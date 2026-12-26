package krazy.books.reader.engine.reflowable

import android.content.Context
import android.net.Uri
import krazy.books.crengine.CrengineLog
import krazy.books.crengine.CrengineDocument
import krazy.books.crengine.CrengineLayoutKey
import krazy.books.crengine.RenderedCrenginePage
import krazy.books.reader.engine.common.MemoryManager
import krazy.books.reader.model.BookFormat
import krazy.books.reader.model.BookMetadata
import krazy.books.reader.model.HyphenationMode
import krazy.books.reader.model.Locator
import krazy.books.reader.model.RflFontFace
import krazy.books.reader.model.RflDisplayMode
import krazy.books.reader.model.RflSettings
import krazy.books.reader.model.TocEntry
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import kotlin.math.roundToInt

class CrengineBookEngine(
    private val context: Context,
    uri: Uri,
    private val format: BookFormat,
    private val cacheKey: String? = null
) : Closeable, MemoryManager.Trimmable {

    companion object {
        private data class CacheEntry(
            val engine: CrengineBookEngine,
            var refs: Int
        )

        private val cacheLock = Any()
        private val cache = mutableMapOf<String, CacheEntry>()

        /**
         * KOReader-style refcounted document registry: acquiring an already-open document for the
         * same URI/format returns the live engine instead of reloading it from disk.
         */
        fun acquire(context: Context, uri: Uri, format: BookFormat): CrengineBookEngine {
            val key = uri.toString() + "|" + format.name
            synchronized(cacheLock) {
                cache[key]?.let { entry ->
                    entry.refs++
                    return entry.engine
                }
                val engine = CrengineBookEngine(context, uri, format, key)
                cache[key] = CacheEntry(engine, 1)
                return engine
            }
        }
    }

    @Volatile
    private var opened: Boolean = false

    private val document = CrengineDocument(context, uri, format.extensions.firstOrNull().orEmpty())
    private val backgroundPathCache = mutableMapOf<String, String?>()
    private var indexedLayoutVersion = -1

    var metadata: BookMetadata = BookMetadata(title = "Book", format = format)
        private set
    var tocEntries: List<TocEntry> = emptyList()
        private set
    var extractedImages: List<String> = emptyList()
        private set

    /** True for fixed-layout formats (PDF, XPS, SVG, DJVU) that CREngine renders natively without reflow. */
    val isFixedLayout: Boolean
        get() = format != BookFormat.EPUB && format != BookFormat.FB2 && format != BookFormat.MOBI &&
            format != BookFormat.DOCX && format != BookFormat.HTML && format != BookFormat.TXT &&
            format != BookFormat.MHTML && format != BookFormat.XHTML && format != BookFormat.RTF &&
            format != BookFormat.MD && format != BookFormat.CSV && format != BookFormat.ODT &&
            format != BookFormat.FODT && format != BookFormat.CHM

    /** Native document handle exposed for CREngine memory manager tracking. */
    val nativeHandle: Long
        get() = document.nativeHandle

    val pageCount: Int
        get() = document.pageCount.coerceAtLeast(1)
    val currentPage: Int
        get() = document.currentPage.coerceIn(0, (pageCount - 1).coerceAtLeast(0))
    val layoutVersion: Int
        get() = document.layoutVersion

    suspend fun open(): Pair<BookMetadata, List<TocEntry>> {
        if (opened) return metadata to tocEntries
        val info = document.open()
        val totalPages = info.pageCount.coerceAtLeast(1)
        val toc = if (info.tocTitles.isNotEmpty()) {
            info.tocTitles.indices.map { i ->
                val page = info.tocPages.getOrNull(i)?.coerceIn(0, totalPages - 1) ?: 0
                val label = info.tocTitles[i].ifBlank { "Chapter ${i + 1}" }
                TocEntry(
                    id = "toc-$i",
                    title = label,
                    locator = Locator(
                        progressFraction = fractionForPage(page, totalPages),
                        chapterIndex = i,
                        pageIndex = page,
                        entryIndex = i,
                        cfi = "page:$page",
                        chapterTitle = label
                    ),
                    level = info.tocLevels.getOrNull(i)?.coerceAtLeast(0) ?: 0
                )
            }
        } else {
            listOf(
                TocEntry(
                    id = "toc-0",
                    title = info.title,
                    locator = Locator(
                        progressFraction = 0f,
                        chapterIndex = 0,
                        pageIndex = 0,
                        entryIndex = 0,
                        cfi = "page:0",
                        chapterTitle = info.title
                    ),
                    level = 0
                )
            )
        }
        tocEntries = toc
        metadata = BookMetadata(
            title = info.title,
            author = info.author,
            series = info.series,
            language = info.language,
            description = info.description,
            format = format,
            totalChapters = toc.size.coerceAtLeast(1),
            totalPages = totalPages,
            isFixedLayoutRfxl = false,
            hasEmbeddedCssFonts = false
        )
        opened = true
        return metadata to toc
    }

    fun prepareLayout(
        width: Int,
        height: Int,
        settings: RflSettings,
        theme: ReflowThemeSpec,
        density: Float,
        backgroundImagePath: String? = null,
        onPaginationLayoutStarted: () -> Unit = {}
    ): Int {
        val safeDensity = density.coerceAtLeast(1f)
        val basePx = 16f * safeDensity
        val fontSizePx = if (isFixedLayout) 16 else (basePx * settings.fontSizeEm.effective()).roundToInt().coerceAtLeast(8)
        val lineHeightPct = if (isFixedLayout) 100 else (settings.lineHeightEm.effective() * 100f).roundToInt().coerceIn(80, 300)
        val marginTop = if (isFixedLayout) 0 else (basePx * settings.marginTopRem.effective()).roundToInt().coerceAtLeast(0)
        val marginBottom = if (isFixedLayout) 0 else (basePx * settings.marginBottomRem.effective()).roundToInt().coerceAtLeast(0)
        val marginLeft = if (isFixedLayout) 0 else (basePx * settings.marginLeftRem.effective()).roundToInt().coerceAtLeast(0)
        val marginRight = if (isFixedLayout) 0 else (basePx * settings.marginRightRem.effective()).roundToInt().coerceAtLeast(0)
        val resolved = ReflowThemeCss.resolve(theme)
        val bg = parseColorInt(resolved.bg)
        val fg = parseColorInt(resolved.fg)
        val hyphenation = !isFixedLayout && settings.effectiveHyphenationMode() != HyphenationMode.OFF
        val css = if (isFixedLayout) "" else buildCss(settings, resolved.link, hyphenation)
        val selectedFace = settings.fontFace.effective()
        val customFontRegistered = selectedFace != RflFontFace.CUSTOM_FOLDER ||
            (settings.customFontPath.isNotBlank() && document.registerFont(settings.customFontPath))
        val fontFace = when (selectedFace) {
            RflFontFace.BOOK_DEFAULT -> ""
            RflFontFace.LITERATA -> "Literata"
            RflFontFace.PLUS_JAKARTA -> "Plus Jakarta Sans"
            RflFontFace.JETBRAINS_MONO -> "JetBrains Mono"
            RflFontFace.SERIF -> "Noto Serif"
            RflFontFace.SANS_SERIF -> "Roboto"
            RflFontFace.MONOSPACE -> "Droid Sans Mono"
            RflFontFace.CUSTOM_FOLDER ->
                if (customFontRegistered) settings.customFontFamily.ifBlank { "Noto Serif" } else "Noto Serif"
        }
        val total = document.applyLayout(
            CrengineLayoutKey(
                width = width,
                height = height,
                fontSizePx = fontSizePx,
                lineHeightPct = lineHeightPct,
                marginLeft = marginLeft,
                marginRight = marginRight,
                marginTop = marginTop,
                marginBottom = marginBottom,
                fontFace = if (isFixedLayout) "" else fontFace,
                customFontPath = settings.customFontPath,
                textColor = fg,
                backgroundColor = bg,
                css = css,
                paginationCss = buildCss(settings, null, hyphenation),
                viewMode = if (isFixedLayout || settings.displayMode == RflDisplayMode.SCROLL) 0 else 1,
                visiblePageCount = if (isFixedLayout || settings.displayMode == RflDisplayMode.SCROLL) {
                    1
                } else {
                    settings.columns.coerceIn(1, 2)
                },
                hyphenation = hyphenation
            ),
            onPaginationLayoutStarted = onPaginationLayoutStarted
        )
        if (document.layoutVersion != indexedLayoutVersion) {
            val toc = document.readToc()
            tocEntries = buildCrengineTocEntries(
                snapshot = CrengineTocSnapshot(
                    titles = toc.titles.toList(),
                    pages = toc.pages.toList(),
                    levels = toc.levels.toList()
                ),
                totalPages = total,
                fallbackTitle = metadata.title
            )
            metadata = metadata.copy(totalPages = total)
            indexedLayoutVersion = document.layoutVersion
        }
        document.setBackgroundImage(resolveBackgroundImagePath(backgroundImagePath))
        return total
    }

    fun renderPage(
        page: Int,
        width: Int,
        height: Int,
        settings: RflSettings,
        theme: ReflowThemeSpec,
        density: Float
    ): RenderedCrenginePage? {
        return document.renderCurrentPage(width, height)?.let { bitmap ->
            RenderedCrenginePage(bitmap = bitmap, pageIndex = document.currentPage, totalPages = document.pageCount)
        }
    }

    private fun buildCss(settings: RflSettings, linkColor: String?, hyphenation: Boolean): String {
        val spacing = settings.paragraphSpacingEm.effective().coerceIn(0f, 4f)
        val indent = settings.paragraphIndentEm.effective().coerceIn(0f, 6f)
        val hyph = if (hyphenation) "hyphens:auto;" else "hyphens:none;"
        return "html,body{margin:0;padding:0;}body{text-align:justify;$hyph}" +
            "p{margin:${spacing}em 0;text-indent:${indent}em;}" +
            (linkColor?.let { "a{color:$it;}" } ?: "")
    }

    private fun resolveBackgroundImagePath(uriValue: String?): String? {
        val value = uriValue?.takeIf { it.isNotBlank() } ?: return null
        return backgroundPathCache.getOrPut(value) {
            val uri = Uri.parse(value)
            when (uri.scheme?.lowercase()) {
                null -> File(value).takeIf { it.isFile }?.absolutePath
                "file" -> uri.path?.let(::File)?.takeIf { it.isFile }?.absolutePath
                "content" -> {
                    val extension = uri.lastPathSegment?.substringAfterLast('.', "")
                        ?.takeIf { it.isNotBlank() }?.let { ".$it" } ?: ".img"
                    val directory = File(context.cacheDir, "crengine-wallpapers").apply { mkdirs() }
                    val target = File(directory, "${value.hashCode().toUInt().toString(16)}$extension")
                    if (!target.isFile || target.length() == 0L) {
                        val temporary = File(directory, "${target.name}.tmp")
                        val input = context.contentResolver.openInputStream(uri)
                        if (input == null) {
                            CrengineLog.warn("CrengineBookEngine", "Cannot read wallpaper URI=$value")
                            return@getOrPut null
                        }
                        input.use { source ->
                            FileOutputStream(temporary).use { output -> source.copyTo(output) }
                        }
                        if (target.exists()) target.delete()
                        if (!temporary.renameTo(target)) {
                            temporary.delete()
                            CrengineLog.warn("CrengineBookEngine", "Cannot cache wallpaper URI=$value")
                            return@getOrPut null
                        }
                    }
                    target.absolutePath
                }
                else -> {
                    CrengineLog.warn("CrengineBookEngine", "Unsupported native wallpaper URI=$value")
                    null
                }
            }
        }
    }

    private fun parseColorInt(cssColor: String): Int = runCatching {
        android.graphics.Color.parseColor(cssColor) and 0xFFFFFF
    }.getOrDefault(0x000000)

    private fun fractionForPage(page: Int, total: Int): Float =
        if (total <= 1) 0f else page.toFloat() / (total - 1).toFloat()

    fun goToPage(page: Int): Boolean = document.goToPage(page)

    fun currentPageText(): String = document.currentPageText()

    fun getPageText(page: Int): String = document.getPageText(page)

    fun linkAt(x: Int, y: Int): String = document.linkAt(x, y)

    fun followLink(href: String): Boolean = document.followLink(href)

    fun tocPageForChapter(chapterIndex: Int): Int =
        tocEntries.getOrNull(chapterIndex)?.locator?.pageIndex ?: 0

    override fun onTrimMemory(level: Int) {
        // Drop derived native page images under memory pressure without closing the document,
        // mirroring KOReader's cache-pressure eviction. Never block the UI thread on native work.
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_MODERATE) {
            document.clearImageCacheAsync()
        }
    }

    override fun close() {
        val key = cacheKey
        if (key != null) {
            val shouldCloseNow = synchronized(cacheLock) {
                val entry = cache[key]
                if (entry?.engine === this) {
                    if (entry.refs > 1) {
                        entry.refs--
                        false
                    } else {
                        cache.remove(key)
                        true
                    }
                } else {
                    false
                }
            }
            if (!shouldCloseNow) {
                extractedImages = emptyList()
                return
            }
        }
        opened = false
        document.close()
        extractedImages = emptyList()
    }
}
