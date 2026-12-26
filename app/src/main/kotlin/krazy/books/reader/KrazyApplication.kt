package krazy.books.reader

import android.app.Application
import android.content.ComponentCallbacks2
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import coil.memory.MemoryCache
import krazy.books.crengine.CrengineFonts
import krazy.books.reader.data.coil.BookCoverFetcher
import krazy.books.reader.data.db.KrazyDatabase
import krazy.books.reader.data.preferences.SettingsRepository
import krazy.books.reader.data.scanner.LibraryScanner
import krazy.books.reader.engine.common.SevenZipArchives
import krazy.books.reader.engine.fxl.PdfToEpubConverter
import krazy.books.reader.services.crash.CrashReporter
import krazy.books.reader.services.dictionary.DictionaryEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class KrazyApplication : Application(), ImageLoaderFactory {

    companion object {
        @Volatile
        var instance: KrazyApplication? = null
    }

    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val database: KrazyDatabase by lazy { KrazyDatabase.getInstance(this) }
    val settingsRepository: SettingsRepository by lazy { SettingsRepository(this) }
    val dictionaryEngine: DictionaryEngine by lazy { DictionaryEngine(this) }
    val libraryScanner: LibraryScanner by lazy {
        LibraryScanner(this, database.bookDao(), database.folderWatcherDao())
    }

    @Volatile
    var isSessionUnlocked: Boolean = false

    override fun onCreate() {
        super.onCreate()
        instance = this
        CrashReporter.install(this)
        CrashReporter.setProcessStateSummary(this, "app", null, "startup")
        // Register CREngine fonts synchronously before any document can be opened.
        runCatching {
            CrengineFonts.ensureFontsInstalled(this, settingsRepository.rflSettings.value.fontsFolderPath)
        }
        appScope.launch {
            runCatching { CrashReporter.captureHistoricalProcessExits(this@KrazyApplication) }
            runCatching { SevenZipArchives.ensureInitialized() }
            // Touch dictionaryEngine after 7-Zip init so any BZ2 dictionary
            // restored at startup has native archive support ready.
            dictionaryEngine
            PdfToEpubConverter.cleanupCrashOrphans(database.folderWatcherDao())
        }
    }

    override fun newImageLoader(): ImageLoader {
        return ImageLoader.Builder(this)
            .components {
                add(BookCoverFetcher.BookCoverKeyer())
                add(BookCoverFetcher.Factory(this@KrazyApplication))
            }
            .memoryCache {
                MemoryCache.Builder(this)
                    .maxSizePercent(0.20)
                    .build()
            }
            .diskCache {
                DiskCache.Builder()
                    .directory(cacheDir.resolve("coil_cover_disk_cache"))
                    .maxSizeBytes(48L * 1024 * 1024)
                    .build()
            }
            .crossfade(true)
            .build()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE) {
            runCatching {
                coil.Coil.imageLoader(this).memoryCache?.clear()
            }
        }
    }
}
