package krazy.libmobi

import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.charset.Charset

/**
 * Header-only MOBI/KF8 reader. It follows the same lazy strategy as the reference
 * JavaScript parser: read the PDB record table, then load only the header records
 * (and optionally the cover resource) with [RandomAccessFile]. The full document
 * and its image records are never read into memory here.
 */
object MobiHeaderReader {

    private const val MAX_RECORD0_BYTES = 2 * 1024 * 1024
    private const val MAX_COVER_BYTES = 32 * 1024 * 1024L
    private const val NOT_SET = 0xFFFFFFFFL

    data class Metadata(
        val title: String = "",
        val author: String = "",
        val publisher: String = "",
        val subject: String = "",
        val date: String = "",
        val description: String = "",
        val language: String = "",
        val cover: ByteArray? = null
    )

    fun read(file: File, includeCover: Boolean): Metadata? = runCatching {
        RandomAccessFile(file, "r").use { raf ->
            readFrom(RandomAccessFileSource(raf), includeCover)
        }
    }.getOrNull()

    fun read(channel: FileChannel, includeCover: Boolean): Metadata? = runCatching {
        readFrom(ChannelSource(channel), includeCover)
    }.getOrNull()

    private interface Source {
        val length: Long
        fun read(offset: Long, destination: ByteArray, length: Int)
    }

    private class RandomAccessFileSource(private val raf: RandomAccessFile) : Source {
        override val length: Long get() = raf.length()

        override fun read(offset: Long, destination: ByteArray, length: Int) {
            raf.seek(offset)
            raf.readFully(destination, 0, length)
        }
    }

    private class ChannelSource(private val channel: FileChannel) : Source {
        override val length: Long get() = channel.size()

        override fun read(offset: Long, destination: ByteArray, length: Int) {
            val buffer = ByteBuffer.wrap(destination, 0, length)
            var position = offset
            while (buffer.hasRemaining()) {
                val read = channel.read(buffer, position)
                if (read < 0) throw EOFException("unexpected end of file")
                if (read == 0) throw IOException("read returned 0 bytes")
                position += read
            }
        }
    }

