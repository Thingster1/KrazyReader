package com.example.engine.reflowable

import android.os.Process
import com.example.model.RflSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlin.math.ceil

data class ChapterMeasurement(
    val chapterIndex: Int,
    val title: String,
    val estimatedPages: Int,
    val wordCount: Int
)

/**
 * Background chapter measurer computing page heights per chapter and summing a real-time
 * total page count as measurements complete. Refines and re-measures whenever RflSettings change.
 */
class ChapterMeasurer {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var measureJob: Job? = null

    private val _measurements = MutableStateFlow<List<ChapterMeasurement>>(emptyList())
    val measurements: StateFlow<List<ChapterMeasurement>> = _measurements.asStateFlow()

    private val _totalPages = MutableStateFlow(1)
    val totalPages: StateFlow<Int> = _totalPages.asStateFlow()

    private val _isMeasuring = MutableStateFlow(false)
    val isMeasuring: StateFlow<Boolean> = _isMeasuring.asStateFlow()

    fun measureAll(
        chapters: List<SpineChapter>,
        settings: RflSettings,
        viewportWidthDp: Int,
        viewportHeightDp: Int
    ) {
        measureJob?.cancel()
        measureJob = scope.launch {
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
            _isMeasuring.value = true
            val fontScale = settings.fontSizeEm.effective().coerceAtLeast(0.6f)
            val lineScale = settings.lineHeightEm.effective().coerceAtLeast(1.0f)
            val cols = settings.columns.coerceIn(1, 2)
            val marginH = settings.marginLeftRem.effective() +
                (if (settings.syncOppositeMargins) settings.marginLeftRem.effective() else settings.marginRightRem.effective())
            val marginV = settings.marginTopRem.effective() +
                (if (settings.syncOppositeMargins) settings.marginTopRem.effective() else settings.marginBottomRem.effective())

            val usableAreaRatio = ((viewportWidthDp - marginH * 16f).coerceAtLeast(160f) / 360f) *
                ((viewportHeightDp - marginV * 16f).coerceAtLeast(240f) / 640f)
            val wordsPerPage = ((260f * usableAreaRatio * cols) / (fontScale * (lineScale / 1.4f)))
                .coerceIn(70f, 900f)

            val list = ArrayList<ChapterMeasurement>(chapters.size)
            var runningPages = 0
            for (ch in chapters) {
                val pages = ceil(ch.estimatedWords.coerceAtLeast(1) / wordsPerPage).toInt().coerceAtLeast(1)
                runningPages += pages
                list.add(ChapterMeasurement(ch.index, ch.title, pages, ch.estimatedWords))
                _measurements.value = list.toList()
                _totalPages.value = runningPages
            }
            _isMeasuring.value = false
        }
    }

    fun release() {
        measureJob?.cancel()
        scope.cancel()
    }
}
