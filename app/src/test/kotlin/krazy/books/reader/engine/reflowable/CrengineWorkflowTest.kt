package krazy.books.reader.engine.reflowable

import krazy.books.crengine.CrengineCachePolicy
import krazy.books.crengine.CrengineCacheResult
import krazy.books.crengine.CrengineLayoutKey
import krazy.books.crengine.CrengineReadingMath
import krazy.books.reader.model.Locator
import krazy.books.reader.model.TocEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

private fun tocEntry(index: Int, page: Int, title: String = "Chapter ${index + 1}"): TocEntry =
    TocEntry(
        id = "toc-$index",
        title = title,
        locator = Locator(
            progressFraction = 0f,
            chapterIndex = index,
            pageIndex = page,
            entryIndex = index,
            cfi = "page:$page",
            chapterTitle = title
        ),
        level = 0
    )

class CrengineWorkflowTest {

    @Test
    fun visualOnlyLayoutChangesDoNotInvalidatePagination() {
        val original = CrengineLayoutKey(
            width = 400,
            height = 800,
            fontSizePx = 20,
            lineHeightPct = 120,
            marginLeft = 10,
            marginRight = 10,
            marginTop = 8,
            marginBottom = 8,
            fontFace = "Noto Serif",
            customFontPath = "",
            textColor = 0x111111,
            backgroundColor = 0xFFFFFF,
            css = "p{margin:1em;}a{color:#111111;}",
            paginationCss = "p{margin:1em;}",
            viewMode = 1,
            visiblePageCount = 1,
            hyphenation = false
        )
        val recolored = original.copy(
            textColor = 0xEEEEEE,
            backgroundColor = 0x000000,
            css = "p{margin:1em;}a{color:#EEEEEE;}"
        )

        assertTrue(original.hasSamePaginationAs(recolored))
        assertFalse(original.hasSamePaginationAs(recolored.copy(fontSizePx = 22)))
    }

    @Test
    fun fractionAndRestorePageMapProportionally() {
        assertEquals(0f, CrengineReadingPosition.fractionForPage(0, 10), 0.0001f)
        assertEquals(1f, CrengineReadingPosition.fractionForPage(9, 10), 0.0001f)
        assertEquals(0f, CrengineReadingPosition.fractionForPage(5, 1), 0.0001f)

        assertEquals(4, CrengineReadingPosition.restorePage(4, 10, 10))
        assertEquals(0, CrengineReadingPosition.restorePage(4, 1, 20))
        assertEquals(6, CrengineReadingPosition.restorePage(3, 5, 9))
        assertEquals(6, CrengineReadingMath.restorePage(3, 5, 9))
    }

    @Test
    fun pageForLocatorPrefersCfiThenPageThenTocThenProgress() {
        val toc = listOf(tocEntry(0, 0), tocEntry(1, 5), tocEntry(2, 9))

        assertEquals(
            3,
            CrengineReadingPosition.pageForLocator(
                Locator(pageIndex = 7, cfi = "page:3"),
                10,
                toc
            )
        )
        assertEquals(
            7,
            CrengineReadingPosition.pageForLocator(Locator(pageIndex = 7), 10, toc)
        )
        assertEquals(
            5,
            CrengineReadingPosition.pageForLocator(
                Locator(chapterIndex = 1, pageIndex = 0),
                10,
                toc
            )
        )
        assertEquals(
            5,
            CrengineReadingPosition.pageForLocator(
                Locator(progressFraction = 0.5f),
                11,
                toc
            )
        )
        assertEquals(0, CrengineReadingPosition.pageForLocator(null, 10, toc))
    }

