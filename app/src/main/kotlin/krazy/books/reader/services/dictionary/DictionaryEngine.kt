package krazy.books.reader.services.dictionary

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.net.Uri
import android.os.Environment
import krazy.books.reader.services.crash.CrashLogLevel
import krazy.books.reader.services.crash.CrashReporter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import net.sf.sevenzipjbinding.ArchiveFormat
import net.sf.sevenzipjbinding.IInArchive
import net.sf.sevenzipjbinding.IInStream
import net.sf.sevenzipjbinding.ISequentialOutStream
import net.sf.sevenzipjbinding.SevenZip
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

enum class DictionaryFormat { STARDICT, SLOB, MDICT, BABYLON, DICT }

data class DictionaryDefinition(
    val headword: String,
    val rawDefinition: String,
    val sourceName: String,
    val format: DictionaryFormat,
    val sourceId: String = ""
) {
    /** Jsoup/HTML rendering is deferred until a definition is actually shown. */
    val definition: String by lazy(LazyThreadSafetyMode.NONE) {
        renderDefinitionText(rawDefinition)
    }
}

data class LoadedDictionaryInfo(
    val id: String,
    val name: String,
    val format: DictionaryFormat,
    val entryCount: Int,
    val enabled: Boolean = true,
    val author: String = "",
    val description: String = "",
    val language: String = "",
    val indexed: Boolean = true
)

internal data class DictionaryMetadata(
    val name: String,
    val author: String = "",
    val description: String = "",
    val language: String = ""
)

/**
 * Registry-only SQLite store: keeps dictionary metadata, enabled flags, sort
 * order, and file URIs/paths under "Krazy Reader/Dictionaries".
 * NO dictionary entries or pointers are ever stored in SQLite.
 */