    private fun readFrom(source: Source, includeCover: Boolean): Metadata? {
        val fileLength = source.length
        if (fileLength < 78) return null

        val pdb = ByteArray(78)
        source.read(0L, pdb, pdb.size)
        val pdbName = ascii(pdb, 0, 32)
        val numRecords = u16(pdb, 76)
        if (numRecords <= 0) return null

        val tableLength = numRecords * 8
        if (78L + tableLength > fileLength) return null
        val table = ByteArray(tableLength)
        source.read(78L, table, table.size)

        fun recordStart(index: Int): Long = u32(table, index * 8)
        fun recordEnd(index: Int): Long =
            if (index + 1 < numRecords) recordStart(index + 1) else fileLength

        fun readRecord(index: Int, maxBytes: Long): ByteArray? {
            if (index !in 0 until numRecords) return null
            val start = recordStart(index)
            val end = recordEnd(index)
            if (start < 0L || end <= start || start >= fileLength) return null
            val length = (end - start).coerceAtMost(maxBytes)
            if (length <= 0L) return null
            val bytes = ByteArray(length.toInt())
            source.read(start, bytes, bytes.size)
            return bytes
        }

        fun readRecordPrefix(index: Int, maxBytes: Int): ByteArray? {
            if (index !in 0 until numRecords) return null
            val start = recordStart(index)
            val end = recordEnd(index)
            if (start < 0L || end <= start || start >= fileLength) return null
            val length = (end - start).coerceAtMost(maxBytes.toLong()).toInt()
            if (length <= 0) return null
            val bytes = ByteArray(length)
            source.read(start, bytes, bytes.size)
            return bytes
        }

        val record0 = readRecord(0, MAX_RECORD0_BYTES.toLong()) ?: return null
        val mobiHeader = parseMobiHeader(record0)

        if (mobiHeader == null) {
            val compression = u16(record0, 0)
            if (compression !in setOf(1, 2, 17480)) return null
            return Metadata(title = pdbName)
        }

        var chosenHeader: MobiHeader = mobiHeader
        var chosenRecord = record0
        var kf8Boundary: Long? = null
        if (mobiHeader.version < 8L) {
            val boundary = mobiHeader.exth?.uint(121)
            if (boundary != null && boundary != NOT_SET) {
                kf8Boundary = boundary
                for (candidate in longArrayOf(boundary, boundary + 1)) {
                    if (candidate < 1L || candidate >= numRecords.toLong()) continue
                    val record = readRecord(candidate.toInt(), MAX_RECORD0_BYTES.toLong()) ?: continue
                    val header = parseMobiHeader(record) ?: continue
                    if (header.version >= 8L) {
                        chosenHeader = header
                        chosenRecord = record
                        break
                    }
                }
            }
        }

        val primary = extractFields(chosenHeader, chosenRecord, pdbName)
        val secondary = if (chosenRecord !== record0) {
            extractFields(mobiHeader, record0, pdbName)
        } else null

        fun pick(first: String, second: String?): String =
            first.ifBlank { second.orEmpty() }

        val coverCandidates = LinkedHashSet<Long>()
        fun addCoverCandidate(header: MobiHeader, offset: Long?) {
            if (offset == null || offset == NOT_SET) return
            val base = header.resourceStart
            val absolute = base + offset
            if (absolute in 0 until numRecords.toLong()) coverCandidates.add(absolute)
            if (header !== mobiHeader && kf8Boundary != null) {
                val relative = kf8Boundary + 1 + base + offset
                if (relative in 0 until numRecords.toLong()) coverCandidates.add(relative)
            }
        }

        val chosenCoverOffset = chosenHeader.exth?.uint(201) ?: chosenHeader.exth?.uint(202)
        val mobiCoverOffset = mobiHeader.exth?.uint(201) ?: mobiHeader.exth?.uint(202)
        if (chosenHeader !== mobiHeader) {
            addCoverCandidate(mobiHeader, mobiCoverOffset)
            addCoverCandidate(mobiHeader, chosenCoverOffset)
            addCoverCandidate(chosenHeader, chosenCoverOffset)
            addCoverCandidate(chosenHeader, mobiCoverOffset)
        } else {
            addCoverCandidate(chosenHeader, chosenCoverOffset)
        }

        var cover: ByteArray? = null
        if (includeCover) {
            for (candidate in coverCandidates) {
                val prefix = runCatching {
                    readRecordPrefix(candidate.toInt(), 16)
                }.getOrNull() ?: continue
                if (looksLikeImage(prefix)) {
                    cover = runCatching {
                        readRecord(candidate.toInt(), MAX_COVER_BYTES)
                    }.getOrNull()
                    if (cover != null) break
                }
            }
            if (cover == null) {
                val first = coverCandidates.firstOrNull()
                if (first != null) {
                    cover = runCatching {
                        readRecord(first.toInt(), MAX_COVER_BYTES)
                    }.getOrNull()
                }
            }
        }

        return Metadata(
            title = pick(primary.title, secondary?.title).ifBlank { pdbName },
            author = pick(primary.author, secondary?.author),
            publisher = pick(primary.publisher, secondary?.publisher),
            subject = pick(primary.subject, secondary?.subject),
            date = pick(primary.date, secondary?.date),
            description = pick(primary.description, secondary?.description),
            language = pick(primary.language, secondary?.language),
            cover = cover
        )
    }

    private data class Fields(
        val title: String,
        val author: String,
        val publisher: String,
        val subject: String,
        val date: String,
        val description: String,
        val language: String
    )

    private data class MobiHeader(
        val version: Long,
        val encoding: Long,
        val titleOffset: Long,
        val titleLength: Long,
        val resourceStart: Long,
        val localeLanguage: Int,
        val exth: Exth?
    )