    @Test
    fun buildTocEntriesUsesNativeTitlesPagesAndLevels() {
        val entries = buildCrengineTocEntries(
            snapshot = CrengineTocSnapshot(
                titles = listOf("One", "", "Three"),
                pages = listOf(0, 4, 99),
                levels = listOf(0, 1, 2)
            ),
            totalPages = 10,
            fallbackTitle = "Fallback"
        )

        assertEquals(3, entries.size)
        assertEquals(listOf("One", "Chapter 2", "Three"), entries.map { it.title })
        assertEquals(listOf(0, 4, 9), entries.map { it.locator.pageIndex })
        assertEquals(listOf(0, 1, 2), entries.map { it.level })
        assertEquals(listOf(0f, 4f / 9f, 1f), entries.map { it.locator.progressFraction })
    }

    @Test
    fun buildTocEntriesFallsBackWhenNativeTocIsEmpty() {
        val entries = buildCrengineTocEntries(
            snapshot = CrengineTocSnapshot(emptyList(), emptyList(), emptyList()),
            totalPages = 1,
            fallbackTitle = "Book Title"
        )

        assertEquals(1, entries.size)
        assertEquals("Book Title", entries.single().title)
        assertEquals(0, entries.single().locator.pageIndex)
    }

    @Test
    fun reflowableTocEntriesUseNextDistinctPageForChapterLength() {
        val entries = buildReflowableTocEntries(
            tocEntries = listOf(
                tocEntry(0, 0),
                tocEntry(1, 5),
                tocEntry(2, 5),
                tocEntry(3, 9)
            ),
            totalPages = 10
        )

        assertEquals(listOf(1, 6, 6, 10), entries.map { it.startPage })
        assertEquals(listOf(5, 4, 4, 1), entries.map { it.pages })
    }

    @Test
    fun chapterIndexPublishesMeasurementsAndClearsOnRelease() {
        val index = ReflowableChapterIndex()
        assertFalse(index.isMeasuring.value)
        assertEquals(1, index.totalPages.value)

        index.beginLayout()
        assertTrue(index.isMeasuring.value)
        index.cancelLayout()
        assertFalse(index.isMeasuring.value)
        index.beginLayout()

        index.updateFromToc(
            tocEntries = listOf(tocEntry(0, 0), tocEntry(1, 4)),
            totalPages = 8
        )

        assertFalse(index.isMeasuring.value)
        assertEquals(8, index.totalPages.value)
        assertEquals(listOf(4, 4), index.measurements.value.map { it.estimatedPages })
        assertEquals(listOf(1, 5), index.measuredTocFlow.value.map { it.startPage })
        assertTrue(index.measurements.value.all { it.isLiveMeasured })

        index.release()
        assertTrue(index.measurements.value.isEmpty())
        assertTrue(index.measuredTocFlow.value.isEmpty())
        assertEquals(1, index.totalPages.value)
    }

    @Test
    fun cachePolicyDoublesTimeoutUntilDoneAndCaps() {
        val timeouts = mutableListOf<Long>()
        val result = CrengineCachePolicy.run(
            updateCache = { timeout ->
                timeouts += timeout
                if (timeouts.size < 4) CrengineCachePolicy.RESULT_TIMEOUT
                else CrengineCachePolicy.RESULT_DONE
            },
            initialTimeoutMs = 100L,
            maxTimeoutMs = 350L
        )

        assertEquals(CrengineCacheResult.DONE, result)
        assertEquals(listOf(100L, 200L, 350L, 350L), timeouts)
    }

    @Test
    fun cachePolicyReturnsErrorAndHonorsAttemptLimit() {
        var calls = 0
        val error = CrengineCachePolicy.run(
            updateCache = {
                calls += 1
                CrengineCachePolicy.RESULT_ERROR
            }
        )
        assertEquals(CrengineCacheResult.ERROR, error)
        assertEquals(1, calls)

        var timeoutCalls = 0
        val timeout = CrengineCachePolicy.run(
            updateCache = {
                timeoutCalls += 1
                CrengineCachePolicy.RESULT_TIMEOUT
            },
            maxAttempts = 3
        )
        assertEquals(CrengineCacheResult.TIMEOUT, timeout)
        assertEquals(3, timeoutCalls)
    }
}
