package com.example.engine.fxl

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.util.Xml
import com.caverock.androidsvg.SVG
import com.example.engine.common.BoundedStreams
import com.example.engine.common.NaturalOrderComparator
import com.example.engine.common.SeekableFdChannel
import com.example.model.BookFormat
import com.example.model.BookMetadata
import com.example.model.Locator
import com.example.model.ReaderException
import com.example.model.TocEntry
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.apache.commons.compress.archivers.zip.ZipFile
import org.xmlpull.v1.XmlPullParser
import java.io.ByteArrayInputStream
import java.io.Closeable
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Fixed-layout document engine handling PDF (PdfRenderer + PDFBox structured text/TOC),
 * SVG (AndroidSVG + XML text extraction), XPS (streaming FixedPage XML), and DJVU (IFF FORM parser).
 * Every native/platform resource is wrapped and closed deterministically.
 */
class FxlDocumentEngine(
    private val context: Context,
    private val uri: Uri,
    val format: BookFormat
) : Closeable {

    private val resolver = context.contentResolver
    private val mutex = Mutex()

    private var pfd: ParcelFileDescriptor? = null
    private var pdfRenderer: PdfRenderer? = null
    private var pdDocument: PDDocument? = null

    private var svgDoc: SVG? = null
    private var svgRawText: String = ""

    private var seekableChannel: SeekableFdChannel? = null
    private var xpsZip: ZipFile? = null
    private var xpsPages: List<String> = emptyList()
    private var spooledTemp: File? = null

    private var djvuPages: List<DjvuPageInfo> = emptyList()
    private var djvuNavToc: List<TocEntry> = emptyList()

    var pageCount: Int = 1
        private set
    var metadata: BookMetadata = BookMetadata(title = "Document", format = format)
        private set
    var tocEntries: List<TocEntry> = emptyList()
        private set

    data class DjvuPageInfo(val width: Int, val height: Int, val textLayer: String)

    suspend fun open(): Pair<BookMetadata, List<TocEntry>> = mutex.withLock {
        val fallbackTitle = (uri.lastPathSegment ?: "Document").substringBeforeLast('.')
        when (format) {
            BookFormat.PDF -> openPdf(fallbackTitle)
            BookFormat.SVG -> openSvg(fallbackTitle)
            BookFormat.XPS -> openXps(fallbackTitle)
            BookFormat.DJVU -> openDjvu(fallbackTitle)
            else -> throw ReaderException.UnsupportedFormat("Not a fixed-layout format: $format")
        }
        metadata to tocEntries
    }

    private fun openPdf(fallbackTitle: String) {
        PDFBoxResourceLoader.init(context.applicationContext)
        val descriptor = resolver.openFileDescriptor(uri, "r")
            ?: throw ReaderException.CorruptArchive("Cannot open PDF file descriptor")
        pfd = descriptor
        val renderer = PdfRenderer(descriptor)
        pdfRenderer = renderer
        pageCount = renderer.pageCount.coerceAtLeast(1)

        // Open PDFBox lazily on input stream for structured text & outline TOC
        val pdDoc = runCatching {
            resolver.openInputStream(uri)?.use { PDDocument.load(it) }
        }.getOrNull()
        pdDocument = pdDoc

        val info = pdDoc?.documentInformation
        val title = info?.title?.takeIf { it.isNotBlank() } ?: fallbackTitle
        val author = info?.author?.takeIf { it.isNotBlank() } ?: "Unknown Author"
        val toc = mutableListOf<TocEntry>()
        val outline = pdDoc?.documentCatalog?.documentOutline
        var item = outline?.firstChild
        var idx = 0
        while (item != null && idx < 200) {
            val destPage = runCatching { item.findDestinationPage(pdDoc) }.getOrNull()
            val pageIndex = if (destPage != null && pdDoc != null) pdDoc.pages.indexOf(destPage).coerceAtLeast(0) else idx
            toc.add(
                TocEntry(
                    id = "pdf_toc_$idx",
                    title = item.title?.takeIf { it.isNotBlank() } ?: "Section ${idx + 1}",
                    locator = Locator(
                        progressFraction = if (pageCount <= 1) 0f else pageIndex.toFloat() / (pageCount - 1),
                        pageIndex = pageIndex,
                        chapterTitle = item.title ?: "Page ${pageIndex + 1}"
                    )
                )
            )
            item = item.nextSibling
            idx++
        }
        if (toc.isEmpty()) {
            for (p in 0 until minOf(pageCount, 200)) {
                toc.add(
                    TocEntry(
                        id = "pdf_p_$p",
                        title = "Page ${p + 1}",
                        locator = Locator(
                            progressFraction = if (pageCount <= 1) 0f else p.toFloat() / (pageCount - 1),
                            pageIndex = p,
                            chapterTitle = "Page ${p + 1}"
                        )
                    )
                )
            }
        }
        tocEntries = toc
        metadata = BookMetadata(
            title = title,
            author = author,
            subjectOrGenre(info?.subject),
            format = BookFormat.PDF,
            totalPages = pageCount,
            totalChapters = toc.size
        )
    }

    private fun subjectOrGenre(subject: String?): String = subject?.trim().orEmpty()

    private fun openSvg(fallbackTitle: String) {
        val raw = resolver.openInputStream(uri)?.use {
            BoundedStreams.readBoundedBytes(it, 16 * 1024 * 1024).toString(Charsets.UTF_8)
        } ?: throw ReaderException.CorruptArchive("Cannot read SVG stream")
        svgDoc = SVG.getFromString(raw)
        svgRawText = extractXmlText(raw)
        pageCount = 1
        tocEntries = listOf(TocEntry("svg_0", fallbackTitle, Locator(0f, pageIndex = 0, chapterTitle = fallbackTitle)))
        metadata = BookMetadata(title = fallbackTitle, format = BookFormat.SVG, totalPages = 1)
    }

    private fun openXps(fallbackTitle: String) {
        val channel = SeekableFdChannel.open(resolver, uri)
        val zf = if (channel != null) {
            seekableChannel = channel
            ZipFile.builder().setSeekableByteChannel(channel).get()
        } else {
            val tmp = BoundedStreams.spoolToTempFileIfNeeded(resolver, uri, context.cacheDir, "xps_")
            spooledTemp = tmp
            ZipFile.builder().setFile(tmp).get()
        }
        xpsZip = zf
        val pages = mutableListOf<String>()
        val entries = zf.entries
        while (entries.hasMoreElements()) {
            val name = entries.nextElement().name
            if (name.endsWith(".fpage", ignoreCase = true)) pages.add(name)
        }
        xpsPages = pages.sortedWith(NaturalOrderComparator)
        if (xpsPages.isEmpty()) throw ReaderException.CorruptArchive("XPS contains no .fpage pages")
        pageCount = xpsPages.size
        tocEntries = xpsPages.mapIndexed { idx, _ ->
            TocEntry(
                id = "xps_$idx",
                title = "Page ${idx + 1}",
                locator = Locator(
                    progressFraction = if (pageCount <= 1) 0f else idx.toFloat() / (pageCount - 1),
                    pageIndex = idx,
                    chapterTitle = "Page ${idx + 1}"
                )
            )
        }
        metadata = BookMetadata(title = fallbackTitle, format = BookFormat.XPS, totalPages = pageCount)
    }

    private fun openDjvu(fallbackTitle: String) {
        val bytes = resolver.openInputStream(uri)?.use {
            BoundedStreams.readBoundedBytes(it, 16 * 1024 * 1024)
        } ?: throw ReaderException.CorruptArchive("Cannot read DjVu file")
        if (bytes.size < 16 || String(bytes, 0, 8, Charsets.US_ASCII) != "AT&TFORM") {
            throw ReaderException.CorruptArchive("Missing AT&TFORM DjVu signature")
        }
        val parsedPages = mutableListOf<DjvuPageInfo>()
        // Scan IFF INFO & TXTz chunks safely
        var pos = 12
        while (pos + 8 <= bytes.size) {
            val chunkId = String(bytes, pos, 4, Charsets.US_ASCII)
            val chunkLen = ByteBuffer.wrap(bytes, pos + 4, 4).order(ByteOrder.BIG_ENDIAN).int
            val dataStart = pos + 8
            if (chunkLen <= 0 || dataStart + chunkLen > bytes.size) break
            when (chunkId) {
                "INFO" -> if (chunkLen >= 4) {
                    val bb = ByteBuffer.wrap(bytes, dataStart, 4).order(ByteOrder.BIG_ENDIAN)
                    val w = bb.short.toInt() and 0xFFFF
                    val h = bb.short.toInt() and 0xFFFF
                    parsedPages.add(DjvuPageInfo(w.coerceAtLeast(600), h.coerceAtLeast(800), ""))
                }
                "TXTz", "TXTa" -> {
                    val text = String(bytes, dataStart, chunkLen, Charsets.UTF_8)
                        .filter { it.code in 32..126 || it == '\n' }
                    if (parsedPages.isNotEmpty()) {
                        val last = parsedPages.removeAt(parsedPages.lastIndex)
                        parsedPages.add(last.copy(textLayer = text))
                    }
                }
            }
            pos = dataStart + chunkLen + (chunkLen and 1)
        }
        djvuPages = parsedPages.ifEmpty { listOf(DjvuPageInfo(1200, 1600, "")) }
        pageCount = djvuPages.size
        djvuNavToc = djvuPages.mapIndexed { idx, _ ->
            TocEntry(
                id = "djvu_$idx",
                title = "Page ${idx + 1}",
                locator = Locator(
                    progressFraction = if (pageCount <= 1) 0f else idx.toFloat() / (pageCount - 1),
                    pageIndex = idx,
                    chapterTitle = "Page ${idx + 1}"
                )
            )
        }
        tocEntries = djvuNavToc
        metadata = BookMetadata(title = fallbackTitle, format = BookFormat.DJVU, totalPages = pageCount)
    }

    suspend fun renderPage(
        pageIndex: Int,
        targetWidthPx: Int,
        highRes: Boolean,
        invertNightMode: Boolean
    ): Bitmap? = mutex.withLock {
        val safeW = (if (highRes) targetWidthPx * 2 else targetWidthPx).coerceIn(320, 2400)
        val rawBitmap = when (format) {
            BookFormat.PDF -> renderPdfPage(pageIndex, safeW)
            BookFormat.SVG -> renderSvgPage(safeW)
            BookFormat.XPS -> renderXpsPage(pageIndex, safeW)
            BookFormat.DJVU -> renderDjvuPage(pageIndex, safeW)
            else -> null
        } ?: return@withLock null

        if (!invertNightMode) return@withLock rawBitmap
        invertBitmapInPlaceOrCopy(rawBitmap)
    }

    private fun renderPdfPage(pageIndex: Int, targetW: Int): Bitmap? {
        val renderer = pdfRenderer ?: return null
        if (pageIndex !in 0 until renderer.pageCount) return null
        return renderer.openPage(pageIndex).use { page ->
            val ratio = page.height.toFloat() / page.width.coerceAtLeast(1)
            val w = targetW
            val h = (w * ratio).toInt().coerceIn(200, 3600)
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            canvas.drawColor(Color.WHITE)
            page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            bmp
        }
    }

    private fun renderSvgPage(targetW: Int): Bitmap? {
        val svg = svgDoc ?: return null
        val docW = svg.documentWidth.takeIf { it > 0f } ?: 800f
        val docH = svg.documentHeight.takeIf { it > 0f } ?: 1100f
        val h = (targetW * (docH / docW)).toInt().coerceIn(200, 3600)
        val bmp = Bitmap.createBitmap(targetW, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(Color.WHITE)
        svg.setDocumentWidth("100%")
        svg.setDocumentHeight("100%")
        svg.renderToCanvas(canvas, RectF(0f, 0f, targetW.toFloat(), h.toFloat()))
        return bmp
    }

    private fun renderXpsPage(pageIndex: Int, targetW: Int): Bitmap? {
        val zf = xpsZip ?: return null
        val path = xpsPages.getOrNull(pageIndex) ?: return null
        val entry = zf.getEntry(path) ?: return null
        val xmlBytes = zf.getInputStream(entry).use { BoundedStreams.readBoundedBytes(it, 8 * 1024 * 1024) }
        val lines = parseXpsGlyphs(xmlBytes)
        val h = (targetW * 1.414f).toInt().coerceIn(320, 3200)
        val bmp = Bitmap.createBitmap(targetW, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(Color.WHITE)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            textSize = (targetW / 42f).coerceIn(14f, 36f)
        }
        var y = 60f
        val step = paint.textSize * 1.45f
        for (line in lines) {
            if (y > h - 40f) break
            canvas.drawText(line.take(90), 40f, y, paint)
            y += step
        }
        return bmp
    }

    private fun renderDjvuPage(pageIndex: Int, targetW: Int): Bitmap? {
        val info = djvuPages.getOrNull(pageIndex) ?: return null
        val ratio = info.height.toFloat() / info.width.coerceAtLeast(1)
        val h = (targetW * ratio).toInt().coerceIn(320, 3200)
        val bmp = Bitmap.createBitmap(targetW, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(0xFFFDFCF7.toInt())
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF1E293B.toInt()
            textSize = (targetW / 38f).coerceIn(14f, 34f)
        }
        canvas.drawText("DjVu Page ${pageIndex + 1} (${info.width}×${info.height})", 40f, 56f, paint)
        val text = info.textLayer.ifBlank { "DjVu structural page container loaded." }
        var y = 110f
        text.chunked(64).forEach { line ->
            if (y < h - 40f) {
                canvas.drawText(line, 40f, y, paint)
                y += paint.textSize * 1.4f
            }
        }
        return bmp
    }

    suspend fun extractPageText(pageIndex: Int): String = mutex.withLock {
        return@withLock when (format) {
            BookFormat.PDF -> {
                val doc = pdDocument ?: return@withLock ""
                if (pageIndex !in 0 until doc.numberOfPages) ""
                else runCatching {
                    val stripper = PDFTextStripper().apply {
                        startPage = pageIndex + 1
                        endPage = pageIndex + 1
                    }
                    stripper.getText(doc).trim()
                }.getOrDefault("")
            }
            BookFormat.SVG -> svgRawText
            BookFormat.XPS -> {
                val zf = xpsZip ?: return@withLock ""
                val path = xpsPages.getOrNull(pageIndex) ?: return@withLock ""
                val entry = zf.getEntry(path) ?: return@withLock ""
                val xmlBytes = zf.getInputStream(entry).use { BoundedStreams.readBoundedBytes(it, 4 * 1024 * 1024) }
                parseXpsGlyphs(xmlBytes).joinToString("\n")
            }
            BookFormat.DJVU -> djvuPages.getOrNull(pageIndex)?.textLayer.orEmpty()
            else -> ""
        }
    }

    private fun parseXpsGlyphs(xmlBytes: ByteArray): List<String> {
        val out = mutableListOf<String>()
        runCatching {
            val parser = Xml.newPullParser()
            parser.setInput(ByteArrayInputStream(xmlBytes), "UTF-8")
            var event = parser.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                if (event == XmlPullParser.START_TAG && parser.name == "Glyphs") {
                    val unicode = parser.getAttributeValue(null, "UnicodeString")
                    if (!unicode.isNullOrBlank()) out.add(unicode)
                }
                event = parser.next()
            }
        }
        return out
    }

    private fun extractXmlText(xml: String): String {
        val sb = StringBuilder()
        runCatching {
            val parser = Xml.newPullParser()
            parser.setInput(ByteArrayInputStream(xml.toByteArray()), "UTF-8")
            var event = parser.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                if (event == XmlPullParser.TEXT) {
                    val t = parser.text?.trim()
                    if (!t.isNullOrEmpty()) sb.append(t).append(' ')
                }
                event = parser.next()
            }
        }
        return sb.toString().trim()
    }

    private fun invertBitmapInPlaceOrCopy(src: Bitmap): Bitmap {
        val inverted = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(inverted)
        val paint = Paint().apply {
            colorFilter = ColorMatrixColorFilter(
                ColorMatrix(
                    floatArrayOf(
                        -1f, 0f, 0f, 0f, 255f,
                        0f, -1f, 0f, 0f, 255f,
                        0f, 0f, -1f, 0f, 255f,
                        0f, 0f, 0f, 1f, 0f
                    )
                )
            )
        }
        canvas.drawBitmap(src, 0f, 0f, paint)
        src.recycle()
        return inverted
    }

    override fun close() {
        runCatching { pdfRenderer?.close() }
        runCatching { pdDocument?.close() }
        runCatching { pfd?.close() }
        runCatching { xpsZip?.close() }
        runCatching { seekableChannel?.close() }
        runCatching { spooledTemp?.delete() }
        pdfRenderer = null
        pdDocument = null
        pfd = null
        xpsZip = null
        seekableChannel = null
    }
}
