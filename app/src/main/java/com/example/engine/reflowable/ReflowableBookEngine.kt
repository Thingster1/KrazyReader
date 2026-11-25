package com.example.engine.reflowable

import android.content.Context
import android.net.Uri
import android.os.Process
import android.util.Xml
import android.webkit.WebResourceResponse
import androidx.webkit.WebViewAssetLoader
import com.example.engine.common.BoundedStreams
import com.example.engine.common.SeekableFdChannel
import com.example.R
import com.example.model.BookFormat
import com.example.model.BookMetadata
import com.example.model.Locator
import com.example.model.ReaderException
import com.example.model.RflDisplayMode
import com.example.model.RflFontFace
import com.example.model.RflSettings
import com.example.model.TocEntry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.apache.commons.compress.archivers.zip.ZipFile
import org.jsoup.Jsoup
import org.xmlpull.v1.XmlPullParser
import java.io.ByteArrayInputStream
import java.io.Closeable
import java.io.File
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

data class SpineChapter(
    val index: Int,
    val title: String,
    val assetPath: String,
    val inlineHtml: String? = null,
    val estimatedWords: Int = 0
)

/**
 * Unified ReflowableViewer Engine (VIEWREFLOWABLE):
 * - Lazy streaming EPUB spine + byte-threshold + H1 splitting for monolithic HTML/Calibre EPUBs
 * - Dual-path MOBI, CHM, FB2, DOCX, HTML, MHTML, XHTML, RTF, MD, CSV, ODT, FODT
 * - Serves all CSS, fonts (TTF, OTF, TTC, WOFF, WOFF2, EOT, OTC), JS, and images via WebViewAssetLoader
 *   (no base64 inlining!)
 * - Supports RFXL pre-paginated fixed-layout detection
 */
