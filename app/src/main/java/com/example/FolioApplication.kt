package com.example

import android.app.Application
import android.content.ComponentCallbacks2
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import coil.memory.MemoryCache
import com.example.data.coil.BookCoverFetcher
import com.example.data.db.FolioDatabase
import com.example.data.preferences.SettingsRepository
import com.example.data.scanner.LibraryScanner
import com.example.engine.common.SevenZipArchives
import com.example.engine.fxl.PdfToEpubConverter
import com.example.services.dictionary.DictionaryEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class FolioApplication : Application(), ImageLoaderFactory {

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val database: FolioDatabase by lazy { FolioDatabase.getInstance(this) }
    val settingsRepository: SettingsRepository by lazy { SettingsRepository(this) }
    val dictionaryEngine: DictionaryEngine by lazy { DictionaryEngine(this) }
    val libraryScanner: LibraryScanner by lazy {
        LibraryScanner(this, database.bookDao(), database.folderWatcherDao())
    }

    @Volatile
    var isSessionUnlocked: Boolean = false

    override fun onCreate() {
        super.onCreate()
        // Crash recovery cleanup for orphaned PDF reflow temporary EPUBs
        appScope.launch {
            runCatching { SevenZipArchives.ensureInitialized() }
            PdfToEpubConverter.cleanupCrashOrphans(database.folderWatcherDao())
        }
    }

    override fun newImageLoader(): ImageLoader {
        return ImageLoader.Builder(this)
            .components {
                add(BookCoverFetcher.BookCoverKeyer())
                add(BookCoverFetcher.Factory(this@FolioApplication))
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