    private class Exth(private val entries: Map<Int, List<ByteArray>>, private val encoding: Long) {
        fun string(type: Int): String =
            entries[type]?.firstOrNull()?.let { decode(it, encoding).trim('\u0000', ' ', '\r', '\n') }.orEmpty()

        fun strings(type: Int): List<String> = entries[type].orEmpty().mapNotNull { raw ->
            decode(raw, encoding).trim('\u0000', ' ', '\r', '\n').ifBlank { null }
        }

        fun uint(type: Int): Long? =
            entries[type]?.firstOrNull()?.takeIf { it.size >= 4 }?.let { u32(it, 0) }
    }

    private fun parseMobiHeader(buf: ByteArray): MobiHeader? {
        if (buf.size < 132) return null
        if (ascii(buf, 16, 4) != "MOBI") return null
        val headerLength = u32(buf, 20)
        val encoding = u32(buf, 28)
        val version = u32(buf, 36)
        val titleOffset = u32(buf, 84)
        val titleLength = u32(buf, 88)
        val localeLanguage = u8(buf, 95)
        val resourceStart = u32(buf, 108)
        val exthFlag = u32(buf, 128)
        val exthStart = headerLength + 16L
        val exth = if ((exthFlag and 0x40L) != 0L && exthStart < buf.size.toLong()) {
            parseExth(buf, exthStart.toInt(), encoding)
        } else null
        return MobiHeader(
            version = version,
            encoding = encoding,
            titleOffset = titleOffset,
            titleLength = titleLength,
            resourceStart = resourceStart,
            localeLanguage = localeLanguage,
            exth = exth
        )
    }

    private fun extractFields(header: MobiHeader, record: ByteArray, pdbName: String): Fields {
        val exth = header.exth
        val exthTitle = exth?.string(503).orEmpty()
        val embeddedTitle = if (
            header.titleOffset >= 0L &&
            header.titleLength > 0L &&
            header.titleOffset < record.size.toLong()
        ) {
            val start = header.titleOffset.toInt()
            val end = (header.titleOffset + header.titleLength)
                .coerceAtMost(record.size.toLong())
                .toInt()
            decode(record.copyOfRange(start, end), header.encoding)
        } else ""

        val language = exth?.string(524).orEmpty()
            .ifBlank { MOBI_LANGUAGES[header.localeLanguage].orEmpty() }

        return Fields(
            title = exthTitle.ifBlank { embeddedTitle }.ifBlank { pdbName },
            author = exth?.strings(100)?.joinToString(", ").orEmpty(),
            publisher = exth?.string(101).orEmpty(),
            subject = exth?.string(105).orEmpty(),
            date = exth?.string(106).orEmpty(),
            description = exth?.string(103).orEmpty(),
            language = language
        )
    }

    private fun parseExth(buf: ByteArray, start: Int, encoding: Long): Exth? {
        if (start < 0 || start + 12 > buf.size) return null
        if (ascii(buf, start, 4) != "EXTH") return null
        val length = u32(buf, start + 4)
        val count = u32(buf, start + 8)
        if (length < 12L) return null
        val end = (start + length).coerceAtMost(buf.size.toLong()).toInt()
        val entries = LinkedHashMap<Int, MutableList<ByteArray>>()
        var offset = start + 12
        var read = 0L
        while (read < count && offset + 8 <= end) {
            val type = u32(buf, offset)
            val recordLength = u32(buf, offset + 4)
            if (recordLength < 8L || offset + recordLength > end) break
            val dataStart = offset + 8
            val dataEnd = (offset + recordLength).toInt()
            if (dataEnd > dataStart) {
                entries.getOrPut(type.toInt()) { ArrayList(1) }.add(buf.copyOfRange(dataStart, dataEnd))
            }
            offset = dataEnd
            read++
        }
        return Exth(entries, encoding)
    }

    private fun decode(bytes: ByteArray, encoding: Long): String {
        val charset: Charset = when (encoding) {
            1252L -> runCatching { Charset.forName("windows-1252") }.getOrDefault(Charsets.UTF_8)
            65001L -> Charsets.UTF_8
            else -> Charsets.UTF_8
        }
        return runCatching { String(bytes, charset) }.getOrDefault("")
    }

