package krazy.books.reader.ui.reader.viewers

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.webkit.WebView
import krazy.books.reader.data.preferences.SettingsRepository
import krazy.books.reader.engine.comic.ComicArchiveReader
import krazy.books.reader.engine.common.MemoryManager
import krazy.books.reader.engine.fxl.FxlDocumentEngine
import krazy.books.reader.engine.reflowable.ChapterMeasurer
import krazy.books.reader.engine.reflowable.ReflowableBookEngine
import krazy.books.reader.model.BookFormat
import krazy.books.reader.model.BookMetadata
import krazy.books.reader.model.ComicLayoutMode
import krazy.books.reader.model.Locator
import krazy.books.reader.model.PageTurnAnimation
import krazy.books.reader.model.RflDisplayMode
import krazy.books.reader.model.TocEntry
import krazy.books.reader.model.ViewerCategory
import krazy.books.reader.model.ViewerContract
import krazy.books.reader.services.audio.AudioPlayerController
import krazy.books.reader.services.audio.TtsTextSanitizer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

sealed class ActiveViewerHost(
    val category: ViewerCategory,
    val format: BookFormat
) : ViewerContract {
    protected val _locator = MutableStateFlow(Locator())
    val locatorFlow: StateFlow<Locator> = _locator.asStateFlow()

    protected val _metadata = MutableStateFlow(BookMetadata(title = "Loading...", format = format))
    val metadataFlow: StateFlow<BookMetadata> = _metadata.asStateFlow()

    protected val _toc = MutableStateFlow<List<TocEntry>>(emptyList())
    val tocFlow: StateFlow<List<TocEntry>> = _toc.asStateFlow()

    protected val _settingsTick = MutableStateFlow(0)
    val settingsTick: StateFlow<Int> = _settingsTick.asStateFlow()

    protected val _turnEpoch = MutableStateFlow(0)
    val turnEpoch: StateFlow<Int> = _turnEpoch.asStateFlow()

    @Volatile
    var lastTurnDirection: Int = 0
        protected set

    @Volatile
    var snapshotRequester: (() -> Bitmap?)? = null

    private val _curlSnapshot = MutableStateFlow<Bitmap?>(null)
    val curlSnapshot: StateFlow<Bitmap?> = _curlSnapshot.asStateFlow()

    fun captureTurnSnapshot() {
        _curlSnapshot.value = runCatching { snapshotRequester?.invoke() }.getOrNull()
    }

    fun clearCurlSnapshot() {
        val prev = _curlSnapshot.value
        _curlSnapshot.value = null
        if (prev != null && !prev.isRecycled) prev.recycle()
    }

    override fun currentLocator(): Locator = _locator.value
    override fun progressFraction(): Float = _locator.value.progressFraction
    override fun toc(): List<TocEntry> = _toc.value
    override fun applySettings() {
        _settingsTick.value += 1
    }
}

class ComicViewerHost(
    private val context: Context,
    format: BookFormat,
    private val settingsRepo: SettingsRepository
) : ActiveViewerHost(ViewerCategory.COMIC, format) {

    var reader: ComicArchiveReader? = null
        private set

    override suspend fun open(uri: Uri, locator: Locator?) {
        val archive = ComicArchiveReader(context, uri, format)
        val (meta, tocList) = archive.openIndex()
        reader = archive
        _metadata.value = meta
        _toc.value = tocList
        val initialIdx = (locator?.pageIndex ?: 0).coerceIn(0, (archive.pageCount - 1).coerceAtLeast(0))
        updatePage(initialIdx)
    }

    override suspend fun next(): Boolean {
        val total = reader?.pageCount ?: return false
        val step = stepSize()
        val nextIdx = (_locator.value.pageIndex + step).coerceAtMost(total - 1)
        if (nextIdx == _locator.value.pageIndex) return false
        captureTurnSnapshot()
        lastTurnDirection = 1
        _turnEpoch.value += 1
        updatePage(nextIdx)
        return true
    }

    override suspend fun prev(): Boolean {
        val step = stepSize()
        val prevIdx = (_locator.value.pageIndex - step).coerceAtLeast(0)
        if (prevIdx == _locator.value.pageIndex) return false
        captureTurnSnapshot()
        lastTurnDirection = -1
        _turnEpoch.value += 1
        updatePage(prevIdx)
        return true
    }

    override suspend fun goTo(locator: Locator) {
        val total = reader?.pageCount ?: return
        val idx = locator.pageIndex.coerceIn(0, (total - 1).coerceAtLeast(0))
        lastTurnDirection = 0
        _turnEpoch.value += 1
        updatePage(idx)
    }

    private fun stepSize(): Int {
        val s = settingsRepo.comicSettings.value
        if (s.layoutMode != ComicLayoutMode.TWO_PAGE) return 1
        if (s.skipCoverInTwoPage && _locator.value.pageIndex == 0) return 1
        return 2
    }

    fun updatePage(index: Int) {
        val total = (reader?.pageCount ?: 1).coerceAtLeast(1)
        val clamped = index.coerceIn(0, total - 1)
        val title = _toc.value.getOrNull(clamped)?.title ?: "Page ${clamped + 1}"
        _locator.value = Locator(
            progressFraction = if (total <= 1) 1f else clamped.toFloat() / (total - 1),
            pageIndex = clamped,
            entryIndex = clamped,
            chapterTitle = title
        )
    }

    suspend fun loadPage(index: Int, w: Int, h: Int): Bitmap? = reader?.getPageBitmap(index, w, h)

    override suspend fun selectedText(): String? = null

    override fun release() {
        clearCurlSnapshot()
        reader?.close()
        reader = null
    }
}

