package krazy.books.reader.services.dictionary

import android.util.Base64
import krazy.books.reader.engine.common.SevenZipArchives
import net.sf.sevenzipjbinding.ArchiveFormat
import org.jsoup.Jsoup
import org.tukaani.xz.LZMA2InputStream
import org.tukaani.xz.LZMAInputStream
import org.tukaani.xz.XZInputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.charset.Charset
import java.text.Normalizer
import java.util.LinkedHashMap
import java.util.Locale
import java.util.zip.Inflater

internal data class IntOffsetEntry(
    val word: String,
    val offset: Long,
    val size: Int
)

internal data class DictEntry(
    val word: String,
    val offset: Long,
    val size: Int
)

internal const val MAX_DICTIONARY_BYTES = 512 * 1024 * 1024
internal const val MAX_IN_MEMORY_BLOCK_BYTES = 16 * 1024 * 1024
private const val BLOCK_CACHE_BUDGET_BYTES = 24L * 1024 * 1024
private const val BLOCK_CACHE_MAX_ENTRY_BYTES = BLOCK_CACHE_BUDGET_BYTES / 4

private const val POINTER_PREFIX = "@@KRAZY-PTR:"
private val CONTENT_TYPE_CHARSET = Regex("(?i)charset=([^;\\s]+)")

internal fun encodeDictionaryPointer(vararg parts: String): String =
    POINTER_PREFIX + parts.joinToString("|")

internal fun isDictionaryPointer(definition: String): Boolean =
    definition.startsWith(POINTER_PREFIX)

internal fun dictionaryPointerParts(definition: String): List<String>? =
    if (!isDictionaryPointer(definition)) {
        null
    } else {
        definition.removePrefix(POINTER_PREFIX).split('|')
    }

private val COMBINING_MARKS = Regex("\\p{M}+")

/** Case- and diacritic-folded lookup key shared by indexes and queries. */
internal fun collationKey(raw: String): String =
    Normalizer.normalize(raw, Normalizer.Form.NFD)
        .lowercase(Locale.ROOT)
        .replace(COMBINING_MARKS, "")

internal fun compareBytes(a: ByteArray, b: ByteArray): Int {
    val common = minOf(a.size, b.size)
    for (index in 0 until common) {
        val left = a[index].toInt() and 0xFF
        val right = b[index].toInt() and 0xFF
        if (left != right) return left - right
    }
    return a.size - b.size
}

internal fun ByteArray.startsWithBytes(prefix: ByteArray): Boolean {
    if (prefix.size > size) return false
    for (index in prefix.indices) {
        if (this[index] != prefix[index]) return false
    }
    return true
}

/**
 * Byte-budgeted LRU shared by SLOB bins, MDict record blocks and dictzip
 * chunks. Oversized blocks are refused admission so one big block cannot
 * evict the working set.
 */
internal class DictionaryBlockCache(
    private val maxBytes: Long = BLOCK_CACHE_BUDGET_BYTES,
    private val maxEntryBytes: Long = BLOCK_CACHE_MAX_ENTRY_BYTES
) {
    private val lock = Any()
    private val values = LinkedHashMap<String, Any>(64, 0.75f, true)
    private val weights = HashMap<String, Long>()
    private var currentBytes = 0L

    @Suppress("UNCHECKED_CAST")
    fun <V> get(key: String): V? = synchronized(lock) { values[key] as V? }

    fun <V> put(key: String, value: V, weight: Long) {
        if (weight <= 0L || weight > maxEntryBytes) return
        synchronized(lock) {
            val previous = weights.remove(key)
            if (previous != null) currentBytes -= previous
            values[key] = value as Any
            weights[key] = weight
            currentBytes += weight
            val iterator = values.entries.iterator()
            while (currentBytes > maxBytes && iterator.hasNext()) {
                val entry = iterator.next()
                currentBytes -= weights.remove(entry.key) ?: 0L
                iterator.remove()
            }
        }
    }
}

internal fun readIntBe(bytes: ByteArray, offset: Int, width: Int): Int {
    if (width !in 1..4 || offset < 0 || offset + width > bytes.size) return 0
    var value = 0
    for (index in 0 until width) {
        value = (value shl 8) or (bytes[offset + index].toInt() and 0xFF)
    }
    return value
}

