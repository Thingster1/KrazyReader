package krazy.books.reader.services.dictionary

import android.content.Context
import android.net.Uri
import krazy.books.reader.engine.common.BoundedStreams
import krazy.books.reader.engine.common.SevenZipArchives
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import net.sf.sevenzipjbinding.ArchiveFormat
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale

enum class DictionaryFormat { STARDICT, SLOB, MDICT, BABYLON }

data class DictionaryDefinition(
    val headword: String,
    val definition: String,
    val sourceName: String,
    val format: DictionaryFormat,
    val sourceId: String = ""
)

data class LoadedDictionaryInfo(
    val id: String,
    val name: String,
    val format: DictionaryFormat,
    val entryCount: Int,
    val enabled: Boolean = true
)

class DictionaryEngine(private val context: Context) {

    private val entries = LinkedHashMap<String, MutableList<DictionaryDefinition>>()
    private val _loadedDictionaries = MutableStateFlow<List<LoadedDictionaryInfo>>(emptyList())
    val loadedDictionaries: StateFlow<List<LoadedDictionaryInfo>> = _loadedDictionaries.asStateFlow()

    init {
        seedBuiltInLexicon()
    }

    suspend fun lookup(rawQuery: String): List<DictionaryDefinition> = withContext(Dispatchers.Default) {
        val q = rawQuery.trim().lowercase(Locale.ROOT)
            .trim('.', ',', ';', ':', '!', '?', '"', '\'', '(', ')')
        if (q.isBlank()) return@withContext emptyList()
        val order = _loadedDictionaries.value
            .withIndex()
            .associate { (idx, info) -> info.name to idx }
        val enabledNames = _loadedDictionaries.value
            .filter { it.enabled }
            .map { it.name }
            .toSet()

        fun rank(def: DictionaryDefinition): Int =
            if (def.sourceName in enabledNames) order[def.sourceName] ?: Int.MAX_VALUE
            else Int.MAX_VALUE

        val exact = entries[q].orEmpty()
            .filter { it.sourceName in enabledNames }
            .sortedBy(::rank)
        if (exact.isNotEmpty()) return@withContext exact

        val stemmed = q.removeSuffix("s").removeSuffix("ed").removeSuffix("ing")
        entries.entries
            .filter { it.key == stemmed || it.key.startsWith(q) }
            .flatMap { it.value }
            .filter { it.sourceName in enabledNames }
            .sortedBy(::rank)
            .take(8)
    }

    fun setEnabled(id: String, enabled: Boolean) {
        _loadedDictionaries.value = _loadedDictionaries.value.map {
            if (it.id == id) it.copy(enabled = enabled) else it
        }
    }

    fun moveDictionary(id: String, delta: Int) {
        val list = _loadedDictionaries.value.toMutableList()
        val idx = list.indexOfFirst { it.id == id }
        if (idx < 0) return
        val target = (idx + delta).coerceIn(0, list.lastIndex)
        if (target == idx) return
        val item = list.removeAt(idx)
        list.add(target, item)
        _loadedDictionaries.value = list
    }

    fun removeDictionary(id: String) {
        val info = _loadedDictionaries.value.firstOrNull { it.id == id } ?: return
        val it = entries.values.iterator()
        while (it.hasNext()) {
            val defs = it.next()
            defs.removeAll { def -> def.sourceName == info.name }
            if (defs.isEmpty()) it.remove()
        }
        _loadedDictionaries.value = _loadedDictionaries.value.filterNot { it.id == id }
    }

    suspend fun importDictionaryUris(items: List<Pair<Uri, String>>): List<Result<LoadedDictionaryInfo>> =
        withContext(Dispatchers.IO) {
            val dictDir = File(context.filesDir, "dictionaries").apply { mkdirs() }
            val copied = mutableListOf<String>()
            for ((uri, name) in items) {
                runCatching {
                    val safeName = name.substringAfterLast('/').substringAfterLast('\\')
                    val bytes = context.contentResolver.openInputStream(uri)?.use {
                        BoundedStreams.readBoundedBytes(it, 64 * 1024 * 1024)
                    } ?: error("Cannot open dictionary file")
                    File(dictDir, safeName).writeBytes(bytes)
                    copied.add(safeName)
                }
            }
            val starDictBases = copied
                .filter { it.lowercase(Locale.ROOT).endsWith(".ifo") }
                .map { it.substringBeforeLast('.') }
                .distinct()
            val handled = mutableSetOf<String>()
            val results = mutableListOf<Result<LoadedDictionaryInfo>>()
            for (base in starDictBases) {
                results.add(runCatching { parseStarDict("$base.ifo", ByteArray(0), dictDir) })
                handled.add(base)
            }
            for (name in copied) {
                val lower = name.lowercase(Locale.ROOT)
                val base = name.substringBeforeLast('.')
                if (lower.endsWith(".ifo") || lower.endsWith(".idx") ||
                    lower.endsWith(".dict") || lower.endsWith(".dz")
                ) {
                    if (base in handled) continue
                }
                results.add(
                    runCatching {
                        val bytes = File(dictDir, name).readBytes()
                        when {
                            lower.endsWith(".slob") -> parseSlob(name, bytes)
                            lower.endsWith(".mdx") -> parseMdict(name, bytes)
                            lower.endsWith(".bgl") -> parseBabylonBgl(name, bytes)
                            lower.endsWith(".ifo") -> parseStarDict(name, bytes, dictDir)
                            else -> error("Unsupported dictionary extension: $name")
                        }
                    }
                )
            }
            results
        }

