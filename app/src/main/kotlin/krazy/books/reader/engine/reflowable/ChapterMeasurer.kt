package krazy.books.reader.engine.reflowable

import android.os.Process
import krazy.books.reader.model.RflDisplayMode
import krazy.books.reader.model.RflFontFace
import krazy.books.reader.model.RflSettings
import krazy.books.reader.model.TocEntry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.math.ceil
import kotlin.math.max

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

fun buildMeasuredTocFlow(
    tocEntries: List<TocEntry>,
    measurements: List<ChapterMeasurement>
): List<MeasuredTocEntry> {
    if (tocEntries.isEmpty()) return emptyList()
    val byChapter = measurements.associateBy { it.chapterIndex }
    val maxChapter = maxOf(
        tocEntries.maxOfOrNull { it.locator.chapterIndex } ?: 0,
        measurements.maxOfOrNull { it.chapterIndex } ?: 0
    ).coerceAtLeast(0)
    val prefixPages = IntArray(maxChapter + 2)
    for (m in byChapter.values) {
        val idx = m.chapterIndex
        if (idx in 0..maxChapter) {
            prefixPages[idx + 1] = m.estimatedPages.coerceAtLeast(1)
        }
    }
    for (i in 1 until prefixPages.size) {
        prefixPages[i] += prefixPages[i - 1]
    }
    return tocEntries.map { entry ->
        val chapterIndex = entry.locator.chapterIndex.coerceAtLeast(0)
        val precedingPages = if (chapterIndex <= maxChapter) {
            prefixPages[chapterIndex]
        } else {
            prefixPages[maxChapter + 1]
        }
        val measurement = byChapter[chapterIndex]
        MeasuredTocEntry(
            entry = entry,
            chapterIndex = chapterIndex,
            startPage = precedingPages + 1,
            pages = (measurement?.estimatedPages ?: 1).coerceAtLeast(1),
            wordCount = measurement?.wordCount ?: entry.wordCount
        )
    }
}