class ReflowableViewerHost(
    private val context: Context,
    format: BookFormat,
    private val settingsRepo: SettingsRepository
) : ActiveViewerHost(ViewerCategory.REFLOWABLE, format) {

    var engine: ReflowableBookEngine? = null
        private set
    val chapterMeasurer = ChapterMeasurer()
    val memory = MemoryManager()

    @Volatile
    var webViewRef: WebView? = null

    @Volatile
    var lastSelectedText: String = ""

    @Volatile
    var currentSubPageIndex: Int = 0

    @Volatile
    var currentSubPageTotal: Int = 1

    private val _currentHtml = MutableStateFlow("")
    val currentHtml: StateFlow<String> = _currentHtml.asStateFlow()

    override suspend fun open(uri: Uri, locator: Locator?) {
        // Chapter size limit removed: the engine never splits chapters by bytes.
        val eng = ReflowableBookEngine(context, uri, format)
        eng.isJsAllowedFlag = settingsRepo.securitySettings.value.allowBookJs
        val (meta, tocList) = eng.open()
        engine = eng
        memory.registerResource(eng) { it.close() }
        _metadata.value = meta
        _toc.value = tocList
        val targetChapter = (locator?.chapterIndex ?: 0).coerceIn(0, (eng.chapters.size - 1).coerceAtLeast(0))
        loadChapter(targetChapter, locator?.scrollOffsetRatio ?: 0f)
        chapterMeasurer.measureAll(eng.chapters, settingsRepo.rflSettings.value, 412, 860)
    }

    fun attachWebView(webView: WebView) {
        webViewRef = webView
        memory.registerWebView(webView)
    }

    fun detachWebView(webView: WebView) {
        if (webViewRef === webView) webViewRef = null
        memory.unregisterWebView(webView)
        memory.safeDestroyWebView(webView)
    }

    suspend fun loadChapter(index: Int, scrollRatio: Float = 0f) {
        val eng = engine ?: return
        val clamped = index.coerceIn(0, (eng.chapters.size - 1).coerceAtLeast(0))
        val settings = settingsRepo.rflSettings.value
        val tb = settingsRepo.toolbarSettings.value
        val allowJs = settingsRepo.securitySettings.value.allowBookJs
        eng.isJsAllowedFlag = allowJs
        currentSubPageIndex = 0
        currentSubPageTotal = 1
        _currentHtml.value = eng.getStyledChapterHtml(
            chapterIndex = clamped,
            settings = settings,
            allowBookJs = allowJs,
            targetContrastRatio = tb.contrastRatio,
            eyeComfort = tb.eyeComfortMode
        )
        val total = eng.chapters.size.coerceAtLeast(1)
        val title = eng.chapters.getOrNull(clamped)?.title ?: "Chapter ${clamped + 1}"
        _locator.value = Locator(
            progressFraction = ((clamped + scrollRatio) / total.toFloat()).coerceIn(0f, 1f),
            chapterIndex = clamped,
            scrollOffsetRatio = scrollRatio,
            cfi = "chapter:$clamped",
            chapterTitle = title
        )
    }

    fun updateSubPageState(pageIdx: Int, totalPages: Int) {
        currentSubPageIndex = pageIdx.coerceAtLeast(0)
        currentSubPageTotal = totalPages.coerceAtLeast(1)
        val totalCh = (engine?.chapters?.size ?: 1).coerceAtLeast(1)
        val ratio = currentSubPageIndex.toFloat() / currentSubPageTotal.toFloat()
        val ch = _locator.value.chapterIndex
        chapterMeasurer.reportLiveChapterPages(ch, currentSubPageTotal)
        _locator.value = _locator.value.copy(
            progressFraction = ((ch + ratio) / totalCh.toFloat()).coerceIn(0f, 1f),
            scrollOffsetRatio = ratio
        )
    }

    override suspend fun next(): Boolean {
        val s = settingsRepo.rflSettings.value
        val wv = webViewRef
        val wantCurl = needsCurlSnapshot()
        // Capture the snapshot BEFORE the page moves, otherwise the curl texture
        // is the already-turned page and the animation looks like nothing happened.
        if (wantCurl) captureTurnSnapshot()
        // PAGE mode is always horizontal pagination (direction no longer gates it).
        if (s.displayMode == RflDisplayMode.PAGE && wv != null) {
            val movedInChapter = withContext(Dispatchers.Main) {
                evaluateJsBoolean(wv, "window.krazyNextSubPage && window.krazyNextSubPage()")
            }
            if (movedInChapter) {
                lastTurnDirection = 1
                _turnEpoch.value += 1
                return true
            }
        }
        val total = engine?.chapters?.size ?: run {
            if (wantCurl) clearCurlSnapshot()
            return false
        }
        val current = _locator.value.chapterIndex
        if (current + 1 >= total) {
            if (wantCurl) clearCurlSnapshot()
            return false
        }
        lastTurnDirection = 1
        _turnEpoch.value += 1
        loadChapter(current + 1)
        return true
    }

    override suspend fun prev(): Boolean {
        val s = settingsRepo.rflSettings.value
        val wv = webViewRef
        val wantCurl = needsCurlSnapshot()
        if (wantCurl) captureTurnSnapshot()
        if (s.displayMode == RflDisplayMode.PAGE && wv != null) {
            val movedInChapter = withContext(Dispatchers.Main) {
                evaluateJsBoolean(wv, "window.krazyPrevSubPage && window.krazyPrevSubPage()")
            }
            if (movedInChapter) {
                lastTurnDirection = -1
                _turnEpoch.value += 1
                return true
            }
        }
        val current = _locator.value.chapterIndex
        if (current <= 0) {
            if (wantCurl) clearCurlSnapshot()
            return false
        }
        lastTurnDirection = -1
        _turnEpoch.value += 1
        loadChapter(current - 1)
        return true
    }

    private fun needsCurlSnapshot(): Boolean =
        settingsRepo.animationSettings.value.pageTurnAnimation == PageTurnAnimation.CURL

    override suspend fun goTo(locator: Locator) {
        lastTurnDirection = 0
        _turnEpoch.value += 1
        loadChapter(locator.chapterIndex, locator.scrollOffsetRatio)
    }

    override fun applySettings() {
        super.applySettings()
        engine?.let { eng ->
            chapterMeasurer.measureAll(eng.chapters, settingsRepo.rflSettings.value, 412, 860)
        }
    }

    override suspend fun selectedText(): String? = lastSelectedText.takeIf { it.isNotBlank() }

    /**
     * Extracts ONLY visible prose on screen via WebView JS, falling back to chapter plain text,
     * with all XHTML/HTML/CSS/code syntax stripped out.
     */
    suspend fun extractVisibleTtsText(includeCode: Boolean = false): String {
        val wv = webViewRef
        if (wv != null) {
            val rawVisible = withContext(Dispatchers.Main) {
                suspendCancellableCoroutine<String> { cont ->
                    val arg = if (includeCode) "true" else "false"
                    wv.evaluateJavascript("window.krazyExtractVisiblePageText ? window.krazyExtractVisiblePageText($arg) : ''") { res ->
                        val cleaned = res?.trim()?.removeSurrounding("\"")
                            ?.replace("\\n", "\n")
                            ?.replace("\\\"", "\"")
                            .orEmpty()
                        cont.resume(cleaned)
                    }
                }
            }
            val prose = TtsTextSanitizer.extractVisibleProse(rawVisible)
            if (prose.isNotBlank()) return prose
        }
        val fallbackChapter = withContext(Dispatchers.IO) {
            engine?.getChapterPlainText(_locator.value.chapterIndex).orEmpty()
        }
        return TtsTextSanitizer.extractVisibleProse(fallbackChapter)
    }

    private suspend fun evaluateJsBoolean(wv: WebView, script: String): Boolean =
        suspendCancellableCoroutine { cont ->
            wv.evaluateJavascript("(function(){ return !!($script); })()") { result ->
                cont.resume(result == "true")
            }
        }

    override fun release() {
        clearCurlSnapshot()
        chapterMeasurer.release()
        webViewRef = null
        memory.destroy()
        engine = null
    }
}

