package krazy.books.reader.services.dictionary

import java.io.BufferedInputStream
import java.util.zip.DataFormatException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.ArrayDeque
import java.util.zip.Inflater

internal data class BglEntry(
    val headword: String,
    val alternates: List<String>,
    val definition: String
)

/**
 * Stateful parser for Babylon blocks.
 *
 * Info blocks (type 0/3) update the charset hints immediately and entry blocks
 * are decoded straight from the single block buffer that was just read. No
 * block list, section or payload is ever staged on disk or held in memory.
 */
internal class BglEntryParser {

    private var defaultCharsetCode: Int? = null
    private var sourceCharsetCode: Int? = null
    private var targetCharsetCode: Int? = null
    private var utf8 = false

    private val rawMeta = LinkedHashMap<Int, ByteArray>()

    private var defaultEncoding: String = "windows-1252"
    private var sourceEncoding: String = "windows-1252"
    private var targetEncoding: String = "windows-1252"

    fun onInfoBlock(type: Int, data: ByteArray) {
        when (type) {
            0 -> parseType0(data)
            3 -> parseType3(data)
        }
    }

    fun onEntryBlock(type: Int, data: ByteArray): BglEntry? = when (type) {
        1, 7, 10, 13 -> parseClassic(data)
        11 -> parseWideAdaptive(data)
        else -> null
    }

    fun metadata(fallbackName: String): DictionaryMetadata = DictionaryMetadata(
        name = decodeTitle().ifBlank { fallbackName },
        author = decodeAuthor(),
        description = decodeMeta(0x09, targetEncoding),
        language = ""
    )

    private fun parseType0(data: ByteArray) {
        if (data.isEmpty()) return
        if (data[0].toInt() and 0xFF == 8 && data.size >= 2) {
            defaultCharsetCode = data[1].toInt() and 0xFF
            resolveEncodings()
        }
    }

    private fun parseType3(data: ByteArray) {
        if (data.size < 3) return
        val code = ((data[0].toInt() and 0xFF) shl 8) or (data[1].toInt() and 0xFF)
        val value = data.copyOfRange(2, data.size)
        when (code) {
            0x11 -> {
                utf8 = (readIntBe(value, 0, minOf(value.size, 4)) and 0x8000) != 0
                resolveEncodings()
            }
            0x1A -> if (value.isNotEmpty()) {
                sourceCharsetCode = value[0].toInt() and 0xFF
                resolveEncodings()
            }
            0x1B -> if (value.isNotEmpty()) {
                targetCharsetCode = value[0].toInt() and 0xFF
                resolveEncodings()
            }
            0x01, 0x02, 0x09, 0x30, 0x31 -> rawMeta[code] = value
        }
    }

    private fun resolveEncodings() {
        val fallback = charsetFromBglCode(defaultCharsetCode) ?: "windows-1252"
        defaultEncoding = fallback
        sourceEncoding = when {
            utf8 -> "UTF-8"
            else -> charsetFromBglCode(sourceCharsetCode) ?: fallback
        }
        targetEncoding = when {
            utf8 -> "UTF-8"
            else -> charsetFromBglCode(targetCharsetCode) ?: fallback
        }
    }

    private fun decodeTitle(): String {
        rawMeta[0x30]?.let { wide ->
            return decodeUtf16Info(wide).orEmpty()
        }
        return decodeMeta(0x01, targetEncoding)
    }

    private fun decodeAuthor(): String {
        rawMeta[0x31]?.let { wide ->
            return decodeUtf16Info(wide).orEmpty()
        }
        return decodeMeta(0x02, targetEncoding)
    }

    private fun decodeMeta(code: Int, charset: String): String {
        val value = rawMeta[code] ?: return ""
        return sanitizeHeadword(
            decodeCharsetTags(value, charset).replace("\u0000", "")
        )
    }

    private fun decodeUtf16Info(value: ByteArray): String? {
        if (value.size >= 8 && value[0].toInt() == 0 && value[1].toInt() == 1) {
            val chars = readIntBe(value, 2, 4)
            val bytes = (chars * 2).coerceAtMost(value.size - 8).coerceAtLeast(0)
            if (bytes > 0) {
                return String(value, 8, bytes, Charsets.UTF_16LE).trim('\u0000')
            }
        }
        return runCatching {
            String(value, Charsets.UTF_16LE).trim('\u0000')
        }.getOrNull()
    }