class ChapterMeasurer(
    private val sequentialSlots: Int = DEFAULT_SEQUENTIAL_SLOTS
) {
    companion object {
        const val DEFAULT_SEQUENTIAL_SLOTS = 8
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val stateMutex = Mutex()
    private var measureJob: Job? = null

    @Volatile
    private var sequentialAnchor: Int = 0

    @Volatile
    private var pausedUntilMs: Long = 0L

    private var currentChapters: List<SpineChapter> = emptyList()
    private var currentSettings: RflSettings? = null
    private var currentViewportWidthDp: Int = 360
    private var currentViewportHeightDp: Int = 640
    private val liveLock = Any()
    private val pendingLivePages = HashMap<Int, Int>()

    private val _measurements = MutableStateFlow<List<ChapterMeasurement>>(emptyList())
    val measurements: StateFlow<List<ChapterMeasurement>> = _measurements.asStateFlow()

    private val _totalPages = MutableStateFlow(1)
    val totalPages: StateFlow<Int> = _totalPages.asStateFlow()

    private val _isMeasuring = MutableStateFlow(false)
    val isMeasuring: StateFlow<Boolean> = _isMeasuring.asStateFlow()

    private val _measuredChaptersCount = MutableStateFlow(0)
    val measuredChaptersCount: StateFlow<Int> = _measuredChaptersCount.asStateFlow()

    fun measureAll(
        chapters: List<SpineChapter>,
        settings: RflSettings,
        viewportWidthDp: Int,
        viewportHeightDp: Int,
        anchorChapter: Int = 0
    ) {
        val safeWidth = viewportWidthDp.coerceAtLeast(120)
        val safeHeight = viewportHeightDp.coerceAtLeast(160)
        val layoutChanged = currentSettings != null && (
            currentSettings != settings ||
                currentViewportWidthDp != safeWidth ||
                currentViewportHeightDp != safeHeight
            )
        measureJob?.cancel()
        currentChapters = chapters
        currentSettings = settings
        currentViewportWidthDp = safeWidth
        currentViewportHeightDp = safeHeight
        sequentialAnchor = anchorChapter.coerceIn(0, (chapters.size - 1).coerceAtLeast(0))

        if (chapters.isEmpty()) {
            _measurements.value = emptyList()
            _totalPages.value = 1
            _measuredChaptersCount.value = 0
            _isMeasuring.value = false
            return
        }

        if (layoutChanged) {
            synchronized(liveLock) { pendingLivePages.clear() }
        }

        measureJob = scope.launch {
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
            _isMeasuring.value = true
            try {
                val initial = stateMutex.withLock {
                    val existingByIndex = if (layoutChanged) emptyMap() else _measurements.value.associateBy { it.chapterIndex }
                    val pendingSnapshot = synchronized(liveLock) { pendingLivePages.toMap() }
                    chapters.mapIndexed { _, ch ->
                        val prev = existingByIndex[ch.index]
                        if (prev != null && prev.isLiveMeasured) {
                            prev.copy(title = ch.title, wordCount = ch.estimatedWords)
                        } else {
                            val pendingLive = pendingSnapshot[ch.index]
                            if (pendingLive != null) {
                                ChapterMeasurement(
                                    chapterIndex = ch.index,
                                    title = ch.title,
                                    estimatedPages = pendingLive.coerceAtLeast(1),
                                    wordCount = ch.estimatedWords,
                                    isLiveMeasured = true
                                )
                            } else {
                                val est = estimateChapterPages(
                                    chapter = ch,
                                    settings = settings,
                                    viewportWidthDp = currentViewportWidthDp,
                                    viewportHeightDp = currentViewportHeightDp
                                )
                                ChapterMeasurement(
                                    chapterIndex = ch.index,
                                    title = ch.title,
                                    estimatedPages = est,
                                    wordCount = ch.estimatedWords,
                                    isLiveMeasured = false
                                )
                            }
                        }
                    }
                }

                if (isActive) {
                    val reconciled = synchronized(liveLock) {
                        if (pendingLivePages.isEmpty()) {
                            initial
                        } else {
                            val byIndex = initial.associateBy { it.chapterIndex }.toMutableMap()
                            for ((chapterIndex, pages) in pendingLivePages) {
                                val existing = byIndex[chapterIndex]
                                if (existing != null) {
                                    byIndex[chapterIndex] = existing.copy(
                                        estimatedPages = pages.coerceAtLeast(1),
                                        isLiveMeasured = true
                                    )
                                }
                            }
                            initial.map { byIndex[it.chapterIndex] ?: it }
                        }
                    }
                    publishMeasurements(reconciled)
                }
            } finally {
                _isMeasuring.value = false
            }
        }
    }

    fun reanchor(chapterIndex: Int) {
        if (currentChapters.isEmpty()) return
        val clamped = chapterIndex.coerceIn(0, currentChapters.size - 1)
        if (clamped == sequentialAnchor) return
        sequentialAnchor = clamped
        val settings = currentSettings ?: return
        measureAll(
            chapters = currentChapters,
            settings = settings,
            viewportWidthDp = currentViewportWidthDp,
            viewportHeightDp = currentViewportHeightDp,
            anchorChapter = clamped
        )
    }

    fun navigateExplicit(chapterIndex: Int) {
        if (currentChapters.isEmpty()) return
        val clamped = chapterIndex.coerceIn(0, currentChapters.size - 1)
        sequentialAnchor = clamped
        val settings = currentSettings ?: return

        scope.launch {
            val updated = stateMutex.withLock {
                val list = _measurements.value.toMutableList()
                val targetPos = list.indexOfFirst { it.chapterIndex == currentChapters[clamped].index }
                if (targetPos >= 0 && !list[targetPos].isLiveMeasured) {
                    val ch = currentChapters[clamped]
                    val est = estimateChapterPages(
                        chapter = ch,
                        settings = settings,
                        viewportWidthDp = currentViewportWidthDp,
                        viewportHeightDp = currentViewportHeightDp
                    )
                    list[targetPos] = list[targetPos].copy(
                        title = ch.title,
                        estimatedPages = est,
                        wordCount = ch.estimatedWords
                    )
                    list
                } else {
                    null
                }
            }
            if (updated != null) {
                publishMeasurements(updated)
            }
        }
    }

    fun pauseFor(durationMs: Long) {
        if (durationMs > 0L) {
            pausedUntilMs = System.currentTimeMillis() + durationMs
        }
    }

    /**
     * Reconciles estimated page count for the active chapter with the WebView's live
     * measured sub-page count after fonts, images, and CSS multi-column layout settle.
     */
    fun reportLiveChapterPages(chapterIndex: Int, liveTotalPages: Int) {
        if (liveTotalPages < 1) return
        synchronized(liveLock) {
            pendingLivePages[chapterIndex] = liveTotalPages
            val current = _measurements.value.toMutableList()
            val idx = current.indexOfFirst { it.chapterIndex == chapterIndex }
            if (idx >= 0) {
                val existing = current[idx]
                if (existing.estimatedPages != liveTotalPages || !existing.isLiveMeasured) {
                    current[idx] = existing.copy(
                        estimatedPages = liveTotalPages,
                        isLiveMeasured = true
                    )
                    publishMeasurements(current)
                }
            } else if (currentChapters.isNotEmpty()) {
                val chapter = currentChapters.firstOrNull { it.index == chapterIndex }
                if (chapter != null) {
                    current.add(
                        ChapterMeasurement(
                            chapterIndex = chapter.index,
                            title = chapter.title,
                            estimatedPages = liveTotalPages,
                            wordCount = chapter.estimatedWords,
                            isLiveMeasured = true
                        )
                    )
                    current.sortBy { it.chapterIndex }
                    publishMeasurements(current)
                }
            }
        }
    }

    fun reportMeasuredChapterPages(chapterIndex: Int, measuredPages: Int) {
        reportLiveChapterPages(chapterIndex, measuredPages)
    }

    fun reportExternalMeasurements(updated: List<ChapterMeasurement>, totalPages: Int) {
        synchronized(liveLock) {
            pendingLivePages.clear()
            _isMeasuring.value = false
            _measurements.value = updated
            _totalPages.value = totalPages.coerceAtLeast(1)
            _measuredChaptersCount.value = updated.count { it.isLiveMeasured }
        }
    }

    fun isChapterMeasured(chapterIndex: Int): Boolean =
        _measurements.value.firstOrNull { it.chapterIndex == chapterIndex }?.isLiveMeasured == true

    fun measuredTocFlow(tocEntries: List<TocEntry>): List<MeasuredTocEntry> =
        buildMeasuredTocFlow(tocEntries, _measurements.value)

    fun globalPageFor(chapterIndex: Int, subPage: Int): Int {
        val list = _measurements.value
        if (list.isEmpty()) return 0
        var offset = 0
        for (item in list) {
            if (item.chapterIndex == chapterIndex) {
                return offset + subPage.coerceIn(0, (item.estimatedPages - 1).coerceAtLeast(0))
            }
            offset += item.estimatedPages.coerceAtLeast(1)
        }
        return offset
    }

    fun findChapterForGlobalPage(globalPage: Int): Pair<Int, Int> {
        val list = _measurements.value
        if (list.isEmpty()) return 0 to 0
        var remaining = globalPage.coerceAtLeast(0)
        for (item in list) {
            val count = item.estimatedPages.coerceAtLeast(1)
            if (remaining < count) {
                val sub = if (item.isLiveMeasured) remaining else 0
                return item.chapterIndex to sub
            }
            remaining -= count
        }
        val last = list.last()
        val lastSub = if (last.isLiveMeasured) (last.estimatedPages - 1).coerceAtLeast(0) else 0
        return last.chapterIndex to lastSub
    }

    private suspend fun waitIfPaused() {
        while (true) {
            val remaining = pausedUntilMs - System.currentTimeMillis()
            if (remaining <= 0L) return
            kotlinx.coroutines.delay(remaining.coerceAtMost(250L))
        }
    }

    private fun buildOrderedIndices(total: Int, anchor: Int): List<Int> {
        if (total <= 0) return emptyList()
        val safeAnchor = anchor.coerceIn(0, total - 1)
        val out = ArrayList<Int>(total)
        val seen = BooleanArray(total)

        val windowEnd = minOf(total, safeAnchor + sequentialSlots)
        for (i in safeAnchor until windowEnd) {
            if (!seen[i]) {
                seen[i] = true
                out.add(i)
            }
        }
        for (i in 0 until total) {
            if (!seen[i]) {
                seen[i] = true
                out.add(i)
            }
        }
        return out
    }

    private fun estimateChapterPages(
        chapter: SpineChapter,
        settings: RflSettings,
        viewportWidthDp: Int,
        viewportHeightDp: Int
    ): Int {
        val fontScale = settings.fontSizeEm.effective().coerceAtLeast(0.5f)
        val lineScale = settings.lineHeightEm.effective().coerceAtLeast(0.8f)
        val faceAdvanceFactor = when (settings.fontFace.effective()) {
            RflFontFace.JETBRAINS_MONO, RflFontFace.MONOSPACE -> 1.15f
            RflFontFace.PLUS_JAKARTA -> 0.96f
            else -> 1.0f
        }
        // PAGE mode is always horizontal pagination.
        val isHorizontalPaginated = settings.displayMode == RflDisplayMode.PAGE
        val cols = if (isHorizontalPaginated) settings.columns.coerceIn(1, 2) else 1

        val mTop = settings.marginTopRem.effective()
        val mBottom = if (settings.syncOppositeMargins) mTop else settings.marginBottomRem.effective()
        val mLeft = settings.marginLeftRem.effective()
        val mRight = if (settings.syncOppositeMargins) mLeft else settings.marginRightRem.effective()

        val marginH = mLeft + mRight
        val marginV = mTop + mBottom

        val usableWidthDp = (viewportWidthDp - marginH * 16f).coerceAtLeast(140f)
        val usableHeightDp = (viewportHeightDp - marginV * 16f).coerceAtLeast(200f)
        val usableAreaRatio = (usableWidthDp / 360f) * (usableHeightDp / 640f)

        val wordsPerPage = ((260f * usableAreaRatio * cols) /
            (fontScale * faceAdvanceFactor * (lineScale / 1.4f)))
            .coerceIn(60f, 1200f)

        return ceil(max(1, chapter.estimatedWords) / wordsPerPage).toInt().coerceAtLeast(1)
    }

    private fun publishMeasurements(updated: List<ChapterMeasurement>) {
        _measurements.value = updated
        _totalPages.value = updated.sumOf { it.estimatedPages.coerceAtLeast(1) }.coerceAtLeast(1)
        _measuredChaptersCount.value = updated.count { it.isLiveMeasured }
    }

    fun release() {
        measureJob?.cancel()
        measureJob = null
        scope.cancel()
        currentChapters = emptyList()
        currentSettings = null
        synchronized(liveLock) { pendingLivePages.clear() }
        _measurements.value = emptyList()
        _totalPages.value = 1
        _measuredChaptersCount.value = 0
        _isMeasuring.value = false
    }
}