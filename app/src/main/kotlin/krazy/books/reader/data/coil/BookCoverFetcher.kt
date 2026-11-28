package krazy.books.reader.data.coil

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.RectF
import android.net.Uri
import android.os.ParcelFileDescriptor
import coil.ImageLoader
import coil.decode.DataSource
import coil.fetch.DrawableResult
import coil.fetch.FetchResult
import coil.fetch.Fetcher
import coil.key.Keyer
import coil.request.Options
import com.artifex.mupdf.fitz.Document
import com.artifex.mupdf.fitz.android.AndroidDrawDevice
import com.caverock.androidsvg.SVG
import com.github.axet.djvulibre.DjvuLibre
import krazy.books.reader.engine.common.BoundedStreams
import krazy.books.reader.engine.common.NaturalOrderComparator
import krazy.books.reader.engine.common.SevenZipArchives
import krazy.books.reader.engine.reflowable.MobiParser
import krazy.books.reader.model.BookFormat
import org.jsoup.Jsoup
import org.jsoup.parser.Parser
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest

data class BookCoverRequest(
    val uriString: String,
    val format: BookFormat,
    val cacheKey: String
)

/**
 * Custom Coil disk-backed Fetcher extracting downsampled 2:3 (240x360) book covers from
 * EPUB, MOBI, Comic archives (CBZ/CBR/CBT/CB7), FB2, PDF, XPS, DJVU, and SVG.
 */
