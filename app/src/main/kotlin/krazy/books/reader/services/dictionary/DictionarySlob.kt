package krazy.books.reader.services.dictionary

import java.nio.charset.Charset
import java.util.LinkedHashMap

internal data class SlobItem(
    val key: String,
    val binIndex: Int,
    val itemIndex: Int,
    val fragment: String
)

internal data class SlobContent(
    val bytes: ByteArray,
    val contentType: String
)

/**
 * Reader for the SLOB ("!-1SLOB") dictionary format. Only the header, the
 * requested reference record, and the containing compressed bin are read from
 * disk. Decompressed bins are kept in a small LRU cache instead of the whole
 * dictionary.
 */
internal class SlobFile(
    private val source: DictionarySource,
    private val cache: DictionaryBlockCache = DictionaryBlockCache(),
    private val cachePrefix: String = "slob"
) {

    private val storeOffset: Long
    val refCount: Int
    private val refPositionsOffset: Long
    private val refDataOffset: Long
    private val binPositionsOffset: Long
    private val binDataOffset: Long

    val charset: Charset
    val compression: String
    val tags: Map<String, String>
    private val contentTypes: List<String>

    init {
        val reader = SourceReader(source)
        val magic = reader.readBytes(MAGIC.size)
        require(magic.contentEquals(MAGIC)) { "Not a SLOB dictionary" }
        reader.readBytes(16)
        val encodingName = reader.readTinyText(Charsets.UTF_8)
        charset = charsetForName(encodingName.ifBlank { "UTF-8" })
        compression = reader.readTinyText(charset)
        require(compression in SUPPORTED_COMPRESSIONS) {
            "Unsupported SLOB compression: $compression"
        }

        val tagCount = reader.readUByte()
        val parsedTags = LinkedHashMap<String, String>()
        repeat(tagCount) {
            val key = reader.readTinyText(charset)
            val value = reader.readTinyText(charset)
            if (key.isNotEmpty()) parsedTags[key] = value
        }
        tags = parsedTags

        val typeCount = reader.readUByte()
        val types = ArrayList<String>(typeCount)
        repeat(typeCount) { types += reader.readText(charset, 2) }
        contentTypes = types

        reader.readInt()
        storeOffset = reader.readLong()
        reader.readLong()
        val refsOffset = reader.position.toLong()

        refCount = readIntAt(refsOffset)
        refPositionsOffset = refsOffset + 4
        refDataOffset = refPositionsOffset + refCount.toLong() * 8L

        val binCount = readIntAt(storeOffset)
        binPositionsOffset = storeOffset + 4
        binDataOffset = binPositionsOffset + binCount.toLong() * 8L
    }

    fun ref(index: Int): SlobItem {
        require(index in 0 until refCount) { "SLOB ref index out of range: $index" }
        val position = readLongAt(refPositionsOffset + index.toLong() * 8L)
        val absolute = refDataOffset + position
        var prefetch = REF_RECORD_PREFETCH
        while (true) {
            val chunk = source.readAt(absolute, prefetch)
            require(chunk.isNotEmpty()) { "Unable to read SLOB ref $index" }
            val parsed = runCatching {
                val cursor = ByteCursor(chunk)
                val key = cursor.readText(charset, 2)
                val binIndex = cursor.readInt()
                val itemIndex = cursor.readUShort()
                val fragment = cursor.readTinyText(charset)
                SlobItem(key, binIndex, itemIndex, fragment)
            }.getOrNull()
            if (parsed != null) return parsed
            if (chunk.size < prefetch || prefetch >= MAX_REF_RECORD_PREFETCH) {
                throw IllegalStateException("Unable to parse SLOB ref $index")
            }
            prefetch = minOf(prefetch * 4, MAX_REF_RECORD_PREFETCH)
        }
    }

    fun content(item: SlobItem): SlobContent {
        val bin = loadBin(item.binIndex)
        val bytes = bin.bin.item(item.itemIndex)
        val typeId = bin.contentTypeIds.getOrNull(item.itemIndex)?.toInt()?.and(0xFF) ?: -1
        val type = contentTypes.getOrNull(typeId).orEmpty()
        return SlobContent(bytes, type)
    }

    /**
     * Binary-searches the on-disk reference table without loading it. Each step
     * reads only the single reference record that is compared.
     */
    fun search(query: String): SlobItem? {
        if (refCount <= 0) return null
        val target = collationKey(sanitizeHeadword(query))
        if (target.isEmpty()) return null
        var low = 0
        var high = refCount - 1
        while (low <= high) {
            val middle = (low + high) ushr 1
            val item = runCatching { ref(middle) }.getOrNull() ?: return null
            val key = collationKey(sanitizeHeadword(item.key))
            val compared = key.compareTo(target)
            when {
                compared == 0 -> return item
                compared < 0 -> low = middle + 1
                else -> high = middle - 1
            }
        }
        return null
    }

    internal fun effectiveCharset(contentType: String): Charset {
        val match = CHARSET_PARAM_REGEX.find(contentType)
        val paramCharset = match?.groupValues?.getOrNull(1)?.trim()
        return if (!paramCharset.isNullOrBlank()) {
            charsetForName(paramCharset)
        } else {
            charset
        }
    }

    private fun loadBin(binIndex: Int): CachedBin {
        val cacheKey = "$cachePrefix:bin:$binIndex"
        cache.get<CachedBin>(cacheKey)?.let { return it }
        val position = readLongAt(binPositionsOffset + binIndex.toLong() * 8L)
        val absolute = binDataOffset + position
        val header = source.readAt(absolute, 8)
        require(header.size == 8) { "Unable to read SLOB bin $binIndex" }
        val cursor = ByteCursor(header)
        val itemCount = cursor.readInt()
        require(itemCount in 0..MAX_BIN_ITEMS) { "Corrupt SLOB bin item count" }

        val typeIdsOffset = absolute + 4
        val contentTypeIds = source.readAt(typeIdsOffset, itemCount)
        val lengthOffset = typeIdsOffset + itemCount
        val lengthBytes = source.readAt(lengthOffset, 4)
        require(lengthBytes.size == 4) { "Unable to read SLOB bin length" }
        val compressedLength = readIntBe(lengthBytes, 0, 4)
        require(compressedLength in 0..MAX_IN_MEMORY_BLOCK_BYTES) {
            "SLOB bin is too large: $compressedLength"
        }
        val compressed = source.readAt(lengthOffset + 4, compressedLength)
        require(compressed.size == compressedLength) { "Truncated SLOB bin $binIndex" }
        val decoded = decompress(compressed)
        require(decoded.size <= MAX_IN_MEMORY_BLOCK_BYTES) {
            "SLOB bin decompresses to too many bytes: ${decoded.size}"
        }
        val cached = CachedBin(contentTypeIds, SlobBin(decoded))
        cache.put(cacheKey, cached, decoded.size.toLong())
        return cached
    }

    private fun decompress(bytes: ByteArray): ByteArray = when (compression) {
        "zlib" -> inflateZlib(bytes)
        "bz2" -> decompressBz2(bytes)
        "lzma2" -> decompressLzma2(bytes)
        else -> bytes
    }

    private fun readIntAt(offset: Long): Int {
        val bytes = source.readAt(offset, 4)
        require(bytes.size == 4) { "Unexpected end of SLOB file" }
        return readIntBe(bytes, 0, 4)
    }

    private fun readLongAt(offset: Long): Long {
        val bytes = source.readAt(offset, 8)
        require(bytes.size == 8) { "Unexpected end of SLOB file" }
        return readLongBe(bytes, 0, 8)
    }

    private class CachedBin(
        val contentTypeIds: ByteArray,
        val bin: SlobBin
    )

    private class SlobBin(private val bytes: ByteArray) {
        private val count =
            if (bytes.size < 4) 0 else readIntBe(bytes, 0, 4).coerceIn(0, (bytes.size - 4) / 4)
        private val positionsOffset = 4
        private val dataOffset = positionsOffset + count * 4

        fun item(index: Int): ByteArray {
            require(index in 0 until count) { "SLOB item index out of range: $index" }
            val position = readIntBe(bytes, positionsOffset + index * 4, 4)
            val lengthOffset = dataOffset + position
            require(lengthOffset >= 0 && lengthOffset + 4 <= bytes.size) {
                "Corrupt SLOB item position"
            }
            val length = readIntBe(bytes, lengthOffset, 4)
            val start = lengthOffset + 4
            require(length >= 0 && start + length <= bytes.size) {
                "Corrupt SLOB item length"
            }
            return bytes.copyOfRange(start, start + length)
        }
    }

    private class ByteCursor(private val bytes: ByteArray, var position: Int = 0) {

        fun readUByte(): Int {
            require(position < bytes.size) { "Unexpected end of SLOB header" }
            return bytes[position++].toInt() and 0xFF
        }

        fun readUShort(): Int {
            require(position + 2 <= bytes.size) { "Unexpected end of SLOB header" }
            val value = ((bytes[position].toInt() and 0xFF) shl 8) or
                (bytes[position + 1].toInt() and 0xFF)
            position += 2
            return value
        }

        fun readInt(): Int {
            require(position + 4 <= bytes.size) { "Unexpected end of SLOB header" }
            val value = readIntBe(bytes, position, 4)
            position += 4
            return value
        }

        fun readLong(): Long {
            require(position + 8 <= bytes.size) { "Unexpected end of SLOB header" }
            val value = readLongBe(bytes, position, 8)
            position += 8
            return value
        }

        fun readBytes(length: Int): ByteArray {
            require(length >= 0 && position + length <= bytes.size) {
                "Unexpected end of SLOB header"
            }
            val out = bytes.copyOfRange(position, position + length)
            position += length
            return out
        }

        fun readTinyText(charset: Charset): String = readText(charset, 1)

        fun readText(charset: Charset, lengthWidth: Int): String {
            val length = when (lengthWidth) {
                1 -> readUByte()
                else -> readUShort()
            }
            var payload = readBytes(length)
            val maxLength = if (lengthWidth == 1) 0xFF else 0xFFFF
            if (length == maxLength) {
                val terminator = payload.indexOfZero(0)
                if (terminator >= 0) payload = payload.copyOfRange(0, terminator)
            }
            return String(payload, charset)
        }
    }

    private class SourceReader(private val source: DictionarySource) {
        private var buffer: ByteArray = source.readAt(
            0,
            if (source.size >= 0) {
                minOf(source.size, INITIAL_PREFETCH.toLong()).toInt()
            } else {
                INITIAL_PREFETCH
            }
        )
        private var cursor = 0

        val position: Int get() = cursor

        fun readUByte(): Int {
            ensure(1)
            return buffer[cursor++].toInt() and 0xFF
        }

        fun readUShort(): Int {
            ensure(2)
            val value = ((buffer[cursor].toInt() and 0xFF) shl 8) or
                (buffer[cursor + 1].toInt() and 0xFF)
            cursor += 2
            return value
        }

        fun readInt(): Int {
            ensure(4)
            val value = readIntBe(buffer, cursor, 4)
            cursor += 4
            return value
        }

        fun readLong(): Long {
            ensure(8)
            val value = readLongBe(buffer, cursor, 8)
            cursor += 8
            return value
        }

        fun readBytes(length: Int): ByteArray {
            ensure(length)
            val out = buffer.copyOfRange(cursor, cursor + length)
            cursor += length
            return out
        }

        fun readTinyText(charset: Charset): String = readText(charset, 1)

        fun readText(charset: Charset, lengthWidth: Int): String {
            val length = if (lengthWidth == 1) readUByte() else readUShort()
            var payload = readBytes(length)
            val maxLength = if (lengthWidth == 1) 0xFF else 0xFFFF
            if (length == maxLength) {
                val terminator = payload.indexOfZero(0)
                if (terminator >= 0) payload = payload.copyOfRange(0, terminator)
            }
            return String(payload, charset)
        }

        private fun ensure(count: Int) {
            val required = cursor + count
            if (required <= buffer.size) return
            if (source.size >= 0) {
                require(required.toLong() <= source.size) { "Unexpected end of SLOB file" }
            }
            var target = maxOf(buffer.size * 2, required, INITIAL_PREFETCH)
            if (target.toLong() > MAX_HEADER_BYTES) target = MAX_HEADER_BYTES
            if (source.size >= 0 && target.toLong() > source.size) target = source.size.toInt()
            buffer = source.readAt(0, target)
            require(buffer.size >= required) { "Unable to expand SLOB header buffer" }
        }
    }

    companion object {
        private val MAGIC = "!-1SLOB\u001F".toByteArray(Charsets.ISO_8859_1)
        private const val INITIAL_PREFETCH = 64 * 1024
        private const val REF_RECORD_PREFETCH = 8 * 1024
        private const val MAX_REF_RECORD_PREFETCH = 256 * 1024
        private const val MAX_HEADER_BYTES = 4 * 1024 * 1024
        private const val MAX_BIN_ITEMS = 0xFFFF
        private val SUPPORTED_COMPRESSIONS = setOf("", "zlib", "bz2", "lzma2")
        private val CHARSET_PARAM_REGEX = Regex("(?i)charset=([^;\\s]+)")
    }
}