class FxlViewerHost(
    private val context: Context,
    format: BookFormat,
    private val settingsRepo: SettingsRepository
) : ActiveViewerHost(ViewerCategory.FXL, format) {

    var engine: FxlDocumentEngine? = null
        private set

    override suspend fun open(uri: Uri, locator: Locator?) {
        val eng = FxlDocumentEngine(context, uri, format)
        val (meta, tocList) = eng.open()
        engine = eng
        _metadata.value = meta
        _toc.value = tocList
        val target = (locator?.pageIndex ?: 0).coerceIn(0, (eng.pageCount - 1).coerceAtLeast(0))
        updatePage(target)
    }

    override suspend fun next(): Boolean {
        val total = engine?.pageCount ?: return false
        val step = if (isTwoPage()) {
            if (isSkipCover() && _locator.value.pageIndex == 0) 1 else 2
        } else 1
        val nextIdx = (_locator.value.pageIndex + step).coerceAtMost(total - 1)
        if (nextIdx == _locator.value.pageIndex) return false
        captureTurnSnapshot()
        lastTurnDirection = 1
        _turnEpoch.value += 1
        updatePage(nextIdx)
        return true
    }

    override suspend fun prev(): Boolean {
        val step = if (isTwoPage()) 2 else 1
        val prevIdx = (_locator.value.pageIndex - step).coerceAtLeast(0)
        if (prevIdx == _locator.value.pageIndex) return false
        captureTurnSnapshot()
        lastTurnDirection = -1
        _turnEpoch.value += 1
        updatePage(prevIdx)
        return true
    }

    override suspend fun goTo(locator: Locator) {
        val total = engine?.pageCount ?: return
        lastTurnDirection = 0
        _turnEpoch.value += 1
        updatePage(locator.pageIndex.coerceIn(0, (total - 1).coerceAtLeast(0)))
    }

    fun updatePage(index: Int) {
        val total = (engine?.pageCount ?: 1).coerceAtLeast(1)
        val clamped = index.coerceIn(0, total - 1)
        _locator.value = Locator(
            progressFraction = if (total <= 1) 1f else clamped.toFloat() / (total - 1),
            pageIndex = clamped,
            chapterTitle = "Page ${clamped + 1} of $total"
        )
    }

    fun isTwoPage(): Boolean = when (format) {
        BookFormat.PDF -> settingsRepo.pdfSettings.value.twoPageMode
        BookFormat.DJVU -> settingsRepo.djvuSettings.value.twoPageMode
        BookFormat.XPS -> settingsRepo.xpsSettings.value.twoPageMode
        BookFormat.SVG -> settingsRepo.svgSettings.value.twoPageMode
        else -> false
    }

    fun isSkipCover(): Boolean = when (format) {
        BookFormat.PDF -> settingsRepo.pdfSettings.value.skipCoverInTwoPage
        BookFormat.DJVU -> settingsRepo.djvuSettings.value.skipCoverInTwoPage
        BookFormat.XPS -> settingsRepo.xpsSettings.value.skipCoverInTwoPage
        BookFormat.SVG -> settingsRepo.svgSettings.value.skipCoverInTwoPage
        else -> true
    }

    override suspend fun selectedText(): String? {
        return engine?.extractPageText(_locator.value.pageIndex)?.takeIf { it.isNotBlank() }
    }

    override fun release() {
        clearCurlSnapshot()
        engine?.close()
        engine = null
    }
}

