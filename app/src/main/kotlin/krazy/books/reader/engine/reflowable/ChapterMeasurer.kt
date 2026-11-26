package krazy.books.reader.engine.reflowable

import android.os.Process
import krazy.books.reader.model.RflFontFace
import krazy.books.reader.model.RflSettings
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
            val faceAdvanceFactor = when (settings.fontFace.effective()) {
                RflFontFace.JETBRAINS_MONO, RflFontFace.MONOSPACE -> 1.15f
                RflFontFace.PLUS_JAKARTA -> 0.96f
                else -> 1.0f
            }
            val cols = settings.columns.coerceIn(1, 2)
            val marginH = settings.marginLeftRem.effective() +
                (if (settings.syncOppositeMargins) settings.marginLeftRem.effective() else settings.marginRightRem.effective())
            val marginV = settings.marginTopRem.effective() +
                (if (settings.syncOppositeMargins) settings.marginTopRem.effective() else settings.marginBottomRem.effective())

            val usableAreaRatio = ((viewportWidthDp - marginH * 16f).coerceAtLeast(160f) / 360f) *
                ((viewportHeightDp - marginV * 16f).coerceAtLeast(240f) / 640f)
            val wordsPerPage = ((260f * usableAreaRatio * cols) / (fontScale * faceAdvanceFactor * (lineScale / 1.4f)))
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

    /**
     * Reconciles estimated page count for the active chapter with the WebView's live
     * measured subpage count after fonts and CSS columns finish layout.
     */
    fun reportLiveChapterPages(chapterIndex: Int, liveTotalPages: Int) {
        val current = _measurements.value.toMutableList()
        val idx = current.indexOfFirst { it.chapterIndex == chapterIndex }
        if (idx >= 0 && liveTotalPages >= 1) {
            current[idx] = current[idx].copy(estimatedPages = liveTotalPages)
            _measurements.value = current
            _totalPages.value = current.sumOf { it.estimatedPages }.coerceAtLeast(1)
        }
    }

    fun release() {
        measureJob?.cancel()
        scope.cancel()
    }
}
