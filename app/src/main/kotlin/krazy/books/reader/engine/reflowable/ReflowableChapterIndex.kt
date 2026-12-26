package krazy.books.reader.engine.reflowable

import krazy.books.reader.model.TocEntry
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class ChapterMeasurement(
    val chapterIndex: Int,
    val title: String,
    val estimatedPages: Int,
    val wordCount: Int,
    val isLiveMeasured: Boolean = false
)

data class MeasuredTocEntry(
    val entry: TocEntry,
    val chapterIndex: Int,
    val startPage: Int,
    val pages: Int,
    val wordCount: Int
)

fun buildReflowableTocEntries(
    tocEntries: List<TocEntry>,
    totalPages: Int
): List<MeasuredTocEntry> {
    if (tocEntries.isEmpty()) return emptyList()
    val total = totalPages.coerceAtLeast(1)
    return tocEntries.mapIndexed { index, entry ->
        val start = entry.locator.pageIndex.coerceIn(0, total - 1)
        val nextStart = tocEntries.drop(index + 1)
            .firstOrNull { it.locator.pageIndex > start }
            ?.locator?.pageIndex
            ?.coerceIn(start + 1, total)
            ?: total
        MeasuredTocEntry(
            entry = entry,
            chapterIndex = index,
            startPage = start + 1,
            pages = (nextStart - start).coerceAtLeast(1),
            wordCount = entry.wordCount
        )
    }
}

/**
 * Reflowable chapter index derived directly from CREngine's TOC page map.
 * Unlike the old WebView chapter measurer, it performs no background pagination:
 * LVDocView already owns pagination after updateCache completes.
 */
class ReflowableChapterIndex {
    private val _measurements = MutableStateFlow<List<ChapterMeasurement>>(emptyList())
    val measurements: StateFlow<List<ChapterMeasurement>> = _measurements.asStateFlow()

    private val _measuredToc = MutableStateFlow<List<MeasuredTocEntry>>(emptyList())
    val measuredTocFlow: StateFlow<List<MeasuredTocEntry>> = _measuredToc.asStateFlow()

    private val _totalPages = MutableStateFlow(1)
    val totalPages: StateFlow<Int> = _totalPages.asStateFlow()

    private val _isMeasuring = MutableStateFlow(false)
    val isMeasuring: StateFlow<Boolean> = _isMeasuring.asStateFlow()

    fun beginLayout() {
        _isMeasuring.value = true
    }

    fun cancelLayout() {
        _isMeasuring.value = false
    }

    fun updateFromToc(tocEntries: List<TocEntry>, totalPages: Int) {
        val safeTotal = totalPages.coerceAtLeast(1)
        val entries = buildReflowableTocEntries(tocEntries, safeTotal)
        _measuredToc.value = entries
        _measurements.value = entries.map { item ->
            ChapterMeasurement(
                chapterIndex = item.chapterIndex,
                title = item.entry.title,
                estimatedPages = item.pages.coerceAtLeast(1),
                wordCount = item.wordCount,
                isLiveMeasured = true
            )
        }
        _totalPages.value = safeTotal
        _isMeasuring.value = false
    }

    fun release() {
        _measuredToc.value = emptyList()
        _measurements.value = emptyList()
        _totalPages.value = 1
        _isMeasuring.value = false
    }
}
