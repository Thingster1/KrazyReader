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
import krazy.books.reader.model.RflSettings
import krazy.books.reader.model.SecuritySettings
import krazy.books.reader.model.SvgSettings
import krazy.books.reader.model.ToolbarSettings
import krazy.books.reader.model.XpsSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

private val Context.krazyDataStore: DataStore<Preferences> by preferencesDataStore(name = "krazy_settings")

class SettingsRepository(private val context: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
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
    }

    private inline fun <reified T> observePref(
        key: Preferences.Key<String>,
        crossinline defaultProvider: () -> T
    ): StateFlow<T> {
        return context.krazyDataStore.data
            .map { prefs ->
                val raw = prefs[key]
                if (raw.isNullOrBlank()) defaultProvider()
                else runCatching { json.decodeFromString<T>(raw) }.getOrElse { defaultProvider() }
            }
            .stateIn(scope, SharingStarted.Eagerly, defaultProvider())
    }

    val comicSettings: StateFlow<ComicSettings> = observePref(Keys.COMIC) { ComicSettings() }
    val rflSettings: StateFlow<RflSettings> = observePref(Keys.RFL) { RflSettings() }
    val animationSettings: StateFlow<AnimationSettings> = observePref(Keys.ANIMATION) { AnimationSettings() }
    val pdfSettings: StateFlow<PdfSettings> = observePref(Keys.PDF) { PdfSettings() }
    val djvuSettings: StateFlow<DjvuSettings> = observePref(Keys.DJVU) { DjvuSettings() }
    val xpsSettings: StateFlow<XpsSettings> = observePref(Keys.XPS) { XpsSettings() }
    val svgSettings: StateFlow<SvgSettings> = observePref(Keys.SVG) { SvgSettings() }
    val audioSettings: StateFlow<AudioSettings> = observePref(Keys.AUDIO) { AudioSettings() }
    val toolbarSettings: StateFlow<ToolbarSettings> = observePref(Keys.TOOLBAR) { ToolbarSettings() }
    val securitySettings: StateFlow<SecuritySettings> = observePref(Keys.SECURITY) { SecuritySettings() }
    val librarySettings: StateFlow<LibrarySettings> = observePref(Keys.LIBRARY) { LibrarySettings() }

    suspend fun updateComicSettings(transform: (ComicSettings) -> ComicSettings) {
        updatePref(Keys.COMIC, { ComicSettings() }, transform)
    }

    suspend fun updateRflSettings(transform: (RflSettings) -> RflSettings) {
        updatePref(Keys.RFL, { RflSettings() }, transform)
    }

    suspend fun updateAnimationSettings(transform: (AnimationSettings) -> AnimationSettings) {
        updatePref(Keys.ANIMATION, { AnimationSettings() }, transform)
    }

    suspend fun updatePdfSettings(transform: (PdfSettings) -> PdfSettings) {
        updatePref(Keys.PDF, { PdfSettings() }, transform)
    }

    suspend fun updateDjvuSettings(transform: (DjvuSettings) -> DjvuSettings) {
        updatePref(Keys.DJVU, { DjvuSettings() }, transform)
    }

    suspend fun updateXpsSettings(transform: (XpsSettings) -> XpsSettings) {
        updatePref(Keys.XPS, { XpsSettings() }, transform)
    }

    suspend fun updateSvgSettings(transform: (SvgSettings) -> SvgSettings) {
        updatePref(Keys.SVG, { SvgSettings() }, transform)
    }

    suspend fun updateAudioSettings(transform: (AudioSettings) -> AudioSettings) {
        updatePref(Keys.AUDIO, { AudioSettings() }, transform)
    }

    suspend fun updateToolbarSettings(transform: (ToolbarSettings) -> ToolbarSettings) {
        updatePref(Keys.TOOLBAR, { ToolbarSettings() }, transform)
    }

    suspend fun updateSecuritySettings(transform: (SecuritySettings) -> SecuritySettings) {
        updatePref(Keys.SECURITY, { SecuritySettings() }, transform)
    }

    suspend fun updateLibrarySettings(transform: (LibrarySettings) -> LibrarySettings) {
        updatePref(Keys.LIBRARY, { LibrarySettings() }, transform)
    }

    private suspend inline fun <reified T> updatePref(
        key: Preferences.Key<String>,
        crossinline defaultProvider: () -> T,
        crossinline transform: (T) -> T
    ) {
        context.krazyDataStore.edit { prefs ->
            val current = prefs[key]?.let { raw ->
                runCatching { json.decodeFromString<T>(raw) }.getOrNull()
            } ?: defaultProvider()
            prefs[key] = json.encodeToString(transform(current))
        }
    }
}
