package krazy.books.reader.services.dictionary

import java.nio.charset.Charset
import java.util.Locale

internal data class MdictResult(
    val title: String,
    val author: String = "",
    val description: String = "",
    val encoding: String = "",
    val count: Int = 0
)

internal data class MdictBlockRef(
    val firstWord: String,
    val keyBlockOffset: Long,
    val keyBlockCompressed: Long,
    val pairIndex: Long,
    val dataPos: Long,
    val globalOffset: Long
)

/**
 * Reader for MDict .mdx dictionaries (engine versions 1.x and 2.x).
 *
 * Key blocks are decoded one at a time and only their record pointers are
 * emitted. Record blocks are never inflated while indexing; lookup resolves
 * just the record block that contains the requested headword.
 */
internal class MdictParser(
    private val source: DictionarySource,
    private val fallbackName: String,
    private val blockCache: DictionaryBlockCache? = null,
    private val cachePrefix: String = "mdict"
) {

    private val header: Map<String, String>
    private val version: Double
    private val encodingName: String
    private val textCharset: Charset
    private val isUtf16: Boolean
    private val numberWidth: Int
    private val encrypted: Int
    private val keySectionOffset: Long
    private var recordSectionOffset: Long = 0
    private var recordInfoStart: Long = 0
    private var recordInfoSize: Long = 0

    init {
        val sizeBytes = source.readAt(0, 4)
        require(sizeBytes.size == 4) { "Not an MDict file" }
        val headerSize = readIntBe(sizeBytes, 0, 4)
        require(headerSize in 0..MAX_HEADER_BYTES) { "Corrupt MDict header size" }
        val headerBytes = source.readAt(4, headerSize)
        require(headerBytes.size == headerSize) { "Truncated MDict header" }
        keySectionOffset = 4L + headerSize + 4L

        val text = decodeHeaderText(headerBytes)
        header = parseAttributes(text)
        version = header["GeneratedByEngineVersion"]?.toDoubleOrNull() ?: 2.0
        encodingName = normalizeEncoding(header["Encoding"].orEmpty())
        isUtf16 = encodingName.equals("UTF-16", ignoreCase = true)
        textCharset = if (isUtf16) Charsets.UTF_16LE else charsetForName(encodingName)
        numberWidth = if (version >= 2.0) 8 else 4
        encrypted = when (val value = header["Encrypted"]?.lowercase(Locale.ROOT)) {
            null, "", "no", "0" -> 0
            "yes" -> 1
            else -> value.toIntOrNull() ?: 0
        }
    }

    fun metadata(): MdictResult = MdictResult(
        title = header["Title"]?.takeIf { it.isNotBlank() } ?: fallbackName,
        author = header["Author"].orEmpty(),
        description = header["Description"].orEmpty(),
        encoding = encodingName
    )

    fun index(consumer: (String, String) -> Unit): MdictResult {
        var count = 0
        forEachEntry { key, location, endOffset ->
            if (emitPointer(key, location, endOffset, consumer)) count++
            true
        }
        return metadata().copy(count = count)
    }

    /**
     * Streams key block headers one at a time, locates entries that match
     * [queryLower] and inflates only the record block(s) covering them.
     */
    fun search(
        queryLower: String,
        limit: Int,
        isActive: () -> Boolean = { true }
    ): List<Pair<String, String>> {
        if (limit <= 0 || queryLower.isBlank()) return emptyList()
        requireSupported()
        val queryKey = collationKey(queryLower)
        val out = ArrayList<Pair<String, String>>(limit)
        forEachEntry(isActive) { key, location, endOffset ->
            if (collationKey(key.word).startsWith(queryKey)) {
                val definition = resolveLocation(key, location, endOffset)
                if (definition.isNotBlank()) {
                    out += key.word to definition
                    if (out.size >= limit) return@forEachEntry false
                }
            }
            true
        }
        return out
    }

    private fun forEachEntry(
        isActive: () -> Boolean = { true },
        consumer: (KeyRef, BlockLocation, Long) -> Boolean
    ) {
        walk(isActive, null, consumer)
    }

    /**
     * Builds a compact per-key-block index: the first key of each block plus
     * the record-pair position at that block. This is far smaller than a
     * per-entry index and lets lookup jump straight to the right block.
     */
    fun buildBlockIndex(
        isActive: () -> Boolean = { true },
        consumer: (MdictBlockRef) -> Unit
    ): MdictResult {
        var count = 0
        walk(
            isActive = isActive,
            onBlockStart = { block, keys ->
                consumer(block)
                count += keys.size
            },
            consumer = { _, _, _ -> true }
        )
        return metadata().copy(count = count)
    }

    fun searchBlock(
        block: MdictBlockRef,
        queryKey: String,
        limit: Int,
        nextBlock: MdictBlockRef?,
        out: MutableList<Pair<String, String>>
    ) {
        if (limit <= 0 || out.size >= limit) return
        requireSupported()
        val decoded = decodedKeyBlock(block.keyBlockOffset, block.keyBlockCompressed) ?: return
        val keys = splitKeyBlock(decoded)
        if (keys.isEmpty()) return
        var nextOffset: Long? = null
        for ((index, key) in keys.withIndex()) {
            if (out.size >= limit) break
            if (!collationKey(key.word).startsWith(queryKey)) continue
            val endOffset = if (index + 1 < keys.size) {
                keys[index + 1].offset
            } else {
                if (nextOffset == null) {
                    nextOffset = nextBlock?.let { firstKeyOffset(it) } ?: Long.MIN_VALUE
                }
                nextOffset?.takeIf { it != Long.MIN_VALUE }
            }
            val location = locationFor(block, key.offset) ?: continue
            val definition = resolveAt(location, key.offset, endOffset)
            if (definition.isNotBlank()) out += key.word to definition
        }
    }

    private fun walk(
        isActive: () -> Boolean,
        onBlockStart: ((MdictBlockRef, List<KeyRef>) -> Unit)?,
        consumer: (KeyRef, BlockLocation, Long) -> Boolean
    ) {
        requireSupported()
        val keySection = readKeySection()
        if (keySection.infos.isEmpty()) return

        val recordHeader = source.readAt(recordSectionOffset, numberWidth * 4)
        require(recordHeader.size == numberWidth * 4) { "Corrupt MDict record section" }
        val blockCount = readNumber(recordHeader, 0)
        val infoSize = readNumber(recordHeader, numberWidth * 2)
        val blockArea = recordHeader.size

        require(blockCount in 0..MAX_BLOCKS) { "Corrupt MDict record block count" }
        require(infoSize in 0..MAX_INFO_BYTES) { "Corrupt MDict record info size" }

        recordInfoStart = recordSectionOffset + blockArea
        recordInfoSize = infoSize

        val pairs = RecordPairReader(source, recordInfoStart, infoSize, numberWidth)
        var dataPos = recordInfoStart + infoSize
        var globalOffset = 0L
        var pair = pairs.next()
        var pairIndex = 0L
        var cursorPos = keySection.keyBlocksStart
        val maxEndPos = keySection.keyBlocksStart + keySection.keyBlockSize
        var previousKey: KeyRef? = null
        var previousBlock: BlockLocation? = null
        var stopped = false

        for (info in keySection.infos) {
            if (stopped || !isActive()) break
            val compressedSize = info.compressed
            if (compressedSize <= 8 || compressedSize > MAX_IN_MEMORY_BLOCK_BYTES) break
            if (cursorPos + compressedSize > maxEndPos) break
            val blockOffset = cursorPos
            val slice = source.readAt(cursorPos, compressedSize.toInt())
            if (slice.size != compressedSize.toInt()) break
            cursorPos += compressedSize
            val decoded = runCatching { decodeBlock(slice) }.getOrNull() ?: continue
            val keyBlock = splitKeyBlock(decoded)
            if (keyBlock.isEmpty()) continue

            onBlockStart?.invoke(
                MdictBlockRef(
                    firstWord = keyBlock.first().word,
                    keyBlockOffset = blockOffset,
                    keyBlockCompressed = compressedSize,
                    pairIndex = pairIndex,
                    dataPos = dataPos,
                    globalOffset = globalOffset
                ),
                keyBlock
            )

            for (key in keyBlock) {
                if (!isActive()) {
                    stopped = true
                    break
                }
                while (pair != null && key.offset >= globalOffset + pair.decompressed) {
                    dataPos += pair.compressed
                    globalOffset += pair.decompressed
                    pair = pairs.next()
                    pairIndex++
                }
                if (pair == null) {
                    stopped = true
                    break
                }
                if (key.offset < globalOffset) continue

                val location = BlockLocation(
                    dataPos = dataPos,
                    compressed = pair.compressed,
                    globalOffset = globalOffset,
                    decompressed = pair.decompressed
                )
                val prior = previousKey
                val priorLocation = previousBlock
                if (prior != null && priorLocation != null) {
                    val endOffset = if (priorLocation.sameBlock(location)) {
                        minOf(key.offset, priorLocation.endOffset())
                    } else {
                        priorLocation.endOffset()
                    }
                    if (!consumer(prior, priorLocation, endOffset)) {
                        stopped = true
                        break
                    }
                }
                previousKey = key
                previousBlock = location
            }
        }

        if (stopped) return
        val finalKey = previousKey
        val finalLocation = previousBlock
        if (finalKey != null && finalLocation != null) {
            consumer(finalKey, finalLocation, finalLocation.endOffset())
        }
    }

    private fun locationFor(block: MdictBlockRef, keyOffset: Long): BlockLocation? {
        if (block.pairIndex < 0) return null
        val pairByteOffset = block.pairIndex * numberWidth * 2L
        if (pairByteOffset > recordInfoSize) return null
        val reader = RecordPairReader(
            source,
            recordInfoStart + pairByteOffset,
            recordInfoSize - pairByteOffset,
            numberWidth
        )
        var dataPos = block.dataPos
        var globalOffset = block.globalOffset
        var pair = reader.next() ?: return null
        while (keyOffset >= globalOffset + pair.decompressed) {
            dataPos += pair.compressed
            globalOffset += pair.decompressed
            pair = reader.next() ?: return null
        }
        if (keyOffset < globalOffset) return null
        return BlockLocation(dataPos, pair.compressed, globalOffset, pair.decompressed)
    }

    private fun firstKeyOffset(block: MdictBlockRef): Long? {
        val decoded = decodedKeyBlock(block.keyBlockOffset, block.keyBlockCompressed) ?: return null
        return splitKeyBlock(decoded).firstOrNull()?.offset
    }

    private fun decodedKeyBlock(offset: Long, compressed: Long): ByteArray? {
        if (compressed <= 8 || compressed > MAX_IN_MEMORY_BLOCK_BYTES) return null
        val key = "$cachePrefix:key:$offset:$compressed"
        blockCache?.get<ByteArray>(key)?.let { return it }
        val slice = source.readAt(offset, compressed.toInt())
        if (slice.size != compressed.toInt()) return null
        val decoded = runCatching { decodeBlock(slice) }.getOrNull() ?: return null
        blockCache?.put(key, decoded, decoded.size.toLong())
        return decoded
    }

    private fun resolveLocation(
        key: KeyRef,
        location: BlockLocation,
        endOffset: Long
    ): String = resolveAt(location, key.offset, endOffset)

    private fun resolveAt(
        location: BlockLocation,
        keyOffset: Long,
        endOffset: Long?
    ): String {
        val start = (keyOffset - location.globalOffset).coerceAtLeast(0)
        val upperBound = minOf(endOffset ?: location.endOffset(), location.endOffset())
        val end = (upperBound - location.globalOffset).coerceAtMost(location.decompressed)
        if (end <= start || start > Int.MAX_VALUE || end > Int.MAX_VALUE) return ""
        val decoded = decodedRecordBlock(location) ?: return ""
        val startIndex = start.toInt()
        val endIndex = minOf(end.toInt(), decoded.size)
        if (startIndex >= decoded.size || endIndex <= startIndex) return ""
        return normalizeDefinitionText(
            String(decoded, startIndex, endIndex - startIndex, textCharset)
                .replace("\u0000", "")
        )
    }

    private fun decodedRecordBlock(location: BlockLocation): ByteArray? {
        if (location.compressed <= 8 || location.compressed > MAX_IN_MEMORY_BLOCK_BYTES) return null
        val key = "$cachePrefix:rec:${location.dataPos}:${location.compressed}"
        blockCache?.get<ByteArray>(key)?.let { return it }
        val raw = source.readAt(location.dataPos, location.compressed.toInt())
        if (raw.size != location.compressed.toInt()) return null
        val decoded = runCatching { decodeBlock(raw) }.getOrNull() ?: return null
        blockCache?.put(key, decoded, decoded.size.toLong())
        return decoded
    }

    fun resolvePointer(pointer: String): String? {
        requireSupported()
        val parts = dictionaryPointerParts(pointer) ?: return null
        if (parts.size < 4) return null
        val dataPos = parts[0].toLongOrNull() ?: return null
        val compressedSize = parts[1].toLongOrNull() ?: return null
        val start = parts[2].toIntOrNull() ?: return null
        val end = parts[3].toIntOrNull() ?: return null
        if (compressedSize <= 8 || compressedSize > MAX_IN_MEMORY_BLOCK_BYTES) return null
        if (start < 0 || end <= start) return null

        val raw = source.readAt(dataPos, compressedSize.toInt())
        if (raw.size != compressedSize.toInt()) return null
        val decoded = runCatching { decodeBlock(raw) }.getOrNull() ?: return null
        if (start >= decoded.size) return null
        val safeEnd = minOf(end, decoded.size)
        if (safeEnd <= start) return null
        return normalizeDefinitionText(
            String(decoded, start, safeEnd - start, textCharset).replace("\u0000", "")
        )
    }

    private fun requireSupported() {
        if (version >= 3.0) error("MDict engine version $version is not supported")
        if (encrypted != 0) error("Encrypted MDict dictionaries are not supported")
    }

    private fun emitPointer(
        key: KeyRef,
        location: BlockLocation,
        endOffset: Long,
        consumer: (String, String) -> Unit
    ): Boolean {
        val start = (key.offset - location.globalOffset).coerceAtLeast(0)
        val end = (minOf(endOffset, location.endOffset()) - location.globalOffset)
            .coerceAtMost(location.decompressed)
        if (end <= start || start > Int.MAX_VALUE || end > Int.MAX_VALUE) return false
        if (key.word.isBlank()) return false
        val pointer = encodeDictionaryPointer(
            location.dataPos.toString(),
            location.compressed.toString(),
            start.toString(),
            end.toString()
        )
        consumer(key.word, pointer)
        return true
    }

    private fun readKeySection(): KeySection {
        val numbersBytes = numbersBytes()
        val block = source.readAt(keySectionOffset, numbersBytes)
        require(block.size == numbersBytes) { "Corrupt MDict key section" }
        val blockCount = readNumber(block, 0)
        val infoSize = readNumber(block, numbersBytes - numberWidth * 2)
        val keyBlockSize = readNumber(block, numbersBytes - numberWidth)
        require(blockCount in 0..MAX_BLOCKS) { "Corrupt MDict key block count" }
        require(infoSize in 0..MAX_INFO_BYTES) { "Corrupt MDict key info size" }
        require(keyBlockSize in 0..MAX_DICTIONARY_BYTES.toLong()) {
            "MDict key block section is too large"
        }

        val adlerBytes = if (version >= 2.0) 4L else 0L
        var pos = keySectionOffset + numbersBytes + adlerBytes
        val infoBytes = source.readAt(pos, infoSize.toInt())
        require(infoBytes.size == infoSize.toInt()) { "Truncated MDict key info" }

        val infos = decodeKeyInfo(infoBytes)
        pos += infoSize
        val keyBlocksStart = pos
        recordSectionOffset = keyBlocksStart + keyBlockSize
        return KeySection(keyBlocksStart, keyBlockSize, infos)
    }

    private fun decodeKeyInfo(bytes: ByteArray): List<KeyBlockInfo> {
        val content = if (version >= 2.0) {
            require(bytes.size >= 8) { "Corrupt MDict key info block" }
            decodeBlock(bytes)
        } else {
            bytes
        }

        val textTerm = if (version >= 2.0) 1 else 0
        val out = ArrayList<KeyBlockInfo>()
        var pos = 0
        while (pos + numberWidth <= content.size) {
            pos += numberWidth

            val headSizeWidth = if (version >= 2.0) 2 else 1
            if (pos + headSizeWidth > content.size) break
            val headSize = readIntBe(content, pos, headSizeWidth)
            pos += headSizeWidth
            pos += textLength(headSize, textTerm)
            if (pos + headSizeWidth > content.size) break
            val tailSize = readIntBe(content, pos, headSizeWidth)
            pos += headSizeWidth
            pos += textLength(tailSize, textTerm)
            if (pos + numberWidth * 2 > content.size) break
            val compressed = readNumber(content, pos)
            val decompressed = readNumber(content, pos + numberWidth)
            pos += numberWidth * 2
            if (compressed > 0) out += KeyBlockInfo(compressed, decompressed)
        }
        return out
    }

    private fun splitKeyBlock(bytes: ByteArray): List<KeyRef> {
        val out = ArrayList<KeyRef>()
        val termWidth = if (isUtf16) 2 else 1
        var pos = 0
        while (pos + numberWidth <= bytes.size) {
            val offset = readNumber(bytes, pos)
            pos += numberWidth
            var end = -1
            var cursor = pos
            while (cursor + termWidth <= bytes.size) {
                var zero = true
                for (index in 0 until termWidth) {
                    if (bytes[cursor + index].toInt() != 0) {
                        zero = false
                        break
                    }
                }
                if (zero) {
                    end = cursor
                    break
                }
                cursor += termWidth
            }
            if (end < 0) end = bytes.size
            val word = sanitizeHeadword(String(bytes, pos, end - pos, textCharset))
            pos = (end + termWidth).coerceAtMost(bytes.size)
            if (word.isNotBlank()) out += KeyRef(offset, word)
        }
        return out
    }

    private fun decodeBlock(bytes: ByteArray): ByteArray {
        require(bytes.size >= 8) { "Corrupt MDict block" }
        val type = bytes.copyOfRange(0, 4)
        val payload = bytes.copyOfRange(8, bytes.size)
        return when {
            type.contentEquals(TYPE_NONE) -> payload
            type.contentEquals(TYPE_ZLIB) -> inflateZlib(payload)
            type.contentEquals(TYPE_LZO) -> error("LZO-compressed MDict blocks are not supported")
            else -> error("Unsupported MDict block compression")
        }
    }

    private fun textLength(size: Int, term: Int): Int =
        if (isUtf16) (size + term) * 2 else size + term

    private fun numbersBytes(): Int = numberWidth * (if (version >= 2.0) 5 else 4)

    private fun readNumber(bytes: ByteArray, offset: Int): Long =
        readLongBe(bytes, offset, numberWidth)

    private data class KeyRef(val offset: Long, val word: String)

    private data class KeyBlockInfo(val compressed: Long, val decompressed: Long)

    private data class KeySection(
        val keyBlocksStart: Long,
        val keyBlockSize: Long,
        val infos: List<KeyBlockInfo>
    )

    private data class BlockLocation(
        val dataPos: Long,
        val compressed: Long,
        val globalOffset: Long,
        val decompressed: Long
    ) {
        fun endOffset(): Long = globalOffset + decompressed

        fun sameBlock(other: BlockLocation): Boolean =
            dataPos == other.dataPos && compressed == other.compressed
    }

    private class RecordPairReader(
        private val source: DictionarySource,
        private val infoStart: Long,
        private val infoSize: Long,
        private val numberWidth: Int
    ) {
        private val buffer = ByteArray(BUFFER_BYTES)
        private var bufferPos = 0
        private var bufferLimit = 0
        private var sourcePos = infoStart
        private var sourceRemaining = infoSize

        fun next(): PairInfo? {
            val compressed = readNumber() ?: return null
            val decompressed = readNumber() ?: return null
            if (compressed <= 8 || compressed > MAX_IN_MEMORY_BLOCK_BYTES) return null
            if (decompressed < 0) return null
            return PairInfo(compressed, decompressed)
        }

        private fun readNumber(): Long? {
            if (!ensure(numberWidth)) return null
            val value = readLongBe(buffer, bufferPos, numberWidth)
            bufferPos += numberWidth
            return value
        }

        private fun ensure(count: Int): Boolean {
            if (bufferLimit - bufferPos >= count) return true
            if (bufferPos > 0) {
                System.arraycopy(buffer, bufferPos, buffer, 0, bufferLimit - bufferPos)
                bufferLimit -= bufferPos
                bufferPos = 0
            }
            while (bufferLimit < count) {
                if (sourceRemaining <= 0) return false
                val toRead = minOf((buffer.size - bufferLimit).toLong(), sourceRemaining)
                    .coerceAtMost(Int.MAX_VALUE.toLong())
                    .toInt()
                if (toRead <= 0) return false
                val bytes = source.readAt(sourcePos, toRead)
                if (bytes.isEmpty()) return false
                System.arraycopy(bytes, 0, buffer, bufferLimit, bytes.size)
                bufferLimit += bytes.size
                sourcePos += bytes.size
                sourceRemaining -= bytes.size
            }
            return true
        }

        companion object {
            private const val BUFFER_BYTES = 64 * 1024
        }
    }

    private data class PairInfo(val compressed: Long, val decompressed: Long)

    companion object {
        private const val MAX_HEADER_BYTES = 16 * 1024 * 1024
        private const val MAX_INFO_BYTES = 64L * 1024 * 1024
        private const val MAX_BLOCKS = 10_000_000L

        private val TYPE_NONE = byteArrayOf(0, 0, 0, 0)
        private val TYPE_LZO = byteArrayOf(1, 0, 0, 0)
        private val TYPE_ZLIB = byteArrayOf(2, 0, 0, 0)

        private fun decodeHeaderText(bytes: ByteArray): String {
            var payload = bytes
            if (payload.size >= 2 && payload[payload.size - 1].toInt() == 0 &&
                payload[payload.size - 2].toInt() == 0
            ) {
                payload = payload.copyOfRange(0, payload.size - 2)
            }
            val charset = when {
                payload.size >= 2 && payload[0] == 0xFE.toByte() && payload[1] == 0xFF.toByte() ->
                    Charsets.UTF_16BE
                payload.size >= 2 && payload[0] == 0xFF.toByte() && payload[1] == 0xFE.toByte() ->
                    Charsets.UTF_16LE
                else -> Charsets.UTF_16LE
            }
            return String(payload, charset)
        }

        private fun parseAttributes(text: String): Map<String, String> {
            val out = LinkedHashMap<String, String>()
            val regex = Regex("(\\w+)=\"(.*?)\"", RegexOption.DOT_MATCHES_ALL)
            for (match in regex.findAll(text)) {
                out[match.groupValues[1]] = match.groupValues[2]
            }
            return out
        }

        private fun normalizeEncoding(raw: String): String {
            val name = raw.trim().ifBlank { "UTF-8" }
            return when (name.uppercase(Locale.ROOT)) {
                "GBK", "GB2312" -> "GB18030"
                else -> name
            }
        }
    }
}
