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
import java.nio.charset.Charset
import java.util.ArrayDeque
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.max
import kotlin.math.roundToInt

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
 * - CSS multi-column horizontal pagination on <body> (shared rem/em typography with scroll mode's #kb-flow)
 *   with explicit px viewport/column geometry, retry on zero-size, and scrolled fallback if columns never form
 * - PAGE display mode is always horizontal pagination; the book's forced page/column breaks are neutralised
 * - Position "pins" (last page / progress fraction / anchor) are re-applied on every measure pass, because
 *   the page count keeps changing while images and fonts load. A reader page turn releases the pin.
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
    @Volatile
    private var resolvedCoverPath: String? = null

    private val resourceMap = ConcurrentHashMap<String, ByteArray>()
    private val mobiResourceFiles = ConcurrentHashMap<String, File>()
    private val customFontRegistry = ConcurrentHashMap<String, String>()

    @Volatile
    private var mobiAssetDir: File? = null

    private val chapterHtmlCache = LinkedHashMap<Int, String>(8, 0.75f, true)

    // Small bounded cache of decoded assets. WebView re-requests the same images
    // on every chapter re-entry; caching them avoids a second archive extraction
    // (and the transient failures that came with concurrent extraction).
    private val assetByteCache = LinkedHashMap<String, ByteArray>(32, 0.75f, true)
    private var assetByteCacheSize = 0L
    private val assetByteCacheLock = Any()
    private val maxAssetCacheBytes = 32L * 1024L * 1024L
    private val maxCachedAssetBytes = 4 * 1024 * 1024

    private fun cachedAsset(key: String): ByteArray? =
        synchronized(assetByteCacheLock) { assetByteCache[key] }

    private fun cacheAsset(key: String, bytes: ByteArray) {
        if (bytes.size > maxCachedAssetBytes) return
        synchronized(assetByteCacheLock) {
            assetByteCache[key]?.let { assetByteCacheSize -= it.size }
            assetByteCache[key] = bytes
            assetByteCacheSize += bytes.size
            val iterator = assetByteCache.entries.iterator()
            while (assetByteCacheSize > maxAssetCacheBytes && iterator.hasNext()) {
                val entry = iterator.next()
                assetByteCacheSize -= entry.value.size
                iterator.remove()
            }
        }
    }

    var metadata: BookMetadata = BookMetadata(title = "Book", format = format)
        private set
    var chapters: List<SpineChapter> = emptyList()
        private set
    var tocEntries: List<TocEntry> = emptyList()
        private set
    var extractedImages: List<String> = emptyList()
        private set

    companion object {
        private const val ASSET_ORIGIN = "https://appassets.androidplatform.net/book/"
        private val CSS_URL_RE = Regex(
            """url\(\s*(['"]?)([^'")]+?)\1\s*\)""",
            RegexOption.IGNORE_CASE
        )
        private val srcTags = setOf(
            "img", "image", "source", "video", "audio", "iframe",
            "embed", "track", "input"
        )
        private val srcsetTags = setOf("img", "source")

        private val fontExtensions = setOf("ttf", "otf", "ttc", "woff", "woff2", "eot", "otc")
        private val imageExtensions = setOf("jpg", "jpeg", "png", "gif", "webp", "bmp", "svg", "avif", "apng")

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
        resolvedCoverPath = null

        when (format) {
            BookFormat.EPUB -> openEpubStreaming(fallbackName)
            BookFormat.MOBI -> {
                val mobi = MobiParser.parseBookChapters(resolver, uri, fallbackName, noLimit, context.cacheDir)
                try {
                    resourceMap.putAll(mobi.images)
                    mobiResourceFiles.putAll(mobi.resourceFiles)
                    mobiAssetDir = mobi.assetDir
                    registerConvertedChapters(mobi.metadata, mobi.htmlChapters)
                } catch (t: Throwable) {
                    runCatching { mobi.assetDir?.deleteRecursively() }
                    if (mobiAssetDir == mobi.assetDir) mobiAssetDir = null
                    throw t
                }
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
                    decodeHtmlBytes(it.readBytes())
                } ?: throw ReaderException.CorruptArchive("Cannot read HTML stream")
                val title = HtmlSplitter.extractXhtmlTitle(raw) ?: fallbackName
                val split = HtmlSplitter.splitHtmlToChapters(raw, title, noLimit)
                registerConvertedChapters(BookMetadata(title = title, format = format), split)
            }
            else -> throw ReaderException.UnsupportedFormat("Unsupported reflowable format: $format")
        }

        val mobiImages = mobiResourceFiles.keys.filter { name ->
            val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
            ext in imageExtensions
        }
        extractedImages = (resourceMap.keys + mobiImages + epubImageEntries()).distinct()
        metadata to tocEntries
    }

    suspend fun readCoverBytes(): ByteArray? = ioMutex.withLock {
        resolvedCoverPath?.let { coverPath ->
            epubArchive?.let { zf ->
                readZipEntry(zf, coverPath)?.let { return@withLock it }
            }
            cachedAsset(coverPath)?.let { return@withLock it }
            resourceMap[coverPath]?.let { return@withLock it }
            resourceMap[coverPath.substringAfterLast('/')]?.let { return@withLock it }
            mobiResourceFiles[coverPath]?.takeIf { it.isFile }?.let { return@withLock it.readBytes() }
        }
        extractedImages.firstOrNull { path ->
            path.substringAfterLast('/').lowercase(Locale.ROOT).contains("cover")
        }?.let { candidate ->
            epubArchive?.let { zf -> readZipEntry(zf, candidate)?.let { return@withLock it } }
            resourceMap[candidate]?.let { return@withLock it }
            mobiResourceFiles[candidate]?.takeIf { it.isFile }?.let { return@withLock it.readBytes() }
        }
        null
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
        resolvedCoverPath = parsed.coverHref?.let(::resolveOpfPath)

        val spineFullPaths = parsed.spineHrefs.map { resolveOpfPath(it) }
        val pathToIndex = LinkedHashMap<String, Int>()
        spineFullPaths.forEachIndexed { idx, path ->
            pathToIndex.putIfAbsent(path, idx)
            pathToIndex.putIfAbsent(normalizeRelativePath(path), idx)
        }
        val pathToIndexIgnoreCase = pathToIndex.entries.associate { it.key.lowercase(Locale.ROOT) to it.value }

        fun mapTocItems(items: List<RawTocItem>): List<MappedTocItem> = items.mapNotNull { item ->
            val chapterIndex = pathToIndex[item.path]
                ?: pathToIndexIgnoreCase[item.path.lowercase(Locale.ROOT)]
                ?: return@mapNotNull null
            MappedTocItem(chapterIndex, item.title, item.fragment, item.level)
        }

        val navItems = parsed.navHref?.let { navHref ->
            val fullNavPath = resolveOpfPath(navHref)
            runCatching {
                readZipEntry(zf, fullNavPath)?.let { parseNavToc(it, fullNavPath) } ?: emptyList()
            }.getOrDefault(emptyList())
        }.orEmpty()
        var tocItems = mapTocItems(navItems)
        if (tocItems.isEmpty()) {
            val ncxItems = parsed.ncxHref?.let { ncxHref ->
                val fullNcxPath = resolveOpfPath(ncxHref)
                runCatching {
                    readZipEntry(zf, fullNcxPath)?.let { parseNcxToc(it, fullNcxPath) } ?: emptyList()
                }.getOrDefault(emptyList())
            }.orEmpty()
            tocItems = mapTocItems(ncxItems)
        }

        val navTitleByChapter = LinkedHashMap<Int, String>()
        for (item in tocItems) {
            if (!navTitleByChapter.containsKey(item.chapterIndex)) {
                navTitleByChapter[item.chapterIndex] = item.title
            }
        }

        val bookTitle = parsed.metadata.title
        val spineChapters = parsed.spineHrefs.mapIndexed { spineIdx, _ ->
            val fullPath = spineFullPaths[spineIdx]
            val uncompressedSize = zf.find(fullPath)?.size ?: 0L
            val headingTitle = peekChapterTitle(zf, fullPath, bookTitle)
            val previewTitle = headingTitle ?: navTitleByChapter[spineIdx] ?: "Chapter ${spineIdx + 1}"
            SpineChapter(
                index = spineIdx,
                title = previewTitle,
                assetPath = fullPath,
                inlineHtml = null,
                estimatedWords = ((uncompressedSize / 8L).toInt()).coerceAtLeast(120)
            )
        }

        val builtToc = if (tocItems.isNotEmpty()) {
            tocItems.mapIndexed { idx, item ->
                val chapterTitle = spineChapters.getOrNull(item.chapterIndex)?.title ?: item.title
                TocEntry(
                    id = if (item.fragment.isBlank()) "toc_${idx}_ch${item.chapterIndex}"
                    else "toc_${idx}_ch${item.chapterIndex}_${item.fragment}",
                    title = item.title,
                    locator = Locator(
                        chapterIndex = item.chapterIndex,
                        chapterTitle = chapterTitle,
                        cfi = buildTocCfi(item.chapterIndex, item.fragment)
                    ),
                    level = item.level,
                    estimatedPages = 0
                )
            }
        } else {
            spineChapters.map { ch ->
                TocEntry(
                    id = "ch_${ch.index}",
                    title = ch.title,
                    locator = Locator(
                        chapterIndex = ch.index,
                        chapterTitle = ch.title,
                        cfi = buildTocCfi(ch.index, "")
                    ),
                    level = 0,
                    estimatedPages = 0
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
                estimatedPages = 0
            )
        }
        metadata = meta.copy(totalChapters = spine.size)
    }

    /**
     * @param startAtEnd true when entering this chapter from the one AFTER it. The bridge then pins
     *   the pager to the last page from the very first frame and keeps it there while images/fonts
     *   change the page count, until the reader turns a page. Ignored outside PAGE mode.
     */
    suspend fun getStyledChapterHtml(
        chapterIndex: Int,
        settings: RflSettings,
        allowBookJs: Boolean,
        targetContrastRatio: Float = 7.0f,
        eyeComfort: Boolean = false,
        startAtEnd: Boolean = false,
        theme: ReflowThemeSpec? = null
    ): String {
        val chapter = chapters.getOrNull(chapterIndex)
            ?: return HtmlSplitter.wrapHtml("Empty", "", "<p>Chapter unavailable.</p>")

        val rawHtml = ioMutex.withLock {
            chapterHtmlCache[chapterIndex] ?: run {
                val loaded = chapter.inlineHtml ?: run {
                    val zf = epubArchive
                    if (zf != null) readZipEntry(zf, chapter.assetPath)?.let { decodeHtmlBytes(it) }.orEmpty()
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
        return buildInjectedChapterHtml(
            rawHtml, chapter.assetPath, settings, allowBookJs, targetContrastRatio, eyeComfort, startAtEnd, theme
        )
    }

    fun assetBaseForChapter(chapterIndex: Int): String {
        val href = chapters.getOrNull(chapterIndex)?.assetPath.orEmpty()
        val dir = normalizeRelativePath(href).substringBeforeLast('/', "")
        return if (dir.isEmpty()) ASSET_ORIGIN else ASSET_ORIGIN + dir + "/"
    }

    suspend fun getChapterPlainText(chapterIndex: Int): String {
        val chapter = chapters.getOrNull(chapterIndex) ?: return ""
        val rawHtml = ioMutex.withLock {
            chapterHtmlCache[chapterIndex] ?: chapter.inlineHtml ?: run {
                val zf = epubArchive
                if (zf != null) readZipEntry(zf, chapter.assetPath)?.let { decodeHtmlBytes(it) }.orEmpty() else ""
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
                    val loaded = readZipEntry(zf, next.assetPath)?.let { decodeHtmlBytes(it) } ?: return@withLock
                    chapterHtmlCache[nextIndex] = loaded
                }
            }
        }
    }

    private fun buildInjectedChapterHtml(
        rawHtml: String,
        chapterHref: String,
        settings: RflSettings,
        allowBookJs: Boolean,
        targetContrastRatio: Float = 7.0f,
        eyeComfort: Boolean = false,
        startAtEnd: Boolean = false,
        theme: ReflowThemeSpec? = null
    ): String {
        val doc = Jsoup.parse(rawHtml)
        if (!allowBookJs) {
            doc.select("script").remove()
        }
        rewriteChapterResourceUrls(doc, chapterHref)

        // Native lazy-loading only decodes media when it intersects the scroll
        // viewport. PAGE mode never scrolls (it slides the multi-column body with
        // a transform), so a `loading="lazy"` image past page one is never
        // considered visible and stays blank forever. Load everything eagerly.
        doc.select("[loading]").forEach { el ->
            if (el.localTagName() in setOf("img", "iframe", "video", "audio", "source", "track", "embed")) {
                el.removeAttr("loading")
            }
        }
        // Some EPUB generators defer the real URL into a data-* attribute for a
        // JavaScript lazy-loader. With book JS disabled those images never load,
        // so promote the deferred source into the real one.
        doc.select("img").forEach { img ->
            if (img.attr("src").isBlank()) {
                val deferred = listOf(
                    "data-src", "data-original", "data-lazy-src", "data-original-src"
                ).firstNotNullOfOrNull { key ->
                    img.attr(key).takeIf { it.isNotBlank() }
                }
                if (deferred != null) {
                    img.attr("src", toAssetUrl(deferred, normalizeRelativePath(chapterHref).substringBeforeLast('/', "")))
                }
            }
        }

        val effectiveLang = settings.hyphenationLanguage.ifBlank { metadata.language.ifBlank { "en" } }
        doc.selectFirst("html")?.attr("lang", effectiveLang)

        val themeSpec = theme ?: ReflowThemeSpec(
            bgHex = settings.primaryBgColorHex(),
            textHex = null,
            linkHex = null,
            accentHex = null,
            contrastRatio = targetContrastRatio,
            eyeComfort = eyeComfort
        )
        val themeVars = ReflowThemeCss.resolve(themeSpec)
        // The native layer paints background/wallpaper; the page itself stays transparent.
        val primaryBg = "transparent"
        val textHexCss = "var(--krazy-fg)"
        val linkHexCss = "var(--krazy-link)"
        val isRfxl = metadata.isFixedLayoutRfxl

        // Books often ship their own viewport (fixed width or initial-scale) which
        // makes the layout viewport wider than the WebView, so text spills past the
        // right margin in PAGE mode. Pin reflowable documents to device width.
        if (!isRfxl) {
            doc.select("meta[name=viewport]").remove()
            doc.head().appendElement("meta")
                .attr("name", "viewport")
                .attr("content", "width=device-width, initial-scale=1.0, maximum-scale=1.0, user-scalable=no")
        }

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
        val hasExplicitFontFace = useCustomFont || fontFace != RflFontFace.BOOK_DEFAULT

        // Resolve every custom font face (ttf/otf/ttc/otc, sibling files, collection
        // sub-fonts, target-role expansion, mono/duospace sub-fonts) and register
        // each face key in the asset path handler registry.
        val customFaces: List<CustomFontFaceSpec> = if (useCustomFont) resolveCustomFontFaces(customPath, context) else emptyList()
        for (f in customFaces) {
            customFontRegistry[f.fontKey] = f.sourceUriOrPath
        }
        if (useCustomFont) {
            // Base key for the custom path itself (kept for compatibility with the legacy single @font-face URL).
            val baseExt = customPath.substringAfterLast('.', "").lowercase(Locale.ROOT).ifBlank { "ttf" }
            val baseKey = Integer.toHexString(customPath.hashCode()) + "." + baseExt
            customFontRegistry[baseKey] = customPath
        }
        val customMonoFaces = customFaces.filter { it.isMonospaceOrDuospace }
        val monoWiringCss = if (customMonoFaces.isNotEmpty()) {
            "\npre, code, kbd, samp { font-family: 'KrazyCustomMono', monospace !important; }"
        } else {
            ""
        }
        val fontFaceCss = when {
            useCustomFont -> {
                if (customFaces.isNotEmpty()) {
                    buildMultiFaceCss(customFaces) + monoWiringCss
                } else {
                    // No faces could be resolved (unexpected custom path): keep the legacy single @font-face.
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
            useCustomFont -> {
                val base = "font-family: 'KrazyCustomFont', serif !important;"
                if (customMonoFaces.isNotEmpty()) base + " pre, code, kbd, samp { font-family: 'KrazyCustomMono', monospace !important; }"
                else base
            }
            fontFace != RflFontFace.BOOK_DEFAULT -> "font-family: ${fontFace.cssFamily} !important;"
            else -> ""
        }

        // Headings, spans and inline styles must not override the chosen face.
        val fontInheritCss = if (hasExplicitFontFace) {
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
        // Scroll mode lays content out inside #kb-clip/#kb-flow. Horizontal PAGE mode keeps
        // <body> as the multi-column pager: nested multicol fragmentainers do not paint
        // reliably in Android WebView (the blank-page regression), so paging stays on body.
        // Both modes still share the exact same typography and margin values below.
        if (!isRfxl && !isHorizontalPaginated && bodyEl != null && doc.getElementById("kb-clip") == null) {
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
            val fontInheritRule = if (hasExplicitFontFace) {
                "body *:not(pre):not(code):not(kbd):not(samp) { font-family: inherit !important; }"
            } else {
                ""
            }
            // <body> is the multi-column pager. Typography/margins use the exact same
            // rem/em values that scroll mode applies to #kb-flow; only the viewport and
            // column geometry are expressed in px (CSS fallback here + bridge script).
            """
            $fontFaceCss
            html {
                margin: 0 !important;
                padding: 0 !important;
                width: 100vw !important;
                height: 100vh !important;
                overflow: hidden !important;
                background-color: $primaryBg !important;
                -webkit-text-size-adjust: 100% !important;
                text-size-adjust: 100% !important;
                font-size: 16px !important;
            }
            html body {
                margin: 0 !important;
                padding: ${mTop}rem ${mRight}rem ${mBottom}rem ${mLeft}rem !important;
                box-sizing: border-box !important;
                width: 100vw !important;
                height: 100vh !important;
                overflow: visible !important;
                column-width: calc(100vw - ${padHRem}rem) !important;
                -webkit-column-width: calc(100vw - ${padHRem}rem) !important;
                column-gap: ${padHRem}rem !important;
                -webkit-column-gap: ${padHRem}rem !important;
                column-fill: auto !important;
                -webkit-column-fill: auto !important;
                transform-origin: 0 0 !important;
                -webkit-transform-origin: 0 0 !important;
                will-change: transform;
                backface-visibility: hidden;
                background-color: $primaryBg !important;
                background-image: none !important;
                color: $textHexCss !important;
                -webkit-text-fill-color: $textHexCss !important;
                $fontFamilyRule
                font-size: ${fontSizeEm}rem !important;
                line-height: $lineHeightEm !important;
                $hyphensCss
                overflow-wrap: break-word !important;
                word-wrap: break-word !important;
            }
            body *, body *::before, body *::after {
                break-before: auto !important;
                break-after: auto !important;
                page-break-before: auto !important;
                page-break-after: auto !important;
                column-span: none !important;
            }
            /* Colour on every container. font-size / line-height stay forced only on
               block text elements; div and span are left alone so drop caps and other
               em-sized inline spans keep the book's own em values. */
            body p, body li, body blockquote, body div, body section, body article, body span {
                color: $textHexCss !important;
                -webkit-text-fill-color: $textHexCss !important;
            }
            body p, body li, body blockquote, body section, body article {
                font-size: inherit !important;
                line-height: inherit !important;
            }
            $fontInheritRule
            body p {
                margin-top: 0 !important;
                margin-bottom: ${paraSpacingEm}em !important;
                text-indent: ${paraIndentEm}em !important;
                break-inside: auto !important;
            }
            /* Drop caps (and normal typography) expect the first paragraph to be
               flush with the margin; forcing an indent on it pushed the line of
               text into the floated initial letter. */
            body p:first-of-type,
            body p[class*="drop" i],
            body p[class*="first" i],
            body [class*="dropcap" i] p:first-child,
            body [class*="drop-cap" i] p:first-child {
                text-indent: 0 !important;
            }
            /* Fixed-width wrappers inside many EPUBs caused the column to be
               wider than the page, painting text over the right margin. */
            html, body {
                max-width: 100vw !important;
            }
            body > div, body > section, body > article, body > main, body > table,
            body div, body section, body article, body main {
                max-width: 100% !important;
                box-sizing: border-box !important;
            }
            body table {
                max-width: 100% !important;
            }
            body h1, body h2, body h3, body h4, body h5, body h6 {
                color: $textHexCss !important;
                -webkit-text-fill-color: $textHexCss !important;
                break-after: avoid !important;
                page-break-after: avoid !important;
            }
            /* Replaced content cannot split, so forcing break-inside:avoid on an
               image taller than the column made Chromium drop it from the column
               flow entirely (empty space, no picture). Cap the height to the usable
               column height (--kb-colh is set by the bridge), let it scale naturally,
               and do not request an avoid-break on the image or its wrapper. */
            html body img, html body svg, html body video, html body canvas {
                display: block !important;
                max-width: 100% !important;
                max-height: var(--kb-colh, calc(100vh - ${padVRem}rem - 4px)) !important;
                width: auto !important;
                height: auto !important;
                object-fit: contain !important;
                margin-left: auto !important;
                margin-right: auto !important;
                break-inside: auto !important;
                page-break-inside: auto !important;
            }
            html body figure, html body picture {
                max-width: 100% !important;
                break-inside: auto !important;
                page-break-inside: auto !important;
            }
            body pre, body code {
                white-space: pre-wrap !important;
                overflow-wrap: anywhere !important;
                break-inside: avoid !important;
            }
            body a[href] {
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
                "background-image: repeating-linear-gradient(to bottom, transparent 0, transparent calc(100vh - 2px), var(--krazy-divider) calc(100vh - 1px), transparent 100vh);"
            } else {
                ""
            }
            val bodyFontOverride = if (hasExplicitFontFace) {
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
                -webkit-text-size-adjust: 100% !important;
                text-size-adjust: 100% !important;
                font-size: 16px !important;
            }
            #kb-clip {
                background-color: transparent !important;
                color: $textHexCss !important;
                -webkit-text-fill-color: $textHexCss !important;
                box-sizing: border-box !important;
                overflow-wrap: break-word;
            }
            /* Typography and margins belong to the inner flow ONLY. Applying the
               same em-based font-size and rem padding to both #kb-clip and its
               child #kb-flow multiplied the user's font size (em compounds) and
               doubled every margin, so scrolled text drifted far away from the
               value shown in the settings sheet and from Page mode. */
            #kb-flow {
                background-color: transparent !important;
                color: $textHexCss !important;
                -webkit-text-fill-color: $textHexCss !important;
                $fontFamilyRule
                font-size: ${fontSizeEm}rem !important;
                line-height: $lineHeightEm !important;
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
        val startAtEndFlag = if (isHorizontalPaginated && startAtEnd) "true" else "false"
        val bridgeScript = """
            <script>
            (function() {
                if (window.__krazyReaderInstalled) return;
                window.__krazyReaderInstalled = true;
                window.__krazyHorizontalMode = $horizontalModeFlag;
                window.__krazyPageIndex = 0;
                window.__krazyTotalPages = 0;
                window.__krazyCols = $colsCfg;
                window.__krazyStride = 0;
                // Position pins. The page count keeps changing while images and fonts load,
                // so "go to last page / fraction / anchor" is re-applied on every measure pass
                // until the reader turns a page (which releases the pins).
                window.__krazyPinEnd = $startAtEndFlag;
                window.__krazyPinFrac = -1;
                window.__krazyPinAnchor = '';
                var __measureTimer = 0;

                var CFG = { mt: $mTop, mb: $mBottom, ml: $mLeft, mr: $mRight };
                function viewW() { return window.innerWidth || document.documentElement.clientWidth || 1; }
                function viewH() { return window.innerHeight || document.documentElement.clientHeight || 1; }
                function put(el, k, v) { try { el.style.setProperty(k, v, 'important'); } catch (e) {} }
                function remPx() {
                    var fs = 16;
                    try { fs = parseFloat(window.getComputedStyle(document.documentElement).fontSize) || 16; } catch (e) {}
                    return fs;
                }
                function releasePins() {
                    window.__krazyPinEnd = false;
                    window.__krazyPinFrac = -1;
                    window.__krazyPinAnchor = '';
                }

                function pagerEl() { return document.body; }

                // Apply explicit pixel geometry so the multi-column fragmentainer is exactly the
                // viewport height. Padding/typography stay in CSS (rem/em) so PAGE mode matches
                // scroll mode exactly; only viewport and column geometry are set in px here.
                function applyBodyLayout() {
                    if (!window.__krazyHorizontalMode) return false;
                    var b = pagerEl();
                    if (!b) return false;
                    var w = viewW();
                    var h = viewH();
                    if (w < 50 || h < 50) return false;
                    var rem = remPx();
                    var ml = Math.round(CFG.ml * rem), mr = Math.round(CFG.mr * rem);
                    var mt = Math.round(CFG.mt * rem), mb = Math.round(CFG.mb * rem);
                    var gap = ml + mr;
                    var colW = Math.max(40, w - gap);
                    var de = document.documentElement;
                    put(de, 'width', w + 'px');
                    put(de, 'height', h + 'px');
                    put(de, 'overflow', 'hidden');
                    put(de, '--kb-colh', Math.max(40, h - mt - mb - 4) + 'px');
                    put(b, 'box-sizing', 'border-box');
                    put(b, 'display', 'block');
                    put(b, 'float', 'none');
                    put(b, 'margin', '0');
                    put(b, 'padding-top', mt + 'px');
                    put(b, 'padding-bottom', mb + 'px');
                    put(b, 'padding-left', ml + 'px');
                    put(b, 'padding-right', mr + 'px');
                    put(b, 'width', w + 'px');
                    put(b, 'height', h + 'px');
                    put(b, 'max-width', w + 'px');
                    put(b, 'overflow', 'visible');
                    put(b, 'transform', 'none');
                    put(b, 'column-count', 'auto');
                    put(b, '-webkit-column-count', 'auto');
                    put(b, 'column-width', colW + 'px');
                    put(b, '-webkit-column-width', colW + 'px');
                    put(b, 'column-gap', gap + 'px');
                    put(b, '-webkit-column-gap', gap + 'px');
                    put(b, 'column-fill', 'auto');
                    put(b, '-webkit-column-fill', 'auto');
                    window.__krazyStride = colW + gap;
                    window.__krazyTotalPages = 0;
                    return true;
                }

                function strideWidth() {
                    if (window.__krazyStride > 0) return window.__krazyStride;
                    return viewW();
                }

                function notify(idx, total) {
                    try {
                        if (window.KrazyBridge && window.KrazyBridge.onSubPageChanged) {
                            window.KrazyBridge.onSubPageChanged(idx | 0, Math.max(1, total | 0));
                        }
                    } catch (e) {}
                }

                function totalColumnWidth() {
                    var b = pagerEl();
                    if (!b) return 0;
                    var w = Math.max(b.scrollWidth || 0, b.offsetWidth || 0, b.clientWidth || 0);
                    try {
                        var box = b.getBoundingClientRect();
                        var kids = b.children || [];
                        for (var i = 0; i < kids.length; i++) {
                            var r = kids[i].getBoundingClientRect();
                            var right = r.right - box.left;
                            if (right > w) w = right;
                        }
                    } catch (e) {}
                    return w;
                }

                function countPages() {
                    if (!window.__krazyHorizontalMode) return countScrollPages();
                    var stride = strideWidth();
                    if (!(stride > 0)) stride = viewW();
                    var sw = totalColumnWidth();
                    if (sw <= 0) return 1;
                    return Math.max(1, Math.round(sw / stride));
                }

                function scrollViewportHeight() {
                    return Math.max(viewH(), 100);
                }

                function countScrollPages() {
                    var de = document.documentElement;
                    var body = document.body;
                    var sh = Math.max(
                        de ? (de.scrollHeight || 0) : 0,
                        body ? (body.scrollHeight || 0) : 0
                    );
                    if (!(sh > 0)) return 1;
                    return Math.max(1, Math.ceil(sh / scrollViewportHeight()));
                }

                function currentScrollPage(total) {
                    var de = document.documentElement;
                    var body = document.body;
                    var top = window.pageYOffset || (de ? de.scrollTop : 0) || (body ? body.scrollTop : 0) || 0;
                    return clampPage(Math.floor(top / scrollViewportHeight()), total);
                }

                // Page turns must be instant. Measuring the full multi-column
                // layout forces a synchronous reflow of every body child, so it
                // is only done when the layout can actually have changed (measure
                // pass, resize, image/font load) and cached for navigation.
                function cachedPages() {
                    if (!window.__krazyHorizontalMode) return 1;
                    if (window.__krazyTotalPages > 0) return window.__krazyTotalPages;
                    window.__krazyTotalPages = countPages();
                    return window.__krazyTotalPages;
                }

                function clampPage(n, total) {
                    var t = Math.max(1, total | 0);
                    return Math.max(0, Math.min(t - 1, n | 0));
                }

                // Only valid while the pager transform is 'none' (i.e. inside krazyMeasure,
                // right after applyBodyLayout), so rect.left is the untransformed column position.
                function anchorPageUntransformed(id, total) {
                    try {
                        var el = document.getElementById(id);
                        if (!el) {
                            var named = document.getElementsByName(id);
                            el = named && named.length ? named[0] : null;
                        }
                        if (!el) return -1;
                        var stride = strideWidth();
                        if (!(stride > 0)) return -1;
                        var r = el.getBoundingClientRect();
                        return Math.max(0, Math.min(total - 1, Math.floor(r.left / stride)));
                    } catch (e) { return -1; }
                }

                function applyPage(idx, total) {
                    var b = pagerEl();
                    if (!b) return;
                    if (window.__krazyHorizontalMode) {
                        var stride = strideWidth();
                        var x = idx > 0 ? Math.round(-idx * stride) : 0;
                        b.style.transform = 'translateX(' + x + 'px)';
                        b.style.webkitTransform = 'translateX(' + x + 'px)';
                    }
                    notify(idx, total);
                }

                window.krazyMeasure = function() {
                    if (!window.__krazyHorizontalMode) {
                        var scrollTotal = countScrollPages();
                        var scrollIdx = currentScrollPage(scrollTotal);
                        window.__krazyTotalPages = scrollTotal;
                        window.__krazyPageIndex = scrollIdx;
                        window.__krazyLastReportedTotal = scrollTotal;
                        notify(scrollIdx, scrollTotal);
                        return scrollTotal;
                    }
                    applyBodyLayout();
                    window.__krazyTotalPages = countPages();
                    var total = window.__krazyTotalPages;
                    var idx;
                    if (window.__krazyPinEnd) {
                        idx = Math.max(0, total - 1);
                    } else if (window.__krazyPinAnchor) {
                        var ap = anchorPageUntransformed(window.__krazyPinAnchor, total);
                        idx = ap >= 0 ? ap : clampPage(window.__krazyPageIndex, total);
                    } else if (window.__krazyPinFrac >= 0) {
                        idx = Math.min(total - 1, Math.floor(window.__krazyPinFrac * total));
                    } else {
                        idx = clampPage(window.__krazyPageIndex, total);
                    }
                    window.__krazyPageIndex = idx;
                    applyPage(idx, total);
                    return total;
                };

                window.krazyGoSubPage = function(idx) {
                    if (!window.__krazyHorizontalMode) return false;
                    releasePins();
                    var total = cachedPages();
                    window.__krazyPageIndex = clampPage(idx, total);
                    applyPage(window.__krazyPageIndex, total);
                    return true;
                };

                // Land on the last page and stay there while the page count settles.
                window.krazyGoLastSubPage = function() {
                    if (!window.__krazyHorizontalMode) {
                        try { window.scrollTo(0, Math.max(0, (document.documentElement.scrollHeight || 0) - viewH())); } catch (e) {}
                        return true;
                    }
                    window.__krazyPinEnd = true;
                    window.__krazyPinFrac = -1;
                    window.__krazyPinAnchor = '';
                    window.krazyMeasure();
                    return true;
                };
                window.krazyGoToLastPage = window.krazyGoLastSubPage;

                window.krazyNextSubPage = function() {
                    if (!window.__krazyHorizontalMode) return false;
                    var total = cachedPages();
                    if (window.__krazyPageIndex + 1 < total) {
                        releasePins();
                        window.__krazyPageIndex += 1;
                        applyPage(window.__krazyPageIndex, total);
                        return true;
                    }
                    return false;
                };

                window.krazyPrevSubPage = function() {
                    if (!window.__krazyHorizontalMode) return false;
                    if (window.__krazyPageIndex > 0) {
                        releasePins();
                        var total = cachedPages();
                        window.__krazyPageIndex -= 1;
                        applyPage(window.__krazyPageIndex, total);
                        return true;
                    }
                    return false;
                };

                // Keeps the fraction pinned across later layout changes until the reader turns a page.
                window.krazyGoToProgress = function(fraction) {
                    var frac = Math.max(0, Math.min(1, Number(fraction) || 0));
                    if (!window.__krazyHorizontalMode) {
                        try {
                            var maxY = Math.max(0, (document.documentElement.scrollHeight || 0) - viewH());
                            window.scrollTo(0, Math.round(maxY * frac));
                        } catch (e) {}
                        return true;
                    }
                    window.__krazyPinEnd = false;
                    window.__krazyPinAnchor = '';
                    window.__krazyPinFrac = frac;
                    window.krazyMeasure();
                    return true;
                };

                // Returns false when the element does not exist so the caller can fall back.
                window.krazyScrollToAnchor = function(id) {
                    try {
                        if (!id) return false;
                        var el = document.getElementById(id);
                        if (!el) {
                            var named = document.getElementsByName(id);
                            el = named && named.length ? named[0] : null;
                        }
                        if (!el) return false;
                        if (!window.__krazyHorizontalMode) {
                            el.scrollIntoView();
                            return true;
                        }
                        window.__krazyPinEnd = false;
                        window.__krazyPinFrac = -1;
                        window.__krazyPinAnchor = id;
                        window.krazyMeasure();
                        return true;
                    } catch (e) { return false; }
                };

                window.krazyExtractVisiblePageText = function(includeCode) {
                    var root = document.body;
                    if (!root) return '';
                    var selector = includeCode ? 'h1,h2,h3,h4,p,li,blockquote,pre,code' : 'h1,h2,h3,h4,p,li,blockquote';
                    var blocks = root.querySelectorAll(selector);
                    var vw = Math.max(viewW(), 100);
                    var vh = Math.max(viewH(), 100);
                    var visible = [];
                    for (var i = 0; i < blocks.length; i++) {
                        var el = blocks[i];
                        if (el.getAttribute('aria-hidden') === 'true') continue;
                        if (!includeCode && el.closest('pre,code,script,style,noscript,svg')) continue;
                        var cs = window.getComputedStyle ? window.getComputedStyle(el) : null;
                        if (cs && (cs.display === 'none' || cs.visibility === 'hidden' || cs.opacity === '0')) continue;
                        var rect = el.getBoundingClientRect();
                        if (rect.width > 0 && rect.height > 0 &&
                            rect.right > 0 && rect.left < vw &&
                            rect.bottom > 0 && rect.top < vh) {
                            var t = (el.innerText || el.textContent || '').replace(/\s+/g, ' ').trim();
                            if (t.length > 0) visible.push(t);
                        }
                    }
                    if (visible.length === 0) {
                        var clone = root.cloneNode(true);
                        var bad = clone.querySelectorAll('script,style,pre,code,noscript,svg');
                        for (var j = 0; j < bad.length; j++) bad[j].remove();
                        return (clone.innerText || clone.textContent || '').trim();
                    }
                    return visible.join('. ');
                };

                window.krazyApplyTheme = function(fg, link, accent, selection, divider) {
                    try {
                        var r = document.documentElement;
                        if (fg) r.style.setProperty('--krazy-fg', fg);
                        if (link) r.style.setProperty('--krazy-link', link);
                        if (accent) r.style.setProperty('--krazy-accent', accent);
                        if (selection) r.style.setProperty('--krazy-selection', selection);
                        if (divider) r.style.setProperty('--krazy-divider', divider);
                        if (window.KrazyBridge && window.KrazyBridge.onThemeApplied) window.KrazyBridge.onThemeApplied();
                    } catch (e) {}
                };

                function scheduleMeasure() {
                    clearTimeout(__measureTimer);
                    __measureTimer = setTimeout(function() { try { window.krazyMeasure(); } catch (e) {} }, 60);
                }

                function reportSelection() {
                    try {
                        var sel = window.getSelection();
                        var text = sel ? sel.toString().trim() : '';
                        if (window.KrazyBridge) window.KrazyBridge.onSelectionChanged(text);
                        if (window.KrazyBridge && sel && sel.rangeCount > 0) {
                            var r = sel.getRangeAt(0).getBoundingClientRect();
                            if (text) window.KrazyBridge.onSelectionRect(r.left, r.top, r.right, r.bottom);
                        }
                    } catch (e) {}
                }
                document.addEventListener('selectionchange', reportSelection);
                document.addEventListener('touchend', function() { setTimeout(reportSelection, 60); }, { passive: true });
                document.addEventListener('click', function(e) {
                    try {
                        var target = e.target.closest('a');
                        if (target && target.getAttribute('href')) {
                            var href = target.getAttribute('href');
                            if (window.KrazyBridge) {
                                e.preventDefault();
                                window.KrazyBridge.onLinkClicked(href);
                            }
                        }
                    } catch (err) {}
                }, true);

                function bindImage(img) {
                    if (!img || img.__kkBound) return;
                    img.__kkBound = true;
                    var retries = 0;
                    img.addEventListener('load', function() { scheduleMeasure(); });
                    img.addEventListener('error', function() {
                        // A failed asset request is often transient (concurrent
                        // extraction or a slow font/image); retry before giving up.
                        var src = img.getAttribute('src');
                        if (retries < 2 && src) {
                            retries++;
                            setTimeout(function() {
                                try { img.setAttribute('src', src); } catch (e) {}
                            }, 200 * retries);
                        }
                        scheduleMeasure();
                    });
                    if (img.complete) scheduleMeasure();
                }
                function bindAllImages() {
                    var imgs = document.querySelectorAll('img');
                    for (var i = 0; i < imgs.length; i++) bindImage(imgs[i]);
                }
                bindAllImages();
                if (window.MutationObserver) {
                    var imageObserver = new MutationObserver(function(mutations) {
                        var changed = false;
                        for (var i = 0; i < mutations.length; i++) {
                            if (mutations[i].type === 'attributes') { changed = true; continue; }
                            var nodes = mutations[i].addedNodes || [];
                            for (var j = 0; j < nodes.length; j++) {
                                var node = nodes[j];
                                if (node.nodeType !== 1) continue;
                                if (node.tagName === 'IMG') { bindImage(node); changed = true; }
                                else if (node.querySelectorAll) {
                                    var nested = node.querySelectorAll('img');
                                    for (var k = 0; k < nested.length; k++) { bindImage(nested[k]); changed = true; }
                                }
                            }
                        }
                        if (changed) scheduleMeasure();
                    });
                    imageObserver.observe(document.documentElement || document.body, {
                        childList: true,
                        subtree: true,
                        attributes: true,
                        attributeFilter: ['src', 'srcset']
                    });
                }
                if (document.fonts) {
                    if (document.fonts.ready) document.fonts.ready.then(function() { scheduleMeasure(); });
                    if (document.fonts.addEventListener) document.fonts.addEventListener('loadingdone', function() { scheduleMeasure(); });
                }
                window.addEventListener('load', function() {
                    scheduleMeasure();
                    setTimeout(scheduleMeasure, 250);
                    setTimeout(scheduleMeasure, 800);
                });
                window.addEventListener('resize', function() { scheduleMeasure(); });

                var __krazyScrollTimer = 0;
                function scheduleScrollNotify() {
                    if (window.__krazyHorizontalMode || __krazyScrollTimer) return;
                    __krazyScrollTimer = setTimeout(function() {
                        __krazyScrollTimer = 0;
                        try {
                            var total = countScrollPages();
                            var idx = currentScrollPage(total);
                            if (window.__krazyPageIndex !== idx || window.__krazyLastReportedTotal !== total) {
                                window.__krazyTotalPages = total;
                                window.__krazyPageIndex = idx;
                                window.__krazyLastReportedTotal = total;
                                notify(idx, total);
                            }
                        } catch (e) {}
                    }, 60);
                }
                window.addEventListener('scroll', scheduleScrollNotify, { passive: true });

                // Entering from the next chapter: pin to the last page immediately so the
                // first page never flashes; later measure passes keep it pinned.
                if (window.__krazyPinEnd) {
                    try { window.krazyMeasure(); } catch (e) {}
                }

                try {
                    if (window.KrazyBridge && window.KrazyBridge.onThemeRequested) window.KrazyBridge.onThemeRequested();
                } catch (e) {}


                setTimeout(function() { try { window.krazyMeasure(); } catch (e) {} }, 80);
                setTimeout(function() { try { window.krazyMeasure(); } catch (e) {} }, 300);
                setTimeout(function() { try { window.krazyMeasure(); } catch (e) {} }, 900);
            })();
            </script>
        """.trimIndent()

        doc.head().append("<style id=\"krazy-reader-theme-vars\">${ReflowThemeCss.rootCss(themeVars)}</style>")
        doc.head().append("<style id=\"krazy-reader-theme\">$rfxlStyle</style>")
        doc.body().append(bridgeScript)
        return doc.outerHtml()
    }

    /**
     * Rewrites every relative resource reference in the chapter against the
     * chapter's own location inside the book, producing absolute asset URLs.
     *
     * Without this, an XHTML chapter such as `OEBPS/Text/chapter1.xhtml` that
     * references `../Images/foo.jpg` was requested from the asset root as
     * `/book/../Images/foo.jpg`, so only images that happened to sit at the
     * archive root (usually just a few tiny icons) ever loaded.
     */
    private fun rewriteChapterResourceUrls(doc: org.jsoup.nodes.Document, chapterHref: String) {
        val chapterDir = normalizeRelativePath(chapterHref).substringBeforeLast('/', "")
        for (el in doc.allElements) {
            val tag = el.localTagName()

            if (tag in srcTags && el.hasAttr("src")) {
                val value = el.attr("src")
                if (value.isNotBlank()) el.attr("src", toAssetUrl(value, chapterDir))
            }

            if (tag in srcsetTags && el.hasAttr("srcset")) {
                el.attr("srcset", rewriteSrcset(el.attr("srcset"), chapterDir))
            }

            if (tag == "image") {
                if (el.hasAttr("xlink:href")) {
                    el.attr("xlink:href", toAssetUrl(el.attr("xlink:href"), chapterDir))
                }
                if (el.hasAttr("href")) {
                    el.attr("href", toAssetUrl(el.attr("href"), chapterDir))
                }
            }

            if (tag == "link" && el.hasAttr("href")) {
                val isStylesheet = el.attr("rel")
                    .split(Regex("\\s+"))
                    .any { it.equals("stylesheet", ignoreCase = true) }
                if (isStylesheet) {
                    el.attr("href", toAssetUrl(el.attr("href"), chapterDir))
                }
            }

            if (el.hasAttr("style")) {
                val style = el.attr("style")
                if (style.contains("url(", ignoreCase = true)) {
                    el.attr("style", rewriteCssUrls(style, chapterDir))
                }
            }
        }

        for (styleEl in doc.select("style")) {
            val css = runCatching { styleEl.data() }.getOrNull().orEmpty()
            if (css.contains("url(", ignoreCase = true)) {
                styleEl.text(rewriteCssUrls(css, chapterDir))
            }
        }
    }

    private fun toAssetUrl(raw: String, baseDir: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return raw
        val lower = trimmed.lowercase(Locale.ROOT)
        if (lower.startsWith("http://") || lower.startsWith("https://") ||
            lower.startsWith("data:") || lower.startsWith("blob:") ||
            lower.startsWith("file:") || lower.startsWith("mailto:") ||
            lower.startsWith("tel:") || lower.startsWith("javascript:") ||
            lower.startsWith("about:") || lower.startsWith("//") ||
            trimmed.startsWith("#") ||
            trimmed.startsWith(ASSET_ORIGIN) || trimmed.startsWith("krazy/")
        ) return raw

        val fragment = trimmed.substringAfter('#', "")
        val withoutFragment = trimmed.substringBefore('#')
        val query = withoutFragment.substringAfter('?', "")
        val pathPart = withoutFragment.substringBefore('?')
        val resolved = resolveAssetPath(baseDir, pathPart)
        if (resolved.isEmpty()) return raw

        val suffix = if (query.isNotEmpty()) "?$query" else ""
        val base = ASSET_ORIGIN + resolved + suffix
        return if (fragment.isNotEmpty()) "$base#$fragment" else base
    }

    private fun resolveAssetPath(baseDir: String, rawPath: String): String {
        val clean = rawPath.replace('\\', '/')
        val combined = when {
            clean.startsWith("/") -> clean
            baseDir.isEmpty() -> clean
            else -> "$baseDir/$clean"
        }
        val stack = ArrayDeque<String>()
        for (part in combined.split('/')) {
            when (part) {
                "", "." -> Unit
                ".." -> if (stack.isNotEmpty()) stack.removeLast()
                else -> stack.addLast(part)
            }
        }
        return stack.joinToString("/")
    }

    private fun rewriteSrcset(value: String, baseDir: String): String {
        if (value.isBlank()) return value
        if (value.contains("data:", ignoreCase = true)) return value
        return value.split(',').joinToString(", ") { candidate ->
            val trimmed = candidate.trim()
            if (trimmed.isEmpty()) {
                trimmed
            } else {
                val splitAt = trimmed.indexOfFirst { it.isWhitespace() }
                if (splitAt < 0) {
                    toAssetUrl(trimmed, baseDir)
                } else {
                    toAssetUrl(trimmed.substring(0, splitAt), baseDir) + trimmed.substring(splitAt)
                }
            }
        }
    }

    private fun rewriteCssUrls(css: String, baseDir: String): String {
        if (css.isEmpty() || !css.contains("url(", ignoreCase = true)) return css
        return CSS_URL_RE.replace(css) { match ->
            val quote = match.groupValues[1]
            val url = match.groupValues[2]
            "url($quote${toAssetUrl(url, baseDir)}$quote)"
        }
    }

    fun createAssetPathHandler(): WebViewAssetLoader.PathHandler {
        // Binary responses: no charset, explicit 200 + CORS so images/fonts load
        // regardless of the page origin. Matches the KrazySuite asset handler.
        fun binaryResponse(mime: String, stream: InputStream) = WebResourceResponse(
            mime,
            null,
            200,
            "OK",
            mapOf(
                "Access-Control-Allow-Origin" to "*",
                "Cache-Control" to "public, max-age=31536000, immutable"
            ),
            stream
        )

        return WebViewAssetLoader.PathHandler { path ->
            val clean = normalizeRelativePath(path)

            if (clean.startsWith("krazy-user-font/")) {
                // Strip any fragment/query so registry lookups match the plain key.
                val fontKey = clean.removePrefix("krazy-user-font/").substringBefore('#').substringBefore('?')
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
                    return@PathHandler binaryResponse(guessAssetMime(clean), stream)
                }
            }

            val bytes = cachedAsset(clean)
                ?: resourceMap[clean]
                ?: resourceMap[clean.substringAfterLast('/')]
                ?: epubArchive?.let { zf ->
                    readZipEntry(zf, clean) ?: readZipEntry(zf, resolveOpfPath(clean))
                }
                ?: return@PathHandler null

            val mime = guessAssetMime(clean)
            if (mime != "text/css") cacheAsset(clean, bytes)
            if (mime == "application/javascript" && !isJsAllowedFlag) {
                return@PathHandler WebResourceResponse("application/javascript", "UTF-8", ByteArrayInputStream(ByteArray(0)))
            }

            // Style sheets carry url(...) refs relative to their own location; rewrite
            // them the same way chapter HTML is rewritten so CSS images/fonts resolve.
            val served = if (mime == "text/css") {
                val cssDir = clean.substringBeforeLast('/', "")
                rewriteCssUrls(bytes.toString(Charsets.UTF_8), cssDir).toByteArray(Charsets.UTF_8)
            } else {
                bytes
            }

            val charset = when {
                mime.startsWith("text/") -> "UTF-8"
                mime == "application/javascript" -> "UTF-8"
                mime == "application/json" -> "UTF-8"
                mime.endsWith("+xml") || mime == "application/xml" -> "UTF-8"
                else -> null
            }
            WebResourceResponse(
                mime,
                charset,
                200,
                "OK",
                mapOf(
                    "Access-Control-Allow-Origin" to "*",
                    "Cache-Control" to "public, max-age=31536000, immutable"
                ),
                ByteArrayInputStream(served)
            )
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
            "bmp" -> "image/bmp"
            "avif" -> "image/avif"
            "apng" -> "image/apng"
            "svg" -> "image/svg+xml"
            "xhtml", "html", "htm" -> "application/xhtml+xml"
            "xml", "opf", "ncx" -> "application/xml"
            "json" -> "application/json"
            "txt" -> "text/plain"
            "mp3" -> "audio/mpeg"
            "m4a" -> "audio/mp4"
            "aac" -> "audio/aac"
            "ogg", "oga" -> "audio/ogg"
            "opus" -> "audio/opus"
            "wav" -> "audio/wav"
            "flac" -> "audio/flac"
            "mp4", "m4v" -> "video/mp4"
            "webm" -> "video/webm"
            "ogv" -> "video/ogg"
            "mov" -> "video/quicktime"
            "mkv" -> "video/x-matroska"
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
            !entry.isDirectory && imageExtensions.any { lower.endsWith(".$it") }
        }.map { it.path }
    }

    private fun readZipEntry(zf: SevenZipArchive, path: String): ByteArray? {
        val normalized = normalizeRelativePath(path)
        val entry = zf.find(normalized) ?: zf.find(path) ?: return null
        return runCatching { zf.read(entry, Int.MAX_VALUE) }.getOrNull()
    }

    private fun decodeHtmlBytes(bytes: ByteArray, fallbackCharset: Charset = Charsets.UTF_8): String {
        if (bytes.isEmpty()) return ""
        val charset = when {
            bytes.size >= 3 && bytes[0] == 0xEF.toByte() &&
                bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte() -> Charsets.UTF_8
            bytes.size >= 2 && bytes[0] == 0xFE.toByte() &&
                bytes[1] == 0xFF.toByte() -> Charsets.UTF_16BE
            bytes.size >= 2 && bytes[0] == 0xFF.toByte() &&
                bytes[1] == 0xFE.toByte() -> Charsets.UTF_16LE
            else -> {
                val head = bytes.copyOfRange(0, minOf(bytes.size, 2048))
                    .toString(Charsets.ISO_8859_1)
                val declared = Regex(
                    """(?:charset\s*=\s*["']?([A-Za-z0-9_\-:.]+)|encoding\s*=\s*["']([^"']+)["'])""",
                    RegexOption.IGNORE_CASE
                ).find(head)
                val name = declared?.groupValues?.getOrNull(1)?.takeIf { it.isNotBlank() }
                    ?: declared?.groupValues?.getOrNull(2)?.takeIf { it.isNotBlank() }
                if (name == null) fallbackCharset
                else runCatching { Charset.forName(name.trim()) }.getOrDefault(fallbackCharset)
            }
        }
        return bytes.toString(charset).removePrefix("\uFEFF")
    }

    private fun resolveOpfPath(href: String): String {
        val rel = normalizeRelativePath(href)
        if (opfBaseDir.isBlank()) return rel
        if (rel == opfBaseDir || rel.startsWith("$opfBaseDir/")) return rel
        return normalizeRelativePath("$opfBaseDir/$rel")
    }

    private fun peekChapterTitle(zf: SevenZipArchive, path: String, bookTitle: String? = null): String? {
        val bytes = readZipEntry(zf, path) ?: return null
        if (bytes.isEmpty()) return null
        return runCatching {
            HtmlSplitter.extractXhtmlTitle(decodeHtmlBytes(bytes), bookTitle)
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

    private data class ManifestItem(
        val id: String,
        val href: String,
        val mediaType: String,
        val properties: Set<String>
    )

    private data class ParsedOpf(
        val metadata: BookMetadata,
        val spineHrefs: List<String>,
        val navHref: String?,
        val ncxHref: String?,
        val coverHref: String?
    )

    private data class RawTocItem(
        val title: String,
        val path: String,
        val fragment: String,
        val level: Int
    )

    private data class MappedTocItem(
        val chapterIndex: Int,
        val title: String,
        val fragment: String,
        val level: Int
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
        var coverMetaId: String? = null
        var coverPropHref: String? = null
        val manifest = LinkedHashMap<String, ManifestItem>()
        val spineIds = mutableListOf<String>()
        var spineTocId: String? = null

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
                    if (metaName.equals("cover", ignoreCase = true) && content.isNotBlank()) {
                        coverMetaId = content
                    }
                    if (prop == "rendition:layout" && el.text().trim().equals("pre-paginated", true)) {
                        isRfxl = true
                    }
                }
                "item" -> {
                    val id = el.attr("id").trim()
                    val href = el.attr("href").trim()
                    val media = el.attr("media-type").trim()
                    val props = el.attr("properties").trim().split(Regex("\\s+"))
                        .filter { it.isNotBlank() }
                        .map { it.lowercase(Locale.ROOT) }
                        .toSet()
                    if (id.isNotBlank() && href.isNotBlank()) {
                        manifest[id] = ManifestItem(id, href, media, props)
                        if ("cover-image" in props && coverPropHref == null) coverPropHref = href
                    }
                }
                "spine" -> {
                    val tocId = el.attr("toc").trim()
                    if (tocId.isNotBlank()) spineTocId = tocId
                }
                "itemref" -> {
                    el.attr("idref").trim().takeIf { it.isNotBlank() }?.let { spineIds.add(it) }
                }
            }
        }

        val coverHref = coverPropHref
            ?: coverMetaId?.let { manifest[it]?.href }
            ?: manifest.values.firstOrNull { item ->
                val media = item.mediaType.lowercase(Locale.ROOT)
                media.startsWith("image/") && (
                    item.id.contains("cover", ignoreCase = true) ||
                        item.href.contains("cover", ignoreCase = true)
                    )
            }?.href

        val navItem = manifest.values.firstOrNull { item ->
            "nav" in item.properties && (
                item.mediaType.isBlank() ||
                    item.mediaType.contains("html", ignoreCase = true) ||
                    item.mediaType.contains("xml", ignoreCase = true)
                )
        } ?: manifest.values.firstOrNull { "nav" in it.properties }
            ?: manifest.values.firstOrNull { item ->
                val media = item.mediaType.lowercase(Locale.ROOT)
                (media == "application/xhtml+xml" || media == "text/html") && (
                    item.id.equals("nav", ignoreCase = true) ||
                        item.id.equals("toc", ignoreCase = true) ||
                        item.href.substringAfterLast('/').substringBeforeLast('.')
                            .let { it.equals("nav", true) || it.equals("toc", true) || it.contains("contents", true) }
                    )
            }

        val ncxItem = spineTocId?.let { manifest[it] }
            ?: manifest.values.firstOrNull { item ->
                val media = item.mediaType.lowercase(Locale.ROOT)
                media.contains("dtbncx") || media.contains("ncx")
            }
            ?: manifest.values.firstOrNull { it.href.lowercase(Locale.ROOT).endsWith(".ncx") }

        val spineHrefs = spineIds.mapNotNull { manifest[it]?.href }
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
        return ParsedOpf(meta, spineHrefs, navItem?.href, ncxItem?.href, coverHref)
    }

    private fun buildTocCfi(chapterIndex: Int, fragment: String): String =
        if (fragment.isBlank()) "chapter:$chapterIndex" else "chapter:$chapterIndex#$fragment"

    private fun resolveTocHref(href: String, documentPath: String): Pair<String, String>? {
        val raw = href.trim()
        if (raw.isEmpty()) return null
        val lower = raw.lowercase(Locale.ROOT)
        if (lower.startsWith("http:") || lower.startsWith("https:") ||
            lower.startsWith("mailto:") || lower.startsWith("javascript:") ||
            lower.startsWith("data:")
        ) return null

        val hashIdx = raw.indexOf('#')
        val pathPart = if (hashIdx >= 0) raw.substring(0, hashIdx) else raw
        val fragmentRaw = if (hashIdx >= 0) raw.substring(hashIdx + 1) else ""
        val queryIdx = pathPart.indexOf('?')
        val pathOnly = if (queryIdx >= 0) pathPart.substring(0, queryIdx) else pathPart
        val documentDir = documentPath.substringBeforeLast('/', "")
        val resolvedPath = when {
            pathOnly.isBlank() -> normalizeRelativePath(documentPath)
            pathOnly.startsWith("/") -> normalizeRelativePath(pathOnly)
            documentDir.isBlank() -> normalizeRelativePath(pathOnly)
            else -> normalizeRelativePath("$documentDir/$pathOnly")
        }
        val fragment = runCatching {
            URLDecoder.decode(fragmentRaw, "UTF-8")
        }.getOrDefault(fragmentRaw).trim()
        return resolvedPath to fragment
    }

    private fun Element.epubTypeTokens(): Set<String> {
        val tokens = HashSet<String>()
        for (attr in attributes()) {
            val key = attr.key.lowercase(Locale.ROOT)
            if (key == "epub:type" || key.endsWith(":type")) {
                attr.value.lowercase(Locale.ROOT).split(Regex("\\s+")).forEach { token ->
                    if (token.isNotBlank()) tokens.add(token)
                }
            }
        }
        return tokens
    }

    private fun parseNavToc(bytes: ByteArray, navPath: String): List<RawTocItem> {
        val text = decodeHtmlBytes(bytes)
        val doc = runCatching {
            Jsoup.parse(text, "", JsoupXmlParser.xmlParser())
        }.getOrElse { Jsoup.parse(text) }

        val navs = doc.select("nav")
        val tocNav = navs.firstOrNull { "toc" in it.epubTypeTokens() }
            ?: navs.firstOrNull { nav ->
                nav.attr("role").equals("doc-toc", ignoreCase = true) ||
                    nav.attr("id").equals("toc", ignoreCase = true)
            }
            ?: return emptyList()

        val out = ArrayList<RawTocItem>()

        fun walkList(list: Element, depth: Int) {
            val items = list.children().filter { it.localTagName() == "li" }
            for (li in items) {
                val anchor = li.select("a[href]").firstOrNull { it.closest("li") === li }
                if (anchor != null) {
                    val label = anchor.text().trim()
                    val href = anchor.attr("href").trim()
                    if (label.isNotBlank() && href.isNotBlank()) {
                        resolveTocHref(href, navPath)?.let { (path, fragment) ->
                            out.add(RawTocItem(label, path, fragment, depth))
                        }
                    }
                }
                val nestedLists = li.select("ol, ul").filter { it.closest("li") === li }
                for (nested in nestedLists) {
                    walkList(nested, depth + 1)
                }
            }
        }

        val topLists = tocNav.children().filter { it.localTagName() == "ol" || it.localTagName() == "ul" }
        if (topLists.isEmpty()) {
            tocNav.select("ol, ul").firstOrNull()?.let { walkList(it, 0) }
        } else {
            topLists.forEach { walkList(it, 0) }
        }
        return out
    }

    private fun parseNcxToc(bytes: ByteArray, ncxPath: String): List<RawTocItem> {
        val doc = Jsoup.parse(ByteArrayInputStream(bytes), "UTF-8", "", JsoupXmlParser.xmlParser())
        val navMap = doc.allElements.firstOrNull { it.localTagName() == "navmap" } ?: return emptyList()
        val out = ArrayList<RawTocItem>()

        fun walk(parent: Element, depth: Int) {
            val points = parent.children().filter { it.localTagName() == "navpoint" }
            for (point in points) {
                val label = point.children()
                    .firstOrNull { it.localTagName() == "navlabel" }
                    ?.text()?.trim().orEmpty()
                val src = point.children()
                    .firstOrNull { it.localTagName() == "content" }
                    ?.attr("src")?.trim().orEmpty()
                if (label.isNotBlank() && src.isNotBlank()) {
                    resolveTocHref(src, ncxPath)?.let { (path, fragment) ->
                        out.add(RawTocItem(label, path, fragment, depth))
                    }
                }
                walk(point, depth + 1)
            }
        }

        walk(navMap, 0)
        return out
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
        resolvedCoverPath = null
        synchronized(assetByteCacheLock) {
            assetByteCache.clear()
            assetByteCacheSize = 0L
        }
        runCatching { mobiAssetDir?.deleteRecursively() }
        mobiAssetDir = null
        runCatching { epubArchive?.close() }
        epubArchive = null
    }
}