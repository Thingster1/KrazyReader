package com.example.data.coil

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.RectF
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.util.Xml
import coil.ImageLoader
import coil.decode.DataSource
import coil.fetch.DrawableResult
import coil.fetch.FetchResult
import coil.fetch.Fetcher
import coil.key.Keyer
import coil.request.Options
import com.caverock.androidsvg.SVG
import com.example.engine.common.NaturalOrderComparator
import com.example.engine.common.SeekableFdChannel
import com.example.engine.reflowable.MobiParser
import com.example.model.BookFormat
import org.apache.commons.compress.archivers.zip.ZipFile
import org.xmlpull.v1.XmlPullParser
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest

data class BookCoverRequest(
    val uriString: String,
    val format: BookFormat,
    val cacheKey: String
)

/**
 * Custom Coil disk-backed Fetcher extracting downsampled 2:3 book covers from inside
 * EPUB, MOBI (mobi_get_cover), Comic archives, FB2, PDF, and SVG, caching persistently offline.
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

        // Save persistently offline in 2:3 downsampled dimensions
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
                val res = MobiParser.extractMetadataOnly(resolver, uri, "cover")
                res.coverBytes?.let { decodeSampledBytes(it, targetW, targetH) }
            }
            BookFormat.PDF -> {
                resolver.openFileDescriptor(uri, "r")?.use { pfd ->
                    PdfRenderer(pfd).use { renderer ->
                        if (renderer.pageCount <= 0) return@use null
                        renderer.openPage(0).use { page ->
                            val bmp = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
                            Canvas(bmp).drawColor(Color.WHITE)
                            page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                            bmp
                        }
                    }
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
            BookFormat.CBZ -> {
                SeekableFdChannel.open(resolver, uri)?.use { ch ->
                    ZipFile.builder().setSeekableByteChannel(ch).get().use { zf ->
                        val firstImg = zf.entries.toList()
                            .filter { !it.isDirectory && isImg(it.name) }
                            .map { it.name }
                            .sortedWith(NaturalOrderComparator)
                            .firstOrNull() ?: return@use null
                        zf.getInputStream(zf.getEntry(firstImg)).use { s ->
                            decodeSampledBytes(s.readBytes(), targetW, targetH)
                        }
                    }
                }
            }
            BookFormat.EPUB -> {
                SeekableFdChannel.open(resolver, uri)?.use { ch ->
                    ZipFile.builder().setSeekableByteChannel(ch).get().use { zf ->
                        val coverEntry = zf.entries.toList().firstOrNull {
                            !it.isDirectory && isImg(it.name) && it.name.contains("cover", ignoreCase = true)
                        } ?: zf.entries.toList().firstOrNull { !it.isDirectory && isImg(it.name) }
                        coverEntry?.let { entry ->
                            zf.getInputStream(entry).use { s ->
                                decodeSampledBytes(s.readBytes(), targetW, targetH)
                            }
                        }
                    }
                }
            }
            BookFormat.FB2 -> {
                resolver.openInputStream(uri)?.use { stream ->
                    val parser = Xml.newPullParser()
                    parser.setInput(stream, null)
                    var inBinary = false
                    var event = parser.eventType
                    while (event != XmlPullParser.END_DOCUMENT) {
                        if (event == XmlPullParser.START_TAG && parser.name.equals("binary", true)) {
                            inBinary = true
                        } else if (event == XmlPullParser.TEXT && inBinary) {
                            val b64 = parser.text?.trim()
                            if (!b64.isNullOrBlank()) {
                                val bytes = android.util.Base64.decode(b64, android.util.Base64.DEFAULT)
                                return@use decodeSampledBytes(bytes, targetW, targetH)
                            }
                        } else if (event == XmlPullParser.END_TAG && parser.name.equals("binary", true)) {
                            inBinary = false
                        }
                        event = parser.next()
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