    private fun parseClassic(data: ByteArray): BglEntry? {
        var pos = 0
        if (pos >= data.size) return null
        val wordLength = data[pos].toInt() and 0xFF
        pos++
        if (pos + wordLength > data.size) return null
        val wordBytes = data.copyOfRange(pos, pos + wordLength)
        pos += wordLength

        if (pos + 2 > data.size) return null
        val defLength = readIntBe(data, pos, 2)
        pos += 2
        if (defLength < 0 || pos + defLength > data.size) return null
        val defBytes = data.copyOfRange(pos, pos + defLength)
        pos += defLength

        val alternates = mutableListOf<String>()
        while (pos < data.size) {
            val length = data[pos].toInt() and 0xFF
            pos++
            if (pos + length > data.size) break
            if (length > 0) {
                val alt = decodeKey(data.copyOfRange(pos, pos + length))
                if (alt.isNotBlank()) alternates += alt
            }
            pos += length
        }

        val word = decodeKey(wordBytes)
        if (word.isBlank()) return null
        return BglEntry(
            headword = word,
            alternates = alternates.distinct().filter { !it.equals(word, ignoreCase = true) },
            definition = decodeDefinition(defBytes)
        )
    }

    private fun parseWideAdaptive(data: ByteArray): BglEntry? =
        parseWide(data, 5) ?: parseWide(data, 4)

    private fun parseWide(data: ByteArray, wordWidth: Int): BglEntry? {
        var pos = 0
        if (pos + wordWidth > data.size) return null
        val wordLength = readLongBe(data, pos, wordWidth)
        pos += wordWidth
        if (wordLength <= 0 || wordLength > 4096 || pos + wordLength > data.size) return null
        val wordBytes = data.copyOfRange(pos, pos + wordLength.toInt())
        pos += wordLength.toInt()

        if (pos + 4 > data.size) return null
        val altCount = readLongBe(data, pos, 4)
        pos += 4
        if (altCount < 0 || altCount > 4096) return null

        val alternates = mutableListOf<String>()
        for (index in 0 until altCount.toInt()) {
            if (pos + 4 > data.size) return null
            val length = readLongBe(data, pos, 4)
            pos += 4
            if (length == 0L) break
            if (length < 0 || length > 4096 || pos + length > data.size) return null
            val alt = decodeKey(data.copyOfRange(pos, pos + length.toInt()))
            if (alt.isNotBlank()) alternates += alt
            pos += length.toInt()
        }

        if (pos + 4 > data.size) return null
        val defLength = readLongBe(data, pos, 4)
        pos += 4
        if (defLength <= 0 || defLength > MAX_DEFINITION_BYTES || pos + defLength > data.size) {
            return null
        }
        val defBytes = data.copyOfRange(pos, pos + defLength.toInt())

        val word = decodeKey(wordBytes)
        if (word.isBlank()) return null
        return BglEntry(
            headword = word,
            alternates = alternates.distinct().filter { !it.equals(word, ignoreCase = true) },
            definition = decodeDefinition(defBytes)
        )
    }

    private fun decodeKey(bytes: ByteArray): String {
        val decoded = decodeCharsetTags(bytes, sourceEncoding)
        val cleaned = decoded
            .replace(Regex("\\$\\d+\\$"), "")
            .replace(Regex("\\$+"), "")
        return sanitizeHeadword(cleaned)
    }

    private fun decodeDefinition(bytes: ByteArray): String {
        val main = stripTrailingFields(bytes)
        val decoded = decodeCharsetTags(main, targetEncoding)
        return normalizeDefinitionText(decoded)
    }

    private fun stripTrailingFields(bytes: ByteArray): ByteArray {
        var index = 0
        while (index < bytes.size) {
            if (bytes[index].toInt() and 0xFF == 0x14 &&
                (index + 1 >= bytes.size || (bytes[index + 1].toInt() and 0xFF) != 0x20)
            ) {
                return bytes.copyOfRange(0, index)
            }
            index++
        }
        return bytes
    }

