package krazy.books.reader.engine.reflowable

import android.content.Context
import android.net.Uri
import android.os.Process
import android.webkit.WebResourceResponse
import androidx.documentfile.provider.DocumentFile
import androidx.webkit.WebViewAssetLoader
import krazy.books.reader.R
import krazy.books.reader.engine.common.SevenZipArchive
import krazy.books.reader.engine.common.SevenZipArchives
import krazy.books.reader.model.BookFormat
import krazy.books.reader.model.BookMetadata
import krazy.books.reader.model.HyphenationMode
import krazy.books.reader.model.Locator
import krazy.books.reader.model.ReaderException
import krazy.books.reader.model.RflDisplayMode
import krazy.books.reader.model.RflFontFace
import krazy.books.reader.model.RflSettings
import krazy.books.reader.model.TocEntry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.parser.Parser as JsoupXmlParser
import java.io.ByteArrayInputStream
import java.io.Closeable
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.net.URLDecoder
import java.util.ArrayDeque
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.max

data class SpineChapter(
    val index: Int,
    val title: String,
    val assetPath: String,
    val inlineHtml: String? = null,
    val estimatedWords: Int = 0
)

data class CustomFontEntry(
    val displayName: String,
    val filePath: String,
    val formatCss: String
)

/**
 * Unified ReflowableViewer Engine (VIEWREFLOWABLE):
 * - Lazy streaming EPUB spine via 7-Zip-JBinding (no chapter size limit, no byte splitting)
 * - MOBI, CHM, FB2, DOCX, HTML, MHTML, XHTML, RTF, MD, CSV, ODT, FODT
 * - Fonts Folder discovery & direct disk / DocumentFile serving (TTF/OTF/TTC/OTC/WOFF/WOFF2/EOT)
 * - CSS multi-column horizontal pagination (#kb-clip / #kb-flow) with explicit px layout (paginator-inline geometry),
 *   retry on zero-size, and scrolled fallback if columns never form
 * - PAGE display mode is always horizontal pagination
 * - Configurable CSS hyphenation, anchor/progress seeking, and document.fonts recalculation
 */
