package krazy.books.reader.services.dictionary

import java.util.zip.Inflater

/**
 * Random-access reader for dictzip (`.dict.dz`) files. Dictzip is a gzip member
 * whose FEXTRA field carries a chunk table, letting each chunk be inflated
 * independently. Only the chunks an entry spans are ever touched.
 */
internal class DictionaryDictzip private constructor(
    private val source: DictionarySource,
    private val cache: DictionaryBlockCache,
    private val cachePrefix: String,
    private val dataOffset: Long,
    private val chunkLength: Int,
    private val chunkLengths: IntArray
) {

    private val chunkStarts = LongArray(chunkLengths.size + 1).also { starts ->
        for (index in chunkLengths.indices) {
            starts[index + 1] = starts[index] + chunkLengths[index]
        }
    }

    /** Upper bound of the decompressed data length (the final chunk may be shorter). */
    val size: Long = chunkLength.toLong() * chunkLengths.size

    fun readAt(offset: Long, length: Int): ByteArray {
        if (offset < 0 || length <= 0 || offset >= size) return ByteArray(0)
        val actual = minOf(length.toLong(), size - offset).toInt()
        if (actual <= 0) return ByteArray(0)
        val out = ByteArray(actual)
        var outPos = 0
        var remaining = actual
        var chunkIndex = (offset / chunkLength).toInt()
        var within = (offset % chunkLength).toInt()
        while (remaining > 0 && chunkIndex < chunkLengths.size) {
            val chunk = loadChunk(chunkIndex)
            if (chunk.isEmpty()) break
            if (within >= chunk.size) break
            val take = minOf(remaining, chunk.size - within)
            System.arraycopy(chunk, within, out, outPos, take)
            outPos += take
            remaining -= take
            chunkIndex++
            within = 0
        }
        return if (outPos == actual) out else out.copyOf(outPos)
    }

    private fun loadChunk(index: Int): ByteArray {
        val key = "$cachePrefix:dz:$index"
        cache.get<ByteArray>(key)?.let { return it }
        val compressedStart = dataOffset + chunkStarts[index]
        val compressedSize = chunkLengths[index]
        if (compressedSize <= 0 || compressedSize > MAX_IN_MEMORY_BLOCK_BYTES) return ByteArray(0)
        val raw = source.readAt(compressedStart, compressedSize)
        if (raw.size != compressedSize) return ByteArray(0)
        val inflated = inflateRaw(raw, chunkLength) ?: return ByteArray(0)
        cache.put(key, inflated, inflated.size.toLong())
        return inflated
    }

    companion object {
        private const val GZIP_HEADER_BYTES = 12
        private const val EXTRA_RA_SUBFIELD = 0x5241

        fun open(
            source: DictionarySource,
            cache: DictionaryBlockCache,
            cachePrefix: String
        ): DictionaryDictzip? {
            if (source.size in 0L until GZIP_HEADER_BYTES.toLong()) return null
            val head = source.readAt(0, 64 * 1024)
            if (head.size < GZIP_HEADER_BYTES) return null
            if (head[0] != 0x1F.toByte() || head[1] != 0x8B.toByte()) return null
            if (head[2].toInt() and 0xFF != 8) return null
            val flags = head[3].toInt() and 0xFF
            if (flags and 4 == 0) return null
            val extraLength = readIntLe(head, 10, 2)
            val extraStart = GZIP_HEADER_BYTES
            val extraEnd = extraStart + extraLength
            if (extraLength <= 0 || extraEnd > head.size) return null

            var chunkLength = 0
            var chunkLengths: IntArray? = null
            var pos = extraStart
            while (pos + 4 <= extraEnd) {
                val si1 = head[pos].toInt() and 0xFF
                val si2 = head[pos + 1].toInt() and 0xFF
                val length = readIntLe(head, pos + 2, 2)
                val dataStart = pos + 4
                val dataEnd = dataStart + length
                if (dataEnd > extraEnd) break
                if ((si1 shl 8 or si2) == EXTRA_RA_SUBFIELD && length >= 6) {
                    val chunkLengthValue = readIntLe(head, dataStart + 2, 2)
                    val chunkCount = readIntLe(head, dataStart + 4, 2)
                    if (chunkLengthValue > 0 && chunkCount > 0) {
                        val tableBytes = chunkCount * 2
                        if (dataStart + 6 + tableBytes <= dataEnd) {
                            val table = IntArray(chunkCount)
                            var valid = true
                            for (i in 0 until chunkCount) {
                                val value = readIntLe(head, dataStart + 6 + i * 2, 2)
                                if (value < 0) {
                                    valid = false
                                    break
                                }
                                table[i] = value
                            }
                            if (valid) {
                                chunkLength = chunkLengthValue
                                chunkLengths = table
                            }
                        }
                    }
                }
                pos = dataEnd
            }
            val parsedLengths = chunkLengths ?: return null
            var dataOffset = extraEnd
            if (flags and 8 != 0) {
                dataOffset = skipZeroTerminated(head, dataOffset)
            }
            if (flags and 16 != 0) {
                dataOffset = skipZeroTerminated(head, dataOffset)
            }
            if (flags and 2 != 0) {
                dataOffset += 2
            }
            if (dataOffset < 0 || dataOffset >= head.size) return null
            if (chunkLength <= 0) return null
            return DictionaryDictzip(
                source = source,
                cache = cache,
                cachePrefix = cachePrefix,
                dataOffset = dataOffset.toLong(),
                chunkLength = chunkLength,
                chunkLengths = parsedLengths
            )
        }

        private fun skipZeroTerminated(bytes: ByteArray, start: Int): Int {
            var index = start
            while (index < bytes.size && bytes[index].toInt() != 0) index++
            return index + 1
        }

        private fun inflateRaw(raw: ByteArray, expected: Int): ByteArray? {
            val limit = minOf(expected, MAX_IN_MEMORY_BLOCK_BYTES)
            if (limit <= 0) return null
            val inflater = Inflater(true)
            try {
                inflater.setInput(raw)
                val out = ByteArray(limit)
                var total = 0
                while (total < out.size && !inflater.finished()) {
                    val read = inflater.inflate(out, total, out.size - total)
                    if (read > 0) {
                        total += read
                    } else if (inflater.needsInput() || inflater.needsDictionary()) {
                        break
                    } else {
                        break
                    }
                }
                return if (total <= 0) null else out.copyOf(total)
            } catch (_: Exception) {
                return null
            } finally {
                inflater.end()
            }
        }
    }
}