    private fun looksLikeImage(bytes: ByteArray): Boolean {
        if (bytes.size >= 3 &&
            bytes[0] == 0xFF.toByte() &&
            bytes[1] == 0xD8.toByte() &&
            bytes[2] == 0xFF.toByte()
        ) return true
        if (bytes.size >= 8 &&
            bytes[0] == 0x89.toByte() &&
            bytes[1] == 0x50.toByte() &&
            bytes[2] == 0x4E.toByte() &&
            bytes[3] == 0x47.toByte()
        ) return true
        if (bytes.size >= 6 && String(bytes, 0, 3, Charsets.US_ASCII) == "GIF") return true
        if (bytes.size >= 2 &&
            bytes[0] == 0x42.toByte() &&
            bytes[1] == 0x4D.toByte()
        ) return true
        if (bytes.size >= 12) {
            val riff = String(bytes, 0, 4, Charsets.US_ASCII)
            val webp = String(bytes, 8, 4, Charsets.US_ASCII)
            if (riff == "RIFF" && webp == "WEBP") return true
        }
        return false
    }

    private fun ascii(bytes: ByteArray, offset: Int, length: Int): String {
        if (offset < 0 || length <= 0 || offset + length > bytes.size) return ""
        return String(bytes, offset, length, Charsets.US_ASCII)
            .trim('\u0000', ' ', '\r', '\n', '\t')
    }

    private fun u8(bytes: ByteArray, offset: Int): Int =
        if (offset in bytes.indices) bytes[offset].toInt() and 0xFF else 0

    private fun u16(bytes: ByteArray, offset: Int): Int {
        if (offset < 0 || offset + 2 > bytes.size) return 0
        return ((bytes[offset].toInt() and 0xFF) shl 8) or
            (bytes[offset + 1].toInt() and 0xFF)
    }

    private fun u32(bytes: ByteArray, offset: Int): Long {
        if (offset < 0 || offset + 4 > bytes.size) return 0L
        return ((bytes[offset].toLong() and 0xFF) shl 24) or
            ((bytes[offset + 1].toLong() and 0xFF) shl 16) or
            ((bytes[offset + 2].toLong() and 0xFF) shl 8) or
            (bytes[offset + 3].toLong() and 0xFF)
    }

    private val MOBI_LANGUAGES = mapOf(
        1 to "ar", 2 to "bg", 3 to "ca", 4 to "zh", 5 to "cs", 6 to "da", 7 to "de",
        8 to "el", 9 to "en", 10 to "es", 11 to "fi", 12 to "fr", 13 to "he", 14 to "hu",
        15 to "is", 16 to "it", 17 to "ja", 18 to "ko", 19 to "nl", 20 to "no", 21 to "pl",
        22 to "pt", 23 to "rm", 24 to "ro", 25 to "ru", 26 to "hr", 27 to "sk", 28 to "sq",
        29 to "sv", 30 to "th", 31 to "tr", 32 to "ur", 33 to "id", 34 to "uk", 35 to "be",
        36 to "sl", 37 to "et", 38 to "lv", 39 to "lt", 41 to "fa", 42 to "vi", 43 to "hy",
        44 to "az", 45 to "eu", 46 to "hsb", 47 to "mk", 48 to "st", 49 to "ts", 50 to "tn",
        52 to "xh", 53 to "zu", 54 to "af", 55 to "ka", 56 to "fo", 57 to "hi", 58 to "mt",
        59 to "se", 62 to "ms", 63 to "kk", 65 to "sw", 67 to "uz", 68 to "tt", 69 to "bn",
        70 to "pa", 71 to "gu", 72 to "or", 73 to "ta", 74 to "te", 75 to "kn", 76 to "ml",
        77 to "as", 78 to "mr", 79 to "sa", 82 to "cy", 83 to "gl", 87 to "kok", 97 to "ne",
        98 to "fy"
    )
}