class ReflowableBookEngine(
    private val context: Context,
    private val uri: Uri,
    private val format: BookFormat,
    @Suppress("unused") private val byteThresholdKb: Int = 0 // kept for call-site compatibility; size limit removed
) : Closeable {

    private val resolver = context.contentResolver
    private val ioMutex = Mutex()
    private val prefetchScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var epubArchive: SevenZipArchive? = null
    private var opfBaseDir: String = ""

    private val resourceMap = ConcurrentHashMap<String, ByteArray>()
    private val mobiResourceFiles = ConcurrentHashMap<String, File>()
    private val customFontRegistry = ConcurrentHashMap<String, String>()

    @Volatile
    private var mobiAssetDir: File? = null

    private val chapterHtmlCache = LinkedHashMap<Int, String>(8, 0.75f, true)

    var metadata: BookMetadata = BookMetadata(title = "Book", format = format)
        private set
    var chapters: List<SpineChapter> = emptyList()
        private set
    var tocEntries: List<TocEntry> = emptyList()
        private set
    var extractedImages: List<String> = emptyList()
        private set

    companion object {
        private val fontExtensions = setOf("ttf", "otf", "ttc", "woff", "woff2", "eot", "otc")

        private fun formatCssForExtension(ext: String): String = when (ext.lowercase(Locale.ROOT)) {
            "ttf" -> "truetype"
            "otf" -> "opentype"
            "ttc", "otc" -> "collection"
            "woff" -> "woff"
            "woff2" -> "woff2"
            "eot" -> "embedded-opentype"
            else -> "truetype"
        }

        private fun normalizeRelativePath(rawPath: String): String {
            val cleaned = runCatching {
                URLDecoder.decode(rawPath.substringBefore('#').substringBefore('?'), "UTF-8")
            }.getOrDefault(rawPath.substringBefore('#').substringBefore('?'))
                .replace('\\', '/')
                .trimStart('/')

            val stack = ArrayDeque<String>()
            for (part in cleaned.split('/')) {
                when (part) {
                    "", "." -> Unit
                    ".." -> if (stack.isNotEmpty()) stack.removeLast()
                    else -> stack.addLast(part)
                }
            }
            return stack.joinToString("/")
        }

        fun discoverCustomFonts(fontsFolderPath: String): List<CustomFontEntry> =
            discoverCustomFonts(null, fontsFolderPath)

        fun discoverCustomFonts(context: Context?, fontsFolderPath: String): List<CustomFontEntry> {
            if (fontsFolderPath.isBlank()) return emptyList()
            val out = mutableListOf<CustomFontEntry>()

            if (fontsFolderPath.startsWith("content://") && context != null) {
                runCatching {
                    val tree = DocumentFile.fromTreeUri(context, Uri.parse(fontsFolderPath))
                    fun walkDoc(node: DocumentFile?, depth: Int) {
                        if (node == null || depth > 5) return
                        if (node.isDirectory) {
                            node.listFiles().forEach { walkDoc(it, depth + 1) }
                        } else if (node.isFile) {
                            val name = node.name.orEmpty()
                            val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
                            if (ext in fontExtensions) {
                                out.add(
                                    CustomFontEntry(
                                        displayName = name.substringBeforeLast('.'),
                                        filePath = node.uri.toString(),
                                        formatCss = formatCssForExtension(ext)
                                    )
                                )
                            }
                        }
                    }
                    walkDoc(tree, 0)
                }
                return out.sortedBy { it.displayName.lowercase(Locale.ROOT) }
            }

            val dir = File(fontsFolderPath.removePrefix("file://"))
            if (!dir.exists() || !dir.isDirectory) return emptyList()
            runCatching {
                dir.walkTopDown().maxDepth(5).forEach { file ->
                    if (file.isFile) {
                        val ext = file.extension.lowercase(Locale.ROOT)
                        if (ext in fontExtensions) {
                            out.add(
                                CustomFontEntry(
                                    displayName = file.nameWithoutExtension,
                                    filePath = file.absolutePath,
                                    formatCss = formatCssForExtension(ext)
                                )
                            )
                        }
                    }
                }
            }
            return out.sortedBy { it.displayName.lowercase(Locale.ROOT) }
        }
    }

    suspend fun open(): Pair<BookMetadata, List<TocEntry>> = ioMutex.withLock {
        // No chapter size limit: converters receive "unlimited" so nothing is split by bytes.
        val noLimit = Int.MAX_VALUE
        val fallbackName = (uri.lastPathSegment ?: "Book").substringBeforeLast('.')

        when (format) {
            BookFormat.EPUB -> openEpubStreaming(fallbackName)
            BookFormat.MOBI -> {
                val mobi = MobiParser.parseBookChapters(resolver, uri, fallbackName, noLimit, context.cacheDir)
                resourceMap.putAll(mobi.images)
                mobiResourceFiles.putAll(mobi.resourceFiles)
                mobiAssetDir = mobi.assetDir
                registerConvertedChapters(mobi.metadata, mobi.htmlChapters)
            }
            BookFormat.CHM -> {
                val chm = ChmParser.parse(resolver, uri, fallbackName)
                registerConvertedChapters(chm.metadata, chm.chapters)
            }
            BookFormat.FB2 -> {
                val conv = resolver.openInputStream(uri)?.use {
                    FormatConverters.convertFb2(it, fallbackName, noLimit)
                } ?: throw ReaderException.CorruptArchive("Cannot read FB2 stream")
                resourceMap.putAll(conv.resources)
                registerConvertedChapters(conv.metadata, conv.chapters)
            }
            BookFormat.DOCX -> {
                val conv = resolver.openInputStream(uri)?.use {
                    FormatConverters.convertDocx(it, fallbackName, noLimit, context.cacheDir)
                } ?: throw ReaderException.CorruptArchive("Cannot read DOCX stream")
                resourceMap.putAll(conv.resources)
                registerConvertedChapters(conv.metadata, conv.chapters)
            }
            BookFormat.ODT, BookFormat.FODT -> {
                val conv = resolver.openInputStream(uri)?.use {
                    FormatConverters.convertOdtOrFodt(it, format == BookFormat.FODT, fallbackName, noLimit, context.cacheDir)
                } ?: throw ReaderException.CorruptArchive("Cannot read ODT/FODT stream")
                resourceMap.putAll(conv.resources)
                registerConvertedChapters(conv.metadata, conv.chapters)
            }
            BookFormat.MHTML -> {
                val conv = resolver.openInputStream(uri)?.use {
                    FormatConverters.convertMhtml(it, fallbackName, noLimit)
                } ?: throw ReaderException.CorruptArchive("Cannot read MHTML stream")
                resourceMap.putAll(conv.resources)
                registerConvertedChapters(conv.metadata, conv.chapters)
            }
            BookFormat.RTF -> {
                val conv = resolver.openInputStream(uri)?.use {
                    FormatConverters.convertRtf(it, fallbackName, noLimit)
                } ?: throw ReaderException.CorruptArchive("Cannot read RTF stream")
                registerConvertedChapters(conv.metadata, conv.chapters)
            }
            BookFormat.MD -> {
                val conv = resolver.openInputStream(uri)?.use {
                    FormatConverters.convertMarkdown(it, fallbackName, noLimit)
                } ?: throw ReaderException.CorruptArchive("Cannot read Markdown stream")
                registerConvertedChapters(conv.metadata, conv.chapters)
            }
            BookFormat.CSV -> {
                val conv = resolver.openInputStream(uri)?.use {
                    FormatConverters.convertCsv(it, fallbackName, noLimit)
                } ?: throw ReaderException.CorruptArchive("Cannot read CSV stream")
                registerConvertedChapters(conv.metadata, conv.chapters)
            }
            BookFormat.HTML, BookFormat.XHTML -> {
                val raw = resolver.openInputStream(uri)?.use {
                    it.readBytes().toString(Charsets.UTF_8)
                } ?: throw ReaderException.CorruptArchive("Cannot read HTML stream")
                val title = HtmlSplitter.extractXhtmlTitle(raw) ?: fallbackName
                val split = HtmlSplitter.splitHtmlToChapters(raw, title, noLimit)
                registerConvertedChapters(BookMetadata(title = title, format = format), split)
            }
            else -> throw ReaderException.UnsupportedFormat("Unsupported reflowable format: $format")
        }

        val mobiImages = mobiResourceFiles.keys.filter { name ->
            val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
            ext in setOf("jpg", "jpeg", "png", "gif", "webp", "bmp", "svg")
        }
        extractedImages = (resourceMap.keys + mobiImages + epubImageEntries()).distinct()
        metadata to tocEntries
    }

    private fun openEpubStreaming(fallbackName: String) {
        val zf = SevenZipArchives.open(context, uri, context.cacheDir, "epub_")
        epubArchive = zf

        val containerBytes = readZipEntry(zf, "META-INF/container.xml")
            ?: throw ReaderException.CorruptArchive("EPUB missing META-INF/container.xml")
        val opfPath = parseContainerOpfPath(containerBytes)
            ?: throw ReaderException.CorruptArchive("EPUB missing rootfile OPF path")
        opfBaseDir = normalizeRelativePath(opfPath).substringBeforeLast('/', "")
        val opfBytes = readZipEntry(zf, opfPath)
            ?: throw ReaderException.CorruptArchive("EPUB OPF not found: $opfPath")

        val parsed = parseOpf(opfBytes, fallbackName)
        val spineChapters = mutableListOf<SpineChapter>()
        val builtToc = mutableListOf<TocEntry>()

        val outlineTitles = parsed.navOrNcxHref?.let { navHref ->
            val fullNavPath = resolveOpfPath(navHref)
            readZipEntry(zf, fullNavPath)?.let { parseOutlineTitles(it) }
        }.orEmpty()

        // One spine item = one chapter. Never split, so the original file (head, body attrs, links) loads untouched.
        parsed.spineHrefs.forEachIndexed { spineIdx, href ->
            val fullPath = resolveOpfPath(href)
            val uncompressedSize = zf.find(fullPath)?.size ?: 0L
            val titleFromOutline = outlineTitles[href] ?: outlineTitles[normalizeRelativePath(href)]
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
                    estimatedPages = max(1, ((uncompressedSize / 2000L).toInt()).coerceAtLeast(1))
                )
            )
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
                estimatedPages = max(1, ch.estimatedWords / 280)
            )
        }
        metadata = meta.copy(totalChapters = spine.size)
    }

    suspend fun getStyledChapterHtml(
        chapterIndex: Int,
        settings: RflSettings,
        allowBookJs: Boolean,
        targetContrastRatio: Float = 7.0f,
        eyeComfort: Boolean = false
    ): String {
        val chapter = chapters.getOrNull(chapterIndex)
            ?: return HtmlSplitter.wrapHtml("Empty", "", "<p>Chapter unavailable.</p>")

        val rawHtml = ioMutex.withLock {
            chapterHtmlCache[chapterIndex] ?: run {
                val loaded = chapter.inlineHtml ?: run {
                    val zf = epubArchive
                    if (zf != null) readZipEntry(zf, chapter.assetPath)?.toString(Charsets.UTF_8).orEmpty()
                    else ""
                }
                chapterHtmlCache[chapterIndex] = loaded
                if (chapterHtmlCache.size > 8) {
                    val oldest = chapterHtmlCache.keys.first()
                    chapterHtmlCache.remove(oldest)
                }
                loaded
            }
        }

        prefetchNextChapter(chapterIndex + 1)
        return buildInjectedChapterHtml(rawHtml, settings, allowBookJs, targetContrastRatio, eyeComfort)
    }

    suspend fun getChapterPlainText(chapterIndex: Int): String {
        val chapter = chapters.getOrNull(chapterIndex) ?: return ""
        val rawHtml = ioMutex.withLock {
            chapterHtmlCache[chapterIndex] ?: chapter.inlineHtml ?: run {
                val zf = epubArchive
                if (zf != null) readZipEntry(zf, chapter.assetPath)?.toString(Charsets.UTF_8).orEmpty() else ""
            }
        }
        return extractReadablePlainText(rawHtml)
    }

    private fun extractReadablePlainText(rawHtml: String): String {
        val doc = Jsoup.parse(rawHtml)
        doc.select("script, style, pre, code, noscript, svg").remove()
        return doc.body()?.text()?.trim().orEmpty()
    }

    private fun prefetchNextChapter(nextIndex: Int) {
        val next = chapters.getOrNull(nextIndex) ?: return
        if (next.inlineHtml != null || chapterHtmlCache.containsKey(nextIndex)) return
        prefetchScope.launch {
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
            ioMutex.withLock {
                if (!chapterHtmlCache.containsKey(nextIndex)) {
                    val zf = epubArchive ?: return@withLock
                    val loaded = readZipEntry(zf, next.assetPath)?.toString(Charsets.UTF_8) ?: return@withLock
                    chapterHtmlCache[nextIndex] = loaded
                }
            }
        }
    }

    private fun buildInjectedChapterHtml(
        rawHtml: String,
        settings: RflSettings,
        allowBookJs: Boolean,
        targetContrastRatio: Float = 7.0f,
        eyeComfort: Boolean = false
    ): String {
        val doc = Jsoup.parse(rawHtml)
        if (!allowBookJs) {
            doc.select("script").remove()
        }

        val effectiveLang = settings.hyphenationLanguage.ifBlank { metadata.language.ifBlank { "en" } }
        doc.selectFirst("html")?.attr("lang", effectiveLang)

        val primaryBg = settings.primaryBgColorHex()
        val textHexCss = ContrastAndTexture.accessibleHexCss(
            bgHex = primaryBg,
            targetRatio = targetContrastRatio,
            eyeComfort = eyeComfort
        )
        val linkHexCss = ContrastAndTexture.accessibleLinkHexCss(
            bgHex = primaryBg,
            targetRatio = targetContrastRatio,
            eyeComfort = eyeComfort
        )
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
        val customPath = settings.customFontPath
        val useCustomFont = fontFace == RflFontFace.CUSTOM_FOLDER && customPath.isNotBlank()
        val fontFaceCss = when {
            useCustomFont -> {
                val fName = if (customPath.startsWith("content://")) {
                    DocumentFile.fromSingleUri(context, Uri.parse(customPath))?.name ?: "custom.ttf"
                } else {
                    File(customPath.removePrefix("file://")).name
                }
                val ext = fName.substringAfterLast('.', "ttf").lowercase(Locale.ROOT)
                    .filter { it.isLetterOrDigit() }
                    .ifBlank { "ttf" }
                // ASCII-safe key: the asset loader hands the handler a DECODED path, so an encoded name never matched.
                val fontKey = Integer.toHexString(customPath.hashCode()) + "." + ext
                customFontRegistry[fontKey] = customPath
                // No format() hint on purpose: an unsupported hint (e.g. 'collection') makes Chromium skip the source.
                """
                @font-face {
                    font-family: 'KrazyCustomFont';
                    src: url('https://appassets.androidplatform.net/book/krazy-user-font/$fontKey');
                    font-weight: normal;
                    font-style: normal;
                    font-display: swap;
                }
                """.trimIndent()
            }
            fontFace.assetFontName != null -> {
                """
                @font-face {
                    font-family: '${fontFace.cssFamily.substringBetween("'", "'")}';
                    src: url('https://appassets.androidplatform.net/book/krazy-fonts/${fontFace.assetFontName}') format('truetype');
                    font-weight: normal;
                    font-style: normal;
                    font-display: swap;
                }
                """.trimIndent()
            }
            else -> ""
        }

        val fontFamilyRule = when {
            useCustomFont -> "font-family: 'KrazyCustomFont', serif !important;"
            fontFace != RflFontFace.BOOK_DEFAULT -> "font-family: ${fontFace.cssFamily} !important;"
            else -> ""
        }

        // Headings, spans and inline styles must not override the chosen face.
        val fontInheritCss = if (fontFace != RflFontFace.BOOK_DEFAULT) {
            "#kb-flow *:not(pre):not(code):not(kbd):not(samp) { font-family: inherit !important; }"
        } else {
            ""
        }

        val hyphensCss = when (settings.effectiveHyphenationMode()) {
            HyphenationMode.OFF -> "-webkit-hyphens: none !important; hyphens: none !important;"
            HyphenationMode.MANUAL -> "-webkit-hyphens: manual !important; hyphens: manual !important;"
            HyphenationMode.AUTO -> "-webkit-hyphens: auto !important; hyphens: auto !important; text-align: justify;"
        }

        // PAGE mode is always horizontal pagination (nothing here can page vertically, and
        // the settings sheet has no direction control, so a VERTICAL default silently broke PAGE mode).
        val isHorizontalPaginated = !isRfxl && settings.displayMode == RflDisplayMode.PAGE

        val bodyEl = doc.body()
        if (!isRfxl && bodyEl != null && doc.getElementById("kb-clip") == null) {
            val bodyChildrenHtml = bodyEl.html()
            bodyEl.html("<div id=\"kb-clip\"><div id=\"kb-flow\">$bodyChildrenHtml</div></div>")
        }

        val colsCfg = settings.columns.coerceIn(1, 2)

        val rfxlStyle = if (isRfxl) {
            """
            $fontFaceCss
            html, body {
                margin: 0 !important;
                padding: 0 !important;
                width: 100vw !important;
                min-height: 100vh !important;
                aspect-ratio: 16 / 9;
                background-color: $primaryBg !important;
                color: $textHexCss !important;
                -webkit-text-fill-color: $textHexCss !important;
                $fontFamilyRule
            }
            """.trimIndent()
        } else if (isHorizontalPaginated) {
            val padHRem = mLeft + mRight
            val padVRem = mTop + mBottom
            // CSS here is only the pre-JS fallback; the bridge script overrides it with explicit px.
            // column-width = size/cols - gap - 1px (paginator-inline geometry) so the column count is never short.
            """
            $fontFaceCss
            html, body {
                width: 100vw !important;
                height: 100vh !important;
                margin: 0 !important;
                padding: 0 !important;
                overflow: hidden !important;
                background-color: $primaryBg !important;
                color: $textHexCss !important;
                -webkit-text-fill-color: $textHexCss !important;
            }
            #kb-clip {
                position: relative !important;
                width: 100vw !important;
                height: 100vh !important;
                overflow: hidden !important;
                margin: 0 !important;
                padding: 0 !important;
                box-sizing: border-box !important;
                background-color: $primaryBg !important;
            }
            #kb-flow {
                display: block !important;
                box-sizing: border-box !important;
                width: 100vw !important;
                height: calc(100vh - ${padVRem}rem) !important;
                margin: ${mTop}rem 0 ${mBottom}rem 0 !important;
                padding: 0 ${mRight}rem 0 ${mLeft}rem !important;
                column-width: calc(100vw / $colsCfg - ${padHRem}rem - 1px) !important;
                -webkit-column-width: calc(100vw / $colsCfg - ${padHRem}rem - 1px) !important;
                column-gap: ${padHRem}rem !important;
                -webkit-column-gap: ${padHRem}rem !important;
                column-fill: auto !important;
                -webkit-column-fill: auto !important;
                background-color: transparent !important;
                color: $textHexCss !important;
                -webkit-text-fill-color: $textHexCss !important;
                $fontFamilyRule
                font-size: ${fontSizeEm}em !important;
                line-height: ${lineHeightEm}em !important;
                $hyphensCss
                overflow-wrap: break-word !important;
                word-wrap: break-word !important;
            }
            #kb-flow p, #kb-flow li, #kb-flow blockquote, #kb-flow div, #kb-flow section, #kb-flow article {
                color: $textHexCss !important;
                -webkit-text-fill-color: $textHexCss !important;
                ${if (fontFace != RflFontFace.BOOK_DEFAULT) "font-family: inherit !important;" else ""}
            }
            $fontInheritCss
            #kb-flow p {
                margin-top: 0 !important;
                margin-bottom: ${paraSpacingEm}em !important;
                text-indent: ${paraIndentEm}em !important;
                break-inside: auto;
            }
            #kb-flow h1, #kb-flow h2, #kb-flow h3, #kb-flow h4, #kb-flow h5, #kb-flow h6 {
                color: $textHexCss !important;
                -webkit-text-fill-color: $textHexCss !important;
                break-after: avoid;
                page-break-after: avoid;
            }
            #kb-flow img, #kb-flow svg, #kb-flow video {
                max-width: 100% !important;
                max-height: calc(100vh - ${padVRem + 1f}rem) !important;
                width: auto !important;
                height: auto !important;
                break-inside: avoid;
                page-break-inside: avoid;
            }
            #kb-flow pre, #kb-flow code {
                white-space: pre-wrap;
                overflow-wrap: anywhere;
                break-inside: avoid;
            }
            #kb-flow a[href] {
                color: $linkHexCss !important;
                -webkit-text-fill-color: $linkHexCss !important;
                text-decoration: underline !important;
                text-decoration-thickness: 1.5px !important;
            }
            """.trimIndent()
        } else {
            val columnCss = if (settings.displayMode == RflDisplayMode.PAGE && settings.columns == 2) {
                "column-count: 2; column-gap: 2rem; column-fill: auto;"
            } else {
                ""
            }
            val pageBreakCss = if (settings.displayMode == RflDisplayMode.SCROLL && settings.scrollPageBreaks) {
                "background-image: repeating-linear-gradient(to bottom, transparent 0, transparent calc(100vh - 2px), rgba(11,87,208,0.18) calc(100vh - 1px), transparent 100vh);"
            } else {
                ""
            }
            val bodyFontOverride = if (fontFace != RflFontFace.BOOK_DEFAULT) {
                "font-family: inherit !important;"
            } else {
                ""
            }
            """
            $fontFaceCss
            html, body {
                background-color: $primaryBg !important;
                color: $textHexCss !important;
                -webkit-text-fill-color: $textHexCss !important;
                margin: 0 !important;
                padding: 0 !important;
                box-sizing: border-box !important;
            }
            #kb-clip, #kb-flow {
                background-color: transparent !important;
                color: $textHexCss !important;
                -webkit-text-fill-color: $textHexCss !important;
                $fontFamilyRule
                font-size: ${fontSizeEm}em !important;
                line-height: ${lineHeightEm}em !important;
                $hyphensCss
                padding: ${mTop}rem ${mRight}rem ${mBottom}rem ${mLeft}rem !important;
                box-sizing: border-box !important;
                overflow-wrap: break-word;
                $columnCss
                $pageBreakCss
            }
            #kb-flow p, #kb-flow li, #kb-flow blockquote, #kb-flow div, #kb-flow section, #kb-flow article {
                color: $textHexCss !important;
                -webkit-text-fill-color: $textHexCss !important;
                $bodyFontOverride
            }
            $fontInheritCss
            #kb-flow p {
                margin-top: 0 !important;
                margin-bottom: ${paraSpacingEm}em !important;
                text-indent: ${paraIndentEm}em !important;
            }
            #kb-flow img, #kb-flow svg {
                max-width: 100% !important;
                height: auto !important;
            }
            #kb-flow a[href] {
                color: $linkHexCss !important;
                -webkit-text-fill-color: $linkHexCss !important;
                text-decoration: underline !important;
                text-decoration-thickness: 1.5px !important;
            }
            """.trimIndent()
        }

        val horizontalModeFlag = if (isHorizontalPaginated) "true" else "false"
        // ASCII only inside this script. Layout mirrors paginator-inline: explicit px, trunc'd column width,
        // gap = left+right margins so one page stride == viewport width.
        // The red #kb-dbg strip is a temporary diagnostic: delete dbg() and its calls once pages show.
        val bridgeScript = """
            <script>
            (function() {
                window.__krazyHorizontalMode = $horizontalModeFlag;
                window.__krazyPageIndex = 0;
                var CFG = {cols: $colsCfg, mt: $mTop, mb: $mBottom, ml: $mLeft, mr: $mRight};
                var tries = 0;
                var fellBack = false;

                function clipEl() { return document.getElementById('kb-clip'); }
                function flowEl() { return document.getElementById('kb-flow') || document.body; }
                function viewW() { return window.innerWidth || document.documentElement.clientWidth || 0; }
                function viewH() { return window.innerHeight || document.documentElement.clientHeight || 0; }
                function put(el, k, v) { el.style.setProperty(k, v, 'important'); }
                function remPx() {
                    var fs = 16;
                    try { fs = parseFloat(window.getComputedStyle(document.documentElement).fontSize) || 16; } catch (e) {}
                    return fs;
                }
                function notify(idx, total) {
                    if (window.KrazyBridge && window.KrazyBridge.onSubPageChanged) {
                        window.KrazyBridge.onSubPageChanged(idx, total);
                    }
                }
                function dbg(msg) {
                    var d = document.getElementById('kb-dbg');
                    if (!d) {
                        d = document.createElement('div');
                        d.id = 'kb-dbg';
                        d.style.cssText = 'position:fixed;left:0;top:0;z-index:99999;background:#c00;color:#fff;font:11px monospace;padding:2px 4px;pointer-events:none;';
                        document.body.appendChild(d);
                    }
                    d.textContent = msg;
                }

                function applyLayout() {
                    if (!window.__krazyHorizontalMode || fellBack) return false;
                    var clip = clipEl();
                    var flow = flowEl();
                    var w = viewW();
                    var h = viewH();
                    if (!clip || flow === document.body || w < 50 || h < 50) return false;
                    var rem = remPx();
                    var ml = CFG.ml * rem, mr = CFG.mr * rem, mt = CFG.mt * rem, mb = CFG.mb * rem;
                    var gap = ml + mr;
                    var colW = Math.max(40, Math.floor(w / CFG.cols - gap));
                    put(clip, 'width', w + 'px');
                    put(clip, 'height', h + 'px');
                    put(flow, 'box-sizing', 'border-box');
                    put(flow, 'width', w + 'px');
                    put(flow, 'height', Math.max(40, h - mt - mb) + 'px');
                    put(flow, 'margin', mt + 'px 0 ' + mb + 'px 0');
                    put(flow, 'padding', '0 ' + mr + 'px 0 ' + ml + 'px');
                    put(flow, 'column-width', colW + 'px');
                    put(flow, '-webkit-column-width', colW + 'px');
                    put(flow, 'column-gap', gap + 'px');
                    put(flow, '-webkit-column-gap', gap + 'px');
                    put(flow, 'column-fill', 'auto');
                    put(flow, '-webkit-column-fill', 'auto');
                    return true;
                }

                function contentRightPx() {
                    var f = flowEl();
                    var clip = clipEl();
                    var best = Math.max(clip ? clip.scrollWidth : 0, f.scrollWidth || 0);
                    try {
                        var base = f.getBoundingClientRect().left;
                        var range = document.createRange();
                        range.selectNodeContents(f);
                        var rects = range.getClientRects();
                        for (var i = 0; i < rects.length; i++) {
                            var r = rects[i];
                            if (r.width > 0 || r.height > 0) {
                                var rel = r.right - base;
                                if (rel > best) best = rel;
                            }
                        }
                    } catch (e) {}
                    return best;
                }

                window.krazyTotalSubPages = function() {
                    if (!window.__krazyHorizontalMode) return 1;
                    var pw = Math.max(viewW(), 100);
                    return Math.max(1, Math.ceil((contentRightPx() - 4) / pw));
                };

                function layoutBroken(total) {
                    var f = flowEl();
                    var r = f.getBoundingClientRect();
                    if (r.height < 1 || r.width < 1) return true;
                    var hasText = ((f.textContent || '').replace(/\s+/g, '')).length > 0;
                    return hasText && total <= 1 && (f.scrollHeight - f.clientHeight) > 8;
                }

                function fallbackToScrolled() {
                    if (fellBack) return;
                    fellBack = true;
                    window.__krazyHorizontalMode = false;
                    var de = document.documentElement;
                    var b = document.body;
                    var clip = clipEl();
                    var f = flowEl();
                    put(de, 'overflow', 'auto'); put(de, 'height', 'auto'); put(de, 'width', '100%');
                    put(b, 'overflow', 'visible'); put(b, 'height', 'auto'); put(b, 'width', '100%');
                    if (clip) {
                        put(clip, 'overflow', 'visible'); put(clip, 'height', 'auto'); put(clip, 'width', '100%');
                    }
                    put(f, 'height', 'auto'); put(f, 'width', 'auto');
                    put(f, 'column-width', 'auto'); put(f, '-webkit-column-width', 'auto');
                    put(f, 'column-gap', 'normal'); put(f, 'transform', 'none');
                    dbg('FELL BACK to scrolled');
                    notify(0, 1);
                }

                window.krazyGoSubPage = function(idx) {
                    if (!window.__krazyHorizontalMode) return false;
                    var total = window.krazyTotalSubPages();
                    var clamped = Math.max(0, Math.min(Math.floor(Number(idx) || 0), total - 1));
                    window.__krazyPageIndex = clamped;
                    var f = flowEl();
                    if (f) {
                        var offset = clamped * viewW();
                        f.style.transform = clamped > 0 ? ('translateX(' + (-offset) + 'px)') : 'translateX(0px)';
                    }
                    notify(clamped, total);
                    return true;
                };

                window.krazyGoToProgress = function(fraction) {
                    if (!window.__krazyHorizontalMode) return false;
                    var total = window.krazyTotalSubPages();
                    var clampedFrac = Math.max(0, Math.min(1, Number(fraction) || 0));
                    var targetIdx = Math.min(total - 1, Math.floor(clampedFrac * total));
                    return window.krazyGoSubPage(targetIdx);
                };

                window.krazyMeasure = function() {
                    if (!window.__krazyHorizontalMode) {
                        if (!fellBack) dbg('horizontal=false fb=' + fellBack);
                        return 1;
                    }
                    var ok = applyLayout();
                    var total = window.krazyTotalSubPages();
                    if (ok) {
                        tries++;
                        if (tries >= 4 && layoutBroken(total)) {
                            fallbackToScrolled();
                            return 1;
                        }
                    }
                    if (window.__krazyPageIndex >= total) {
                        window.__krazyPageIndex = Math.max(0, total - 1);
                    }
                    window.krazyGoSubPage(window.__krazyPageIndex);
                    var f = flowEl();
                    dbg('h=true ' + viewW() + 'x' + viewH() + ' ok=' + ok +
                        ' cw=' + window.getComputedStyle(f).columnWidth +
                        ' sh=' + f.scrollHeight + '/' + f.clientHeight +
                        ' total=' + total + ' kids=' + f.children.length +
                        ' txt=' + (f.textContent || '').length);
                    return total;
                };

                window.krazyNextSubPage = function() {
                    if (!window.__krazyHorizontalMode) return false;
                    var total = window.krazyTotalSubPages();
                    if (window.__krazyPageIndex + 1 < total) {
                        return window.krazyGoSubPage(window.__krazyPageIndex + 1);
                    }
                    return false;
                };

                window.krazyPrevSubPage = function() {
                    if (!window.__krazyHorizontalMode) return false;
                    if (window.__krazyPageIndex > 0) {
                        return window.krazyGoSubPage(window.__krazyPageIndex - 1);
                    }
                    return false;
                };

                window.krazyExtractVisiblePageText = function(includeCode) {
                    var root = flowEl() || document.body;
                    var selector = includeCode ? 'h1,h2,h3,h4,p,li,blockquote,pre,code' : 'h1,h2,h3,h4,p,li,blockquote';
                    var blocks = root.querySelectorAll(selector);
                    var w = Math.max(viewW(), 100);
                    var h = Math.max(viewH(), 100);
                    var visible = [];
                    for (var i = 0; i < blocks.length; i++) {
                        var el = blocks[i];
                        if (el.getAttribute('aria-hidden') === 'true') continue;
                        if (!includeCode && el.closest('pre,code,script,style,noscript,svg')) continue;
                        var cs = window.getComputedStyle ? window.getComputedStyle(el) : null;
                        if (cs && (cs.display === 'none' || cs.visibility === 'hidden' || cs.opacity === '0')) continue;
                        var rect = el.getBoundingClientRect();
                        if (rect.width > 0 && rect.height > 0 &&
                            rect.right > 0 && rect.left < w &&
                            rect.bottom > 0 && rect.top < h) {
                            var t = (el.innerText || el.textContent || '').replace(/\s+/g, ' ').trim();
                            if (t.length > 0) visible.push(t);
                        }
                    }
                    if (visible.length === 0 && root) {
                        var clone = root.cloneNode(true);
                        var bad = clone.querySelectorAll('script,style,pre,code,noscript,svg');
                        for (var j = 0; j < bad.length; j++) bad[j].remove();
                        return (clone.innerText || clone.textContent || '').trim();
                    }
                    return visible.join('. ');
                };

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

                var clipNode = clipEl();
                if (clipNode) {
                    // The UA may scroll an overflow:hidden clip on focus/selection; we page by transform only.
                    clipNode.addEventListener('scroll', function() {
                        if (clipNode.scrollLeft !== 0) clipNode.scrollLeft = 0;
                    });
                }

                var imgs = document.querySelectorAll('img');
                for (var i = 0; i < imgs.length; i++) {
                    if (!imgs[i].complete) {
                        imgs[i].addEventListener('load', function() { setTimeout(function() { window.krazyMeasure(); }, 40); });
                        imgs[i].addEventListener('error', function() { setTimeout(function() { window.krazyMeasure(); }, 40); });
                    }
                }

                if (document.fonts) {
                    if (document.fonts.ready) {
                        document.fonts.ready.then(function() {
                            setTimeout(function() { window.krazyMeasure(); }, 40);
                        });
                    }
                    if (document.fonts.addEventListener) {
                        document.fonts.addEventListener('loadingdone', function() {
                            setTimeout(function() { window.krazyMeasure(); }, 40);
                        });
                    }
                }
                window.addEventListener('load', function() {
                    setTimeout(function() { window.krazyMeasure(); }, 40);
                    setTimeout(function() { window.krazyMeasure(); }, 250);
                });
                window.addEventListener('resize', function() { setTimeout(function() { window.krazyMeasure(); }, 50); });
                setTimeout(function() { window.krazyMeasure(); }, 80);
                setTimeout(function() { window.krazyMeasure(); }, 300);
                setTimeout(function() { window.krazyMeasure(); }, 800);
                setTimeout(function() { window.krazyMeasure(); }, 1500);
            })();
            </script>
        """.trimIndent()

        doc.head().append("<style id=\"krazy-reader-theme\">$rfxlStyle</style>")
        doc.body().append(bridgeScript)
        return doc.outerHtml()
    }

    fun createAssetPathHandler(): WebViewAssetLoader.PathHandler {
        // Binary responses: no charset, explicit 200 + CORS so fonts load regardless of the page origin.
        fun binaryResponse(mime: String, stream: InputStream) = WebResourceResponse(
            mime, null, 200, "OK", mapOf("Access-Control-Allow-Origin" to "*"), stream
        )

        return WebViewAssetLoader.PathHandler { path ->
            val clean = normalizeRelativePath(path)

            if (clean.startsWith("krazy-user-font/")) {
                val fontKey = clean.removePrefix("krazy-user-font/")
                val targetPath = customFontRegistry[fontKey]
                if (!targetPath.isNullOrBlank()) {
                    if (targetPath.startsWith("content://")) {
                        val stream = runCatching { resolver.openInputStream(Uri.parse(targetPath)) }.getOrNull()
                        if (stream != null) return@PathHandler binaryResponse(guessAssetMime(fontKey), stream)
                    } else {
                        val fontFile = File(targetPath.removePrefix("file://"))
                        if (fontFile.exists() && fontFile.isFile) {
                            val stream = runCatching { FileInputStream(fontFile) }.getOrNull()
                            if (stream != null) return@PathHandler binaryResponse(guessAssetMime(fontFile.name), stream)
                        }
                    }
                }
            }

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
                        return@PathHandler binaryResponse("font/ttf", stream)
                    }
                }
            }

            val fileBacked = mobiResourceFiles[clean]
                ?: mobiResourceFiles[clean.substringAfterLast('/')]
            if (fileBacked != null && fileBacked.isFile) {
                val stream = runCatching { FileInputStream(fileBacked) }.getOrNull()
                if (stream != null) {
                    return@PathHandler WebResourceResponse(guessAssetMime(clean), "UTF-8", stream)
                }
            }

            val bytes = resourceMap[clean]
                ?: resourceMap[clean.substringAfterLast('/')]
                ?: epubArchive?.let { zf ->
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
        val cleanHref = normalizeRelativePath(href).substringAfterLast('/')
        return chapters.indexOfFirst {
            normalizeRelativePath(it.assetPath).substringAfterLast('/').equals(cleanHref, ignoreCase = true)
        }.takeIf { it >= 0 }
    }

    private fun epubImageEntries(): List<String> {
        val zf = epubArchive ?: return emptyList()
        return zf.entries.filter { entry ->
            val lower = entry.path.lowercase(Locale.ROOT)
            !entry.isDirectory && (lower.endsWith(".jpg") || lower.endsWith(".jpeg") ||
                lower.endsWith(".png") || lower.endsWith(".webp") || lower.endsWith(".gif") || lower.endsWith(".svg"))
        }.map { it.path }
    }

    private fun readZipEntry(zf: SevenZipArchive, path: String): ByteArray? {
        val normalized = normalizeRelativePath(path)
        val entry = zf.find(normalized) ?: zf.find(path) ?: return null
        return runCatching { zf.read(entry, Int.MAX_VALUE) }.getOrNull()
    }

    private fun resolveOpfPath(href: String): String {
        val rel = normalizeRelativePath(href)
        if (opfBaseDir.isBlank()) return rel
        if (rel == opfBaseDir || rel.startsWith("$opfBaseDir/")) return rel
        return normalizeRelativePath("$opfBaseDir/$rel")
    }

    private fun peekChapterTitle(zf: SevenZipArchive, path: String): String? {
        val bytes = readZipEntry(zf, path) ?: return null
        if (bytes.isEmpty()) return null
        return runCatching {
            HtmlSplitter.extractXhtmlTitle(bytes.toString(Charsets.UTF_8))
        }.getOrNull()
    }

    private fun Element.localTagName(): String =
        tagName().substringAfter(':').lowercase(Locale.ROOT)

    private fun parseContainerOpfPath(bytes: ByteArray): String? {
        return runCatching {
            val doc = Jsoup.parse(ByteArrayInputStream(bytes), "UTF-8", "", JsoupXmlParser.xmlParser())
            doc.allElements.firstOrNull { it.localTagName() == "rootfile" }
                ?.attr("full-path")?.takeIf { it.isNotBlank() }
        }.getOrNull()
    }

    private data class ParsedOpf(
        val metadata: BookMetadata,
        val spineHrefs: List<String>,
        val navOrNcxHref: String?
    )

    private fun parseOpf(bytes: ByteArray, fallbackName: String): ParsedOpf {
        val doc = Jsoup.parse(ByteArrayInputStream(bytes), "UTF-8", "", JsoupXmlParser.xmlParser())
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

        for (el in doc.allElements) {
            when (el.localTagName()) {
                "title" -> el.text().trim().takeIf { it.isNotEmpty() }?.let { title = it }
                "creator" -> el.text().trim().takeIf { it.isNotEmpty() }?.let { author = it }
                "publisher" -> el.text().trim().takeIf { it.isNotEmpty() }?.let { publisher = it }
                "date" -> el.text().trim().takeIf { it.isNotEmpty() }?.let { year = it.take(4) }
                "subject" -> if (genre.isEmpty()) el.text().trim().takeIf { it.isNotEmpty() }?.let { genre = it }
                "language" -> el.text().trim().takeIf { it.isNotEmpty() }?.let { language = it }
                "description" -> el.text().trim().takeIf { it.isNotEmpty() }?.let { description = it }
                "meta" -> {
                    val prop = el.attr("property").trim()
                    val metaName = el.attr("name").trim()
                    val content = el.attr("content").trim()
                    if (metaName == "calibre:series" && content.isNotBlank()) series = content
                    if (prop == "rendition:layout" && el.text().trim().equals("pre-paginated", true)) {
                        isRfxl = true
                    }
                }
                "item" -> {
                    val id = el.attr("id").trim()
                    val href = el.attr("href").trim()
                    val props = el.attr("properties").trim().split(Regex("\\s+"))
                    val media = el.attr("media-type").trim()
                    if (id.isNotBlank() && href.isNotBlank()) {
                        manifest[id] = href
                        if ("nav" in props) navHref = href
                        if (media.contains("ncx", ignoreCase = true)) ncxHref = href
                    }
                }
                "itemref" -> {
                    el.attr("idref").trim().takeIf { it.isNotBlank() }?.let { spineIds.add(it) }
                }
            }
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
            val text = bytes.toString(Charsets.UTF_8)
            val doc = Jsoup.parse(text)
            doc.select("a[href]").forEach { a ->
                val rawHref = a.attr("href").substringBefore('#')
                val label = a.text().trim()
                if (rawHref.isNotBlank() && label.isNotBlank()) {
                    map[rawHref] = label
                    map[normalizeRelativePath(rawHref)] = label
                }
            }
            doc.select("navPoint").forEach { np ->
                val label = np.selectFirst("navLabel text")?.text()?.trim().orEmpty()
                val rawSrc = np.selectFirst("content")?.attr("src")?.substringBefore('#').orEmpty()
                if (rawSrc.isNotBlank() && label.isNotBlank()) {
                    map[rawSrc] = label
                    map[normalizeRelativePath(rawSrc)] = label
                }
            }
        }
        return map
    }

    private fun countWords(html: String): Int {
        if (html.isBlank()) return 0
        val text = Jsoup.parseBodyFragment(html).text().trim()
        if (text.isEmpty()) return 0
        return text.split(Regex("\\s+")).count { it.isNotBlank() }
    }

    override fun close() {
        prefetchScope.cancel()
        chapterHtmlCache.clear()
        resourceMap.clear()
        mobiResourceFiles.clear()
        customFontRegistry.clear()
        runCatching { mobiAssetDir?.deleteRecursively() }
        mobiAssetDir = null
        runCatching { epubArchive?.close() }
        epubArchive = null
    }
}