    private fun decodeCharsetTags(bytes: ByteArray, defaultEncoding: String): String {
        if (bytes.isEmpty()) return ""
        val raw = String(bytes, Charsets.ISO_8859_1)
        val matches = CHARSET_TAG.findAll(raw).toList()
        if (matches.isEmpty()) {
            return decodeSegment(bytes, defaultEncoding)
        }

        val stack = ArrayDeque<String>()
        val out = StringBuilder()
        var last = 0
        for (match in matches) {
            if (match.range.first > last) {
                val chunk = raw.substring(last, match.range.first)
                out.append(
                    decodeSegment(
                        chunk.toByteArray(Charsets.ISO_8859_1),
                        stack.lastOrNull() ?: defaultEncoding
                    )
                )
            }
            val tag = match.value
            if (tag.startsWith("</")) {
                if (stack.isNotEmpty()) stack.removeLast()
            } else {
                val code = match.groupValues.getOrNull(1)?.lowercase().orEmpty()
                stack.addLast(charsetTagEncoding(code, defaultEncoding))
            }
            last = match.range.last + 1
        }
        if (last < raw.length) {
            out.append(
                decodeSegment(
                    raw.substring(last).toByteArray(Charsets.ISO_8859_1),
                    stack.lastOrNull() ?: defaultEncoding
                )
            )
        }
        return out.toString()
    }

    private fun charsetTagEncoding(code: String, defaultEncoding: String): String = when (code) {
        "t" -> "babylon-reference"
        "u" -> "UTF-8"
        "g" -> "GBK"
        "k", "e" -> sourceEncoding
        else -> defaultEncoding
    }

    private fun decodeSegment(bytes: ByteArray, encoding: String): String {
        if (bytes.isEmpty()) return ""
        if (encoding == "babylon-reference") {
            return decodeBabylonReference(bytes)
        }
        return runCatching {
            String(bytes, charsetForName(encoding))
        }.getOrElse {
            String(bytes, Charsets.UTF_8)
        }
    }

    private fun decodeBabylonReference(bytes: ByteArray): String {
        val text = String(bytes, Charsets.ISO_8859_1)
        val out = StringBuilder()
        for (part in text.split(';')) {
            val trimmed = part.trim()
            if (trimmed.length == 4 && trimmed.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' }) {
                val code = trimmed.toIntOrNull(16)
                if (code != null && code > 0 && code <= 0x10FFFF) {
                    out.appendCodePoint(code)
                }
            }
        }
        return out.toString()
    }

    companion object {
        private const val MAX_DEFINITION_BYTES = 8L * 1024 * 1024

        private val CHARSET_TAG =
            Regex("(?i)<charset\\s+c=['\"]?(\\w)['\"]?>|</charset>")

        private fun charsetFromBglCode(code: Int?): String? = when (code) {
            0x41, 0x42 -> "windows-1252"
            0x43 -> "windows-1250"
            0x44 -> "windows-1251"
            0x45 -> "Shift_JIS"
            0x46 -> "Big5"
            0x47 -> "GBK"
            0x48 -> "windows-1257"
            0x49 -> "windows-1253"
            0x4A -> "EUC-KR"
            0x4B -> "windows-1254"
            0x4C -> "windows-1255"
            0x4D -> "windows-1256"
            0x4E -> "TIS-620"
            else -> null
        }
    }
}

/**
 * Inflates the Babylon gzip payload written by the engine header and emits only
 * the single block that was just decoded. Used on lookup so matching entries are
 * evaluated while the stream is consumed; nothing is queued or written to disk.
 */
internal fun streamBglEntries(
    inflated: InputStream,
    fallbackName: String,
    isActive: () -> Boolean = { true },
    onEntry: (BglEntry) -> Unit
): DictionaryMetadata {
    val parser = BglEntryParser()
    val reader = BlockReader(BufferedInputStream(inflated, STREAM_BUFFER_BYTES))
    while (true) {
        if (!isActive()) break
        val block = reader.next() ?: break
        when (block.type) {
            0, 3 -> parser.onInfoBlock(block.type, block.data)
            1, 7, 10, 11, 13 -> parser.onEntryBlock(block.type, block.data)?.let(onEntry)
        }
    }
    return parser.metadata(fallbackName)
}

/**
 * Index pass: emits each Babylon entry together with the decompressed-stream
 * offset of its block, so a later lookup can re-inflate only up to that point.
 */
