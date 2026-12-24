package krazy.books.crengine

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import kotlin.math.roundToInt

data class CrengineDocumentInfo(
    val title: String,
    val author: String,
    val series: String,
    val language: String,
    val description: String,
    val pageCount: Int,
    val tocTitles: Array<String>,
    val tocPages: IntArray,
    val tocLevels: IntArray
)

data class RenderedCrenginePage(
    val bitmap: Bitmap,
    val pageIndex: Int,
    val totalPages: Int
)

class CrengineDocument(
    private val context: Context,
    private val uri: Uri,
    private val extension: String
) : Closeable {

    private val lock = Any()
    private var handle: Long = CrengineNative.nativeCreate()
    private var sourceFile: File? = null
    private var lastConfigKey: String? = null

    var pageCount: Int = 1
        private set
    var currentPage: Int = 0
        private set
    val extractedImages: List<String> = emptyList()

    fun open(): CrengineDocumentInfo = synchronized(lock) {
        if (handle == 0L) handle = CrengineNative.nativeCreate()
        val local = resolveLocalFile()
        sourceFile = local
        val cacheDir = File(context.cacheDir, "crengine-cache").apply { mkdirs() }
        CrengineNative.nativeOpen(handle, local.absolutePath, cacheDir.absolutePath)
        val rawMeta = CrengineNative.nativeGetMetadata(handle)
        val title = rawMeta.getOrNull(0).orEmpty().ifBlank {
            local.nameWithoutExtension.ifBlank { "Book" }
        }
        val author = rawMeta.getOrNull(1).orEmpty().ifBlank { "Unknown Author" }
        val series = rawMeta.getOrNull(2).orEmpty()
        val language = rawMeta.getOrNull(3).orEmpty()
        val description = rawMeta.getOrNull(4).orEmpty()

        pageCount = CrengineNative.nativePageCount(handle).coerceAtLeast(1)
        currentPage = CrengineNative.nativeCurrentPage(handle).coerceIn(0, pageCount - 1)
        lastConfigKey = null
        CrengineDocumentInfo(
            title = title,
            author = author,
            series = series,
            language = language,
            description = description,
            pageCount = pageCount,
            tocTitles = CrengineNative.nativeGetTocTitles(handle),
            tocPages = CrengineNative.nativeGetTocPages(handle),
            tocLevels = CrengineNative.nativeGetTocLevels(handle)
        )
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
        val input = context.contentResolver.openInputStream(uri)
            ?: throw IllegalStateException("Cannot open book URI")
        input.use { source ->
            FileOutputStream(out).use { target -> source.copyTo(target, 64 * 1024) }
        }
        return out
    }

    fun renderPage(
        page: Int,
        width: Int,
        height: Int,
        fontSizePx: Int,
        lineHeightPct: Int,
        marginLeft: Int,
        marginRight: Int,
        marginTop: Int,
        marginBottom: Int,
        fontFace: String,
        textColor: Int,
        backgroundColor: Int,
        css: String,
        viewMode: Int,
        hyphenation: Boolean
    ): RenderedCrenginePage? = synchronized(lock) {
        if (handle == 0L || width <= 0 || height <= 0) return null
        val desiredPage = page.coerceIn(0, (pageCount - 1).coerceAtLeast(0))
        val key = listOf(
            width, height, fontSizePx, lineHeightPct,
            marginLeft, marginRight, marginTop, marginBottom,
            fontFace, textColor, backgroundColor, css, viewMode, hyphenation
        ).joinToString("|")

        if (key != lastConfigKey) {
            val oldTotal = pageCount.coerceAtLeast(1)
            val ratio = if (oldTotal > 1) desiredPage.toFloat() / (oldTotal - 1) else 0f
            CrengineNative.nativeConfigure(
                handle,
                width,
                height,
                fontSizePx,
                lineHeightPct,
                marginLeft,
                marginRight,
                marginTop,
                marginBottom,
                fontFace,
                textColor,
                backgroundColor,
                css,
                viewMode,
                hyphenation
            )
            pageCount = CrengineNative.nativePageCount(handle).coerceAtLeast(1)
            val restored = if (pageCount > 1) {
                (ratio * (pageCount - 1)).roundToInt().coerceIn(0, pageCount - 1)
            } else {
                0
            }
            CrengineNative.nativeGoToPage(handle, restored)
            currentPage = CrengineNative.nativeCurrentPage(handle).coerceIn(0, pageCount - 1)
            lastConfigKey = key
        } else if (currentPage != desiredPage) {
            CrengineNative.nativeGoToPage(handle, desiredPage)
            currentPage = CrengineNative.nativeCurrentPage(handle).coerceIn(0, pageCount - 1)
        }

        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val ok = CrengineNative.nativeRender(handle, bitmap)
        if (!ok) {
            bitmap.recycle()
            null
        } else {
            RenderedCrenginePage(bitmap, currentPage, pageCount)
        }
    }

    fun goToPage(page: Int): Boolean = synchronized(lock) {
        if (handle == 0L) return false
        val target = page.coerceIn(0, (pageCount - 1).coerceAtLeast(0))
        val ok = CrengineNative.nativeGoToPage(handle, target)
        currentPage = CrengineNative.nativeCurrentPage(handle).coerceIn(0, (pageCount - 1).coerceAtLeast(0))
        ok
    }

    fun refreshPageCount(): Int = synchronized(lock) {
        if (handle == 0L) return 1
        pageCount = CrengineNative.nativePageCount(handle).coerceAtLeast(1)
        currentPage = currentPage.coerceIn(0, pageCount - 1)
        pageCount
    }

    fun currentPageText(): String = synchronized(lock) {
        if (handle == 0L) "" else CrengineNative.nativeGetPageText(handle).orEmpty()
    }

    fun getPageText(page: Int): String = synchronized(lock) {
        if (handle == 0L) return ""
        val target = page.coerceIn(0, (pageCount - 1).coerceAtLeast(0))
        CrengineNative.nativeGoToPage(handle, target)
        currentPage = CrengineNative.nativeCurrentPage(handle).coerceIn(0, (pageCount - 1).coerceAtLeast(0))
        CrengineNative.nativeGetPageText(handle).orEmpty()
    }

    fun linkAt(x: Int, y: Int): String = synchronized(lock) {
        if (handle == 0L) "" else CrengineNative.nativeGetLink(handle, x, y).orEmpty()
    }

    fun followLink(href: String): Boolean = synchronized(lock) {
        if (handle == 0L || href.isBlank()) return false
        val ok = CrengineNative.nativeFollowLink(handle, href)
        pageCount = CrengineNative.nativePageCount(handle).coerceAtLeast(1)
        currentPage = CrengineNative.nativeCurrentPage(handle).coerceIn(0, (pageCount - 1).coerceAtLeast(0))
        ok
    }

    override fun close() {
        synchronized(lock) {
            if (handle != 0L) {
                CrengineNative.nativeDestroy(handle)
                handle = 0L
            }
            lastConfigKey = null
        }
    }
}