internal class DictionaryRegistryDb(context: Context) : SQLiteOpenHelper(
    context.applicationContext,
    File(resolveStorageDir(context), "krazy_dict_registry.db").absolutePath,
    null,
    2
) {
    init {
        File(resolveStorageDir(context), "krazy_dict_registry.db").parentFile?.mkdirs()
        setWriteAheadLoggingEnabled(true)
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS dictionaries (
                id TEXT PRIMARY KEY NOT NULL,
                name TEXT NOT NULL,
                format TEXT NOT NULL,
                enabled INTEGER NOT NULL DEFAULT 1,
                author TEXT NOT NULL DEFAULT '',
                description TEXT NOT NULL DEFAULT '',
                language TEXT NOT NULL DEFAULT '',
                entry_count INTEGER NOT NULL DEFAULT 0,
                indexed INTEGER NOT NULL DEFAULT 1,
                sort_order INTEGER NOT NULL DEFAULT 0,
                created_at INTEGER NOT NULL DEFAULT 0,
                index_state TEXT NOT NULL DEFAULT '',
                source_size INTEGER NOT NULL DEFAULT -1,
                source_modified INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS dictionary_files (
                dictionary_id TEXT NOT NULL,
                role TEXT NOT NULL,
                uri TEXT NOT NULL,
                name TEXT NOT NULL,
                PRIMARY KEY (dictionary_id, role, uri),
                FOREIGN KEY (dictionary_id) REFERENCES dictionaries(id) ON DELETE CASCADE
            )
            """.trimIndent()
        )
    }

    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        runCatching { db.setForeignKeyConstraintsEnabled(true) }
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            addColumnIfMissing(db, "index_state", "TEXT NOT NULL DEFAULT ''")
            addColumnIfMissing(db, "source_size", "INTEGER NOT NULL DEFAULT -1")
            addColumnIfMissing(db, "source_modified", "INTEGER NOT NULL DEFAULT 0")
        }
        // Ensure any tables introduced by newer schema versions exist.
        onCreate(db)
    }

    override fun onDowngrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // Never delete user dictionary records on a downgrade.
    }

    private fun addColumnIfMissing(db: SQLiteDatabase, column: String, definition: String) {
        runCatching {
            db.execSQL("ALTER TABLE dictionaries ADD COLUMN $column $definition")
        }
    }

    fun loadRecords(): List<DictionaryRecord> {
        val filesById = mutableMapOf<String, MutableList<DictionaryFileRef>>()
        readableDatabase.query(
            "dictionary_files",
            arrayOf("dictionary_id", "role", "uri", "name"),
            null,
            null,
            null,
            null,
            "role ASC"
        ).use { c ->
            while (c.moveToNext()) {
                val id = c.getString(0) ?: continue
                filesById.getOrPut(id) { mutableListOf() } += DictionaryFileRef(
                    role = c.getString(1).orEmpty(),
                    uri = c.getString(2).orEmpty(),
                    name = c.getString(3).orEmpty()
                )
            }
        }

        val out = mutableListOf<DictionaryRecord>()
        readableDatabase.query(
            "dictionaries",
            arrayOf(
                "id", "name", "format", "enabled", "author", "description",
                "language", "entry_count", "indexed", "sort_order",
                "index_state", "source_size", "source_modified"
            ),
            null,
            null,
            null,
            null,
            "sort_order ASC, created_at ASC, id ASC"
        ).use { c ->
            while (c.moveToNext()) {
                val id = c.getString(0) ?: continue
                out += DictionaryRecord(
                    id = id,
                    name = c.getString(1).orEmpty(),
                    format = c.getString(2).orEmpty(),
                    enabled = c.getInt(3) != 0,
                    author = c.getString(4).orEmpty(),
                    description = c.getString(5).orEmpty(),
                    language = c.getString(6).orEmpty(),
                    entryCount = c.getInt(7),
                    indexed = c.getInt(8) != 0,
                    sortOrder = c.getInt(9),
                    files = filesById[id].orEmpty(),
                    indexState = c.getString(10).orEmpty(),
                    sourceSize = c.getLong(11),
                    sourceModified = c.getLong(12)
                )
            }
        }
        return out
    }

    fun loadRecord(id: String): DictionaryRecord? = loadRecords().firstOrNull { it.id == id }

    fun upsertRecord(record: DictionaryRecord) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            val values = ContentValues().apply {
                put("id", record.id)
                put("name", record.name)
                put("format", record.format)
                put("enabled", if (record.enabled) 1 else 0)
                put("author", record.author)
                put("description", record.description)
                put("language", record.language)
                put("entry_count", record.entryCount)
                put("indexed", if (record.indexed) 1 else 0)
                put("sort_order", record.sortOrder)
                put("index_state", record.indexState)
                put("source_size", record.sourceSize)
                put("source_modified", record.sourceModified)
            }
            val updated = db.update("dictionaries", values, "id = ?", arrayOf(record.id))
            if (updated == 0) {
                values.put("created_at", System.currentTimeMillis())
                db.insertOrThrow("dictionaries", null, values)
            }
            db.delete("dictionary_files", "dictionary_id = ?", arrayOf(record.id))
            for (file in record.files) {
                db.insertWithOnConflict(
                    "dictionary_files",
                    null,
                    ContentValues().apply {
                        put("dictionary_id", record.id)
                        put("role", file.role)
                        put("uri", file.uri)
                        put("name", file.name)
                    },
                    SQLiteDatabase.CONFLICT_REPLACE
                )
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun setEnabled(id: String, enabled: Boolean) {
        writableDatabase.update(
            "dictionaries",
            ContentValues().apply { put("enabled", if (enabled) 1 else 0) },
            "id = ?",
            arrayOf(id)
        )
    }

    fun updateSortOrders(ids: List<String>) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            ids.forEachIndexed { index, id ->
                db.update(
                    "dictionaries",
                    ContentValues().apply { put("sort_order", index) },
                    "id = ?",
                    arrayOf(id)
                )
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun deleteRecord(id: String) {
        writableDatabase.delete("dictionaries", "id = ?", arrayOf(id))
    }

    companion object {
        fun resolveStorageDir(context: Context): File {
            val shared = File(Environment.getExternalStorageDirectory(), "Krazy Reader/Dictionaries")
            if (shared.exists() || runCatching { shared.mkdirs() }.getOrDefault(false)) {
                if (shared.canWrite()) return shared
            }
            return File(
                context.getExternalFilesDir("Dictionaries") ?: context.filesDir,
                "Dictionaries"
            ).apply { mkdirs() }
        }
    }
}

/**
 * Pure direct-from-file dictionary engine:
 * - Never copies entries into SQLite.
 * - Never writes temp files to disk (except atomic sidecar indexes).
 * - Never reads entire files/sections into memory.
 * - Always reads/streams directly from the dictionary's file URI/path on lookup.
 */
class DictionaryEngine(private val context: Context) {

    private data class Fingerprint(val size: Long, val modified: Long)

    private data class CachedLookup(
        val query: String,
        val results: List<DictionaryDefinition>,
        val saturated: Boolean
    )

    private data class IndexBuildOutcome(
        val entryCount: Int,
        val metadata: DictionaryMetadata? = null
    )

    private val _loadedDictionaries = MutableStateFlow<List<LoadedDictionaryInfo>>(emptyList())
    val loadedDictionaries: StateFlow<List<LoadedDictionaryInfo>> = _loadedDictionaries.asStateFlow()

    private val registry = DictionaryRegistryDb(context)
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val records = mutableListOf<DictionaryRecord>()

    private val stateLock = Any()
    private val lookupContext = ThreadLocal<Job?>()
    private val dictMutexes = ConcurrentHashMap<String, Mutex>()
    private val probeSemaphore = Semaphore(MAX_CONCURRENT_PROBES)
    private val lookupSemaphore = Semaphore(MAX_CONCURRENT_LOOKUPS)
    private val building = ConcurrentHashMap.newKeySet<String>()

    private val blockCache = DictionaryBlockCache()
    private val indexStore = DictionaryIndexStore(context)
    private val sourcePool = DictionarySourcePool(context) { uri ->
        slobCache.remove(uri)
        mdictCache.remove(uri)
    }
    private val slobCache = ConcurrentHashMap<String, SlobFile>()
    private val mdictCache = ConcurrentHashMap<String, MdictParser>()
    private val fingerprints = ConcurrentHashMap<String, Fingerprint>()
    private val openIndexes = ConcurrentHashMap<String, DictionaryIndex>()

    private val resultCacheLock = Any()
    private val resultCache = object : LinkedHashMap<String, CachedLookup>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedLookup>?): Boolean =
            size > MAX_CACHED_LOOKUPS
    }

    init {
        val loaded = runCatching { registry.loadRecords() }.getOrDefault(emptyList())
        synchronized(stateLock) {
            records.clear()
            records.addAll(loaded)
            _loadedDictionaries.value = records.map { it.toInfo() }
        }
        loaded.filter { !it.indexed }.forEach { scheduleIndexBuild(it.id) }
    }

    private fun mutexFor(id: String): Mutex =
        dictMutexes.computeIfAbsent(id) { Mutex() }

    suspend fun lookup(rawQuery: String): List<DictionaryDefinition> = withContext(Dispatchers.IO) {
        val query = normalizeQuery(rawQuery)
        if (query.isBlank()) return@withContext emptyList()
        val queryBytes = query.toByteArray(Charsets.UTF_8)

        val active = synchronized(stateLock) {
            records.filter { it.enabled }.sortedBy { it.sortOrder }
        }
        if (active.isEmpty()) return@withContext emptyList()

        cachedLookup(query)?.let { return@withContext it }

        val perDictionary = coroutineScope {
            active.map { record ->
                async {
                    val job = currentCoroutineContext()[Job]
                    lookupSemaphore.withPermit {
                        ensureActive()
                        lookupContext.set(job)
                        try {
                            lookupRecord(record, query, queryBytes)
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (failure: Throwable) {
                            CrashReporter.logReader(CrashLogLevel.WARN, TAG, "Dictionary lookup failed for ${record.id}", failure)
                            emptyList()
                        } finally {
                            lookupContext.remove()
                        }
                    }
                }
            }.awaitAll()
        }

        val merged = ArrayList<DictionaryDefinition>(MAX_RESULTS)
        for (dictionaryResults in perDictionary) {
            for (definition in dictionaryResults) {
                if (merged.size >= MAX_RESULTS) break
                merged += definition
            }
            if (merged.size >= MAX_RESULTS) break
        }
        val result = merged
            .distinctBy { it.sourceId to collationKey(it.headword) }
            .take(MAX_RESULTS)
        storeLookup(query, result)
        result
    }

    private fun lookupRecord(
        record: DictionaryRecord,
        query: String,
        queryBytes: ByteArray
    ): List<DictionaryDefinition> {
        val format = formatOf(record) ?: return emptyList()
        val index = indexFor(record)
        return when (format) {
            DictionaryFormat.SLOB -> lookupSlob(record, query)

            DictionaryFormat.STARDICT -> {
                if (index != null && index.kind == DICTIONARY_INDEX_KIND_SPARSE) {
                    lookupStarDictIndexed(record, index, query, queryBytes)
                } else {
                    scheduleIndexBuild(record.id)
                    lookupStarDictStreaming(record, query)
                }
            }

            DictionaryFormat.DICT -> {
                if (index != null && index.kind == DICTIONARY_INDEX_KIND_SPARSE) {
                    lookupDictIndexed(record, index, query, queryBytes)
                } else {
                    scheduleIndexBuild(record.id)
                    lookupDictStreaming(record, query)
                }
            }

            DictionaryFormat.MDICT -> {
                if (index != null && index.kind == DICTIONARY_INDEX_KIND_MDICT_BLOCK) {
                    lookupMdictIndexed(record, index, query, queryBytes)
                } else {
                    scheduleIndexBuild(record.id)
                    lookupMdictStreaming(record, query)
                }
            }

            DictionaryFormat.BABYLON -> {
                if (index != null && index.kind == DICTIONARY_INDEX_KIND_ENTRY) {
                    lookupBabylonIndexed(record, index, query, queryBytes)
                } else {
                    scheduleIndexBuild(record.id)
                    lookupBabylonStreaming(record, query)
                }
            }
        }
    }

    // ---------------------------------------------------------------------
    // Lookup paths
    // ---------------------------------------------------------------------

    private fun lookupSlob(
        record: DictionaryRecord,
        query: String
    ): List<DictionaryDefinition> {
        val slob = runCatching { slobFor(record) }.getOrNull() ?: return emptyList()
        return querySlobStream(slob, record, query, MAX_PER_DICTIONARY)
    }

    private fun lookupStarDictStreaming(
        record: DictionaryRecord,
        query: String
    ): List<DictionaryDefinition> {
        val idxRef = record.files.firstOrNull { it.role == "idx" } ?: return emptyList()
        val dictRef = record.files.firstOrNull { it.role == "dict" } ?: return emptyList()
        val (offset64, sameTypes) = starDictSettings(record)
        val matches = ArrayList<IntOffsetEntry>(MAX_PER_DICTIONARY)
        withSource(idxRef) { source ->
            streamStarDictMatching(source, offset64, query, MAX_PER_DICTIONARY, 0L) { matches += it }
        }
        if (matches.isEmpty()) return emptyList()
        return withSource(dictRef) { source ->
            readStarDictMatches(source, record, matches, sameTypes)
        }
    }

    private fun lookupStarDictIndexed(
        record: DictionaryRecord,
        index: DictionaryIndex,
        query: String,
        queryBytes: ByteArray
    ): List<DictionaryDefinition> {
        val idxRef = record.files.firstOrNull { it.role == "idx" } ?: return emptyList()
        val dictRef = record.files.firstOrNull { it.role == "dict" } ?: return emptyList()
        val (offset64, sameTypes) = starDictSettings(record)
        val startOffset = index.anchor(queryBytes)?.second?.payload?.getOrNull(0) ?: 0L
        val matches = ArrayList<IntOffsetEntry>(MAX_PER_DICTIONARY)
        withSource(idxRef) { source ->
            streamStarDictMatching(
                source,
                offset64,
                query,
                MAX_PER_DICTIONARY,
                startOffset
            ) { matches += it }
        }
        if (matches.isEmpty()) return emptyList()
        return withSource(dictRef) { source ->
            readStarDictMatches(source, record, matches, sameTypes)
        }
    }

    private fun lookupDictStreaming(
        record: DictionaryRecord,
        query: String
    ): List<DictionaryDefinition> {
        val indexRef = record.files.firstOrNull { it.role == "index" }
        val dictRef = record.files.firstOrNull { it.role == "dict" }
        if (indexRef != null && dictRef != null) {
            val matches = ArrayList<DictEntry>(MAX_PER_DICTIONARY)
            withSource(indexRef) { source ->
                streamDictIndexMatching(source, query, MAX_PER_DICTIONARY, 0L) { matches += it }
            }
            if (matches.isEmpty()) return emptyList()
            return withSource(dictRef) { source ->
                readDictMatches(source, record, matches)
            }
        }
        val mainRef = record.files.firstOrNull() ?: return emptyList()
        return withSource(mainRef) { source ->
            streamDictTextMatches(source, record, query, MAX_PER_DICTIONARY)
        }
    }

    private fun lookupDictIndexed(
        record: DictionaryRecord,
        index: DictionaryIndex,
        query: String,
        queryBytes: ByteArray
    ): List<DictionaryDefinition> {
        val indexRef = record.files.firstOrNull { it.role == "index" } ?: return emptyList()
        val dictRef = record.files.firstOrNull { it.role == "dict" } ?: return emptyList()
        val startOffset = index.anchor(queryBytes)?.second?.payload?.getOrNull(0) ?: 0L
        val matches = ArrayList<DictEntry>(MAX_PER_DICTIONARY)
        withSource(indexRef) { source ->
            streamDictIndexMatching(source, query, MAX_PER_DICTIONARY, startOffset) {
                matches += it
            }
        }
        if (matches.isEmpty()) return emptyList()
        return withSource(dictRef) { source ->
            readDictMatches(source, record, matches)
        }
    }

    private fun lookupMdictStreaming(
        record: DictionaryRecord,
        query: String
    ): List<DictionaryDefinition> {
        val parser = runCatching { mdictFor(record) }.getOrNull() ?: return emptyList()
        val hits = parser.search(query, MAX_PER_DICTIONARY) { coroutineActive() }
        return hits.map { (word, definition) ->
            DictionaryDefinition(
                headword = word,
                rawDefinition = definition,
                sourceName = record.name,
                format = DictionaryFormat.MDICT,
                sourceId = record.id
            )
        }
    }

    private fun lookupMdictIndexed(
        record: DictionaryRecord,
        index: DictionaryIndex,
        query: String,
        queryBytes: ByteArray
    ): List<DictionaryDefinition> {
        val blocks = index.candidateBlocks(queryBytes, MDICT_BLOCK_CANDIDATES)
        if (blocks.isEmpty()) return emptyList()
        val refs = blocks.mapNotNull { blockRecord ->
            val payload = blockRecord.payload
            if (payload.size < 5) {
                null
            } else {
                MdictBlockRef(
                    firstWord = blockRecord.original,
                    keyBlockOffset = payload[0],
                    keyBlockCompressed = payload[1],
                    pairIndex = payload[2],
                    dataPos = payload[3],
                    globalOffset = payload[4]
                )
            }
        }
        if (refs.isEmpty()) return emptyList()
        val parser = runCatching { mdictFor(record) }.getOrNull() ?: return emptyList()
        val hits = ArrayList<Pair<String, String>>(MAX_PER_DICTIONARY)
        for (position in refs.indices) {
            if (hits.size >= MAX_PER_DICTIONARY) break
            runCatching {
                parser.searchBlock(
                    block = refs[position],
                    queryKey = query,
                    limit = MAX_PER_DICTIONARY,
                    nextBlock = refs.getOrNull(position + 1),
                    out = hits
                )
            }.onFailure { CrashReporter.logReader(CrashLogLevel.WARN, TAG, "MDict block lookup failed for ${record.id}", it) }
        }
        return hits.map { (word, definition) ->
            DictionaryDefinition(
                headword = word,
                rawDefinition = definition,
                sourceName = record.name,
                format = DictionaryFormat.MDICT,
                sourceId = record.id
            )
        }
    }

    private fun lookupBabylonStreaming(
        record: DictionaryRecord,
        query: String
    ): List<DictionaryDefinition> {
        return runCatching { queryBabylonStream(record, query) }.getOrDefault(emptyList())
    }

    private fun lookupBabylonIndexed(
        record: DictionaryRecord,
        index: DictionaryIndex,
        query: String,
        queryBytes: ByteArray
    ): List<DictionaryDefinition> {
        val hits = index.prefixEntries(queryBytes, MAX_PER_DICTIONARY)
        if (hits.isEmpty()) return emptyList()
        val targets = hits.mapNotNull { it.payload.getOrNull(0) }.distinct().sorted()
        if (targets.isEmpty()) return emptyList()
        val out = ArrayList<DictionaryDefinition>(hits.size)
        runCatching {
            withBabylonInflated(record) { inflated ->
                resolveBglEntriesAt(inflated, targets, { coroutineActive() }) { entry ->
                    val key = collationKey(entry.headword)
                    if (out.size < MAX_PER_DICTIONARY &&
                        key.startsWith(query) &&
                        entry.definition.isNotBlank()
                    ) {
                        out += DictionaryDefinition(
                            headword = entry.headword,
                            rawDefinition = entry.definition,
                            sourceName = record.name,
                            format = DictionaryFormat.BABYLON,
                            sourceId = record.id
                        )
                    }
                }
            }
        }.onFailure { CrashReporter.logReader(CrashLogLevel.WARN, TAG, "Babylon lookup failed for ${record.id}", it) }
        return out
    }

    private fun querySlobStream(
        slob: SlobFile,
        record: DictionaryRecord,
        queryLower: String,
        limit: Int
    ): List<DictionaryDefinition> {
        if (slob.refCount <= 0 || limit <= 0) return emptyList()

        var low = 0
        var high = slob.refCount - 1
        var start = slob.refCount
        while (low <= high) {
            if (!coroutineActive()) break
            val mid = (low + high) ushr 1
            val item = runCatching { slob.ref(mid) }.getOrNull() ?: run {
                high = mid - 1
                continue
            }
            val keyLower = collationKey(sanitizeHeadword(item.key))
            if (keyLower >= queryLower) {
                start = mid
                high = mid - 1
            } else {
                low = mid + 1
            }
        }

        val out = ArrayList<DictionaryDefinition>(limit)
        var cursor = start
        while (cursor < slob.refCount && out.size < limit) {
            if (!coroutineActive()) break
            val item = runCatching { slob.ref(cursor) }.getOrNull() ?: break
            val headword = sanitizeHeadword(item.key)
            if (!collationKey(headword).startsWith(queryLower)) break
            val content = runCatching { slob.content(item) }.getOrNull()
            if (content != null) {
                val text = decodeText(
                    content.bytes,
                    slob.effectiveCharset(content.contentType),
                    content.contentType
                )
                if (text.isNotBlank() && headword.isNotBlank()) {
                    out += DictionaryDefinition(
                        headword,
                        text,
                        record.name,
                        DictionaryFormat.SLOB,
                        record.id
                    )
                }
            }
            cursor++
        }
        return out
    }

    private fun streamStarDictMatching(
        source: DictionarySource,
        offsetBits64: Boolean,
        queryLower: String,
        limit: Int,
        startOffset: Long,
        onMatch: (IntOffsetEntry) -> Unit
    ) {
        val offsetWidth = if (offsetBits64) 8 else 4
        val tailWidth = offsetWidth + 4
        val chunk = ByteArray(8 * 1024)
        var carry = ByteArray(0)
        var found = 0

        source.openStream().use { input ->
            if (startOffset > 0L && !skipFully(input, startOffset)) return
            while (found < limit) {
                if (!coroutineActive()) break
                val read = input.read(chunk)
                if (read <= 0) break
                val buf = ByteArray(carry.size + read)
                System.arraycopy(carry, 0, buf, 0, carry.size)
                System.arraycopy(chunk, 0, buf, carry.size, read)

                var pos = 0
                while (pos < buf.size && found < limit) {
                    var nul = -1
                    for (i in pos until buf.size) {
                        if (buf[i] == 0.toByte()) {
                            nul = i
                            break
                        }
                    }
                    if (nul < 0 || nul + 1 + tailWidth > buf.size) break
                    val word = sanitizeHeadword(String(buf, pos, nul - pos, Charsets.UTF_8))
                    val offset = if (offsetBits64) {
                        readLongBe(buf, nul + 1, 8)
                    } else {
                        readIntBe(buf, nul + 1, 4).toLong() and 0xFFFFFFFFL
                    }
                    val size = readIntBe(buf, nul + 1 + offsetWidth, 4)
                    val key = collationKey(word)
                    if (word.isNotBlank() && size > 0 && key.startsWith(queryLower)) {
                        onMatch(IntOffsetEntry(word, offset, size))
                        found++
                    } else if (word.isNotBlank() && key > queryLower && !key.startsWith(queryLower)) {
                        return
                    }
                    pos = nul + 1 + tailWidth
                }
                carry = if (pos < buf.size) buf.copyOfRange(pos, buf.size) else ByteArray(0)
            }
        }
    }

    private fun readStarDictMatches(
        dictSource: DictionarySource,
        record: DictionaryRecord,
        matches: List<IntOffsetEntry>,
        sameTypes: String
    ): List<DictionaryDefinition> {
        val dictFile = record.files.firstOrNull { it.role == "dict" }
        val lowerName = dictFile?.name.orEmpty().lowercase(Locale.ROOT)
        val compressed = COMPRESSION_SUFFIXES.any { lowerName.endsWith(it) }
        val out = ArrayList<DictionaryDefinition>(matches.size)

        if (!compressed) {
            for (entry in matches) {
                if (dictSource.size >= 0 && (entry.offset < 0L || entry.offset >= dictSource.size)) {
                    continue
                }
                if (entry.size <= 0) continue
                val safeLen = if (dictSource.size >= 0) {
                    minOf(entry.size.toLong(), dictSource.size - entry.offset).toInt()
                } else {
                    entry.size
                }
                if (safeLen <= 0) continue
                val raw = dictSource.readAt(entry.offset, safeLen)
                val definition = decodeStarDictEntry(raw, 0, raw.size, sameTypes)
                if (definition.isNotBlank()) {
                    out += DictionaryDefinition(
                        entry.word,
                        definition,
                        record.name,
                        DictionaryFormat.STARDICT,
                        record.id
                    )
                }
            }
            return out
        }

        val dictzip = dictzipFor(dictSource, record)
        if (dictzip != null) {
            for (entry in matches) {
                if (entry.offset < 0L || entry.size <= 0) continue
                val raw = dictzip.readAt(entry.offset, entry.size)
                if (raw.isEmpty()) continue
                val definition = decodeStarDictEntry(raw, 0, raw.size, sameTypes)
                if (definition.isNotBlank()) {
                    out += DictionaryDefinition(
                        entry.word,
                        definition,
                        record.name,
                        DictionaryFormat.STARDICT,
                        record.id
                    )
                }
            }
            return out
        }

        val dictFileName = dictFile?.name.orEmpty()
        openSevenZipStream(dictFileName, dictSource, ioScope).use { stream ->
            var pos = 0L
            for (entry in matches.sortedBy { it.offset }) {
                if (entry.offset < pos) continue
                if (!skipFully(stream, entry.offset - pos)) break
                pos = entry.offset
                val raw = readExact(stream, entry.size) ?: break
                pos += raw.size
                val definition = decodeStarDictEntry(raw, 0, raw.size, sameTypes)
                if (definition.isNotBlank()) {
                    out += DictionaryDefinition(
                        entry.word,
                        definition,
                        record.name,
                        DictionaryFormat.STARDICT,
                        record.id
                    )
                }
            }
        }
        return out
    }

    private fun streamDictIndexMatching(
        indexSource: DictionarySource,
        queryLower: String,
        limit: Int,
        startOffset: Long,
        onMatch: (DictEntry) -> Unit
    ) {
        var found = 0
        var position = startOffset
        var carry = ByteArray(0)
        val chunk = ByteArray(8 * 1024)
        while (found < limit) {
            if (!coroutineActive()) break
            val bytes = indexSource.readAt(position, chunk.size)
            if (bytes.isEmpty()) break
            position += bytes.size
            val buffer = ByteArray(carry.size + bytes.size)
            System.arraycopy(carry, 0, buffer, 0, carry.size)
            System.arraycopy(bytes, 0, buffer, carry.size, bytes.size)
            var lineStart = 0
            var newline = buffer.indexOfByte('\n'.code.toByte(), lineStart)
            while (newline >= 0) {
                val line = String(buffer, lineStart, newline - lineStart, Charsets.UTF_8)
                val entry = parseDictIndexLine(line)
                if (entry != null) {
                    val key = collationKey(entry.word)
                    if (key.startsWith(queryLower)) {
                        onMatch(entry)
                        found++
                        if (found >= limit) return
                    } else if (key > queryLower) {
                        return
                    }
                }
                lineStart = newline + 1
                newline = buffer.indexOfByte('\n'.code.toByte(), lineStart)
            }
            carry = buffer.copyOfRange(lineStart, buffer.size)
        }
    }

    private fun readDictMatches(
        dictSource: DictionarySource,
        record: DictionaryRecord,
        matches: List<DictEntry>
    ): List<DictionaryDefinition> {
        val out = ArrayList<DictionaryDefinition>(matches.size)
        val dictzip = dictzipFor(dictSource, record)
        for (entry in matches) {
            if (entry.offset < 0L) continue
            if (entry.size <= 0 && dictSource.size >= 0 && entry.offset >= dictSource.size) continue
            val len = when {
                entry.size > 0 -> entry.size
                else -> 65536
            }
            val definition = if (dictzip != null) {
                val raw = dictzip.readAt(entry.offset, len)
                if (raw.isEmpty()) "" else normalizeDefinitionText(String(raw, Charsets.UTF_8))
            } else {
                if (dictSource.size >= 0 && entry.offset >= dictSource.size) continue
                val safeLen = if (dictSource.size >= 0) {
                    minOf(len.toLong(), dictSource.size - entry.offset).toInt()
                } else {
                    len
                }
                if (safeLen <= 0) continue
                normalizeDefinitionText(
                    String(dictSource.readAt(entry.offset, safeLen), Charsets.UTF_8)
                )
            }
            if (definition.isNotBlank()) {
                out += DictionaryDefinition(
                    entry.word,
                    definition,
                    record.name,
                    DictionaryFormat.DICT,
                    record.id
                )
            }
        }
        return out
    }

    private fun streamDictTextMatches(
        source: DictionarySource,
        record: DictionaryRecord,
        queryLower: String,
        limit: Int
    ): List<DictionaryDefinition> {
        val out = ArrayList<DictionaryDefinition>(limit)
        openSevenZipStream(record.files.first().name, source, ioScope)
            .bufferedReader(Charsets.UTF_8)
            .useLines { lines ->
                for (line in lines) {
                    if (out.size >= limit || !coroutineActive()) break
                    val tab = line.indexOf('\t')
                    if (tab <= 0 || tab + 1 >= line.length) continue
                    val word = sanitizeHeadword(line.substring(0, tab))
                    if (word.isBlank()) continue
                    val key = collationKey(word)
                    if (!key.startsWith(queryLower)) {
                        if (key > queryLower) break
                        continue
                    }
                    val definition = normalizeDefinitionText(line.substring(tab + 1))
                    if (definition.isNotBlank()) {
                        out += DictionaryDefinition(
                            word,
                            definition,
                            record.name,
                            DictionaryFormat.DICT,
                            record.id
                        )
                    }
                }
            }
        return out
    }

    private fun queryBabylonStream(
        record: DictionaryRecord,
        queryLower: String
    ): List<DictionaryDefinition> {
        val out = ArrayList<DictionaryDefinition>(MAX_PER_DICTIONARY)
        withBabylonInflated(record) { inflated ->
            streamBglEntries(inflated, record.name, { coroutineActive() }) { entry ->
                if (out.size < MAX_PER_DICTIONARY &&
                    collationKey(entry.headword).startsWith(queryLower) &&
                    entry.definition.isNotBlank()
                ) {
                    out += DictionaryDefinition(
                        headword = entry.headword,
                        rawDefinition = entry.definition,
                        sourceName = record.name,
                        format = DictionaryFormat.BABYLON,
                        sourceId = record.id
                    )
                }
            }
        }
        return out
    }

    private fun withBabylonInflated(
        record: DictionaryRecord,
        block: (InputStream) -> Unit
    ) {
        val ref = record.files.firstOrNull { it.role == "main" }
            ?: record.files.firstOrNull()
            ?: return
        val pipedOut = PipedOutputStream()
        val pipedIn = PipedInputStream(pipedOut, 64 * 1024)
        val job = ioScope.launch {
            try {
                withSource(ref) { source ->
                    val header = source.readAt(0, 6)
                    if (header.size < 6) return@withSource
                    val gzipOffset = ((header[4].toInt() and 0xFF) shl 8) or
                        (header[5].toInt() and 0xFF)
                    if (gzipOffset < 6) return@withSource
                    source.openStream().use { input ->
                        gunzipToStream(input, pipedOut, gzipOffset.toLong())
                    }
                }
            } catch (t: Throwable) {
                CrashReporter.logReader(CrashLogLevel.WARN, TAG, "Babylon stream error for ${record.id}", t)
            } finally {
                runCatching { pipedOut.close() }
            }
        }
        try {
            BufferedInputStream(pipedIn, 64 * 1024).use(block)
        } finally {
            job.cancel()
        }
    }

    // ---------------------------------------------------------------------
    // Registry mutation
    // ---------------------------------------------------------------------

    fun setEnabled(id: String, enabled: Boolean) {
        synchronized(stateLock) {
            _loadedDictionaries.value = _loadedDictionaries.value.map {
                if (it.id == id) it.copy(enabled = enabled) else it
            }
            val idx = records.indexOfFirst { it.id == id }
            if (idx >= 0) records[idx] = records[idx].copy(enabled = enabled)
        }
        clearLookupCache()
        ioScope.launch { runCatching { registry.setEnabled(id, enabled) } }
    }

    fun moveDictionary(id: String, delta: Int) {
        synchronized(stateLock) {
            val list = _loadedDictionaries.value.toMutableList()
            val idx = list.indexOfFirst { it.id == id }
            if (idx < 0) return
            val target = (idx + delta).coerceIn(0, list.lastIndex)
            if (target == idx) return
            val item = list.removeAt(idx)
            list.add(target, item)
            _loadedDictionaries.value = list

            val byId = records.associateBy { it.id }.toMutableMap()
            list.forEachIndexed { order, info ->
                byId[info.id]?.let { byId[info.id] = it.copy(sortOrder = order) }
            }
            records.clear()
            records.addAll(list.mapNotNull { byId[it.id] })

            val ids = list.map { it.id }
            ioScope.launch { runCatching { registry.updateSortOrders(ids) } }
        }
        clearLookupCache()
    }

    fun removeDictionary(id: String) {
        val removed = synchronized(stateLock) {
            val record = records.firstOrNull { it.id == id }
            _loadedDictionaries.value = _loadedDictionaries.value.filterNot { it.id == id }
            records.removeAll { it.id == id }
            record
        }
        dictMutexes.remove(id)
        building.remove(id)
        openIndexes.remove(id)?.let { runCatching { it.close() } }
        indexStore.delete(id)
        fingerprints.remove(id)
        clearLookupCache()
        removed?.files?.map { it.uri }?.let { uris ->
            sourcePool.invalidate(*uris.toTypedArray())
            uris.forEach { slobCache.remove(it); mdictCache.remove(it) }
        }
        ioScope.launch { runCatching { registry.deleteRecord(id) } }
    }

    suspend fun importDictionaryUris(
        items: List<Pair<Uri, String>>
    ): List<Result<LoadedDictionaryInfo>> = withContext(Dispatchers.IO) {
        if (items.isEmpty()) return@withContext emptyList()
        val refs = items.mapNotNull { (uri, name) ->
            val clean = sanitizeDisplayName(name)
            if (clean.isBlank()) return@mapNotNull null
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
            val role = dictionaryRole(clean) ?: return@mapNotNull null
            DictionaryFileRef(role = role, uri = uri.toString(), name = clean)
        }
        ingestRefs(refs)
    }

    suspend fun importDictionaryUri(
        uri: Uri,
        displayName: String
    ): Result<LoadedDictionaryInfo> =
        importDictionaryUris(listOf(uri to displayName)).firstOrNull()
            ?: Result.failure(IllegalArgumentException("Unsupported dictionary file: $displayName"))

    private suspend fun ingestRefs(
        refs: List<DictionaryFileRef>
    ): List<Result<LoadedDictionaryInfo>> {
        if (refs.isEmpty()) return emptyList()
        val results = ArrayList<Result<LoadedDictionaryInfo>>(refs.size)
        val consumed = HashSet<DictionaryFileRef>()

        val companionGroups = refs
            .filter { it.role != "main" }
            .groupBy { dictionaryBase(it.name).lowercase(Locale.ROOT) }

        for ((baseKey, files) in companionGroups) {
            val roles = files.map { it.role }.toSet()
            val format = when {
                "ifo" in roles || "idx" in roles -> DictionaryFormat.STARDICT
                "index" in roles -> DictionaryFormat.DICT
                else -> null
            } ?: continue
            consumed += files
            results += runCatching {
                val displayName = dictionaryBase(files.first().name)
                    .substringAfterLast('/')
                    .ifBlank { baseKey }
                val uriHint = files.joinToString("|") { it.uri }
                registerRecord(format, baseKey, displayName, files, uriHint)
            }
        }

        for (ref in refs) {
            if (ref in consumed) continue
            if (ref.role != "main") {
                results += Result.failure(
                    IllegalArgumentException("Incomplete dictionary: ${ref.name}")
                )
                continue
            }
            val format = singleFormat(ref.name)
            if (format == null) {
                results += Result.failure(
                    IllegalArgumentException("Unsupported dictionary file: ${ref.name}")
                )
                continue
            }
            results += runCatching {
                registerRecord(format, ref.name, ref.name.substringAfterLast('/'), listOf(ref), ref.uri)
            }
        }
        return results
    }

    private suspend fun registerRecord(
        format: DictionaryFormat,
        idKey: String,
        displayName: String,
        incomingFiles: List<DictionaryFileRef>,
        uriHint: String
    ): LoadedDictionaryInfo {
        val id = idFor(format, idKey, uriHint)
        return mutexFor(id).withLock {
            val existing = registry.loadRecord(id)
            val merged = mergeFiles(existing?.files.orEmpty(), incomingFiles)
            val sortOrder = existing?.sortOrder ?: nextSortOrder()
            val record = DictionaryRecord(
                id = id,
                name = existing?.name ?: displayName.ifBlank { id },
                format = format.name,
                enabled = existing?.enabled ?: true,
                author = existing?.author.orEmpty(),
                description = existing?.description.orEmpty(),
                language = existing?.language.orEmpty(),
                entryCount = existing?.entryCount ?: 0,
                indexed = existing?.indexed ?: false,
                sortOrder = sortOrder,
                files = merged,
                indexState = INDEX_STATE_PENDING,
                sourceSize = existing?.sourceSize ?: -1L,
                sourceModified = existing?.sourceModified ?: 0L
            )
            registry.upsertRecord(record)
            storeRecord(record)
            clearLookupCache()

            ioScope.launch {
                probeSemaphore.withPermit {
                    mutexFor(id).withLock {
                        val meta = runCatching { probeMetadata(record) }.getOrNull()
                        if (meta != null) {
                            val current = registry.loadRecord(id) ?: record
                            val updated = current.copy(
                                name = meta.name.ifBlank { current.name },
                                author = meta.author,
                                description = meta.description,
                                language = meta.language
                            )
                            registry.upsertRecord(updated)
                            storeRecord(updated)
                        }
                    }
                }
            }
            scheduleIndexBuild(id)

            record.toInfo()
        }
    }

    private fun probeMetadata(record: DictionaryRecord): DictionaryMetadata? =
        when (record.format) {
            DictionaryFormat.STARDICT.name -> {
                val ifo = record.files.firstOrNull { it.role == "ifo" } ?: return null
                withSource(ifo) { src ->
                    val fields = parseIfo(
                        String(
                            readPrefix(src, MAX_METADATA_BYTES.toLong()),
                            Charsets.UTF_8
                        )
                    )
                    DictionaryMetadata(
                        name = fields["bookname"]?.takeIf { it.isNotBlank() } ?: record.name,
                        author = fields["author"].orEmpty(),
                        description = sanitizeDefinition(fields["description"].orEmpty()),
                        language = fields["lang"].orEmpty()
                    )
                }
            }

            DictionaryFormat.SLOB.name -> {
                val ref = record.files.firstOrNull() ?: return null
                withSource(ref) { src ->
                    val slob = SlobFile(src, blockCache, record.id)
                    DictionaryMetadata(
                        name = slob.tags["label"]?.takeIf { it.isNotBlank() }
                            ?: slob.tags["title"]?.takeIf { it.isNotBlank() }
                            ?: record.name,
                        author = slob.tags["author"].orEmpty(),
                        description = sanitizeDefinition(slob.tags["description"].orEmpty()),
                        language = slob.tags["language"].orEmpty()
                    )
                }
            }

            DictionaryFormat.MDICT.name -> {
                val parser = runCatching { mdictFor(record) }.getOrNull() ?: return null
                val meta = parser.metadata()
                DictionaryMetadata(
                    name = meta.title.ifBlank { record.name },
                    author = meta.author,
                    description = sanitizeDefinition(meta.description),
                    language = meta.encoding
                )
            }

            else -> null
        }

    // ---------------------------------------------------------------------
    // Sidecar index build
    // ---------------------------------------------------------------------

    private fun scheduleIndexBuild(id: String) {
        if (!building.add(id)) return
        ioScope.launch {
            val job = currentCoroutineContext()[Job]
            try {
                probeSemaphore.withPermit {
                    mutexFor(id).withLock {
                        val record = registry.loadRecord(id) ?: return@withLock
                        buildIndex(record) { job?.isActive == true }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (t: Throwable) {
                CrashReporter.logReader(CrashLogLevel.WARN, TAG, "Index build failed for $id", t)
            } finally {
                building.remove(id)
            }
        }
    }

    private fun buildIndex(
        record: DictionaryRecord,
        isActive: () -> Boolean
    ) {
        val format = formatOf(record) ?: return
        val fingerprint = refreshFingerprint(record)
        if (fingerprint == null) {
            CrashReporter.logReader(CrashLogLevel.WARN, TAG, "Skipping index for ${record.id}: source fingerprint unavailable")
            persistRecord(record.copy(indexed = false, indexState = INDEX_STATE_ERROR))
            return
        }
        val outcome = runCatching {
            when (format) {
                DictionaryFormat.SLOB -> IndexBuildOutcome(slobEntryCount(record))
                DictionaryFormat.STARDICT -> buildStarDictIndex(record, fingerprint, isActive)
                DictionaryFormat.DICT -> buildDictIndex(record, fingerprint, isActive)
                DictionaryFormat.MDICT -> buildMdictIndex(record, fingerprint, isActive)
                DictionaryFormat.BABYLON -> buildBabylonIndex(record, fingerprint, isActive)
            }
        }.getOrElse {
            CrashReporter.logReader(CrashLogLevel.WARN, TAG, "Index build failed for ${record.id}", it)
            IndexBuildOutcome(record.entryCount)
        }
        if (!isActive()) return // Cancelled: leave the record so it can rebuild later.
        val meta = outcome.metadata
        val current = registry.loadRecord(record.id) ?: record
        val updated = current.copy(
            name = meta?.name?.takeIf { it.isNotBlank() } ?: current.name,
            author = meta?.author ?: current.author,
            description = meta?.description ?: current.description,
            language = meta?.language?.takeIf { it.isNotBlank() } ?: current.language,
            entryCount = outcome.entryCount.coerceAtLeast(0),
            indexed = true,
            indexState = INDEX_STATE_READY,
            sourceSize = fingerprint.size,
            sourceModified = fingerprint.modified
        )
        registry.upsertRecord(updated)
        storeRecord(updated)
        fingerprints[record.id] = fingerprint
        clearLookupCache()
    }

    private fun buildStarDictIndex(
        record: DictionaryRecord,
        fingerprint: Fingerprint,
        isActive: () -> Boolean
    ): IndexBuildOutcome {
        val idxRef = record.files.firstOrNull { it.role == "idx" }
            ?: return IndexBuildOutcome(0)
        val ifoRef = record.files.firstOrNull { it.role == "ifo" }
        val offsetBits64 = ifoRef?.let { ref ->
            withSource(ref) { source ->
                parseIfo(String(readPrefix(source, MAX_METADATA_BYTES.toLong()), Charsets.UTF_8))
                    .let { it["idxoffsetbits"]?.trim() == "64" }
            }
        } ?: false
        val tailWidth = if (offsetBits64) 8 + 4 else 4 + 4
        val builder = DictionaryIndexBuilder(
            indexStore.directory(),
            DICTIONARY_INDEX_KIND_SPARSE,
            DictionaryFormat.STARDICT,
            fingerprint.size,
            fingerprint.modified
        )
        var count = 0
        try {
            withSource(idxRef) { source ->
                source.openStream().use { raw ->
                    val input = BufferedInputStream(raw, 64 * 1024)
                    var offset = 0L
                    while (isActive()) {
                        val wordBytes = readCString(input) ?: break
                        if (!readFully(input, tailWidth)) break
                        val wordOffset = offset
                        offset += wordBytes.size + 1 + tailWidth
                        val word = sanitizeHeadword(String(wordBytes, Charsets.UTF_8))
                        if (word.isNotBlank()) {
                            if (count % SPARSE_STRIDE == 0) {
                                builder.add(word, longArrayOf(wordOffset))
                            }
                            count++
                        }
                    }
                }
            }
        } catch (failure: Throwable) {
            builder.cancel()
            throw failure
        }
        if (!isActive()) {
            builder.cancel()
            return IndexBuildOutcome(count)
        }
        val built = builder.build(indexStore.fileFor(record.id), isActive)
        return IndexBuildOutcome(count, null).also { if (!built) CrashReporter.logReader(CrashLogLevel.WARN, TAG, "StarDict index write failed") }
    }

    private fun buildDictIndex(
        record: DictionaryRecord,
        fingerprint: Fingerprint,
        isActive: () -> Boolean
    ): IndexBuildOutcome {
        val indexRef = record.files.firstOrNull { it.role == "index" }
            ?: return IndexBuildOutcome(0)
        val builder = DictionaryIndexBuilder(
            indexStore.directory(),
            DICTIONARY_INDEX_KIND_SPARSE,
            DictionaryFormat.DICT,
            fingerprint.size,
            fingerprint.modified
        )
        var count = 0
        try {
            withSource(indexRef) { source ->
                source.openStream().use { raw ->
                    val input = BufferedInputStream(raw, 64 * 1024)
                    val line = ByteArrayOutputStream()
                    var offset = 0L
                    var lineStart = 0L
                    while (isActive()) {
                        val byte = input.read()
                        if (byte < 0) {
                            if (line.size() > 0) {
                                count += addDictIndexLine(line.toByteArray(), lineStart, count, builder)
                            }
                            break
                        }
                        offset++
                        if (byte == '\n'.code) {
                            count += addDictIndexLine(line.toByteArray(), lineStart, count, builder)
                            line.reset()
                            lineStart = offset
                        } else {
                            line.write(byte)
                        }
                    }
                }
            }
        } catch (failure: Throwable) {
            builder.cancel()
            throw failure
        }
        if (!isActive()) {
            builder.cancel()
            return IndexBuildOutcome(count)
        }
        val built = builder.build(indexStore.fileFor(record.id), isActive)
        return IndexBuildOutcome(count, null).also { if (!built) CrashReporter.logReader(CrashLogLevel.WARN, TAG, "dictd index write failed") }
    }

    private fun addDictIndexLine(
        bytes: ByteArray,
        lineOffset: Long,
        currentCount: Int,
        builder: DictionaryIndexBuilder
    ): Int {
        val text = String(bytes, Charsets.UTF_8).trimEnd('\r')
        if (text.isBlank()) return 0
        val entry = parseDictIndexLine(text) ?: return 0
        if (currentCount % SPARSE_STRIDE == 0) {
            builder.add(entry.word, longArrayOf(lineOffset))
        }
        return 1
    }

    private fun buildMdictIndex(
        record: DictionaryRecord,
        fingerprint: Fingerprint,
        isActive: () -> Boolean
    ): IndexBuildOutcome {
        val parser = runCatching { mdictFor(record) }.getOrNull()
            ?: return IndexBuildOutcome(0)
        val builder = DictionaryIndexBuilder(
            indexStore.directory(),
            DICTIONARY_INDEX_KIND_MDICT_BLOCK,
            DictionaryFormat.MDICT,
            fingerprint.size,
            fingerprint.modified
        )
        val result = try {
            parser.buildBlockIndex(isActive) { block ->
                builder.add(
                    block.firstWord,
                    longArrayOf(
                        block.keyBlockOffset,
                        block.keyBlockCompressed,
                        block.pairIndex,
                        block.dataPos,
                        block.globalOffset
                    )
                )
            }
        } catch (failure: Throwable) {
            builder.cancel()
            throw failure
        }
        if (!isActive()) {
            builder.cancel()
            return IndexBuildOutcome(result.count)
        }
        val built = builder.build(indexStore.fileFor(record.id), isActive)
        val metadata = DictionaryMetadata(
            name = result.title.ifBlank { record.name },
            author = result.author,
            description = sanitizeDefinition(result.description),
            language = result.encoding
        )
        if (!built) CrashReporter.logReader(CrashLogLevel.WARN, TAG, "MDict index write failed")
        return IndexBuildOutcome(result.count, metadata)
    }

    private fun buildBabylonIndex(
        record: DictionaryRecord,
        fingerprint: Fingerprint,
        isActive: () -> Boolean
    ): IndexBuildOutcome {
        val builder = DictionaryIndexBuilder(
            indexStore.directory(),
            DICTIONARY_INDEX_KIND_ENTRY,
            DictionaryFormat.BABYLON,
            fingerprint.size,
            fingerprint.modified
        )
        var count = 0
        var metadata: DictionaryMetadata? = null
        try {
            withBabylonInflated(record) { inflated ->
                metadata = indexBglEntries(inflated, record.name, isActive) { entry, offset ->
                    if (entry.headword.isNotBlank()) {
                        builder.add(entry.headword, longArrayOf(offset))
                        count++
                    }
                }
            }
        } catch (failure: Throwable) {
            builder.cancel()
            throw failure
        }
        if (!isActive()) {
            builder.cancel()
            return IndexBuildOutcome(count)
        }
        val built = builder.build(indexStore.fileFor(record.id), isActive)
        if (!built) CrashReporter.logReader(CrashLogLevel.WARN, TAG, "Babylon index write failed")
        return IndexBuildOutcome(count, metadata)
    }

    private fun slobEntryCount(record: DictionaryRecord): Int {
        val ref = record.files.firstOrNull() ?: return 0
        return withSource(ref) { source ->
            runCatching { SlobFile(source, blockCache, record.id).refCount }.getOrDefault(0)
        }
    }

    private fun indexFor(record: DictionaryRecord): DictionaryIndex? {
        if (!indexStore.fileFor(record.id).isFile) return null
        val fingerprint = fingerprintFor(record) ?: return null
        val cached = openIndexes[record.id]
        if (cached != null) {
            if (cached.sourceSize == fingerprint.size &&
                cached.sourceModified == fingerprint.modified
            ) {
                return cached
            }
            openIndexes.remove(record.id)?.let { runCatching { it.close() } }
        }
        val opened = indexStore.openValid(record, fingerprint.size, fingerprint.modified)
            ?: return null
        openIndexes[record.id] = opened
        return opened
    }

    // ---------------------------------------------------------------------
    // Helpers
    // ---------------------------------------------------------------------

    private fun <T> withSource(
        ref: DictionaryFileRef,
        block: (DictionarySource) -> T
    ): T = sourcePool.withSource(ref.uri, block)

    private fun slobFor(record: DictionaryRecord): SlobFile {
        val ref = record.files.firstOrNull() ?: error("No SLOB file")
        slobCache[ref.uri]?.let { return it }
        val source = sourcePool.retain(ref.uri)
        return try {
            val parser = SlobFile(source, blockCache, record.id)
            slobCache[ref.uri] = parser
            parser
        } catch (t: Throwable) {
            sourcePool.release(ref.uri)
            throw t
        }
    }

    private fun mdictFor(record: DictionaryRecord): MdictParser {
        val ref = record.files.firstOrNull() ?: error("No MDict file")
        mdictCache[ref.uri]?.let { return it }
        val source = sourcePool.retain(ref.uri)
        return try {
            val parser = MdictParser(source, record.name, blockCache, record.id)
            mdictCache[ref.uri] = parser
            parser
        } catch (t: Throwable) {
            sourcePool.release(ref.uri)
            throw t
        }
    }

    private fun dictzipFor(
        source: DictionarySource,
        record: DictionaryRecord
    ): DictionaryDictzip? {
        val file = record.files.firstOrNull { it.role == "dict" } ?: return null
        if (!file.name.lowercase(Locale.ROOT).endsWith(".dz")) return null
        return DictionaryDictzip.open(source, blockCache, record.id)
    }

    private fun starDictSettings(record: DictionaryRecord): Pair<Boolean, String> {
        val ifoRef = record.files.firstOrNull { it.role == "ifo" } ?: return false to ""
        return withSource(ifoRef) { source ->
            val fields = parseIfo(
                String(readPrefix(source, MAX_METADATA_BYTES.toLong()), Charsets.UTF_8)
            )
            (fields["idxoffsetbits"]?.trim() == "64") to
                fields["sametypesequence"]?.trim().orEmpty()
        }
    }

    private fun readPrefix(source: DictionarySource, maxBytes: Long): ByteArray {
        val length = if (source.size >= 0) {
            minOf(source.size, maxBytes).toInt()
        } else {
            maxBytes.toInt()
        }
        return if (length <= 0) ByteArray(0) else source.readAt(0, length)
    }

    private fun readCString(input: InputStream): ByteArray? {
        val out = ByteArrayOutputStream(64)
        while (true) {
            val value = input.read()
            if (value < 0) return null
            if (value == 0) return out.toByteArray()
            out.write(value)
        }
    }

    private fun readFully(input: InputStream, length: Int): Boolean {
        var remaining = length
        val buffer = ByteArray(4 * 1024)
        while (remaining > 0) {
            val read = input.read(buffer, 0, minOf(remaining, buffer.size))
            if (read <= 0) return false
            remaining -= read
        }
        return true
    }

    private fun mergeFiles(
        existing: List<DictionaryFileRef>,
        incoming: List<DictionaryFileRef>
    ): List<DictionaryFileRef> {
        val roles = incoming.map { it.role }.toSet()
        return (existing.filter { it.role !in roles } + incoming)
            .distinctBy { it.role to it.uri }
    }

    private fun nextSortOrder(): Int = synchronized(stateLock) {
        (records.maxOfOrNull { it.sortOrder } ?: -1) + 1
    }

    private fun storeRecord(record: DictionaryRecord) {
        synchronized(stateLock) {
            records.removeAll { it.id == record.id }
            records += record
            records.sortBy { it.sortOrder }
            val info = record.toInfo()
            val current = _loadedDictionaries.value.toMutableList()
            val index = current.indexOfFirst { it.id == record.id }
            if (index >= 0) current[index] = info else current += info
            _loadedDictionaries.value = current.sortedBy { candidate ->
                records.firstOrNull { it.id == candidate.id }?.sortOrder ?: Int.MAX_VALUE
            }
        }
    }

    private fun persistRecord(record: DictionaryRecord) {
        registry.upsertRecord(record)
        storeRecord(record)
        clearLookupCache()
    }

    private fun clearLookupCache() {
        synchronized(resultCacheLock) { resultCache.clear() }
    }

    private fun cachedLookup(query: String): List<DictionaryDefinition>? {
        synchronized(resultCacheLock) {
            val cached = resultCache[query] ?: return null
            return if (!cached.saturated) cached.results else null
        }
    }

    private fun storeLookup(query: String, results: List<DictionaryDefinition>) {
        synchronized(resultCacheLock) {
            resultCache[query] = CachedLookup(query, results, results.size >= MAX_RESULTS)
        }
    }

    private fun fingerprintFor(record: DictionaryRecord): Fingerprint? =
        fingerprints[record.id] ?: computeFingerprint(record)?.also {
            fingerprints[record.id] = it
        }

    private fun refreshFingerprint(record: DictionaryRecord): Fingerprint? =
        computeFingerprint(record, refresh = true)?.also {
            fingerprints[record.id] = it
        }

    private fun computeFingerprint(
        record: DictionaryRecord,
        refresh: Boolean = false
    ): Fingerprint? {
        if (!refresh) {
            fingerprints[record.id]?.let { return it }
        }
        val files = record.files
        if (files.isEmpty()) return null
        var size = 0L
        var modified = 0L
        for (ref in files) {
            val uri = Uri.parse(ref.uri)
            val scheme = uri.scheme?.lowercase(Locale.ROOT)
            if (scheme == null || scheme == "file") {
                val file = File(uri.path ?: ref.uri)
                if (!file.isFile) return null
                size += file.length()
                modified += file.lastModified()
            } else {
                val length = runCatching {
                    context.contentResolver.openAssetFileDescriptor(uri, "r")
                        ?.use { it.length }
                }.getOrNull()
                if (length == null || length < 0) return null
                size += length
            }
        }
        return Fingerprint(size, modified)
    }

    private fun formatOf(record: DictionaryRecord): DictionaryFormat? =
        runCatching { DictionaryFormat.valueOf(record.format) }.getOrNull()

    private fun coroutineActive(): Boolean = lookupContext.get()?.isActive ?: true

    // ---------------------------------------------------------------------
    // Streaming helpers
    // ---------------------------------------------------------------------

    private class SourceInStream(private val source: DictionarySource) : IInStream {
        private var position = 0L

        override fun read(data: ByteArray): Int {
            if (data.isEmpty() || (source.size >= 0 && position >= source.size)) return 0
            val toRead = if (source.size >= 0) {
                minOf(data.size.toLong(), source.size - position).toInt()
            } else {
                data.size
            }
            if (toRead <= 0) return 0
            val bytes = source.readAt(position, toRead)
            if (bytes.isEmpty()) return 0
            System.arraycopy(bytes, 0, data, 0, bytes.size)
            position += bytes.size
            return bytes.size
        }

        override fun seek(offset: Long, seekOrigin: Int): Long {
            val target = when (seekOrigin) {
                IInStream.SEEK_SET -> offset
                IInStream.SEEK_CUR -> position + offset
                IInStream.SEEK_END -> source.size + offset
                else -> throw IOException("Unsupported seek origin: $seekOrigin")
            }
            position = if (source.size >= 0) target.coerceIn(0L, source.size) else target.coerceAtLeast(0L)
            return position
        }

        override fun close() {}
    }

    companion object {
        private const val TAG = "DictionaryEngine"
        private const val MAX_CONCURRENT_PROBES = 2
        private const val MAX_CONCURRENT_LOOKUPS = 4
        private const val MAX_RESULTS = 24
        private const val MAX_PER_DICTIONARY = 12
        private const val MAX_CACHED_LOOKUPS = 8
        private const val MDICT_BLOCK_CANDIDATES = 16
        private const val SPARSE_STRIDE = 256
        internal const val MAX_METADATA_BYTES = 2 * 1024 * 1024

        private const val INDEX_STATE_PENDING = "pending"
        private const val INDEX_STATE_READY = "ready"
        private const val INDEX_STATE_ERROR = "error"

        private val COMPRESSION_SUFFIXES = listOf(
            ".lzma2", ".lzma", ".bz2", ".xz", ".gz", ".dz"
        )
        private val COMPANION_ROLE_SUFFIXES = listOf(
            ".ifo", ".idx", ".dict", ".syn", ".index"
        )

        private fun sanitizeDisplayName(name: String): String =
            name.replace('\\', '/')
                .substringAfterLast('/')
                .replace(Regex("[\\x00-\\x1F]"), "")
                .trim()

        private fun stripCompression(fileName: String): Pair<String, String?> {
            val lower = fileName.lowercase(Locale.ROOT)
            val comp = COMPRESSION_SUFFIXES.firstOrNull { lower.endsWith(it) }
            return if (comp != null) fileName.dropLast(comp.length) to comp else fileName to null
        }

        private fun dictionaryRole(name: String): String? {
            val fileName = sanitizeDisplayName(name)
            if (fileName.isBlank()) return null
            val (stem, comp) = stripCompression(fileName)
            val lowerStem = stem.lowercase(Locale.ROOT)
            return when {
                lowerStem.endsWith(".ifo") -> "ifo"
                lowerStem.endsWith(".idx") -> "idx"
                lowerStem.endsWith(".dict") -> "dict"
                lowerStem.endsWith(".syn") -> "syn"
                lowerStem.endsWith(".index") -> "index"
                comp != null && singleFormat(fileName) != null -> "main"
                singleFormat(fileName) != null -> "main"
                else -> null
            }
        }

        private fun dictionaryBase(name: String): String {
            val norm = name.replace('\\', '/')
            val dir = norm.substringBeforeLast('/', "")
            val fileName = norm.substringAfterLast('/')
            val (stem, _) = stripCompression(fileName)
            val lowerStem = stem.lowercase(Locale.ROOT)
            val suffix = COMPANION_ROLE_SUFFIXES.firstOrNull { lowerStem.endsWith(it) }
            val base = if (suffix != null) stem.dropLast(suffix.length) else stem
            return if (dir.isEmpty()) base else "$dir/$base"
        }

        private fun singleFormat(name: String): DictionaryFormat? {
            val lower = sanitizeDisplayName(name).lowercase(Locale.ROOT)
            return when {
                lower.endsWith(".slob") -> DictionaryFormat.SLOB
                lower.endsWith(".mdx") -> DictionaryFormat.MDICT
                lower.endsWith(".bgl") -> DictionaryFormat.BABYLON
                lower.endsWith(".bz2") ||
                    lower.endsWith(".xz") ||
                    lower.endsWith(".lzma") ||
                    lower.endsWith(".lzma2") ||
                    lower.endsWith(".gz") -> DictionaryFormat.DICT
                else -> null
            }
        }

        private fun idFor(format: DictionaryFormat, key: String, uriHint: String): String {
            val safe = key.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9._-]+"), "_")
            val digest = MessageDigest.getInstance("SHA-256")
                .digest("$key|$uriHint".toByteArray(Charsets.UTF_8))
                .take(4)
                .joinToString("") { "%02x".format(it) }
            return "${format.name.lowercase(Locale.ROOT)}_${safe}_$digest"
        }

        private fun expectedArchiveFormat(fileName: String): ArchiveFormat? {
            val lower = fileName.lowercase(Locale.ROOT)
            return when {
                lower.endsWith(".bz2") -> ArchiveFormat.BZIP2
                lower.endsWith(".lzma") || lower.endsWith(".lzma2") -> ArchiveFormat.LZMA
                lower.endsWith(".gz") || lower.endsWith(".dz") -> ArchiveFormat.GZIP
                lower.endsWith(".7z") -> ArchiveFormat.SEVEN_ZIP
                else -> null
            }
        }

        internal fun openSevenZipStream(
            fileName: String,
            source: DictionarySource,
            scope: CoroutineScope
        ): InputStream {
            val pipedOut = PipedOutputStream()
            val pipedIn = PipedInputStream(pipedOut, 64 * 1024)
            val format = expectedArchiveFormat(fileName)
            scope.launch(Dispatchers.IO) {
                var archive: IInArchive? = null
                try {
                    archive = SevenZip.openInArchive(format, SourceInStream(source))
                    if (archive.numberOfItems > 0) {
                        archive.extractSlow(0, object : ISequentialOutStream {
                            override fun write(data: ByteArray): Int {
                                pipedOut.write(data)
                                return data.size
                            }
                        })
                    }
                } catch (t: Throwable) {
                    CrashReporter.logReader(CrashLogLevel.WARN, TAG, "7-Zip stream extraction error for $fileName", t)
                } finally {
                    runCatching { archive?.close() }
                    runCatching { pipedOut.close() }
                }
            }
            return BufferedInputStream(pipedIn, 64 * 1024)
        }

        private fun normalizeQuery(raw: String): String = collationKey(
            raw.trim().trim(
                '.', ',', ';', ':', '!', '?', '"', '\'', '(', ')', '[', ']',
                '\u201C', '\u201D', '\u2018', '\u2019', '\u2026', '\u00B7'
            )
        )
    }
}

private fun DictionaryRecord.toInfo(): LoadedDictionaryInfo = LoadedDictionaryInfo(
    id = id,
    name = name,
    format = runCatching { DictionaryFormat.valueOf(format) }
        .getOrDefault(DictionaryFormat.STARDICT),
    entryCount = entryCount,
    enabled = enabled,
    author = author,
    description = description,
    language = language,
    indexed = indexed
)