internal fun readLongBe(bytes: ByteArray, offset: Int, width: Int): Long {
    if (width !in 1..8 || offset < 0 || offset + width > bytes.size) return -1L
    var value = 0L
    for (index in 0 until width) {
        value = (value shl 8) or (bytes[offset + index].toLong() and 0xFF)
    }
    return value
}

internal fun readIntLe(bytes: ByteArray, offset: Int, width: Int): Int {
    if (width !in 1..4 || offset < 0 || offset + width > bytes.size) return 0
    var value = 0
    for (index in 0 until width) {
        value = value or ((bytes[offset + index].toInt() and 0xFF) shl (8 * index))
    }
    return value
}

internal fun ByteArray.indexOfZero(start: Int): Int {
    for (index in start until size) if (this[index].toInt() == 0) return index
    return -1
}

internal fun ByteArray.indexOfByte(value: Byte, start: Int): Int {
    for (index in start.coerceAtLeast(0) until size) if (this[index] == value) return index
    return -1
}

internal fun ByteArray.indexOfZeroIn(start: Int, end: Int): Int {
    for (index in start until end) if (this[index].toInt() == 0) return index
    return -1
}

internal fun parseIfo(text: String): Map<String, String> {
    val map = mutableMapOf<String, String>()
    text.removePrefix("\uFEFF").lineSequence().forEach { line ->
        val index = line.indexOf('=')
        if (index > 0) {
            map[line.substring(0, index).trim()] = line.substring(index + 1).trim()
        }
    }
    return map
}

internal fun parseStarDictIndex(
    bytes: ByteArray,
    offsetBits: Boolean
): List<IntOffsetEntry> {
    val out = mutableListOf<IntOffsetEntry>()
    val offsetWidth = if (offsetBits) 8 else 4
    var position = 0
    while (position < bytes.size) {
        val nul = bytes.indexOfZero(position)
        if (nul < 0) break
        val word = String(bytes, position, nul - position, Charsets.UTF_8)
        val fieldStart = nul + 1
        if (fieldStart + offsetWidth + 4 > bytes.size) break
        val offset = readLongBe(bytes, fieldStart, offsetWidth)
        val size = readIntBe(bytes, fieldStart + offsetWidth, 4)
        if (offset >= 0 && size > 0) {
            val cleanWord = sanitizeHeadword(word)
            if (cleanWord.isNotBlank()) {
                out += IntOffsetEntry(cleanWord, offset, size)
            }
        }
        position = fieldStart + offsetWidth + 4
    }
    return out
}

internal fun decodeStarDictEntry(
    bytes: ByteArray,
    offset: Int,
    size: Int,
    sameTypes: String
): String {
    val end = (offset + size).coerceAtMost(bytes.size)
    if (offset < 0 || offset >= end) return ""
    val fields = mutableListOf<Pair<Char, String>>()
    var position = offset
    val types = sameTypes.ifBlank { null }

    if (types != null) {
        for ((index, type) in types.withIndex()) {
            if (position >= end) break
            if (type.isUpperCase()) {
                val length = if (index == types.lastIndex) {
                    end - position
                } else {
                    if (position + 4 > end) break
                    val value = readIntBe(bytes, position, 4)
                    position += 4
                    value.coerceAtMost(end - position)
                }
                val fieldEnd = (position + length).coerceAtMost(end)
                fields += type to decodeStarDictField(type, bytes, position, fieldEnd)
                position = fieldEnd
            } else {
                val nul = bytes.indexOfZeroIn(position, end)
                val fieldEnd = if (nul >= 0) nul else end
                fields += type to decodeStarDictField(type, bytes, position, fieldEnd)
                position = if (nul >= 0) nul + 1 else end
            }
        }
    } else {
        while (position < end) {
            val type = bytes[position].toInt().toChar()
            position++
            if (position > end) break
            if (type.isUpperCase()) {
                if (position + 4 > end) break
                val length = readIntBe(bytes, position, 4)
                    .coerceAtMost(end - position - 4)
                    .coerceAtLeast(0)
                position += 4
                val fieldEnd = (position + length).coerceAtMost(end)
                fields += type to decodeStarDictField(type, bytes, position, fieldEnd)
                position = fieldEnd
            } else if (type.isLetter()) {
                val nul = bytes.indexOfZeroIn(position, end)
                val fieldEnd = if (nul >= 0) nul else end
                fields += type to decodeStarDictField(type, bytes, position, fieldEnd)
                position = if (nul >= 0) nul + 1 else end
            } else {
                break
            }
        }
    }

    return fields
        .filter { it.second.isNotBlank() }
        .sortedBy { (type, _) ->
            when (type) {
                'm', 'h', 'g', 'x', 'k', 'w', 'y', 'l' -> 0
                't' -> 1
                else -> 2
            }
        }
        .joinToString("\n") { (type, value) ->
            if (type == 't') "[$value]" else value
        }
        .trim()
}