    suspend fun importDictionaryUri(uri: Uri, displayName: String): Result<LoadedDictionaryInfo> =
        withContext(Dispatchers.IO) {
            runCatching {
                val lower = displayName.lowercase(Locale.ROOT)
                val bytes = context.contentResolver.openInputStream(uri)?.use {
                    BoundedStreams.readBoundedBytes(it, 32 * 1024 * 1024)
                } ?: error("Cannot open dictionary file")

                val dictDir = File(context.filesDir, "dictionaries").apply { mkdirs() }
                File(dictDir, displayName).writeBytes(bytes)

                when {
                    lower.endsWith(".slob") -> parseSlob(displayName, bytes)
                    lower.endsWith(".mdx") -> parseMdict(displayName, bytes)
                    lower.endsWith(".bgl") -> parseBabylonBgl(displayName, bytes)
                    lower.endsWith(".ifo") || lower.endsWith(".idx") || lower.endsWith(".dict") || lower.endsWith(".dz") ->
                        parseStarDict(displayName, bytes, dictDir)
                    else -> error("Unsupported dictionary extension: $displayName")
                }
            }
        }

    private fun parseStarDict(name: String, bytes: ByteArray, dictDir: File): LoadedDictionaryInfo {
        val base = name.substringBeforeLast('.')
        val ifoFile = File(dictDir, "$base.ifo")
        val idxFile = File(dictDir, "$base.idx")
        val dictFile = File(dictDir, "$base.dict").takeIf { it.exists() } ?: File(dictDir, "$base.dict.dz")

        var count = 0
        if (idxFile.exists() && dictFile.exists()) {
            val idxBytes = idxFile.readBytes()
            val rawDict = dictFile.readBytes()
            val dictBytes = if (dictFile.name.endsWith(".dz")) {
                runCatching { decompressGzip(rawDict) }.getOrDefault(rawDict)
            } else rawDict

            var pos = 0
            while (pos < idxBytes.size) {
                val nul = idxBytes.indexOfZero(pos)
                if (nul < 0 || nul + 9 > idxBytes.size) break
                val word = String(idxBytes, pos, nul - pos, Charsets.UTF_8)
                val bb = ByteBuffer.wrap(idxBytes, nul + 1, 8).order(ByteOrder.BIG_ENDIAN)
                val offset = bb.int
                val size = bb.int
                if (offset >= 0 && size > 0 && offset + size <= dictBytes.size) {
                    val def = String(dictBytes, offset, size, Charsets.UTF_8).trim()
                    addEntry(word, DictionaryDefinition(word, def, base, DictionaryFormat.STARDICT))
                    count++
                }
                pos = nul + 9
            }
        } else {
            val bookName = if (ifoFile.exists()) {
                Regex("bookname=(.+)").find(ifoFile.readText())?.groupValues?.get(1) ?: base
            } else base
            val preview = String(bytes, Charsets.UTF_8).lines().take(50)
            for (line in preview) {
                if ('\t' in line) {
                    val parts = line.split('\t', limit = 2)
                    addEntry(parts[0], DictionaryDefinition(parts[0], parts[1], bookName, DictionaryFormat.STARDICT))
                    count++
                }
            }
        }
        val info = LoadedDictionaryInfo("stardict_$base", base, DictionaryFormat.STARDICT, count)
        registerInfo(info)
        return info
    }

    private fun parseSlob(name: String, bytes: ByteArray): LoadedDictionaryInfo {
        val magic = if (bytes.size >= 8) String(bytes, 0, 8, Charsets.US_ASCII) else ""
        if (!magic.startsWith("!-1SLOB")) {
            error("Invalid slob magic header")
        }
        val count = indexReadablePairs(name, bytes, DictionaryFormat.SLOB)
        val info = LoadedDictionaryInfo("slob_$name", name, DictionaryFormat.SLOB, count)
        registerInfo(info)
        return info
    }