class BookCoverFetcher(
    private val context: Context,
    private val data: BookCoverRequest,
    private val options: Options
) : Fetcher {

    override suspend fun fetch(): FetchResult? {
        val cacheDir = File(context.cacheDir, "cover_cache").apply { mkdirs() }
        val hashed = sha256(data.cacheKey.ifBlank { data.uriString })
        val cachedFile = File(cacheDir, "$hashed.jpg")

        if (cachedFile.exists() && cachedFile.length() > 100) {
            val bmp = BitmapFactory.decodeFile(cachedFile.absolutePath)
            if (bmp != null) {
                return DrawableResult(
                    drawable = android.graphics.drawable.BitmapDrawable(context.resources, bmp),
                    isSampled = true,
                    dataSource = DataSource.DISK
                )
            }
        }

        val uri = runCatching { Uri.parse(data.uriString) }.getOrNull() ?: return null
        val extracted = runCatching { extractDownsampledCover(uri, data.format) }.getOrNull() ?: return null

        runCatching {
            FileOutputStream(cachedFile).use { out ->
                extracted.compress(Bitmap.CompressFormat.JPEG, 82, out)
            }
        }

        return DrawableResult(
            drawable = android.graphics.drawable.BitmapDrawable(context.resources, extracted),
            isSampled = true,
            dataSource = DataSource.DISK
        )
    }

    private fun extractDownsampledCover(uri: Uri, format: BookFormat): Bitmap? {
        val resolver = context.contentResolver
        val targetW = 240
        val targetH = 360
        return when (format) {
            BookFormat.MOBI -> {
                val res = MobiParser.extractMetadataOnly(resolver, uri, "cover", context.cacheDir)
                res.coverBytes?.let { decodeSampledBytes(it, targetW, targetH) }
            }
            BookFormat.PDF, BookFormat.XPS -> {
                var ownedTemp: File? = null
                var doc: Document? = null
                var page: com.artifex.mupdf.fitz.Page? = null
                try {
                    val file = if (uri.scheme == "file" && !uri.path.isNullOrBlank()) {
                        File(uri.path!!)
                    } else {
                        BoundedStreams.spoolToTempFileIfNeeded(resolver, uri, context.cacheDir, "cover_fitz_")
                            .also { ownedTemp = it }
                    }
                    doc = Document.openDocument(file.absolutePath)
                    if (doc.countPages() <= 0) return null
                    page = doc.loadPage(0)
                    AndroidDrawDevice.drawPageFitWidth(page, targetW)
                } finally {
                    runCatching { page?.destroy() }
                    runCatching { doc?.destroy() }
                    runCatching { ownedTemp?.delete() }
                }
            }
            BookFormat.DJVU -> {
                var pfd: ParcelFileDescriptor? = null
                var djvu: DjvuLibre? = null
                var ownedTemp: File? = null
                try {
                    pfd = if (uri.scheme == "file" && !uri.path.isNullOrBlank()) {
                        ParcelFileDescriptor.open(File(uri.path!!), ParcelFileDescriptor.MODE_READ_ONLY)
                    } else {
                        resolver.openFileDescriptor(uri, "r") ?: run {
                            val temp = BoundedStreams.spoolToTempFileIfNeeded(resolver, uri, context.cacheDir, "cover_djvu_")
                            ownedTemp = temp
                            ParcelFileDescriptor.open(temp, ParcelFileDescriptor.MODE_READ_ONLY)
                        }
                    }
                    djvu = DjvuLibre(pfd!!.fileDescriptor)
                    if (djvu.pagesCount <= 0) return null
                    val bmp = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
                    bmp.eraseColor(Color.WHITE)
                    djvu.renderPage(bmp, 0, 0, 0, targetW, targetH, 0, 0, targetW, targetH)
                    bmp
                } finally {
                    runCatching { djvu?.close() }
                    runCatching { pfd?.close() }
                    runCatching { ownedTemp?.delete() }
                }
            }
            BookFormat.SVG -> {
                resolver.openInputStream(uri)?.use { stream ->
                    val svg = SVG.getFromInputStream(stream)
                    val bmp = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
                    val canvas = Canvas(bmp)
                    canvas.drawColor(Color.WHITE)
                    svg.renderToCanvas(canvas, RectF(0f, 0f, targetW.toFloat(), targetH.toFloat()))
                    bmp
                }
            }
            BookFormat.CBZ, BookFormat.CBR, BookFormat.CBT, BookFormat.CB7, BookFormat.EPUB -> {
                SevenZipArchives.open(context, uri, context.cacheDir, "cover_").use { zf ->
                    val images = zf.entries.filter { !it.isDirectory && isImg(it.path) }
                    val cover = if (format == BookFormat.EPUB) {
                        images.firstOrNull { it.path.contains("cover", ignoreCase = true) }
                            ?: images.firstOrNull()
                    } else {
                        images.sortedWith(compareBy(NaturalOrderComparator) { it.path }).firstOrNull()
                    } ?: return@use null
                    zf.read(cover, 24 * 1024 * 1024).let { decodeSampledBytes(it, targetW, targetH) }
                }
            }
            BookFormat.FB2 -> {
                resolver.openInputStream(uri)?.use { stream ->
                    val raw = BoundedStreams.readBoundedBytes(stream, 8 * 1024 * 1024).toString(Charsets.UTF_8)
                    val doc = Jsoup.parse(raw, "", Parser.xmlParser())
                    val coverHref = doc.selectFirst("description coverpage image")
                        ?.attributes()
                        ?.firstOrNull { it.key.endsWith("href", ignoreCase = true) }
                        ?.value?.trimStart('#')
                    val binaryEl = coverHref?.let { id -> doc.selectFirst("binary[id=$id]") }
                        ?: doc.selectFirst("binary")
                    val b64 = binaryEl?.text()?.trim()
                    if (!b64.isNullOrBlank()) {
                        val bytes = android.util.Base64.decode(b64, android.util.Base64.DEFAULT)
                        return@use decodeSampledBytes(bytes, targetW, targetH)
                    }
                    null
                }
            }
            else -> null
        }
    }

    private fun decodeSampledBytes(bytes: ByteArray, reqW: Int, reqH: Int): Bitmap? {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        if (opts.outWidth <= 0 || opts.outHeight <= 0) return null
        var sample = 1
        while (opts.outWidth / (sample * 2) >= reqW && opts.outHeight / (sample * 2) >= reqH) {
            sample *= 2
        }
        val decOpts = BitmapFactory.Options().apply { inSampleSize = sample }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decOpts)
    }

    private fun isImg(name: String): Boolean {
        val l = name.lowercase()
        return l.endsWith(".jpg") || l.endsWith(".jpeg") || l.endsWith(".png") || l.endsWith(".webp")
    }

    private fun sha256(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray())
        return digest.joinToString("") { "%02x".format(it) }
    }

    class Factory(private val context: Context) : Fetcher.Factory<BookCoverRequest> {
        override fun create(data: BookCoverRequest, options: Options, imageLoader: ImageLoader): Fetcher {
            return BookCoverFetcher(context.applicationContext, data, options)
        }
    }

    class BookCoverKeyer : Keyer<BookCoverRequest> {
        override fun key(data: BookCoverRequest, options: Options): String = data.cacheKey.ifBlank { data.uriString }
    }
}