internal fun indexBglEntries(
    inflated: InputStream,
    fallbackName: String,
    isActive: () -> Boolean = { true },
    onEntry: (BglEntry, Long) -> Unit
): DictionaryMetadata {
    val parser = BglEntryParser()
    val reader = BlockReader(BufferedInputStream(inflated, STREAM_BUFFER_BYTES))
    while (true) {
        if (!isActive()) break
        val block = reader.next() ?: break
        when (block.type) {
            0, 3 -> parser.onInfoBlock(block.type, block.data)
            1, 7, 10, 11, 13 -> parser.onEntryBlock(block.type, block.data)
                ?.let { onEntry(it, block.startOffset) }
        }
    }
    return parser.metadata(fallbackName)
}

/**
 * Resolves a set of already-sorted block offsets in one pass. Non-target entry
 * blocks are skipped without allocating their payload, and inflation stops as
 * soon as the last requested block has been decoded.
 */
internal fun resolveBglEntriesAt(
    inflated: InputStream,
    targetOffsets: List<Long>,
    isActive: () -> Boolean = { true },
    onEntry: (BglEntry) -> Unit
): DictionaryMetadata {
    val sorted = targetOffsets.distinct().sorted()
    if (sorted.isEmpty()) return DictionaryMetadata("")
    val parser = BglEntryParser()
    val reader = BlockReader(BufferedInputStream(inflated, STREAM_BUFFER_BYTES))
    var targetIndex = 0
    var fallbackName = ""
    try {
        while (targetIndex < sorted.size) {
            if (!isActive()) break
            val block = reader.next { type, start ->
                val isEntry = type == 1 || type == 7 || type == 10 || type == 11 || type == 13
                isEntry && start != sorted[targetIndex]
            } ?: break
            when (block.type) {
                0, 3 -> parser.onInfoBlock(block.type, block.data)
                1, 7, 10, 11, 13 -> {
                    if (block.startOffset == sorted[targetIndex]) {
                        parser.onEntryBlock(block.type, block.data)?.let(onEntry)
                        targetIndex++
                    }
                }
            }
        }
    } finally {
        // no-op: caller owns the stream
    }
    return parser.metadata(fallbackName)
}

/**
 * Copies the raw DEFLATE payload of a single gzip member from [input] to
 * [output] using fixed-size chunks. The gzip header is parsed in place, the
 * trailer is ignored (Babylon writes zeroed CRC/size fields) and nothing is
 * ever spooled to a temporary file or buffered in full.
 */
internal fun gunzipToStream(
    input: InputStream,
    output: OutputStream,
    startOffset: Long = 0L
) {
    val buffered = BufferedInputStream(input, STREAM_BUFFER_BYTES)
    if (startOffset > 0L && !skipFully(buffered, startOffset)) {
        throw IOException("Unable to seek to gzip payload at $startOffset")
    }
    GzipMemberInputStream(buffered).use { inflated ->
        val buffer = ByteArray(STREAM_BUFFER_BYTES)
        while (true) {
            val read = inflated.read(buffer)
            if (read < 0) break
            if (read > 0) output.write(buffer, 0, read)
        }
    }
    output.flush()
}

/**
 * Indexer wrapper retained for callers that want metadata from the whole file.
 * Entries are still streamed one block at a time through [streamBglEntries].
 */
internal class BglIndexer(
    private val source: DictionarySource,
    private val fallbackName: String
) {
    fun index(consumer: (BglEntry) -> Unit): DictionaryMetadata {
        val header = source.readAt(0, 6)
        require(header.size >= 6) { "Invalid Babylon dictionary" }
        require(
            header[0] == 0x12.toByte() &&
                header[1] == 0x34.toByte() &&
                header[2] == 0x00.toByte() &&
                (header[3] == 0x01.toByte() || header[3] == 0x02.toByte())
        ) { "Invalid Babylon dictionary magic" }
        val gzipOffset = ((header[4].toInt() and 0xFF) shl 8) or
            (header[5].toInt() and 0xFF)
        require(gzipOffset >= 6) { "Invalid Babylon gzip offset" }

        var metadata: DictionaryMetadata? = null
        source.openStream().use { raw ->
            val buffered = BufferedInputStream(raw, STREAM_BUFFER_BYTES)
            if (!skipFully(buffered, gzipOffset.toLong())) {
                error("Unable to locate Babylon gzip stream")
            }
            GzipMemberInputStream(buffered).use { inflated ->
                metadata = streamBglEntries(inflated, fallbackName, onEntry = consumer)
            }
        }
        return metadata ?: DictionaryMetadata(fallbackName)
    }
}