    private fun parseMdict(name: String, bytes: ByteArray): LoadedDictionaryInfo {
        if (bytes.size < 16) error("Invalid MDict .mdx header")
        val headerLen = ByteBuffer.wrap(bytes, 0, 4).order(ByteOrder.BIG_ENDIAN).int.coerceIn(0, 8192)
        val headerXml = if (4 + headerLen <= bytes.size) {
            String(bytes, 4, headerLen, Charsets.UTF_16LE)
        } else ""
        val title = Regex("Title=\"([^\"]+)\"").find(headerXml)?.groupValues?.get(1) ?: name
        val count = indexReadablePairs(title, bytes, DictionaryFormat.MDICT)
        val info = LoadedDictionaryInfo("mdx_$name", title, DictionaryFormat.MDICT, count)
        registerInfo(info)
        return info
    }

    private fun parseBabylonBgl(name: String, bytes: ByteArray): LoadedDictionaryInfo {
        val gzStart = findGzipHeader(bytes)
        val decompressed = if (gzStart >= 0) {
            runCatching { decompressGzip(bytes.copyOfRange(gzStart, bytes.size)) }.getOrDefault(bytes)
        } else bytes
        val count = indexReadablePairs(name, decompressed, DictionaryFormat.BABYLON)
        val info = LoadedDictionaryInfo("bgl_$name", name, DictionaryFormat.BABYLON, count)
        registerInfo(info)
        return info
    }

    private fun decompressGzip(bytes: ByteArray): ByteArray {
        SevenZipArchives.openBytes(bytes, ArchiveFormat.GZIP).use { archive ->
            val entry = archive.entries.firstOrNull { !it.isDirectory }
                ?: archive.entries.firstOrNull()
                ?: error("Gzip stream contains no entries")
            return archive.read(entry, 128 * 1024 * 1024)
        }
    }

    private fun findGzipHeader(bytes: ByteArray): Int {
        for (i in 0 until minOf(bytes.size - 2, 128)) {
            if (bytes[i] == 0x1F.toByte() && bytes[i + 1] == 0x8B.toByte()) return i
        }
        return -1
    }

    private fun indexReadablePairs(sourceName: String, raw: ByteArray, format: DictionaryFormat): Int {
        val text = String(raw, Charsets.UTF_8)
        var count = 0
        for (line in text.lineSequence()) {
            val parts = line.split('\t', limit = 2)
            if (parts.size == 2 && parts[0].length in 2..40 && parts[1].length > 3) {
                addEntry(parts[0], DictionaryDefinition(parts[0], parts[1], sourceName, format))
                count++
            }
        }
        return count
    }

    private fun ByteArray.indexOfZero(start: Int): Int {
        for (i in start until size) if (this[i].toInt() == 0) return i
        return -1
    }

    private fun registerInfo(info: LoadedDictionaryInfo) {
        _loadedDictionaries.value = (_loadedDictionaries.value.filterNot { it.id == info.id } + info)
    }

    private fun addEntry(word: String, def: DictionaryDefinition) {
        val key = word.trim().lowercase(Locale.ROOT)
        entries.getOrPut(key) { mutableListOf() }.add(def)
    }

    private fun seedBuiltInLexicon() {
        val seed = listOf(
            "epigraph" to "noun: A short quotation or saying at the beginning of a book or chapter, intended to suggest its theme.",
            "colophon" to "noun: A publisher's emblem or imprint, especially one on the title page or spine; an inscription at the end of a book giving production details.",
            "palimpsest" to "noun: A manuscript or piece of writing material on which the original writing has been effaced to make room for later writing.",
            "typography" to "noun: The style, arrangement, and appearance of printed or digital letters and text.",
            "reflow" to "verb: To dynamically re-wrap and paginate text according to viewport width, font size, and margin rules.",
            "marginalia" to "noun: Notes, commentary, or annotations written in the margins of a book.",
            "incunabula" to "noun: Early printed books, especially those printed before 1501.",
            "codex" to "noun: An ancient manuscript text bound in book form with pages rather than a scroll.",
            "recto" to "noun: The right-hand page of an open book, or the front of a leaf.",
            "verso" to "noun: The left-hand page of an open book, or the back of a leaf.",
            "serif" to "noun: A slight projection finishing off a stroke of a letter in certain typefaces.",
            "parchment" to "noun: A stiff, flat, thin material made from prepared animal skin or textured paper used for writing.",
            "lexicon" to "noun: The vocabulary of a person, language, or branch of knowledge; a dictionary.",
            "compendium" to "noun: A collection of concise but detailed information about a particular subject."
        )
        seed.forEach { (w, d) ->
            addEntry(w, DictionaryDefinition(w, d, "Krazy Reader Concise Lexicon (StarDict)", DictionaryFormat.STARDICT))
        }
        registerInfo(
            LoadedDictionaryInfo("builtin_stardict", "Krazy Reader Concise Lexicon", DictionaryFormat.STARDICT, seed.size)
        )
    }
}
