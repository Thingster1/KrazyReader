package krazy.books.reader.data.preferences

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import krazy.books.reader.model.AnimationSettings
import krazy.books.reader.model.AudioSettings
import krazy.books.reader.model.ComicSettings
import krazy.books.reader.model.DjvuSettings
import krazy.books.reader.model.LibrarySettings
import krazy.books.reader.model.PdfSettings
import krazy.books.reader.model.ReaderPageBackgroundSettings
import krazy.books.reader.model.ReaderThemeSettings
import krazy.books.reader.model.RflSettings
import krazy.books.reader.model.SecuritySettings
import krazy.books.reader.model.SvgSettings
import krazy.books.reader.model.ToolbarSettings
import krazy.books.reader.model.XpsSettings
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.KSerializer
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.serializer
import java.util.concurrent.ConcurrentHashMap

private val Context.krazyDataStore: DataStore<Preferences> by preferencesDataStore(name = "krazy_settings")

/**
 * KOReader-style settings store: values live in memory as StateFlows, are loaded from DataStore
 * exactly once, and are written back through a single coalesced, serialized persistence path.
 * UI reads therefore never wait on DataStore re-decoding every key on every change.
 */
class SettingsRepository(private val context: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private class Holder<T>(
        val key: Preferences.Key<String>,
        val defaultValue: T,
        val serializer: KSerializer<T>,
        val persistDefault: Boolean
    ) {
        val flow = MutableStateFlow(defaultValue)

        @Volatile
        var dirty: Boolean = false
        var persistJob: Job? = null
        val mutex = Mutex()
    }

    private object Keys {
        val COMIC = stringPreferencesKey("comic_settings")
        val RFL = stringPreferencesKey("rfl_settings")
        val ANIMATION = stringPreferencesKey("animation_settings")
        val PDF = stringPreferencesKey("pdf_settings")
        val DJVU = stringPreferencesKey("djvu_settings")
        val XPS = stringPreferencesKey("xps_settings")
        val SVG = stringPreferencesKey("svg_settings")
        val AUDIO = stringPreferencesKey("audio_settings")
        val TOOLBAR = stringPreferencesKey("toolbar_settings")
        val SECURITY = stringPreferencesKey("security_settings")
        val LIBRARY = stringPreferencesKey("library_settings")
        val READER_PAGE_BG = stringPreferencesKey("reader_page_background_settings")
        val READER_THEME = stringPreferencesKey("reader_theme_settings")
    }

    private val holders = ConcurrentHashMap<Preferences.Key<String>, Holder<*>>()
    private val loaders = mutableListOf<suspend (Preferences) -> Unit>()
    private val loaded = CompletableDeferred<Unit>()

    private fun normalizeAnimationJson(raw: String): String =
        raw.replace(Regex("\"push\"", RegexOption.IGNORE_CASE), "\"SLIDE\"")

    private fun <T> customPref(
        key: Preferences.Key<String>,
        defaultValue: T,
        serializer: KSerializer<T>,
        decode: (Preferences) -> T,
        persistDefault: Boolean = false
    ): MutableStateFlow<T> {
        val holder = Holder(key, defaultValue, serializer, persistDefault)
        holders[key] = holder
        loaders += { prefs ->
            if (!holder.dirty) holder.flow.value = decode(prefs)
        }
        return holder.flow
    }

    private inline fun <reified T> memoryPref(
        key: Preferences.Key<String>,
        crossinline defaultProvider: () -> T
    ): MutableStateFlow<T> {
        val ser = serializer<T>()
        return customPref(
            key = key,
            defaultValue = defaultProvider(),
            serializer = ser,
            decode = { prefs ->
                val raw = prefs[key]
                if (raw.isNullOrBlank()) defaultProvider()
                else runCatching { json.decodeFromString(ser, raw) }.getOrElse { defaultProvider() }
            },
            persistDefault = false
        )
    }

    private fun readPageBg(prefs: Preferences): ReaderPageBackgroundSettings {
        prefs[Keys.READER_PAGE_BG]?.takeIf { it.isNotBlank() }?.let { raw ->
            runCatching { json.decodeFromString<ReaderPageBackgroundSettings>(raw) }.getOrNull()?.let { return it }
        }
        val legacy = prefs[Keys.RFL]?.takeIf { it.isNotBlank() }?.let {
            runCatching { json.decodeFromString<RflSettings>(it) }.getOrNull()
        }
        return legacy?.let(ReaderPageBackgroundSettings::fromLegacy) ?: ReaderPageBackgroundSettings()
    }

    private fun readTheme(prefs: Preferences): ReaderThemeSettings {
        prefs[Keys.READER_THEME]?.takeIf { it.isNotBlank() }?.let { raw ->
            runCatching { json.decodeFromString<ReaderThemeSettings>(raw) }.getOrNull()?.let { return it }
        }
        val legacy = prefs[Keys.TOOLBAR]?.takeIf { it.isNotBlank() }?.let {
            runCatching { json.decodeFromString<ToolbarSettings>(it) }.getOrNull()
        }
        return legacy?.let(ReaderThemeSettings::fromLegacy) ?: ReaderThemeSettings()
    }

    val readerPageBackground: StateFlow<ReaderPageBackgroundSettings> = customPref(
        key = Keys.READER_PAGE_BG,
        defaultValue = ReaderPageBackgroundSettings(),
        serializer = serializer<ReaderPageBackgroundSettings>(),
        decode = { readPageBg(it) },
        persistDefault = true
    )

    val readerTheme: StateFlow<ReaderThemeSettings> = customPref(
        key = Keys.READER_THEME,
        defaultValue = ReaderThemeSettings(),
        serializer = serializer<ReaderThemeSettings>(),
        decode = { readTheme(it) },
        persistDefault = true
    )

    val comicSettings: StateFlow<ComicSettings> = memoryPref(Keys.COMIC) { ComicSettings() }
    val rflSettings: StateFlow<RflSettings> = memoryPref(Keys.RFL) { RflSettings() }
    val animationSettings: StateFlow<AnimationSettings> = customPref(
        key = Keys.ANIMATION,
        defaultValue = AnimationSettings(),
        serializer = serializer<AnimationSettings>(),
        decode = { prefs ->
            val raw = prefs[Keys.ANIMATION]
            if (raw.isNullOrBlank()) AnimationSettings()
            else runCatching {
                json.decodeFromString<AnimationSettings>(normalizeAnimationJson(raw))
            }.getOrElse { AnimationSettings() }
        },
        persistDefault = false
    )
    val pdfSettings: StateFlow<PdfSettings> = memoryPref(Keys.PDF) { PdfSettings() }
    val djvuSettings: StateFlow<DjvuSettings> = memoryPref(Keys.DJVU) { DjvuSettings() }
    val xpsSettings: StateFlow<XpsSettings> = memoryPref(Keys.XPS) { XpsSettings() }
    val svgSettings: StateFlow<SvgSettings> = memoryPref(Keys.SVG) { SvgSettings() }
    val audioSettings: StateFlow<AudioSettings> = memoryPref(Keys.AUDIO) { AudioSettings() }
    val toolbarSettings: StateFlow<ToolbarSettings> = memoryPref(Keys.TOOLBAR) { ToolbarSettings() }
    val securitySettings: StateFlow<SecuritySettings> = memoryPref(Keys.SECURITY) { SecuritySettings() }
    val librarySettings: StateFlow<LibrarySettings> = memoryPref(Keys.LIBRARY) { LibrarySettings() }

    // Load all persisted values exactly once. Updates arriving before this completes are marked
    // dirty and are not overwritten by the loader.
    private val loadJob: Job = scope.launch {
        try {
            val prefs = context.krazyDataStore.data.first()
            loaders.forEach { it(prefs) }
        } catch (_: Throwable) {
            // Keep in-memory defaults if storage cannot be read.
        } finally {
            loaded.complete(Unit)
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> holder(key: Preferences.Key<String>): Holder<T> =
        holders[key] as Holder<T>

    private suspend fun <T> updateHolder(
        holder: Holder<T>,
        transform: (T) -> T
    ) {
        loaded.await()
        holder.dirty = true
        holder.flow.update { transform(it) }
        schedulePersist(holder)
    }

    private fun <T> schedulePersist(holder: Holder<T>) {
        synchronized(holder) {
            holder.persistJob?.cancel()
            holder.persistJob = scope.launch {
                delay(PERSIST_DEBOUNCE_MS)
                holder.mutex.withLock {
                    val value = holder.flow.value
                    context.krazyDataStore.edit { prefs ->
                        if (!holder.persistDefault && value == holder.defaultValue) {
                            prefs.remove(holder.key)
                        } else {
                            prefs[holder.key] = json.encodeToString(holder.serializer, value)
                        }
                    }
                }
            }
        }
    }

    suspend fun updateReaderPageBackground(transform: (ReaderPageBackgroundSettings) -> ReaderPageBackgroundSettings) {
        updateHolder(holder(Keys.READER_PAGE_BG), transform)
    }

    suspend fun updateReaderTheme(transform: (ReaderThemeSettings) -> ReaderThemeSettings) {
        updateHolder(holder(Keys.READER_THEME), transform)
    }

    suspend fun updateComicSettings(transform: (ComicSettings) -> ComicSettings) {
        updateHolder(holder(Keys.COMIC), transform)
    }

    suspend fun updateRflSettings(transform: (RflSettings) -> RflSettings) {
        updateHolder(holder(Keys.RFL), transform)
    }

    suspend fun updateAnimationSettings(transform: (AnimationSettings) -> AnimationSettings) {
        updateHolder(holder(Keys.ANIMATION), transform)
    }

    suspend fun updatePdfSettings(transform: (PdfSettings) -> PdfSettings) {
        updateHolder(holder(Keys.PDF), transform)
    }

    suspend fun updateDjvuSettings(transform: (DjvuSettings) -> DjvuSettings) {
        updateHolder(holder(Keys.DJVU), transform)
    }

    suspend fun updateXpsSettings(transform: (XpsSettings) -> XpsSettings) {
        updateHolder(holder(Keys.XPS), transform)
    }

    suspend fun updateSvgSettings(transform: (SvgSettings) -> SvgSettings) {
        updateHolder(holder(Keys.SVG), transform)
    }

    suspend fun updateAudioSettings(transform: (AudioSettings) -> AudioSettings) {
        updateHolder(holder(Keys.AUDIO), transform)
    }

    suspend fun updateToolbarSettings(transform: (ToolbarSettings) -> ToolbarSettings) {
        updateHolder(holder(Keys.TOOLBAR), transform)
    }

    suspend fun updateSecuritySettings(transform: (SecuritySettings) -> SecuritySettings) {
        updateHolder(holder(Keys.SECURITY), transform)
    }

    suspend fun updateLibrarySettings(transform: (LibrarySettings) -> LibrarySettings) {
        updateHolder(holder(Keys.LIBRARY), transform)
    }

    private companion object {
        const val PERSIST_DEBOUNCE_MS = 150L
    }
}
