package krazy.books.reader.engine.reflowable

import android.content.Context
import android.net.Uri
import android.os.Process
import android.webkit.WebResourceResponse
import androidx.documentfile.provider.DocumentFile
import androidx.webkit.WebViewAssetLoader
import krazy.books.reader.R
import krazy.books.reader.engine.common.BoundedStreams
import krazy.books.reader.engine.common.SevenZipArchive
import krazy.books.reader.engine.common.SevenZipArchives
import krazy.books.reader.model.BookFormat
import krazy.books.reader.model.BookMetadata
import krazy.books.reader.model.HyphenationMode
import krazy.books.reader.model.Locator
import krazy.books.reader.model.PageDirection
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
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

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
 * - Lazy streaming EPUB spine via 7-Zip-JBinding + byte-threshold + H1 splitting
 * - MOBI, CHM, FB2, DOCX, HTML, MHTML, XHTML, RTF, MD (Flexmark), CSV, ODT, FODT
 * - Fonts Folder discovery & direct disk / DocumentFile serving (TTF/OTF/TTC/OTC/WOFF/WOFF2/EOT)
 * - Strict CSS multi-column horizontal pagination (#kb-clip / #kb-flow) respecting margins
 * - Configurable CSS hyphenation & document.fonts.ready recalculation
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

    private var epubArchive: SevenZipArchive? = null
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

        fun discoverCustomFonts(fontsFolderPath: String): List<CustomFontEntry> =
            discoverCustomFonts(null, fontsFolderPath)

        fun discoverCustomFonts(context: Context?, fontsFolderPath: String): List<CustomFontEntry> {
            if (fontsFolderPath.isBlank()) return emptyList()
            val out = mutableListOf<CustomFontEntry>()

            if (fontsFolderPath.startsWith("content://") && context != null) {
                runCatching {
                    val tree = DocumentFile.fromTreeUri(context, Uri.parse(fontsFolderPath))
                    fun walkDoc(node: DocumentFile?, depth: Int) {
                        if (node == null || depth > 3) return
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
                dir.walkTopDown().maxDepth(3).forEach { file ->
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
                    FormatConverters.convertDocx(it, fallbackName, thresholdBytes, context.cacheDir)
                } ?: throw ReaderException.CorruptArchive("Cannot read DOCX stream")
                resourceMap.putAll(conv.resources)
                registerConvertedChapters(conv.metadata, conv.chapters)
            }
            BookFormat.ODT, BookFormat.FODT -> {
                val conv = resolver.openInputStream(uri)?.use {
                    FormatConverters.convertOdtOrFodt(it, format == BookFormat.FODT, fallbackName, thresholdBytes, context.cacheDir)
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
        val zf = SevenZipArchives.open(context, uri, context.cacheDir, "epub_")
        epubArchive = zf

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

        val outlineTitles = parsed.navOrNcxHref?.let { navHref ->
            val fullNavPath = resolveOpfPath(navHref)
            readZipEntry(zf, fullNavPath)?.let { parseOutlineTitles(it) }
        }.orEmpty()

        parsed.spineHrefs.forEachIndexed { spineIdx, href ->
            val fullPath = resolveOpfPath(href)
            val uncompressedSize = zf.find(fullPath)?.size ?: 0L

            if (uncompressedSize > thresholdBytes || parsed.spineHrefs.size == 1) {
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
                if (chapterHtmlCache.size > 4) {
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
        val fontFaceCss = when {
            fontFace == RflFontFace.CUSTOM_FOLDER && customPath.isNotBlank() -> {
                val fName = if (customPath.startsWith("content://")) {
                    DocumentFile.fromSingleUri(context, Uri.parse(customPath))?.name ?: "custom.ttf"
                } else {
                    File(customPath).name
                }
                val ext = fName.substringAfterLast('.', "ttf").lowercase(Locale.ROOT)
                val cssFmt = formatCssForExtension(ext)
                activeCustomFontPath = customPath
                """
                @font-face {
                    font-family: 'KrazyCustomFont';
                    src: url('https://appassets.androidplatform.net/book/krazy-user-font/${Uri.encode(fName)}') format('$cssFmt');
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
        val fontFamilyRule = if (fontFace != RflFontFace.BOOK_DEFAULT) {
            "font-family: ${fontFace.cssFamily} !important;"
        } else ""

        val hyphensCss = when (settings.effectiveHyphenationMode()) {
            HyphenationMode.OFF -> "-webkit-hyphens: none !important; hyphens: none !important;"
            HyphenationMode.MANUAL -> "-webkit-hyphens: manual !important; hyphens: manual !important;"
            HyphenationMode.AUTO -> "-webkit-hyphens: auto !important; hyphens: auto !important; text-align: justify;"
        }

        val isHorizontalPaginated =
            !isRfxl && settings.displayMode == RflDisplayMode.PAGE && settings.direction == PageDirection.HORIZONTAL

        if (!isRfxl && doc.body() != null) {
            val bodyChildrenHtml = doc.body().html()
            doc.body().html("<div id=\"kb-clip\"><div id=\"kb-flow\">$bodyChildrenHtml</div></div>")
        }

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
                -webkit-text-fill-color: $textHexCss !important;
                $fontFamilyRule
            }
            """.trimIndent()
        } else if (isHorizontalPaginated) {
            val cols = settings.columns.coerceIn(1, 2)
            """
            $fontFaceCss
            html, body {
                width: 100vw !important;
                height: 100vh !important;
                margin: 0 !important;
                padding: 0 !important;
                overflow: hidden !important;
                background: transparent !important;
                background-color: transparent !important;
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
                background: transparent !important;
            }
            #kb-flow {
                box-sizing: border-box !important;
                height: calc(100vh - ${mTop + mBottom}rem) !important;
                margin: ${mTop}rem 0 ${mBottom}rem 0 !important;
                padding: 0 ${mRight}rem 0 ${mLeft}rem !important;
                column-width: calc((100vw - ${mLeft + mRight}rem) / $cols) !important;
                -webkit-column-width: calc((100vw - ${mLeft + mRight}rem) / $cols) !important;
                column-gap: ${mLeft + mRight}rem !important;
                -webkit-column-gap: ${mLeft + mRight}rem !important;
                column-fill: auto !important;
                background: transparent !important;
                background-color: transparent !important;
                color: $textHexCss !important;
                -webkit-text-fill-color: $textHexCss !important;
                $fontFamilyRule
                font-size: ${fontSizeEm}em !important;
                line-height: ${lineHeightEm}em !important;
                $hyphensCss
                overflow-wrap: break-word;
                will-change: transform;
            }
            #kb-flow * {
                background-color: transparent !important;
                color: $textHexCss !important;
                -webkit-text-fill-color: $textHexCss !important;
                font-family: ${if (fontFace != RflFontFace.BOOK_DEFAULT) "inherit !important" else "inherit"};
            }
            #kb-flow p {
                margin-top: 0 !important;
                margin-bottom: ${paraSpacingEm}em !important;
                text-indent: ${paraIndentEm}em !important;
                break-inside: auto;
            }
            #kb-flow img, #kb-flow svg {
                max-width: 100% !important;
                max-height: calc(100vh - ${mTop + mBottom + 1f}rem) !important;
                height: auto !important;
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
                "column-count: 2; column-gap: 2rem;"
            } else ""
            val pageBreakCss = if (settings.displayMode == RflDisplayMode.SCROLL && settings.scrollPageBreaks) {
                "background-image: repeating-linear-gradient(to bottom, transparent 0, transparent calc(100vh - 2px), rgba(11,87,208,0.18) calc(100vh - 1px), transparent 100vh);"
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
                -webkit-text-fill-color: $textHexCss !important;
                margin: 0 !important;
                padding: 0 !important;
                box-sizing: border-box !important;
            }
            #kb-clip, #kb-flow {
                background: transparent !important;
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
            #kb-flow * {
                background-color: transparent !important;
                color: $textHexCss !important;
                -webkit-text-fill-color: $textHexCss !important;
                $bodyFontOverride
            }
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
        val bridgeScript = """
            <script>
            (function() {
                window.__krazyHorizontalMode = $horizontalModeFlag;
                window.__krazyPageIndex = 0;

                function pageWidthPx() {
                    var clip = document.getElementById('kb-clip');
                    return Math.max((clip && clip.clientWidth) || window.innerWidth || document.documentElement.clientWidth || 360, 100);
                }

                function flowEl() {
                    return document.getElementById('kb-flow') || document.body;
                }

                window.krazyTotalSubPages = function() {
                    if (!window.__krazyHorizontalMode) return 1;
                    var f = flowEl();
                    var sw = (f && f.scrollWidth) || document.documentElement.scrollWidth || pageWidthPx();
                    return Math.max(1, Math.round(sw / pageWidthPx()));
                };

                window.krazyGoSubPage = function(idx) {
                    if (!window.__krazyHorizontalMode) return false;
                    var total = window.krazyTotalSubPages();
                    var clamped = Math.max(0, Math.min(idx, total - 1));
                    window.__krazyPageIndex = clamped;
                    var offset = clamped * pageWidthPx();
                    var f = flowEl();
                    if (f) {
                        f.style.transition = 'transform 0.22s ease-out';
                        f.style.transform = 'translateX(' + (-offset) + 'px)';
                    }
                    if (window.KrazyBridge && window.KrazyBridge.onSubPageChanged) {
                        window.KrazyBridge.onSubPageChanged(clamped, total);
                    }
                    return true;
                };

                window.krazyMeasure = function() {
                    if (!window.__krazyHorizontalMode) return 1;
                    var total = window.krazyTotalSubPages();
                    if (window.__krazyPageIndex >= total) {
                        window.__krazyPageIndex = Math.max(0, total - 1);
                    }
                    if (window.KrazyBridge && window.KrazyBridge.onSubPageChanged) {
                        window.KrazyBridge.onSubPageChanged(window.__krazyPageIndex, total);
                    }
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
                    var w = pageWidthPx();
                    var h = Math.max(window.innerHeight || document.documentElement.clientHeight || 640, 100);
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

                if (document.fonts && document.fonts.ready) {
                    document.fonts.ready.then(function() {
                        setTimeout(function() { window.krazyMeasure(); }, 60);
                    });
                }
                window.addEventListener('resize', function() { setTimeout(function() { window.krazyMeasure(); }, 50); });
                setTimeout(function() { window.krazyMeasure(); }, 120);
            })();
            </script>
        """.trimIndent()

        doc.head().append("<style id=\"krazy-reader-theme\">$rfxlStyle</style>")
        doc.body().append(bridgeScript)
        return doc.outerHtml()
    }

    @Volatile
    private var activeCustomFontPath: String = ""

    fun createAssetPathHandler(): WebViewAssetLoader.PathHandler {
        return WebViewAssetLoader.PathHandler { path ->
            val clean = path.trimStart('/')
            if (clean.startsWith("krazy-user-font/") && activeCustomFontPath.isNotBlank()) {
                val mime = guessAssetMime(activeCustomFontPath)
                if (activeCustomFontPath.startsWith("content://")) {
                    val stream = runCatching { resolver.openInputStream(Uri.parse(activeCustomFontPath)) }.getOrNull()
                    if (stream != null) return@PathHandler WebResourceResponse(mime, "UTF-8", stream)
                } else {
                    val fontFile = File(activeCustomFontPath)
                    if (fontFile.exists() && fontFile.isFile) {
                        val fileMime = guessAssetMime(fontFile.name)
                        val stream = runCatching { FileInputStream(fontFile) }.getOrNull()
                        if (stream != null) return@PathHandler WebResourceResponse(fileMime, "UTF-8", stream)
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
                        return@PathHandler WebResourceResponse("font/ttf", "UTF-8", stream)
                    }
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
        val cleanHref = href.substringBefore('#').substringAfterLast('/')
        return chapters.indexOfFirst { it.assetPath.substringAfterLast('/').equals(cleanHref, ignoreCase = true) }
            .takeIf { it >= 0 }
    }

    private fun epubImageEntries(): List<String> {
        val zf = epubArchive ?: return emptyList()
        return zf.entries.filter { entry ->
            val lower = entry.path.lowercase(Locale.ROOT)
            !entry.isDirectory && (lower.endsWith(".jpg") || lower.endsWith(".jpeg") ||
                lower.endsWith(".png") || lower.endsWith(".webp"))
        }.map { it.path }
    }

    private fun readZipEntry(zf: SevenZipArchive, path: String): ByteArray? {
        return zf.find(path)?.let { runCatching { zf.read(it, 24 * 1024 * 1024) }.getOrNull() }
    }

    private fun resolveOpfPath(href: String): String {
        val clean = href.substringBefore('#').trimStart('/')
        return if (opfBaseDir.isBlank()) clean else "$opfBaseDir/$clean"
    }

    private fun peekChapterTitle(zf: SevenZipArchive, path: String): String? {
        val entry = zf.find(path) ?: return null
        return runCatching {
            val bytes = zf.read(entry, 24 * 1024 * 1024)
            if (bytes.isEmpty()) return@runCatching null
            HtmlSplitter.extractXhtmlTitle(String(bytes, 0, minOf(bytes.size, 16 * 1024), Charsets.UTF_8))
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
                    val props = el.attr("properties").trim()
                    val media = el.attr("media-type").trim()
                    if (id.isNotBlank() && href.isNotBlank()) {
                        manifest[id] = href
                        if (props.contains("nav")) navHref = href
                        if (media.contains("ncx")) ncxHref = href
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
        runCatching { epubArchive?.close() }
        epubArchive = null
    }
}