private fun decodeStarDictField(
    type: Char,
    bytes: ByteArray,
    start: Int,
    end: Int
): String {
    if (end <= start) return ""
    val charset = when (type) {
        'l' -> Charsets.ISO_8859_1
        else -> Charsets.UTF_8
    }
    val raw = String(bytes, start, end - start, charset)
    return when (type) {
        'r', 'W', 'P', 'X' -> ""
        else -> normalizeDefinitionText(raw)
    }
}

internal fun decodeText(
    bytes: ByteArray,
    charset: Charset,
    contentType: String = ""
): String {
    val declared = CONTENT_TYPE_CHARSET.find(contentType)
        ?.groupValues
        ?.getOrNull(1)
        ?.trim()
        .orEmpty()
    val effective = if (declared.isNotEmpty()) charsetForName(declared) else charset
    return normalizeDefinitionText(String(bytes, effective))
}

/**
 * Cheap cleanup applied while streaming. The expensive Jsoup render happens
 * lazily, only when a definition is actually displayed.
 */
internal fun normalizeDefinitionText(raw: String): String {
    if (raw.isBlank()) return ""
    return raw.replace('\u0000', ' ')
        .replace(Regex("[\\x00-\\x08\\x0B\\x0C\\x0E-\\x1F]"), "")
        .replace('\u00A0', ' ')
        .replace("\r\n", "\n")
        .replace('\r', '\n')
}

internal fun renderDefinitionText(raw: String): String {
    if (raw.isBlank()) return ""
    var text = normalizeDefinitionText(raw)
    if (text.contains('<')) {
        text = text
            .replace(Regex("(?i)<br\\s*/?>"), "\n")
            .replace(Regex("(?i)</(p|div|li|tr|h[1-6]|blockquote)>"), "\n")
        text = runCatching { Jsoup.parse(text).body().wholeText() }.getOrDefault(text)
    } else if (text.contains('&')) {
        text = runCatching {
            org.jsoup.parser.Parser.unescapeEntities(text, false)
        }.getOrDefault(text)
    }
    text = text.replace('\u00A0', ' ').replace("\r\n", "\n").replace('\r', '\n')
    val lines = text.lines().map { it.trim() }
    return lines.joinToString("\n")
        .replace(Regex("\n{3,}"), "\n\n")
        .trim()
}

internal fun sanitizeDefinition(raw: String): String =
    renderDefinitionText(normalizeDefinitionText(raw))

internal fun sanitizeHeadword(raw: String): String {
    if (raw.isBlank()) return ""
    var text = raw.replace('\u0000', ' ')
        .replace(Regex("[\\x00-\\x1F]"), "")
    if (text.contains('<')) {
        text = runCatching { Jsoup.parse(text).text() }.getOrDefault(text)
    } else if (text.contains('&')) {
        text = runCatching {
            org.jsoup.parser.Parser.unescapeEntities(text, false)
        }.getOrDefault(text)
    }
    return text.replace(Regex("\\s+"), " ").trim()
}

internal fun charsetForName(name: String): Charset = when (name.trim().uppercase(Locale.ROOT)) {
    "UTF-8", "UTF8" -> Charsets.UTF_8
    "UTF-16", "UTF16", "UTF-16LE", "UTF16LE" -> Charsets.UTF_16LE
    "GBK", "CP936" -> runCatching { Charset.forName("GBK") }.getOrDefault(Charsets.UTF_8)
    "BIG5", "BIG-5" -> runCatching { Charset.forName("Big5") }.getOrDefault(Charsets.UTF_8)
    else -> runCatching { Charset.forName(name) }.getOrDefault(Charsets.UTF_8)
}

internal fun inflateZlib(bytes: ByteArray): ByteArray {
    val inflater = Inflater()
    try {
        inflater.setInput(bytes)
        val out = ByteArrayOutputStream(bytes.size.coerceAtLeast(64))
        val buffer = ByteArray(64 * 1024)
        while (!inflater.finished()) {
            val read = inflater.inflate(buffer)
            if (read > 0) {
                out.write(buffer, 0, read)
            } else {
                if (inflater.needsInput() || inflater.needsDictionary()) break
            }
        }
        return out.toByteArray()
    } finally {
        inflater.end()
    }
}

