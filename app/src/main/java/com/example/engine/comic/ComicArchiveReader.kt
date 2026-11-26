package com.example.engine.comic

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Process
import android.util.Xml
import com.example.engine.common.NaturalOrderComparator
import com.example.engine.common.SevenZipArchives
import com.example.engine.common.SevenZipArchive
import com.example.model.BookFormat
import com.example.model.BookMetadata
import com.example.model.ReaderException
import com.example.model.TocEntry
import com.example.model.Locator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.xmlpull.v1.XmlPullParser
import java.io.ByteArrayInputStream
import java.io.Closeable
import java.util.Locale

data class ComicPageEntry(
    val index: Int,
    val name: String,
    val isSpread: Boolean = false
)

data class ComicInfoMetadata(
    val title: String? = null,
    val series: String? = null,
    val writer: String? = null,
    val publisher: String? = null,
    val genre: String? = null,
    val year: String? = null,
    val summary: String? = null,
    val tags: List<String> = emptyList()
)

class ComicArchiveReader(
    private val context: Context,
    private val uri: Uri,
    private val format: BookFormat
) : Closeable {

    private val ioMutex = Mutex()
    private val prefetchScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var prefetchJob: Job? = null

    private var archive: SevenZipArchive? = null

    private var imageEntries: List<String> = emptyList()
    var comicInfo: ComicInfoMetadata = ComicInfoMetadata()
        private set

    // Sliding 3-page window (prev, current, next) + reusable bitmap pool
    private val pageWindow = LinkedHashMap<Int, Bitmap>(4, 0.75f, false)
    private val recyclePool = ArrayDeque<Bitmap>(3)

    val pageCount: Int get() = imageEntries.size

    suspend fun openIndex(): Pair<BookMetadata, List<TocEntry>> = ioMutex.withLock {
        try {
            val allNames = mutableListOf<String>()
            var comicInfoBytes: ByteArray? = null

            when (format) {
                BookFormat.CBZ, BookFormat.CB7, BookFormat.CBR, BookFormat.CBT -> Unit
                else -> throw ReaderException.UnsupportedFormat("Not a comic format: $format")
            }
            val opened = SevenZipArchives.open(context, uri, context.cacheDir, "comic_")
            archive = opened
            for (entry in opened.entries) {
                if (entry.isDirectory) continue
                if (entry.path.endsWith("ComicInfo.xml", ignoreCase = true)) {
                    comicInfoBytes = opened.read(entry, 512 * 1024)
                } else if (isImageEntry(entry.path)) {
                    allNames.add(entry.path)
                }
            }

            imageEntries = allNames.sortedWith(NaturalOrderComparator)
            if (imageEntries.isEmpty()) {
                throw ReaderException.CorruptArchive("No readable comic pages found in archive")
            }
            comicInfoBytes?.let { comicInfo = parseComicInfo(it) }

            val fallbackTitle = (uri.lastPathSegment ?: "Comic").substringBeforeLast('.')
            val meta = BookMetadata(
                title = comicInfo.title?.takeIf { it.isNotBlank() } ?: fallbackTitle,
                author = comicInfo.writer?.takeIf { it.isNotBlank() } ?: "Unknown Artist",
                series = comicInfo.series.orEmpty(),
                genre = comicInfo.genre.orEmpty(),
                publisher = comicInfo.publisher.orEmpty(),
                year = comicInfo.year.orEmpty(),
                tags = comicInfo.tags,
                description = comicInfo.summary.orEmpty(),
                format = format,
                totalChapters = imageEntries.size,
                totalPages = imageEntries.size
            )
            // Filenames are allowed for comic TOC with thumbnail keys
            val toc = imageEntries.mapIndexed { idx, name ->
                TocEntry(
                    id = "comic_$idx",
                    title = name.substringAfterLast('/'),
                    locator = Locator(
                        progressFraction = if (imageEntries.size <= 1) 0f else idx.toFloat() / (imageEntries.size - 1),
                        entryIndex = idx,
                        pageIndex = idx,
                        chapterTitle = name.substringAfterLast('/')
                    ),
                    thumbnailKey = "comic_thumb|$uri|$idx",
                    estimatedPages = 1
                )
            }
            meta to toc
        } catch (e: ReaderException) {
            throw e
        } catch (e: Throwable) {
            throw ReaderException.CorruptArchive("Failed to open comic archive: ${e.message}", e)
        }
    }

    suspend fun getPageBitmap(index: Int, targetWidth: Int, targetHeight: Int): Bitmap? {
        if (index !in imageEntries.indices) return null
        val cached = ioMutex.withLock { pageWindow[index] }
        if (cached != null && !cached.isRecycled) {
            scheduleWindowPrefetch(index, targetWidth, targetHeight)
            return cached
        }
        val decoded = decodeEntrySampled(index, targetWidth, targetHeight)
        if (decoded != null) {
            ioMutex.withLock {
                pageWindow[index] = decoded
                evictOutsideWindow(index)
            }
            scheduleWindowPrefetch(index, targetWidth, targetHeight)
        }
        return decoded
    }

    fun isSpreadAspectRatio(bitmap: Bitmap): Boolean {
        return bitmap.width > bitmap.height * 1.25f
    }

    suspend fun decodeThumbnail(index: Int, widthPx: Int = 180, heightPx: Int = 270): Bitmap? {
        if (index !in imageEntries.indices) return null
        return decodeEntrySampled(index, widthPx, heightPx, allowPool = false)
    }

    private fun scheduleWindowPrefetch(centerIndex: Int, targetWidth: Int, targetHeight: Int) {
        prefetchJob?.cancel()
        prefetchJob = prefetchScope.launch {
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
            val neighbors = listOf(centerIndex + 1, centerIndex - 1).filter { it in imageEntries.indices }
            for (idx in neighbors) {
                val alreadyDecoded = ioMutex.withLock { pageWindow.containsKey(idx) }
                if (!alreadyDecoded) {
                    val bmp = runCatching { decodeEntrySampled(idx, targetWidth, targetHeight) }.getOrNull()
                    if (bmp != null) {
                        ioMutex.withLock {
                            pageWindow[idx] = bmp
                            evictOutsideWindow(centerIndex)
                        }
                    }
                }
            }
        }
    }

    private fun evictOutsideWindow(centerIndex: Int) {
        val keep = setOf(centerIndex - 1, centerIndex, centerIndex + 1)
        val keysToRemove = pageWindow.keys.filter { it !in keep }
        for (k in keysToRemove) {
            val evicted = pageWindow.remove(k)
            if (evicted != null && !evicted.isRecycled && recyclePool.size < 3) {
                recyclePool.addLast(evicted)
            } else {
                evicted?.recycle()
            }
        }
    }

    private suspend fun decodeEntrySampled(
        index: Int,
        reqWidth: Int,
        reqHeight: Int,
        allowPool: Boolean = true
    ): Bitmap? = ioMutex.withLock {
        val targetName = imageEntries.getOrNull(index) ?: return@withLock null
        val bytes = readSingleEntryBytes(targetName) ?: return@withLock null

        // Pass 1: bounds only
        val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, boundsOpts)
        if (boundsOpts.outWidth <= 0 || boundsOpts.outHeight <= 0) return@withLock null

        val safeW = reqWidth.coerceAtLeast(360)
        val safeH = reqHeight.coerceAtLeast(540)
        // High quality rule: sample size yields image at or above display size, never below
        val sampleSize = computeHighQualitySampleSize(boundsOpts.outWidth, boundsOpts.outHeight, safeW, safeH)

        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inMutable = true
            inPreferredConfig = Bitmap.Config.ARGB_8888
            if (allowPool && sampleSize == 1) {
                val reusable = recyclePool.firstOrNull {
                    it.isMutable && !it.isRecycled && it.width == boundsOpts.outWidth && it.height == boundsOpts.outHeight
                }
                if (reusable != null) {
                    recyclePool.remove(reusable)
                    inBitmap = reusable
                }
            }
        }

        return@withLock runCatching {
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOpts)
        }.getOrElse {
            // Retry without inBitmap if dimensions/config rejected reuse
            decodeOpts.inBitmap = null
            runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOpts) }.getOrNull()
        }
    }

    private fun computeHighQualitySampleSize(srcW: Int, srcH: Int, reqW: Int, reqH: Int): Int {
        var inSampleSize = 1
        while ((srcW / (inSampleSize * 2)) >= reqW && (srcH / (inSampleSize * 2)) >= reqH) {
            inSampleSize *= 2
        }
        return inSampleSize
    }

    private fun readSingleEntryBytes(targetName: String): ByteArray? {
        val opened = archive ?: return null
        val entry = opened.find(targetName) ?: return null
        return runCatching { opened.read(entry, 24 * 1024 * 1024) }.getOrNull()
    }

    private fun isImageEntry(name: String): Boolean {
        val lower = name.lowercase(Locale.ROOT)
        if (lower.startsWith("__macosx") || lower.substringAfterLast('/').startsWith(".")) return false
        return lower.endsWith(".jpg") || lower.endsWith(".jpeg") ||
            lower.endsWith(".png") || lower.endsWith(".webp") ||
            lower.endsWith(".gif") || lower.endsWith(".bmp")
    }

    private fun parseComicInfo(bytes: ByteArray): ComicInfoMetadata {
        return runCatching {
            val parser = Xml.newPullParser()
            parser.setInput(ByteArrayInputStream(bytes), "UTF-8")
            var title: String? = null
            var series: String? = null
            var writer: String? = null
            var publisher: String? = null
            var genre: String? = null
            var year: String? = null
            var summary: String? = null
            var tags = emptyList<String>()
            var currentTag = ""
            var event = parser.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                when (event) {
                    XmlPullParser.START_TAG -> currentTag = parser.name
                    XmlPullParser.TEXT -> {
                        val text = parser.text?.trim().orEmpty()
                        if (text.isNotEmpty()) {
                            when (currentTag) {
                                "Title" -> title = text
                                "Series" -> series = text
                                "Writer" -> writer = text
                                "Publisher" -> publisher = text
                                "Genre" -> genre = text
                                "Year" -> year = text
                                "Summary" -> summary = text
                                "Tags" -> tags = text.split(',').map { it.trim() }.filter { it.isNotEmpty() }
                            }
                        }
                    }
                    XmlPullParser.END_TAG -> currentTag = ""
                }
                event = parser.next()
            }
            ComicInfoMetadata(title, series, writer, publisher, genre, year, summary, tags)
        }.getOrElse { ComicInfoMetadata() }
    }

    override fun close() {
        prefetchJob?.cancel()
        prefetchScope.cancel()
        pageWindow.values.forEach { if (!it.isRecycled) it.recycle() }
        pageWindow.clear()
        recyclePool.forEach { if (!it.isRecycled) it.recycle() }
        recyclePool.clear()
        runCatching { archive?.close() }
        archive = null
    }
}
