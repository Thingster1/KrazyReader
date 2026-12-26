package krazy.books.reader.engine.reflowable

import krazy.books.reader.model.Locator
import krazy.books.reader.model.TocEntry
import kotlin.math.roundToInt

object CrengineReadingPosition {
    fun fractionForPage(page: Int, totalPages: Int): Float {
        val total = totalPages.coerceAtLeast(1)
        val safePage = page.coerceIn(0, total - 1)
        return if (total <= 1) 0f else safePage.toFloat() / (total - 1).toFloat()
    }

    fun restorePage(previousPage: Int, previousTotal: Int, newTotal: Int): Int {
        val total = newTotal.coerceAtLeast(1)
        val oldTotal = previousTotal.coerceAtLeast(1)
        if (oldTotal == total) return previousPage.coerceIn(0, total - 1)
        if (oldTotal <= 1) return 0
        val ratio = previousPage.coerceIn(0, oldTotal - 1).toFloat() / (oldTotal - 1).toFloat()
        return (ratio * (total - 1)).roundToInt().coerceIn(0, total - 1)
    }

    fun pageForLocator(locator: Locator?, totalPages: Int, toc: List<TocEntry>): Int {
        val total = totalPages.coerceAtLeast(1)
        if (locator == null) return 0
        val cfiPage = locator.cfi.takeIf { it.startsWith("page:") }
            ?.removePrefix("page:")?.toIntOrNull()
        if (cfiPage != null) return cfiPage.coerceIn(0, total - 1)
        if (locator.pageIndex in 1 until total) return locator.pageIndex
        if (locator.chapterIndex > 0 && locator.chapterIndex in toc.indices) {
            val tocPage = toc[locator.chapterIndex].locator.pageIndex
            if (tocPage in 0 until total) return tocPage
        }
        val ratio = when {
            locator.progressFraction > 0f -> locator.progressFraction
            locator.scrollOffsetRatio > 0f -> locator.scrollOffsetRatio
            else -> 0f
        }
        if (ratio > 0f) {
            return (ratio.coerceIn(0f, 1f) * (total - 1)).roundToInt().coerceIn(0, total - 1)
        }
        if (locator.chapterIndex in toc.indices) {
            val tocPage = toc[locator.chapterIndex].locator.pageIndex
            if (tocPage in 0 until total) return tocPage
        }
        return 0
    }
}

data class CrengineTocSnapshot(
    val titles: List<String>,
    val pages: List<Int>,
    val levels: List<Int>
)

fun buildCrengineTocEntries(
    snapshot: CrengineTocSnapshot,
    totalPages: Int,
    fallbackTitle: String
): List<TocEntry> {
    val total = totalPages.coerceAtLeast(1)
    if (snapshot.titles.isEmpty()) {
        val title = fallbackTitle.ifBlank { "Book" }
        return listOf(
            TocEntry(
                id = "toc-0",
                title = title,
                locator = Locator(
                    progressFraction = 0f,
                    chapterIndex = 0,
                    pageIndex = 0,
                    entryIndex = 0,
                    cfi = "page:0",
                    chapterTitle = title
                ),
                level = 0
            )
        )
    }
    return snapshot.titles.mapIndexed { index, rawTitle ->
        val page = snapshot.pages.getOrNull(index)?.coerceIn(0, total - 1) ?: 0
        val title = rawTitle.ifBlank { "Chapter ${index + 1}" }
        TocEntry(
            id = "toc-$index",
            title = title,
            locator = Locator(
                progressFraction = CrengineReadingPosition.fractionForPage(page, total),
                chapterIndex = index,
                pageIndex = page,
                entryIndex = index,
                cfi = "page:$page",
                chapterTitle = title
            ),
            level = snapshot.levels.getOrNull(index)?.coerceAtLeast(0) ?: 0
        )
    }
}