internal fun decompressBz2(bytes: ByteArray): ByteArray {
    if (bytes.size < 3 ||
        bytes[0] != 'B'.code.toByte() ||
        bytes[1] != 'Z'.code.toByte() ||
        bytes[2] != 'h'.code.toByte()
    ) {
        error("Invalid bz2 stream")
    }
    return SevenZipArchives.openBytes(bytes, ArchiveFormat.BZIP2).use { archive ->
        val entry = archive.entries.firstOrNull { !it.isDirectory }
            ?: archive.entries.firstOrNull()
            ?: error("Empty bz2 stream")
        archive.read(entry, MAX_DICTIONARY_BYTES)
    }
}

internal fun decompressLzma2(bytes: ByteArray): ByteArray {
    if (isXzContainer(bytes)) return decompressXz(bytes)
    val sizes = intArrayOf(1 shl 23, 1 shl 26, 1 shl 20, 1 shl 24, 1 shl 22)
    for (dictSize in sizes) {
        val result = runCatching {
            LZMA2InputStream(ByteArrayInputStream(bytes), dictSize).use { it.readBytes() }
        }.getOrNull()
        if (result != null) return result
    }
    return runCatching { decompressXz(bytes) }.getOrElse {
        error("Unable to decompress lzma2 data")
    }
}

internal fun decompressLzma(bytes: ByteArray): ByteArray =
    LZMAInputStream(ByteArrayInputStream(bytes)).use { it.readBytes() }

internal fun decompressXz(bytes: ByteArray): ByteArray =
    XZInputStream(ByteArrayInputStream(bytes)).use { it.readBytes() }

internal fun isXzContainer(bytes: ByteArray): Boolean =
    bytes.size >= 6 &&
        bytes[0] == 0xFD.toByte() &&
        bytes[1] == 0x37.toByte() &&
        bytes[2] == 0x7A.toByte() &&
        bytes[3] == 0x58.toByte() &&
        bytes[4] == 0x5A.toByte() &&
        bytes[5] == 0x00.toByte()

internal fun readExact(input: InputStream, length: Int): ByteArray? {
    if (length < 0) return null
    if (length == 0) return ByteArray(0)
    val out = ByteArray(length)
    var position = 0
    while (position < length) {
        val read = input.read(out, position, length - position)
        if (read <= 0) return if (position == 0) null else out.copyOf(position)
        position += read
    }
    return out
}

internal fun skipFully(input: InputStream, length: Long): Boolean {
    if (length <= 0) return true
    var remaining = length
    val buffer = ByteArray(64 * 1024)
    while (remaining > 0) {
        val toRead = minOf(remaining, buffer.size.toLong()).toInt()
        val read = input.read(buffer, 0, toRead)
        if (read <= 0) {
            val skipped = input.skip(remaining)
            if (skipped <= 0) return false
            remaining -= skipped
        } else {
            remaining -= read
        }
    }
    return true
}

internal fun parseDictIndexLine(line: String): DictEntry? {
    if (line.isBlank() || line.startsWith('#')) return null
    val parts = line.split('\t')
    if (parts.size < 2) return null
    val word = sanitizeHeadword(parts[0])
    if (word.isBlank()) return null
    val offset = decodeDictNumber(parts[1]) ?: return null
    if (offset < 0) return null
    val size = parts.getOrNull(2)
        ?.let { decodeDictNumber(it) }
        ?.takeIf { it > 0 && it <= Int.MAX_VALUE }
        ?.toInt()
        ?: -1
    return DictEntry(word, offset, size)
}

internal fun parseDictIndex(text: String): List<DictEntry> =
    text.lineSequence().mapNotNull { parseDictIndexLine(it) }.toList()

internal fun decodeDictNumber(value: String): Long? {
    val trimmed = value.trim()
    if (trimmed.isEmpty()) return null
    trimmed.toLongOrNull()?.let { return it }
    return runCatching {
        val bytes = Base64.decode(trimmed, Base64.DEFAULT)
        if (bytes.isEmpty()) return@runCatching null
        var result = 0L
        for (byte in bytes) {
            result = (result shl 8) or (byte.toLong() and 0xFF)
        }
        result
    }.getOrNull()
}