private class Block(
    val type: Int,
    val data: ByteArray,
    val startOffset: Long
)

private class BlockReader(private val input: InputStream) {

    var position: Long = 0L
        private set

    fun next(): Block? = next { _, _ -> false }

    fun next(skipData: (type: Int, startOffset: Long) -> Boolean): Block? {
        val startOffset = position
        val first = input.read()
        if (first < 0) return null
        position++
        val type = first and 0x0F
        if (type == 4) return null
        var length = first ushr 4
        if (length < 4) {
            length = readNumber(length + 1) ?: return null
        } else {
            length -= 4
        }
        if (length < 0 || length > MAX_IN_MEMORY_BLOCK_BYTES) return null
        if (skipData(type, startOffset)) {
            if (!skipFully(input, length.toLong())) return null
            position += length
            return Block(type, ByteArray(0), startOffset)
        }
        val data = if (length > 0) readExact(input, length) ?: return null else ByteArray(0)
        position += length
        return Block(type, data, startOffset)
    }

    private fun readNumber(width: Int): Int? {
        if (width !in 1..4) return null
        val bytes = readExact(input, width) ?: return null
        position += width
        return readIntBe(bytes, 0, width)
    }
}

/**
 * Inflates one raw gzip member while ignoring the trailing CRC/size fields.
 * Babylon writes zeroed trailer fields, so a strict GZIPInputStream would
 * reject otherwise valid dictionaries.
 */
private class GzipMemberInputStream(private val input: InputStream) : InputStream() {

    private val inflater = Inflater(true)
    private val inputBuffer = ByteArray(BUFFER_BYTES)
    private var endOfInput = false
    private var closed = false

    init {
        val header = ByteArray(10)
        if (!readFully(input, header)) error("Truncated gzip header")
        require(header[0] == 0x1F.toByte() && header[1] == 0x8B.toByte()) {
            "Invalid gzip stream"
        }
        val flags = header[3].toInt() and 0xFF
        if (flags and 4 != 0) {
            val lengthBytes = ByteArray(2)
            if (!readFully(input, lengthBytes)) error("Truncated gzip extra field")
            val extraLength = (lengthBytes[0].toInt() and 0xFF) or
                ((lengthBytes[1].toInt() and 0xFF) shl 8)
            if (!skipFully(input, extraLength.toLong())) error("Truncated gzip extra field")
        }
        if (flags and 8 != 0 && !skipZeroTerminated(input)) error("Truncated gzip name")
        if (flags and 16 != 0 && !skipZeroTerminated(input)) error("Truncated gzip comment")
        if (flags and 2 != 0 && !skipFully(input, 2)) error("Truncated gzip header checksum")
    }

    override fun read(): Int {
        val single = ByteArray(1)
        val read = read(single, 0, 1)
        return if (read <= 0) -1 else single[0].toInt() and 0xFF
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (closed) throw IOException("Stream closed")
        if (len == 0) return 0
        while (true) {
            if (inflater.finished()) return -1
            val produced = try {
                inflater.inflate(b, off, len)
            } catch (_: DataFormatException) {
                return -1
            }
            if (produced > 0) return produced
            if (inflater.needsInput() && !endOfInput) {
                val read = input.read(inputBuffer)
                if (read <= 0) {
                    endOfInput = true
                } else {
                    inflater.setInput(inputBuffer, 0, read)
                }
                continue
            }
            if (inflater.needsDictionary() || endOfInput) return -1
            if (!inflater.needsInput()) return -1
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        inflater.end()
    }

    companion object {
        private const val BUFFER_BYTES = 64 * 1024

        private fun readFully(input: InputStream, buffer: ByteArray): Boolean {
            var position = 0
            while (position < buffer.size) {
                val read = input.read(buffer, position, buffer.size - position)
                if (read <= 0) return false
                position += read
            }
            return true
        }

        private fun skipZeroTerminated(input: InputStream): Boolean {
            while (true) {
                val value = input.read()
                if (value < 0) return false
                if (value == 0) return true
            }
        }
    }
}

private const val STREAM_BUFFER_BYTES = 64 * 1024
