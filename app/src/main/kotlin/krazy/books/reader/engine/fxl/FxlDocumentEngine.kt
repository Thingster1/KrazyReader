package krazy.books.reader.engine.fxl

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.RectF
import android.net.Uri
import android.os.ParcelFileDescriptor
import com.artifex.mupdf.fitz.Document
import com.artifex.mupdf.fitz.Outline
import com.artifex.mupdf.fitz.StructuredText
import com.artifex.mupdf.fitz.android.AndroidDrawDevice
import com.caverock.androidsvg.SVG
import com.github.axet.djvulibre.DjvuLibre
import krazy.books.reader.engine.common.BoundedStreams
import krazy.books.reader.engine.common.SeekableFdChannel
import krazy.books.reader.model.BookFormat
import krazy.books.reader.model.BookMetadata
import krazy.books.reader.model.Locator
import krazy.books.reader.model.ReaderException
import krazy.books.reader.model.TocEntry
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.jsoup.Jsoup
import org.jsoup.parser.Parser
import java.io.Closeable
import java.io.File

/**
 * Fixed-layout document engine powered by:
 * - MuPDF Fitz (`com.artifex.mupdf.fitz.*`) for PDF and XPS
 * - AndroidSVG for SVG
 * - DjVuLibre (`com.github.axet.djvulibre.DjvuLibre`) for DJVU / DJV
 * All native resources are deterministically closed/destroyed in `close()`.
 */