class ReflowableBookEngine(
    private val context: Context,
    private val uri: Uri,
    private val format: BookFormat,
    private val byteThresholdKb: Int
) : Closeable {

    private val resolver = context.contentResolver
    private val ioMutex = Mutex()
    private val prefetchScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var seekableChannel: SeekableFdChannel? = null
    private var epubZip: ZipFile? = null
    private var spooledFile: File? = null
    private var opfBaseDir: String = ""

    private val resourceMap = ConcurrentHashMap<String, ByteArray>()
    private val chapterHtmlCache = LinkedHashMap<Int, String>(4, 0.75f, true)

    var metadata: BookMetadata = BookMetadata(title = "Book", format = format)
        private set
    var chapters: List<SpineChapter> = emptyList()
        private set
    var tocEntries: List<TocEntry> = emptyList()
        private set
    var extractedImages: List<String> = emptyList()
        private set

    suspend fun open(): Pair<BookMetadata, List<TocEntry>> = ioMutex.withLock {
        val thresholdBytes = byteThresholdKb.coerceAtLeast(32) * 1024
        val fallbackName = (uri.lastPathSegment ?: "Book").substringBeforeLast('.')

        when (format) {
            BookFormat.EPUB -> openEpubStreaming(fallbackName, thresholdBytes)
            BookFormat.MOBI -> {
                val mobi = MobiParser.parseBookChapters(resolver, uri, fallbackName, thresholdBytes)
                resourceMap.putAll(mobi.images)
                registerConvertedChapters(mobi.metadata, mobi.htmlChapters)
            }
            BookFormat.CHM -> {
                val chm = ChmParser.parse(resolver, uri, fallbackName)
                registerConvertedChapters(chm.metadata, chm.chapters)
            }
            BookFormat.FB2 -> {
                val conv = resolver.openInputStream(uri)?.use {
                    FormatConverters.convertFb2(it, fallbackName, thresholdBytes)
                } ?: throw ReaderException.CorruptArchive("Cannot read FB2 stream")
                resourceMap.putAll(conv.resources)
                registerConvertedChapters(conv.metadata, conv.chapters)
            }
            BookFormat.DOCX -> {
                val conv = resolver.openInputStream(uri)?.use {
                    FormatConverters.convertDocx(it, fallbackName, thresholdBytes)
                } ?: throw ReaderException.CorruptArchive("Cannot read DOCX stream")
                resourceMap.putAll(conv.resources)
                registerConvertedChapters(conv.metadata, conv.chapters)
            }
            BookFormat.ODT, BookFormat.FODT -> {
                val conv = resolver.openInputStream(uri)?.use {
                    FormatConverters.convertOdtOrFodt(it, format == BookFormat.FODT, fallbackName, thresholdBytes)
                } ?: throw ReaderException.CorruptArchive("Cannot read ODT/FODT stream")
                resourceMap.putAll(conv.resources)
                registerConvertedChapters(conv.metadata, conv.chapters)
            }
            BookFormat.MHTML -> {
                val conv = resolver.openInputStream(uri)?.use {
                    FormatConverters.convertMhtml(it, fallbackName, thresholdBytes)
                } ?: throw ReaderException.CorruptArchive("Cannot read MHTML stream")
                resourceMap.putAll(conv.resources)
                registerConvertedChapters(conv.metadata, conv.chapters)
            }
            BookFormat.RTF -> {
                val conv = resolver.openInputStream(uri)?.use {
                    FormatConverters.convertRtf(it, fallbackName, thresholdBytes)
                } ?: throw ReaderException.CorruptArchive("Cannot read RTF stream")
                registerConvertedChapters(conv.metadata, conv.chapters)
            }
            BookFormat.MD -> {
                val conv = resolver.openInputStream(uri)?.use {
                    FormatConverters.convertMarkdown(it, fallbackName, thresholdBytes)
                } ?: throw ReaderException.CorruptArchive("Cannot read Markdown stream")
                registerConvertedChapters(conv.metadata, conv.chapters)
            }
            BookFormat.CSV -> {
                val conv = resolver.openInputStream(uri)?.use {
                    FormatConverters.convertCsv(it, fallbackName, thresholdBytes)
                } ?: throw ReaderException.CorruptArchive("Cannot read CSV stream")
                registerConvertedChapters(conv.metadata, conv.chapters)
            }
            BookFormat.HTML, BookFormat.XHTML -> {
                val raw = resolver.openInputStream(uri)?.use {
                    BoundedStreams.readBoundedBytes(it, 16 * 1024 * 1024).toString(Charsets.UTF_8)
                } ?: throw ReaderException.CorruptArchive("Cannot read HTML stream")
                val title = HtmlSplitter.extractXhtmlTitle(raw) ?: fallbackName
                val split = HtmlSplitter.splitHtmlToChapters(raw, title, thresholdBytes)
                registerConvertedChapters(BookMetadata(title = title, format = format), split)
            }
            else -> throw ReaderException.UnsupportedFormat("Unsupported reflowable format: $format")
        }

        extractedImages = (resourceMap.keys + epubImageEntries()).distinct().take(120)
        metadata to tocEntries
    }

    private fun openEpubStreaming(fallbackName: String, thresholdBytes: Int) {
        val channel = SeekableFdChannel.open(resolver, uri)
        val zf = if (channel != null) {
            seekableChannel = channel
            ZipFile.builder().setSeekableByteChannel(channel).get()
        } else {
            val tmp = BoundedStreams.spoolToTempFileIfNeeded(resolver, uri, context.cacheDir, "epub_")
            spooledFile = tmp
            ZipFile.builder().setFile(tmp).get()
        }
        epubZip = zf

        val containerBytes = readZipEntry(zf, "META-INF/container.xml")
            ?: throw ReaderException.CorruptArchive("EPUB missing META-INF/container.xml")
        val opfPath = parseContainerOpfPath(containerBytes)
            ?: throw ReaderException.CorruptArchive("EPUB missing rootfile OPF path")
        opfBaseDir = opfPath.substringBeforeLast('/', "")
        val opfBytes = readZipEntry(zf, opfPath)
            ?: throw ReaderException.CorruptArchive("EPUB OPF not found: $opfPath")

        val parsed = parseOpf(opfBytes, fallbackName)
        val spineChapters = mutableListOf<SpineChapter>()
        val builtToc = mutableListOf<TocEntry>()

        // Check NCX / NAV titles first so TOC uses real outlines, never filenames
        val outlineTitles = parsed.navOrNcxHref?.let { navHref ->
            val fullNavPath = resolveOpfPath(navHref)
            readZipEntry(zf, fullNavPath)?.let { parseOutlineTitles(it) }
        }.orEmpty()

        parsed.spineHrefs.forEachIndexed { spineIdx, href ->
            val fullPath = resolveOpfPath(href)
            val entry = zf.getEntry(fullPath)
            val uncompressedSize = entry?.size ?: 0L

            if (uncompressedSize > thresholdBytes || parsed.spineHrefs.size == 1) {
                // Lazy-read & split monolithic / oversized chapter on H1 and byte threshold
                val rawHtml = readZipEntry(zf, fullPath)?.toString(Charsets.UTF_8).orEmpty()
                val baseTitle = outlineTitles[href] ?: HtmlSplitter.extractXhtmlTitle(rawHtml) ?: "Section ${spineIdx + 1}"
                val split = HtmlSplitter.splitHtmlToChapters(rawHtml, baseTitle, thresholdBytes)
                split.forEachIndexed { partIdx, (partTitle, partHtml) ->
                    val chIdx = spineChapters.size
                    spineChapters.add(
                        SpineChapter(
                            index = chIdx,
                            title = partTitle,
                            assetPath = fullPath,
                            inlineHtml = partHtml,
                            estimatedWords = countWords(partHtml)
                        )
                    )
                    builtToc.add(
                        TocEntry(
                            id = "ch_$chIdx",
                            title = partTitle,
                            locator = Locator(chapterIndex = chIdx, chapterTitle = partTitle),
                            level = if (partIdx == 0) 0 else 1,
                            estimatedPages = maxOf(1, countWords(partHtml) / 280)
                        )
                    )
                }
            } else {
                // Fast lazy chapter registration: peek head/H1 title cleanly without keeping whole book in RAM
                val titleFromOutline = outlineTitles[href]
                val previewTitle = titleFromOutline ?: peekChapterTitle(zf, fullPath) ?: "Chapter ${spineIdx + 1}"
                val chIdx = spineChapters.size
                spineChapters.add(
                    SpineChapter(
                        index = chIdx,
                        title = previewTitle,
                        assetPath = fullPath,
                        inlineHtml = null,
                        estimatedWords = ((uncompressedSize / 8L).toInt()).coerceAtLeast(120)
                    )
                )
                builtToc.add(
                    TocEntry(
                        id = "ch_$chIdx",
                        title = previewTitle,
                        locator = Locator(chapterIndex = chIdx, chapterTitle = previewTitle),
                        estimatedPages = maxOf(1, ((uncompressedSize / 2000L).toInt()).coerceAtLeast(1))
                    )
                )
            }
        }

        if (spineChapters.isEmpty()) {
            throw ReaderException.CorruptArchive("EPUB spine contains no readable chapters")
        }

        chapters = spineChapters
        tocEntries = builtToc
        metadata = parsed.metadata.copy(totalChapters = spineChapters.size)
    }

    private fun registerConvertedChapters(meta: BookMetadata, list: List<Pair<String, String>>) {
        val spine = list.mapIndexed { idx, (title, html) ->
            val words = countWords(html)
            SpineChapter(
                index = idx,
                title = title,
                assetPath = "chapter_$idx.xhtml",
                inlineHtml = html,
                estimatedWords = words
            )
        }
        chapters = spine
        tocEntries = spine.map { ch ->
            TocEntry(
                id = "ch_${ch.index}",
                title = ch.title,
                locator = Locator(chapterIndex = ch.index, chapterTitle = ch.title),
                estimatedPages = maxOf(1, ch.estimatedWords / 280)
            )
        }
        metadata = meta.copy(totalChapters = spine.size)
    }

    suspend fun getStyledChapterHtml(
        chapterIndex: Int,
        settings: RflSettings,
        allowBookJs: Boolean
    ): String {
        val chapter = chapters.getOrNull(chapterIndex)
            ?: return HtmlSplitter.wrapHtml("Empty", "", "<p>Chapter unavailable.</p>")

        val rawHtml = ioMutex.withLock {
            chapterHtmlCache[chapterIndex] ?: run {
                val loaded = chapter.inlineHtml ?: run {
                    val zf = epubZip
                    if (zf != null) readZipEntry(zf, chapter.assetPath)?.toString(Charsets.UTF_8).orEmpty()
                    else ""
                }
                chapterHtmlCache[chapterIndex] = loaded
                if (chapterHtmlCache.size > 4) {
                    val oldest = chapterHtmlCache.keys.first()
                    chapterHtmlCache.remove(oldest)
                }
                loaded
            }
        }

        prefetchNextChapter(chapterIndex + 1)
        return buildInjectedChapterHtml(rawHtml, settings, allowBookJs)
    }

    private fun prefetchNextChapter(nextIndex: Int) {
        val next = chapters.getOrNull(nextIndex) ?: return
        if (next.inlineHtml != null || chapterHtmlCache.containsKey(nextIndex)) return
        prefetchScope.launch {
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
            ioMutex.withLock {
                if (!chapterHtmlCache.containsKey(nextIndex)) {
                    val zf = epubZip ?: return@withLock
                    val loaded = readZipEntry(zf, next.assetPath)?.toString(Charsets.UTF_8) ?: return@withLock
                    chapterHtmlCache[nextIndex] = loaded
                }
            }
        }
    }

    /**
     * Mutes book XHTML background so the second background view (color/texture) shines through,
     * syncs text color at >= 4.5:1 contrast, applies em/rem typography settings, and injects
     * the custom selection + hyperlink JS bridge.
     */
    private fun buildInjectedChapterHtml(
        rawHtml: String,
        settings: RflSettings,
        allowBookJs: Boolean
    ): String {
        val doc = Jsoup.parse(rawHtml)
        if (!allowBookJs) {
            doc.select("script").remove()
        }

        val primaryBg = settings.primaryBgColorHex()
        val textHexCss = ContrastAndTexture.accessibleHexCss(primaryBg)
        val isRfxl = metadata.isFixedLayoutRfxl

        val fontSizeEm = settings.fontSizeEm.effective()
        val lineHeightEm = settings.lineHeightEm.effective()
        val paraSpacingEm = settings.paragraphSpacingEm.effective()
        val paraIndentEm = settings.paragraphIndentEm.effective()
        val mTop = settings.marginTopRem.effective()
        val mBottom = if (settings.syncOppositeMargins) mTop else settings.marginBottomRem.effective()
        val mLeft = settings.marginLeftRem.effective()
        val mRight = if (settings.syncOppositeMargins) mLeft else settings.marginRightRem.effective()

        val fontFace = settings.fontFace.effective()
        val fontFaceCss = if (fontFace.assetFontName != null) {
            """
            @font-face {
                font-family: '${fontFace.cssFamily.substringBetween("'", "'")}';
                src: url('https://appassets.androidplatform.net/book/krazy-fonts/${fontFace.assetFontName}') format('truetype');
                font-weight: normal;
                font-style: normal;
            }
            """.trimIndent()
        } else ""
        val fontFamilyRule = if (fontFace != RflFontFace.BOOK_DEFAULT) {
            "font-family: ${fontFace.cssFamily} !important;"
        } else ""

        val rfxlStyle = if (isRfxl) {
            """
            $fontFaceCss
            html, body {
                margin: 0 !important;
                padding: 0 !important;
                width: 100vw !important;
                min-height: 100vh !important;
                aspect-ratio: 16 / 9;
                background: transparent !important;
                background-color: transparent !important;
                color: $textHexCss !important;
                $fontFamilyRule
            }
            """.trimIndent()
        } else {
            val columnCss = if (settings.displayMode == RflDisplayMode.PAGE && settings.columns == 2) {
                "column-count: 2; column-gap: 2rem;"
            } else ""
            val pageBreakCss = if (settings.displayMode == RflDisplayMode.SCROLL && settings.scrollPageBreaks) {
                "background-image: repeating-linear-gradient(to bottom, transparent 0, transparent calc(100vh - 2px), rgba(128,128,128,0.22) calc(100vh - 1px), transparent 100vh);"
            } else ""
            val bodyFontOverride = if (fontFace != RflFontFace.BOOK_DEFAULT) {
                "font-family: inherit !important;"
            } else ""
            """
            $fontFaceCss
            html, body {
                background: transparent !important;
                background-color: transparent !important;
                color: $textHexCss !important;
                $fontFamilyRule
                font-size: ${fontSizeEm}em !important;
                line-height: ${lineHeightEm}em !important;
                margin: 0 !important;
                padding: ${mTop}rem ${mRight}rem ${mBottom}rem ${mLeft}rem !important;
                box-sizing: border-box !important;
                overflow-wrap: break-word;
                $columnCss
                $pageBreakCss
            }
            body * {
                background-color: transparent !important;
                color: inherit !important;
                $bodyFontOverride
            }
            p {
                margin-top: 0 !important;
                margin-bottom: ${paraSpacingEm}em !important;
                text-indent: ${paraIndentEm}em !important;
            }
            img, svg {
                max-width: 100% !important;
                height: auto !important;
            }
            a[href] {
                color: #D97706 !important;
                text-decoration: underline !important;
                text-decoration-thickness: 1.5px !important;
            }
            """.trimIndent()
        }

        val bridgeScript = """
            <script>
            (function() {
                function notifySel() {
                    var sel = window.getSelection();
                    var text = sel ? sel.toString().trim() : '';
                    if (window.KrazyBridge) {
                        window.KrazyBridge.onSelectionChanged(text);
                    }
                }
                document.addEventListener('selectionchange', notifySel);
                document.addEventListener('touchend', function() { setTimeout(notifySel, 60); }, { passive: true });
                document.addEventListener('contextmenu', function() { setTimeout(notifySel, 60); });
                document.addEventListener('click', function(e) {
                    var target = e.target.closest('a');
                    if (target && target.getAttribute('href')) {
                        var href = target.getAttribute('href');
                        if (window.KrazyBridge) {
                            e.preventDefault();
                            window.KrazyBridge.onLinkClicked(href);
                        }
                    }
                }, true);
            })();
            </script>
        """.trimIndent()

        doc.head().append("<style id=\"krazy-reader-theme\">$rfxlStyle</style>")
        doc.body().append(bridgeScript)
        return doc.outerHtml()
    }

    /**
     * WebViewAssetLoader handler serving CSS, TTF, OTF, TTC, WOFF, WOFF2, EOT, OTC, JS, and images
     * directly from EPUB or in-memory resource map without base64 inlining.
     */
    fun createAssetPathHandler(): WebViewAssetLoader.PathHandler {
        return WebViewAssetLoader.PathHandler { path ->
            val clean = path.trimStart('/')
            if (clean.startsWith("krazy-fonts/")) {
                val resId = when (clean.removePrefix("krazy-fonts/")) {
                    "literata.ttf" -> R.font.literata
                    "plus_jakarta_sans.ttf" -> R.font.plus_jakarta_sans
                    "jetbrains_mono.ttf" -> R.font.jetbrains_mono
                    else -> null
                }
                if (resId != null) {
                    val stream = runCatching { context.resources.openRawResource(resId) }.getOrNull()
                    if (stream != null) {
                        return@PathHandler WebResourceResponse("font/ttf", "UTF-8", stream)
                    }
                }
            }

            val bytes = resourceMap[clean]
                ?: resourceMap[clean.substringAfterLast('/')]
                ?: epubZip?.let { zf ->
                    readZipEntry(zf, clean) ?: readZipEntry(zf, resolveOpfPath(clean))
                }
                ?: return@PathHandler null

            val mime = guessAssetMime(clean)
            if (mime == "application/javascript" && !isJsAllowedFlag) {
                return@PathHandler WebResourceResponse("application/javascript", "UTF-8", ByteArrayInputStream(ByteArray(0)))
            }
            WebResourceResponse(mime, "UTF-8", ByteArrayInputStream(bytes))
        }
    }

    private fun String.substringBetween(start: String, end: String): String {
        val s = indexOf(start)
        if (s < 0) return this
        val e = indexOf(end, s + start.length)
        if (e < 0) return this
        return substring(s + start.length, e)
    }

    @Volatile
    var isJsAllowedFlag: Boolean = false

    private fun guessAssetMime(path: String): String {
        val ext = path.substringAfterLast('.', "").lowercase(Locale.ROOT)
        return when (ext) {
            "css" -> "text/css"
            "js" -> "application/javascript"
            "ttf" -> "font/ttf"
            "otf" -> "font/otf"
            "ttc", "otc" -> "font/collection"
            "woff" -> "font/woff"
            "woff2" -> "font/woff2"
            "eot" -> "application/vnd.ms-fontobject"
            "jpg", "jpeg" -> "image/jpeg"
            "png" -> "image/png"
            "gif" -> "image/gif"
            "webp" -> "image/webp"
            "svg" -> "image/svg+xml"
            "xhtml", "html", "htm" -> "application/xhtml+xml"
            else -> "application/octet-stream"
        }
    }

    fun resolveInternalLinkChapterIndex(href: String): Int? {
        val cleanHref = href.substringBefore('#').substringAfterLast('/')
        return chapters.indexOfFirst { it.assetPath.substringAfterLast('/').equals(cleanHref, ignoreCase = true) }
            .takeIf { it >= 0 }
    }

    private fun epubImageEntries(): List<String> {
        val zf = epubZip ?: return emptyList()
        val list = mutableListOf<String>()
        val entries = zf.entries
        while (entries.hasMoreElements()) {
            val name = entries.nextElement().name
            val lower = name.lowercase(Locale.ROOT)
            if (lower.endsWith(".jpg") || lower.endsWith(".jpeg") || lower.endsWith(".png") || lower.endsWith(".webp")) {
                list.add(name)
            }
        }
        return list
    }

    private fun readZipEntry(zf: ZipFile, path: String): ByteArray? {
        val entry = zf.getEntry(path) ?: return null
        return zf.getInputStream(entry).use { BoundedStreams.readBoundedBytes(it, 24 * 1024 * 1024) }
    }

    private fun resolveOpfPath(href: String): String {
        val clean = href.substringBefore('#').trimStart('/')
        return if (opfBaseDir.isBlank()) clean else "$opfBaseDir/$clean"
    }

    private fun peekChapterTitle(zf: ZipFile, path: String): String? {
        val entry = zf.getEntry(path) ?: return null
        return runCatching {
            zf.getInputStream(entry).use { stream ->
                val buf = ByteArray(16 * 1024)
                val n = stream.read(buf)
                if (n <= 0) return@use null
                HtmlSplitter.extractXhtmlTitle(String(buf, 0, n, Charsets.UTF_8))
            }
        }.getOrNull()
    }

    private fun parseContainerOpfPath(bytes: ByteArray): String? {
        return runCatching {
            val parser = Xml.newPullParser()
            parser.setInput(ByteArrayInputStream(bytes), "UTF-8")
            var event = parser.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                if (event == XmlPullParser.START_TAG && parser.name == "rootfile") {
                    return parser.getAttributeValue(null, "full-path")
                }
                event = parser.next()
            }
            null
        }.getOrNull()
    }

    private data class ParsedOpf(
        val metadata: BookMetadata,
        val spineHrefs: List<String>,
        val navOrNcxHref: String?
    )

    private fun parseOpf(bytes: ByteArray, fallbackName: String): ParsedOpf {
        val parser = Xml.newPullParser()
        parser.setInput(ByteArrayInputStream(bytes), "UTF-8")
        var title = fallbackName
        var author = "Unknown Author"
        var publisher = ""
        var year = ""
        var genre = ""
        var series = ""
        var language = ""
        var description = ""
        var isRfxl = false
        val manifest = LinkedHashMap<String, String>()
        val spineIds = mutableListOf<String>()
        var navHref: String? = null
        var ncxHref: String? = null
        var currentTag = ""
        var metaProp = ""

        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> {
                    val name = parser.name.substringAfter(':').lowercase(Locale.ROOT)
                    currentTag = name
                    when (name) {
                        "meta" -> {
                            metaProp = parser.getAttributeValue(null, "property").orEmpty()
                            val metaName = parser.getAttributeValue(null, "name").orEmpty()
                            val content = parser.getAttributeValue(null, "content").orEmpty()
                            if (metaName == "calibre:series" && content.isNotBlank()) series = content
                        }
                        "item" -> {
                            val id = parser.getAttributeValue(null, "id").orEmpty()
                            val href = parser.getAttributeValue(null, "href").orEmpty()
                            val props = parser.getAttributeValue(null, "properties").orEmpty()
                            val media = parser.getAttributeValue(null, "media-type").orEmpty()
                            if (id.isNotBlank() && href.isNotBlank()) {
                                manifest[id] = href
                                if (props.contains("nav")) navHref = href
                                if (media.contains("ncx")) ncxHref = href
                            }
                        }
                        "itemref" -> {
                            parser.getAttributeValue(null, "idref")?.let { spineIds.add(it) }
                        }
                    }
                }
                XmlPullParser.TEXT -> {
                    val text = parser.text?.trim().orEmpty()
                    if (text.isNotEmpty()) {
                        when (currentTag) {
                            "title" -> title = text
                            "creator" -> author = text
                            "publisher" -> publisher = text
                            "date" -> year = text.take(4)
                            "subject" -> if (genre.isEmpty()) genre = text
                            "language" -> language = text
                            "description" -> description = text
                            "meta" -> if (metaProp == "rendition:layout" && text.equals("pre-paginated", true)) {
                                isRfxl = true
                            }
                        }
                    }
                }
                XmlPullParser.END_TAG -> {
                    currentTag = ""
                    metaProp = ""
                }
            }
            event = parser.next()
        }

        val spineHrefs = spineIds.mapNotNull { manifest[it] }
        val meta = BookMetadata(
            title = title,
            author = author,
            series = series,
            genre = genre,
            publisher = publisher,
            year = year,
            language = language,
            description = description,
            format = BookFormat.EPUB,
            isFixedLayoutRfxl = isRfxl
        )
        return ParsedOpf(meta, spineHrefs, navHref ?: ncxHref)
    }

    private fun parseOutlineTitles(bytes: ByteArray): Map<String, String> {
        val map = LinkedHashMap<String, String>()
        runCatching {
            val text = String(bytes, Charsets.UTF_8)
            val doc = Jsoup.parse(text)
            doc.select("a[href]").forEach { a ->
                val href = a.attr("href").substringBefore('#')
                val label = a.text().trim()
                if (href.isNotBlank() && label.isNotBlank()) map[href] = label
            }
            doc.select("navPoint").forEach { np ->
                val label = np.selectFirst("navLabel text")?.text()?.trim().orEmpty()
                val src = np.selectFirst("content")?.attr("src")?.substringBefore('#').orEmpty()
                if (src.isNotBlank() && label.isNotBlank()) map[src] = label
            }
        }
        return map
    }

    private fun countWords(html: String): Int {
        val plain = html.replace(Regex("<[^>]+>"), " ")
        return plain.trim().split(Regex("\\s+")).count { it.isNotBlank() }
    }

    override fun close() {
        prefetchScope.cancel()
        chapterHtmlCache.clear()
        resourceMap.clear()
        runCatching { epubZip?.close() }
        runCatching { seekableChannel?.close() }
        runCatching { spooledFile?.delete() }
    }
}
