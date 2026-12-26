package krazy.books.crengine

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException

data class CrengineDocumentInfo(
    val title: String,
    val author: String,
    val series: String,
    val language: String,
    val description: String,
    val pageCount: Int = 0,
    val tocTitles: List<String> = emptyList(),
    val tocPages: List<Int> = emptyList(),
    val tocLevels: List<Int> = emptyList()
)

data class CrengineTocInfo(
    val titles: Array<String>,
    val pages: IntArray,
    val levels: IntArray
)

data class RenderedCrenginePage(
    val bitmap: Bitmap,
    val pageIndex: Int,
    val totalPages: Int
)

/**
 * Owns one LVDocView on a dedicated engine thread, matching LxReader's BackgroundThread
 * confinement: open, settings, resize, cache updates, rendering, navigation, and close
 * never run concurrently and never run on the UI thread.
 */
class CrengineDocument(
    private val context: Context,
    private val uri: Uri,
    private val extension: String
) : Closeable {

    private val engineExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "krazy-crengine").apply { isDaemon = true }
    }
    private val lifecycleLock = Any()
    @Volatile
    private var closed = false

    @Volatile
    private var handle: Long = 0L
    private var lastLayoutKey: CrengineLayoutKey? = null
    private var lastBackgroundImagePath: String? = null
    private var backgroundImageInitialized = false
    private val registeredFonts = mutableSetOf<String>()

    /** Reusable render bitmap to avoid reallocation on every page turn. */
    private var renderBitmap: Bitmap? = null
    private var renderBitmapWidth: Int = 0
    private var renderBitmapHeight: Int = 0

    @Volatile
    var pageCount: Int = 0
        private set
    @Volatile
    var currentPage: Int = 0
        private set
    @Volatile
    var layoutVersion: Int = 0
        private set

    /** Native handle exposed for CREngine memory manager tracking. */
    val nativeHandle: Long
        get() = handle

    private fun <T> onEngine(onClosed: () -> T, block: () -> T): T {
        val future = synchronized(lifecycleLock) {
            if (closed) return onClosed()
            try {
                engineExecutor.submit(Callable { block() })
            } catch (e: RejectedExecutionException) {
                if (closed) return onClosed()
                throw e
            }
        }
        return try {
            future.get()
        } catch (e: ExecutionException) {
            val cause = e.cause ?: e
            CrengineLog.error("CrengineDocument", "Engine task failed uri=$uri", cause)
            throw cause
        }
    }

    private fun ensureCreated(): Long {
        if (handle == 0L) {
            CrengineLog.ensureNativeLogConfigured()
            CrengineLog.info("CrengineDocument", "Creating native document uri=$uri")
            handle = CrengineNative.nativeCreate()
        }
        return handle
    }

    fun open(): CrengineDocumentInfo = onEngine(
        onClosed = { throw IllegalStateException("CREngine document is closed: $uri") }
    ) {
        CrengineLog.info("CrengineDocument", "Opening uri=$uri extension=$extension")
        if (handle != 0L) {
            CrengineNative.nativeDestroy(handle)
            handle = 0L
        }
        val nativeHandle = ensureCreated()
        val local = resolveLocalFile()
        val cacheDir = File(context.cacheDir, "crengine-cache").apply { mkdirs() }
        CrengineLog.info("CrengineDocument", "Loading local file=${local.absolutePath} size=${local.length()}")
        CrengineNative.nativeOpen(nativeHandle, local.absolutePath, cacheDir.absolutePath)
        val rawMeta = CrengineNative.nativeGetMetadata(nativeHandle)
        val title = rawMeta.getOrNull(0).orEmpty().ifBlank {
            local.nameWithoutExtension.ifBlank { "Book" }
        }
        val author = rawMeta.getOrNull(1).orEmpty().ifBlank { "Unknown Author" }
        val series = rawMeta.getOrNull(2).orEmpty()
        val language = rawMeta.getOrNull(3).orEmpty()
        val description = rawMeta.getOrNull(4).orEmpty()
        pageCount = 0
        currentPage = 0
        lastLayoutKey = null
        lastBackgroundImagePath = null
        backgroundImageInitialized = false
        val tocTitles = CrengineNative.nativeGetTocTitles(nativeHandle).toList()
        val tocPages = CrengineNative.nativeGetTocPages(nativeHandle).toList()
        val tocLevels = CrengineNative.nativeGetTocLevels(nativeHandle).toList()
        pageCount = 0
        currentPage = 0
        CrengineLog.info(
            "CrengineDocument",
            "Opened handle=$nativeHandle title=\"$title\" author=\"$author\" pages=pending-layout"
        )
        CrengineDocumentInfo(
            title = title,
            author = author,
            series = series,
            language = language,
            description = description,
            pageCount = pageCount,
            tocTitles = tocTitles,
            tocPages = tocPages,
            tocLevels = tocLevels
        )
    }

    fun applyLayout(
        key: CrengineLayoutKey,
        onPaginationLayoutStarted: () -> Unit = {}
    ): Int = onEngine(
        onClosed = { pageCount.coerceAtLeast(1) }
    ) {
        val nativeHandle = ensureCreated()
        if (lastLayoutKey == key && pageCount > 0) return@onEngine pageCount
        val oldPage = currentPage
        val oldTotal = pageCount
        val previousLayout = lastLayoutKey
        val paginationChanged = previousLayout == null ||
            !previousLayout.hasSamePaginationAs(key) || pageCount <= 0
        if (paginationChanged) onPaginationLayoutStarted()
        if (paginationChanged) {
            CrengineNative.nativeApplySettings(
                nativeHandle,
                key.fontSizePx,
                key.lineHeightPct,
                key.marginLeft,
                key.marginRight,
                key.marginTop,
                key.marginBottom,
                key.fontFace,
                key.textColor,
                key.backgroundColor,
                key.viewMode,
                key.hyphenation,
                key.visiblePageCount
            )
            CrengineNative.nativeResize(nativeHandle, key.width, key.height)
        } else {
            CrengineNative.nativeSetColors(nativeHandle, key.textColor, key.backgroundColor)
        }
        if (lastLayoutKey?.css != key.css) CrengineNative.nativeSetStyleSheet(nativeHandle, key.css)
        val cacheResult = if (paginationChanged) {
            CrengineCachePolicy.run(
                updateCache = { timeoutMs ->
                    CrengineNative.nativeUpdateCache(nativeHandle, timeoutMs)
                }
            )
        } else {
            CrengineCacheResult.DONE
        }
        lastLayoutKey = if (cacheResult == CrengineCacheResult.ERROR) null else key
        pageCount = if (paginationChanged && cacheResult != CrengineCacheResult.ERROR) {
            CrengineNative.nativePageCount(nativeHandle).coerceAtLeast(1)
        } else {
            oldTotal.coerceAtLeast(1)
        }
        if (cacheResult == CrengineCacheResult.ERROR) {
            CrengineLog.error(
                "CrengineDocument",
                "Layout cache failed handle=$nativeHandle size=${key.width}x${key.height} font=${key.fontSizePx}px"
            )
            currentPage = CrengineNative.nativeCurrentPage(nativeHandle)
                .coerceIn(0, pageCount - 1)
            return@onEngine pageCount
        }
        if (paginationChanged) layoutVersion += 1
        CrengineLog.info(
            "CrengineDocument",
            "Layout applied handle=$nativeHandle pages=$pageCount size=${key.width}x${key.height} font=${key.fontSizePx}px mode=${key.viewMode}"
        )
        if (paginationChanged && oldTotal > 0) {
            val desired = CrengineReadingMath.restorePage(oldPage, oldTotal, pageCount)
            CrengineNative.nativeGoToPage(nativeHandle, desired)
        }
        currentPage = CrengineNative.nativeCurrentPage(nativeHandle).coerceIn(0, pageCount - 1)
        pageCount
    }

    fun registerFont(path: String): Boolean = onEngine(onClosed = { false }) {
        if (path.isBlank()) return@onEngine false
        if (path in registeredFonts) return@onEngine true
        CrengineLog.ensureNativeLogConfigured()
        val registered = CrengineNative.nativeRegisterFont(path)
        if (registered) registeredFonts += path
        else CrengineLog.warn("CrengineDocument", "Failed to register font path=$path")
        registered
    }

    fun setBackgroundImage(path: String?) = onEngine(onClosed = {}) {
        if (handle == 0L) return@onEngine
        val normalizedPath = path?.takeIf { it.isNotBlank() }
        if (backgroundImageInitialized && normalizedPath == lastBackgroundImagePath) return@onEngine
        CrengineNative.nativeSetBackgroundImage(handle, normalizedPath)
        lastBackgroundImagePath = normalizedPath
        backgroundImageInitialized = true
    }

    fun readToc(): CrengineTocInfo = onEngine(
        onClosed = { CrengineTocInfo(emptyArray(), intArrayOf(), intArrayOf()) }
    ) {
        val nativeHandle = ensureCreated()
        CrengineTocInfo(
            titles = CrengineNative.nativeGetTocTitles(nativeHandle),
            pages = CrengineNative.nativeGetTocPages(nativeHandle),
            levels = CrengineNative.nativeGetTocLevels(nativeHandle)
        )
    }

    fun renderCurrentPage(width: Int, height: Int): Bitmap? = onEngine(onClosed = { null }) {
        if (handle == 0L || width <= 0 || height <= 0 || pageCount <= 0) return@onEngine null
        // Reuse pooled bitmap when size matches to avoid reallocation on every page turn.
        val bitmap = renderBitmap?.takeIf { !it.isRecycled && renderBitmapWidth == width && renderBitmapHeight == height } ?: run {
            renderBitmap?.recycle()
            val newBmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            renderBitmap = newBmp
            renderBitmapWidth = width
            renderBitmapHeight = height
            newBmp
        }
        val ok = CrengineNative.nativeRender(handle, bitmap)
        if (!ok) {
            CrengineLog.error(
                "CrengineDocument",
                "Render failed handle=$handle page=$currentPage total=$pageCount size=${width}x${height}"
            )
            null
        } else {
            bitmap
        }
    }

    fun goToPage(page: Int): Boolean = onEngine(onClosed = { false }) {
        if (handle == 0L || pageCount <= 0) return@onEngine false
        val target = page.coerceIn(0, pageCount - 1)
        val ok = CrengineNative.nativeGoToPage(handle, target)
        currentPage = CrengineNative.nativeCurrentPage(handle).coerceIn(0, pageCount - 1)
        ok
    }

    fun currentPageText(): String = onEngine(onClosed = { "" }) {
        if (handle == 0L) "" else CrengineNative.nativeGetPageText(handle).orEmpty()
    }

    fun getPageText(page: Int): String = onEngine(onClosed = { "" }) {
        if (handle == 0L || pageCount <= 0) return@onEngine ""
        val target = page.coerceIn(0, pageCount - 1)
        CrengineNative.nativeGoToPage(handle, target)
        currentPage = CrengineNative.nativeCurrentPage(handle).coerceIn(0, pageCount - 1)
        CrengineNative.nativeGetPageText(handle).orEmpty()
    }

    fun linkAt(x: Int, y: Int): String = onEngine(onClosed = { "" }) {
        if (handle == 0L) "" else CrengineNative.nativeGetLink(handle, x, y).orEmpty()
    }

    fun followLink(href: String): Boolean = onEngine(onClosed = { false }) {
        if (handle == 0L || href.isBlank()) return@onEngine false
        val ok = CrengineNative.nativeFollowLink(handle, href)
        pageCount = CrengineNative.nativePageCount(handle).coerceAtLeast(1)
        currentPage = CrengineNative.nativeCurrentPage(handle).coerceIn(0, pageCount - 1)
        if (!ok) {
            CrengineLog.warn("CrengineDocument", "Follow link failed handle=$handle href=$href")
        }
        ok
    }

    /** Clear the native page-image cache on the engine thread without blocking the caller. */
    fun clearImageCacheAsync() {
        synchronized(lifecycleLock) {
            if (closed) return
            engineExecutor.execute {
                runCatching {
                    if (handle != 0L) CrengineNative.nativeClearImageCache(handle)
                }.onFailure { failure ->
                    CrengineLog.error("CrengineDocument", "Image cache clear failed uri=$uri", failure)
                }
            }
        }
    }

    private fun resolveLocalFile(): File {
        val scheme = uri.scheme?.lowercase()
        if (scheme == null || scheme == "file") {
            val path = uri.path ?: throw IllegalStateException("Book path is empty")
            val file = File(path)
            if (!file.exists()) throw IllegalStateException("Book file does not exist: $path")
            return file
        }
        val ext = extension.ifBlank { "bin" }
        val name = "book-${uri.toString().hashCode().toUInt().toString(16)}.$ext"
        val out = File(File(context.cacheDir, "crengine-books").apply { mkdirs() }, name)
        if (out.exists() && out.length() > 0L) return out
        CrengineLog.info("CrengineDocument", "Copying content uri=$uri to local cache")
        val input = context.contentResolver.openInputStream(uri)
            ?: throw IllegalStateException("Cannot open book URI")
        input.use { source ->
            FileOutputStream(out).use { target -> source.copyTo(target, 64 * 1024) }
        }
        return out
    }

    override fun close() {
        val closeTask = synchronized(lifecycleLock) {
            if (closed) return
            closed = true
            val task = engineExecutor.submit(Callable {
                if (handle != 0L) {
                    CrengineLog.info("CrengineDocument", "Closing handle=$handle uri=$uri")
                    CrengineNative.nativeDestroy(handle)
                    handle = 0L
                }
            })
            engineExecutor.shutdown()
            task
        }
        runCatching { closeTask.get() }.onFailure { failure ->
            CrengineLog.error("CrengineDocument", "Close failed uri=$uri", failure)
        }
        renderBitmap?.let { bmp ->
            if (!bmp.isRecycled) bmp.recycle()
        }
        renderBitmap = null
        renderBitmapWidth = 0
        renderBitmapHeight = 0
    }
}
