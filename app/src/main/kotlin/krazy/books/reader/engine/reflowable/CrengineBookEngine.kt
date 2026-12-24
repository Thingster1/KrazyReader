package krazy.books.reader.engine.reflowable

import android.content.Context
import android.net.Uri
import krazy.books.crengine.CrengineDocument
import krazy.books.crengine.RenderedCrenginePage
import krazy.books.reader.engine.common.MemoryManager
import krazy.books.reader.model.BookFormat
import krazy.books.reader.model.BookMetadata
import krazy.books.reader.model.HyphenationMode
import krazy.books.reader.model.Locator
import krazy.books.reader.model.RflFontFace
import krazy.books.reader.model.RflSettings
import krazy.books.reader.model.TocEntry
import java.io.Closeable
import kotlin.math.roundToInt

class CrengineBookEngine(
    context: Context,
    uri: Uri,
    private val format: BookFormat
) : Closeable, MemoryManager.Trimmable {

    private val document = CrengineDocument(context, uri, format.extensions.firstOrNull().orEmpty())

    var metadata: BookMetadata = BookMetadata(title = "Book", format = format)
        private set
    var tocEntries: List<TocEntry> = emptyList()
        private set
    var extractedImages: List<String> = emptyList()
        private set

    val pageCount: Int
        get() = document.pageCount.coerceAtLeast(1)
    val currentPage: Int
        get() = document.currentPage.coerceIn(0, (pageCount - 1).coerceAtLeast(0))

    suspend fun open(): Pair<BookMetadata, List<TocEntry>> {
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
        return metadata to toc
    }

    fun renderPage(
        page: Int,
        width: Int,
        height: Int,
        settings: RflSettings,
        theme: ReflowThemeSpec,
        density: Float
    ): RenderedCrenginePage? {
        val safeDensity = density.coerceAtLeast(1f)
        val basePx = 16f * safeDensity
        val fontSizePx = (basePx * settings.fontSizeEm.effective()).roundToInt().coerceAtLeast(8)
        val lineHeightPct = (settings.lineHeightEm.effective() * 100f).roundToInt().coerceIn(80, 300)
        val marginTop = (basePx * settings.marginTopRem.effective()).roundToInt().coerceAtLeast(0)
        val marginBottom = (basePx * (
            if (settings.syncOppositeMargins) settings.marginTopRem.effective()
            else settings.marginBottomRem.effective()
        )).roundToInt().coerceAtLeast(0)
        val marginLeft = (basePx * settings.marginLeftRem.effective()).roundToInt().coerceAtLeast(0)
        val marginRight = (basePx * (
            if (settings.syncOppositeMargins) settings.marginLeftRem.effective()
            else settings.marginRightRem.effective()
        )).roundToInt().coerceAtLeast(0)
        val resolved = ReflowThemeCss.resolve(theme)
        val bg = parseColorInt(resolved.bg)
        val fg = parseColorInt(resolved.fg)
        val hyphenation = settings.effectiveHyphenationMode() != HyphenationMode.OFF
        val css = buildCss(settings, resolved.link, hyphenation)
        return document.renderPage(
            page = page,
            width = width,
            height = height,
            fontSizePx = fontSizePx,
            lineHeightPct = lineHeightPct,
            marginLeft = marginLeft,
            marginRight = marginRight,
            marginTop = marginTop,
            marginBottom = marginBottom,
            fontFace = mapFontFace(settings.fontFace.effective()),
            textColor = fg,
            backgroundColor = bg,
            css = css,
            viewMode = 1,
            hyphenation = hyphenation
        )
    }

    private fun buildCss(settings: RflSettings, linkColor: String, hyphenation: Boolean): String {
        val spacing = settings.paragraphSpacingEm.effective().coerceIn(0f, 4f)
        val indent = settings.paragraphIndentEm.effective().coerceIn(0f, 6f)
        val hyph = if (hyphenation) "hyphens:auto;" else "hyphens:none;"
        return "html,body{margin:0;padding:0;}body{text-align:justify;$hyph}" +
            "p{margin:${spacing}em 0;text-indent:${indent}em;}" +
            "a{color:$linkColor;}"
    }

    private fun mapFontFace(face: RflFontFace): String = when (face) {
        RflFontFace.SERIF, RflFontFace.LITERATA -> "Noto Serif"
        RflFontFace.SANS_SERIF, RflFontFace.PLUS_JAKARTA -> "Roboto"
        RflFontFace.MONOSPACE, RflFontFace.JETBRAINS_MONO -> "Droid Sans Mono"
        else -> ""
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

    override fun onTrimMemory(level: Int) = Unit

    override fun close() {
        document.close()
        extractedImages = emptyList()
    }
}