class AudioViewerHost(
    private val context: Context,
    format: BookFormat,
    private val settingsRepo: SettingsRepository
) : ActiveViewerHost(ViewerCategory.AUDIO, format) {

    private var audioUri: Uri? = null

    override suspend fun open(uri: Uri, locator: Locator?) {
        audioUri = uri
        val title = (uri.lastPathSegment ?: "Audiobook").substringBeforeLast('.')
        _metadata.value = BookMetadata(title = title, format = format)
        _toc.value = listOf(TocEntry("audio_0", title, Locator(0f, audioPositionMs = 0L, chapterTitle = title)))
        AudioPlayerController.playUri(context, uri, title, locator?.audioPositionMs ?: 0L)
        AudioPlayerController.setSpeed(settingsRepo.audioSettings.value.playbackSpeed)
    }

    override suspend fun next(): Boolean {
        val s = settingsRepo.audioSettings.value
        AudioPlayerController.skip(s.skipUnit, forward = true, settings = s)
        syncLocatorFromAudio()
        return true
    }

    override suspend fun prev(): Boolean {
        val s = settingsRepo.audioSettings.value
        AudioPlayerController.skip(s.skipUnit, forward = false, settings = s)
        syncLocatorFromAudio()
        return true
    }

    override suspend fun goTo(locator: Locator) {
        AudioPlayerController.seekTo(locator.audioPositionMs)
        syncLocatorFromAudio()
    }

    override fun currentLocator(): Locator {
        syncLocatorFromAudio()
        return _locator.value
    }

    private fun syncLocatorFromAudio() {
        val st = AudioPlayerController.state.value
        val dur = st.durationMs.coerceAtLeast(1L)
        _locator.value = Locator(
            progressFraction = (st.positionMs.toFloat() / dur).coerceIn(0f, 1f),
            audioPositionMs = st.positionMs,
            chapterTitle = st.title
        )
    }

    override suspend fun selectedText(): String? = null
    override fun release() = Unit
}