class FxlDocumentEngine(
    private val context: Context,
    private val uri: Uri,
    val format: BookFormat
) : Closeable {
    data class PdfSelection(
        val text: String,
        val rect: RectF
    )

    private val resolver = context.contentResolver
    private val mutex = Mutex()

    private var fitzDoc: Document? = null
    private var ownedTempFile: File? = null

    private var svgDocument: SVG? = null
    private var svgRawText: String = ""

    private var djvuPfd: ParcelFileDescriptor? = null
    private var djvuLibre: DjvuLibre? = null

    var pageCount: Int = 1
        private set
    var metadata: BookMetadata = BookMetadata(title = "Document", format = format)
        private set
    var tocEntries: List<TocEntry> = emptyList()
        private set

    suspend fun open(): Pair<BookMetadata, List<TocEntry>> = mutex.withLock {
        val fallbackTitle = (uri.lastPathSegment ?: "Document").substringBeforeLast('.')
        when (format) {
            BookFormat.PDF -> openMuPdfDocument(fallbackTitle, BookFormat.PDF)
            BookFormat.XPS -> openMuPdfDocument(fallbackTitle, BookFormat.XPS)
            BookFormat.SVG -> openSvgWithMuPdfOrFallback(fallbackTitle)
            BookFormat.DJVU -> openDjvuLibre(fallbackTitle)
            else -> throw ReaderException.UnsupportedFormat("Not a fixed-layout format: $format")
        }
        metadata to tocEntries
    }

    private fun resolveReadableFile(): File {
        if (uri.scheme == "file" && !uri.path.isNullOrBlank()) {
            val f = File(uri.path!!)
            if (f.exists() && f.canRead()) return f
        }
        val spooled = BoundedStreams.spoolToTempFileIfNeeded(resolver, uri, context.cacheDir, "fxl_src_")
        ownedTempFile = spooled
        return spooled
    }

    private fun openMuPdfDocument(fallbackTitle: String, fmt: BookFormat) {
        val file = resolveReadableFile()
        val doc = runCatching { Document.openDocument(file.absolutePath) }.getOrElse { e ->
            throw ReaderException.NativeParserFailure("MuPDF failed to open ${fmt.displayLabel}: ${e.message}", e)
        }
        fitzDoc = doc
        pageCount = runCatching { doc.countPages() }.getOrDefault(1).coerceAtLeast(1)

        val title = runCatching { doc.getMetaData(Document.META_INFO_TITLE) }
            .getOrNull()?.trim()?.takeIf { it.isNotBlank() } ?: fallbackTitle
        val author = runCatching { doc.getMetaData(Document.META_INFO_AUTHOR) }
            .getOrNull()?.trim()?.takeIf { it.isNotBlank() } ?: "Unknown Author"
        val subject = runCatching { doc.getMetaData(Document.META_INFO_SUBJECT) }
            .getOrNull()?.trim().orEmpty()
        val producer = runCatching { doc.getMetaData(Document.META_INFO_PRODUCER) }
            .getOrNull()?.trim().orEmpty()
        val keywords = runCatching { doc.getMetaData(Document.META_INFO_KEYWORDS) }
            .getOrNull()?.trim().orEmpty()
        val date = runCatching { doc.getMetaData(Document.META_INFO_CREATIONDATE) }
            .getOrNull()?.trim().orEmpty()
        val year = Regex("\\d{4}").find(date)?.value.orEmpty()

        val toc = mutableListOf<TocEntry>()
        val outlineArr = runCatching { doc.loadOutline() }.getOrNull()
        if (outlineArr != null && outlineArr.isNotEmpty()) {
            flattenFitzOutline(doc, outlineArr, 0, toc)
        }
        if (toc.isEmpty()) {
            for (p in 0 until minOf(pageCount, 300)) {
                toc.add(
                    TocEntry(
                        id = "${fmt.name.lowercase()}_p_$p",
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
            genre = subject,
            publisher = producer,
            year = year,
            tags = keywords.split(',', ';').map { it.trim() }.filter { it.isNotEmpty() },
            format = fmt,
            totalPages = pageCount,
            totalChapters = toc.size
        )
    }

    private fun flattenFitzOutline(
        doc: Document,
        items: Array<Outline>,
        level: Int,
        out: MutableList<TocEntry>
    ) {
        for (item in items) {
            if (out.size >= 400) return
            val label = item.title?.trim()?.takeIf { it.isNotBlank() } ?: "Section ${out.size + 1}"
            val pageIndex = runCatching {
                val loc = doc.resolveLink(item)
                doc.pageNumberFromLocation(loc)
            }.getOrDefault(0).coerceIn(0, (pageCount - 1).coerceAtLeast(0))
            out.add(
                TocEntry(
                    id = "fitz_toc_${out.size}",
                    title = label,
                    locator = Locator(
                        progressFraction = if (pageCount <= 1) 0f else pageIndex.toFloat() / (pageCount - 1),
                        pageIndex = pageIndex,
                        chapterTitle = label
                    ),
                    level = level.coerceIn(0, 3)
                )
            )
            val children = item.down
            if (children != null && children.isNotEmpty()) {
                flattenFitzOutline(doc, children, level + 1, out)
            }
        }
    }

    private fun openSvgWithMuPdfOrFallback(fallbackTitle: String) {
        val raw = resolver.openInputStream(uri)?.use {
            BoundedStreams.readUnboundedBytes(it).toString(Charsets.UTF_8)
        } ?: throw ReaderException.CorruptArchive("Cannot read SVG stream")
        svgRawText = extractXmlText(raw)

        svgDocument = runCatching { SVG.getFromString(raw) }.getOrElse { e ->
            throw ReaderException.NativeParserFailure("Unable to parse SVG: ${e.message}", e)
        }
        pageCount = 1
        tocEntries = listOf(TocEntry("svg_0", fallbackTitle, Locator(0f, pageIndex = 0, chapterTitle = fallbackTitle)))
        metadata = BookMetadata(title = fallbackTitle, format = BookFormat.SVG, totalPages = 1, totalChapters = 1)
    }

    private fun openDjvuLibre(fallbackTitle: String) {
        val pfdCandidate = SeekableFdChannel.open(resolver, uri)?.let {
            it.close()
            resolver.openFileDescriptor(uri, "r")
        } ?: run {
            val file = resolveReadableFile()
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        } ?: throw ReaderException.CorruptArchive("Cannot open DjVu descriptor")

        djvuPfd = pfdCandidate
        val djvu = runCatching { DjvuLibre(pfdCandidate.fileDescriptor) }.getOrElse { e ->
            throw ReaderException.NativeParserFailure("DjVuLibre failed to open document: ${e.message}", e)
        }
        djvu.setCacheSize(10 * 1024 * 1024)
        djvuLibre = djvu
        pageCount = runCatching { djvu.pagesCount }.getOrDefault(1).coerceAtLeast(1)

        val title = runCatching { djvu.getMeta(DjvuLibre.META_TITLE) }
            .getOrNull()?.trim()?.takeIf { it.isNotBlank() } ?: fallbackTitle
        val author = runCatching { djvu.getMeta(DjvuLibre.META_AUTHOR) }
            .getOrNull()?.trim()?.takeIf { it.isNotBlank() } ?: "Unknown Author"

        val bookmarks = runCatching { djvu.bookmarks }.getOrNull()
        val toc = if (bookmarks != null && bookmarks.isNotEmpty()) {
            bookmarks.take(400).mapIndexed { idx, bm ->
                val pIdx = bm.page.coerceIn(0, (pageCount - 1).coerceAtLeast(0))
                val label = bm.title?.trim()?.takeIf { it.isNotBlank() } ?: "Page ${pIdx + 1}"
                TocEntry(
                    id = "djvu_bm_$idx",
                    title = label,
                    locator = Locator(
                        progressFraction = if (pageCount <= 1) 0f else pIdx.toFloat() / (pageCount - 1),
                        pageIndex = pIdx,
                        chapterTitle = label
                    ),
                    level = bm.level.coerceIn(0, 3)
                )
            }
        } else {
            (0 until minOf(pageCount, 300)).map { idx ->
                TocEntry(
                    id = "djvu_p_$idx",
                    title = "Page ${idx + 1}",
                    locator = Locator(
                        progressFraction = if (pageCount <= 1) 0f else idx.toFloat() / (pageCount - 1),
                        pageIndex = idx,
                        chapterTitle = "Page ${idx + 1}"
                    )
                )
            }
        }
        tocEntries = toc
        metadata = BookMetadata(
            title = title,
            author = author,
            format = BookFormat.DJVU,
            totalPages = pageCount,
            totalChapters = toc.size
        )
    }

    suspend fun renderPage(
        pageIndex: Int,
        targetWidthPx: Int,
        highRes: Boolean,
        invertNightMode: Boolean
    ): Bitmap? = mutex.withLock {
        val safeW = (if (highRes) targetWidthPx * 2 else targetWidthPx).coerceIn(320, 2400)
        val rawBitmap = when {
            fitzDoc != null -> renderMuPdfPage(pageIndex, safeW)
            format == BookFormat.SVG -> renderSvgFallback(safeW)
            format == BookFormat.DJVU -> renderDjvuLibrePage(pageIndex, safeW)
            else -> null
        } ?: return@withLock null

        if (!invertNightMode) return@withLock rawBitmap
        invertBitmapInPlaceOrCopy(rawBitmap)
    }

    private fun renderMuPdfPage(pageIndex: Int, targetW: Int): Bitmap? {
        val doc = fitzDoc ?: return null
        if (pageIndex !in 0 until pageCount) return null
        val page = runCatching { doc.loadPage(pageIndex) }.getOrNull() ?: return null
        return try {
            AndroidDrawDevice.drawPageFitWidth(page, targetW)
        } finally {
            runCatching { page.destroy() }
        }
    }

    private fun renderSvgFallback(targetW: Int): Bitmap? {
        val svg = svgDocument ?: return null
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

    private fun renderDjvuLibrePage(pageIndex: Int, targetW: Int): Bitmap? {
        val djvu = djvuLibre ?: return null
        if (pageIndex !in 0 until pageCount) return null
        val info = runCatching { djvu.getPageInfo(pageIndex) }.getOrNull()
        val srcW = info?.width?.takeIf { it > 0 } ?: 1200
        val srcH = info?.height?.takeIf { it > 0 } ?: 1600
        val targetH = (targetW.toFloat() * srcH / srcW).toInt().coerceIn(240, 3600)
        val bmp = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(Color.WHITE)
        djvu.renderPage(bmp, pageIndex, 0, 0, targetW, targetH, 0, 0, targetW, targetH)
        return bmp
    }

    suspend fun extractPageText(pageIndex: Int): String = mutex.withLock {
        val doc = fitzDoc
        if (doc != null && pageIndex in 0 until pageCount) {
            return@withLock extractMuPdfPageText(doc, pageIndex)
        }
        return@withLock when (format) {
            BookFormat.SVG -> svgRawText
            BookFormat.DJVU -> {
                val djvu = djvuLibre ?: return@withLock ""
                if (pageIndex !in 0 until pageCount) return@withLock ""
                runCatching {
                    val txt = djvu.getText(pageIndex, DjvuLibre.ZONE_WORD)
                    txt?.text?.filterNotNull()?.joinToString(" ").orEmpty()
                }.getOrDefault("")
            }
            else -> ""
        }
    }

    private fun extractMuPdfPageText(doc: Document, pageIndex: Int): String {
        val page = runCatching { doc.loadPage(pageIndex) }.getOrNull() ?: return ""
        var st: StructuredText? = null
        return try {
            st = page.toStructuredText()
            val sb = StringBuilder()
            val blocks = st?.blocks ?: return ""
            for (block in blocks) {
                val lines = block?.lines ?: continue
                for (line in lines) {
                    val chars = line?.chars ?: continue
                    for (ch in chars) {
                        sb.append(Character.toChars(ch.c))
                    }
                    sb.append('\n')
                }
                sb.append('\n')
            }
            sb.toString().trim()
        } catch (_: Throwable) {
            ""
        } finally {
            runCatching { st?.destroy() }
            runCatching { page.destroy() }
        }
    }

    suspend fun selectTextAt(pageIndex: Int, normalizedX: Float, normalizedY: Float): PdfSelection? = mutex.withLock {
        val doc = fitzDoc ?: return@withLock null
        if (pageIndex !in 0 until pageCount) return@withLock null
        val page = runCatching { doc.loadPage(pageIndex) }.getOrNull() ?: return@withLock null
        var st: StructuredText? = null
        try {
            st = page.toStructuredText()
            val pageRect = reflectRect(page.javaClass, page) ?: RectF(0f, 0f, 1f, 1f)
            val px = normalizedX.coerceIn(0f, 1f) * pageRect.width()
            val py = normalizedY.coerceIn(0f, 1f) * pageRect.height()
            var bestText = ""
            var bestRect: RectF? = null
            var bestDistance = Float.MAX_VALUE

            for (block in st?.blocks.orEmpty()) {
                for (line in block?.lines.orEmpty()) {
                    val lineChars = line?.chars.orEmpty().toList()
                    for (ch in lineChars) {
                        val charRect = reflectCharRect(ch)
                        if (charRect == null) continue
                        val cx = charRect.centerX()
                        val cy = charRect.centerY()
                        val distance = kotlin.math.abs(cx - px) + kotlin.math.abs(cy - py)
                        val character = runCatching { Character.toChars(ch.c).concatToString() }.getOrNull()
                            ?: continue
                        if (distance < bestDistance) {
                            bestDistance = distance
                            bestText = character
                            bestRect = charRect
                        }
                    }
                    if (lineChars.isNotEmpty()) {
                        val charsNearLine = lineChars.filter { char ->
                            val r = reflectCharRect(char)
                            r != null && r.top <= py && r.bottom >= py
                        }
                        val hit = charsNearLine.minByOrNull { char ->
                            val r = reflectCharRect(char) ?: RectF()
                            kotlin.math.abs(r.centerX() - px)
                        }
                        if (hit != null) {
                            val hitRect = reflectCharRect(hit)
                            val hitIndex = lineChars.indexOf(hit)
                            if (hitIndex >= 0 && hitRect != null) {
                                val left = lineChars.take(hitIndex).lastOrNull { c ->
                                    !runCatching { Character.toChars(c.c).concatToString() }.getOrDefault("")
                                        .firstOrNull()
                                        ?.isWhitespace()
                                        ?: false
                                }?.let { reflectCharRect(it) }
                                val right = lineChars.drop(hitIndex).firstOrNull { c ->
                                    runCatching { Character.toChars(c.c).concatToString() }.getOrDefault("")
                                        .firstOrNull()
                                        ?.isWhitespace()
                                        ?: false
                                }?.let { reflectCharRect(it) }

                                val startIndex = lineChars.take(hitIndex).indexOfLast { c ->
                                    runCatching { Character.toChars(c.c).concatToString() }.getOrDefault("")
                                        .firstOrNull()
                                        ?.isWhitespace()
                                        ?: false
                                }.let { if (it < 0) 0 else it + 1 }
                                val endIndex = lineChars.drop(hitIndex).indexOfFirst { c ->
                                    runCatching { Character.toChars(c.c).concatToString() }.getOrDefault("")
                                        .firstOrNull()
                                        ?.isWhitespace()
                                        ?: false
                                }.let { if (it < 0) lineChars.size else hitIndex + it }

                                val wordChars = lineChars.subList(startIndex, endIndex)
                                val wordText = wordChars.joinToString("") { c ->
                                    runCatching { Character.toChars(c.c).concatToString() }.getOrDefault("")
                                }.trim()
                                val wordRect = wordChars.mapNotNull { reflectCharRect(it) }.fold<RectF, RectF?>(
                                    null
                                ) { acc, r ->
                                    if (acc == null) RectF(r) else RectF(
                                        kotlin.math.min(acc.left, r.left),
                                        kotlin.math.min(acc.top, r.top),
                                        kotlin.math.max(acc.right, r.right),
                                        kotlin.math.max(acc.bottom, r.bottom)
                                    )
                                }
                                if (wordText.isNotBlank() && wordRect != null) {
                                    bestText = wordText
                                    bestRect = wordRect
                                    bestDistance = 0f
                                }
                            }
                        }
                    }
                }
            }
            val rect = bestRect ?: return@withLock null
            PdfSelection(
                text = bestText,
                rect = RectF(
                    (rect.left / pageRect.width()).coerceIn(0f, 1f),
                    (rect.top / pageRect.height()).coerceIn(0f, 1f),
                    (rect.right / pageRect.width()).coerceIn(0f, 1f),
                    (rect.bottom / pageRect.height()).coerceIn(0f, 1f)
                )
            )
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { st?.destroy() }
            runCatching { page.destroy() }
        }
    }

    suspend fun linkAt(pageIndex: Int, normalizedX: Float, normalizedY: Float): String? = mutex.withLock {
        val doc = fitzDoc ?: return@withLock null
        if (pageIndex !in 0 until pageCount) return@withLock null
        val page = runCatching { doc.loadPage(pageIndex) }.getOrNull() ?: return@withLock null
        try {
            val pageRect = reflectRect(page.javaClass, page) ?: RectF(0f, 0f, 1f, 1f)
            val px = normalizedX.coerceIn(0f, 1f) * pageRect.width()
            val py = normalizedY.coerceIn(0f, 1f) * pageRect.height()
            val links = runCatching {
                page.javaClass.methods.firstOrNull { it.name in setOf("getLinks", "loadLinks") }
                    ?.apply { isAccessible = true }
                    ?.invoke(page) as? Array<*>
            }.getOrNull().orEmpty()
            for (link in links) {
                val rect = reflectRect(link?.javaClass, link) ?: continue
                if (rect.contains(px, py)) {
                    val uri = reflectString(link, "uri", "url", "href")
                    if (!uri.isNullOrBlank()) return@withLock uri
                }
            }
            null
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { page.destroy() }
        }
    }

    private fun reflectCharRect(ch: Any): RectF? {
        for (fieldName in listOf("quad", "rect", "bounds")) {
            val field = runCatching {
                ch.javaClass.declaredFields.firstOrNull { it.name == fieldName }?.apply { isAccessible = true }?.get(ch)
            }.getOrNull()
            reflectRect(field?.javaClass, field)?.let { return it }
        }
        for (methodName in listOf("getQuad", "getRect", "getBounds")) {
            val value = runCatching {
                ch.javaClass.methods.firstOrNull { it.name == methodName && it.parameterCount == 0 }
                    ?.apply { isAccessible = true }
                    ?.invoke(ch)
            }.getOrNull()
            reflectRect(value?.javaClass, value)?.let { return it }
        }
        return null
    }

    private fun reflectRect(type: Class<*>?, value: Any?): RectF? {
        if (type == null || value == null) return null
        val direct = runCatching {
            val x0 = type.methods.firstOrNull { it.name == "getX0" }?.invoke(value) as? Number
            val y0 = type.methods.firstOrNull { it.name == "getY0" }?.invoke(value) as? Number
            val x1 = type.methods.firstOrNull { it.name == "getX1" }?.invoke(value) as? Number
            val y1 = type.methods.firstOrNull { it.name == "getY1" }?.invoke(value) as? Number
            if (x0 != null && y0 != null && x1 != null && y1 != null) {
                RectF(x0.toFloat(), y0.toFloat(), x1.toFloat(), y1.toFloat())
            } else null
        }.getOrNull()
        if (direct != null) return direct

        val rectFields = listOf("left", "top", "right", "bottom")
        val values = rectFields.mapNotNull { name ->
            runCatching {
                type.declaredFields.firstOrNull { it.name == name }?.apply { isAccessible = true }?.get(value) as? Number
            }.getOrNull()
        }
        if (values.size == 4) return RectF(values[0].toFloat(), values[1].toFloat(), values[2].toFloat(), values[3].toFloat())

        val androidRect = runCatching { value as? RectF }.getOrNull()
        if (androidRect != null) return RectF(androidRect)
        return null
    }

    private fun reflectString(value: Any?, vararg names: String): String? {
        if (value == null) return null
        val type = value.javaClass
        for (name in names) {
            val field = runCatching {
                type.declaredFields.firstOrNull { it.name == name }?.apply { isAccessible = true }?.get(value) as? String
            }.getOrNull()
            if (!field.isNullOrBlank()) return field
            val getter = runCatching {
                type.methods.firstOrNull { it.name == "get${name.replaceFirstChar { it.uppercase() }}" && it.parameterCount == 0 }
                    ?.apply { isAccessible = true }
                    ?.invoke(value) as? String
            }.getOrNull()
            if (!getter.isNullOrBlank()) return getter
        }
        return null
    }

    private fun extractXmlText(xml: String): String {
        return runCatching {
            Jsoup.parse(xml, "", Parser.xmlParser()).text().trim()
        }.getOrDefault("")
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
        runCatching { fitzDoc?.destroy() }
        runCatching { djvuLibre?.close() }
        runCatching { djvuPfd?.close() }
        runCatching { ownedTempFile?.delete() }
        fitzDoc = null
        svgDocument = null
        djvuLibre = null
        djvuPfd = null
        ownedTempFile = null
    }
}
