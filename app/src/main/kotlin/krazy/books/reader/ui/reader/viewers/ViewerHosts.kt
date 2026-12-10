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
import krazy.books.reader.engine.reflowable.SpineChapter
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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

private data class ResolvedCfiTarget(
    val chapterIndex: Int,
    val progressFraction: Float,
    val anchorId: String?
)

private object ReflowableCfiHelper {
    private fun sanitizeAssertion(raw: String): String =
        raw.substringAfterLast('/').substringBefore('.').replace(Regex("[^A-Za-z0-9_.-]"), "_")

    fun build(
        chapters: List<SpineChapter>,
        chapterIndex: Int,
        subPageIndex: Int = 0,
        subPageTotal: Int = 1,
        progressFraction: Float = 0f,
        anchorId: String? = null
    ): String {
        val ch = chapters.getOrNull(chapterIndex) ?: return ""
        val spineStep = (chapterIndex + 1) * 2
        val idPart = ch.assetPath.takeIf { it.isNotBlank() }
            ?.let(::sanitizeAssertion)
            ?.takeIf { it.isNotBlank() }
            ?.let { "[$it]" }
            .orEmpty()
        val anchorPart = anchorId?.takeIf { it.isNotBlank() }?.let { "!/4/$it" }.orEmpty()
        val safeTotal = subPageTotal.coerceAtLeast(1)
        val safeSub = subPageIndex.coerceIn(0, safeTotal - 1)
        val pct = (progressFraction.coerceIn(0f, 1f) * 10000f).toInt()
        return "epubcfi(/6/$spineStep$idPart$anchorPart!/4/2[$safeSub/$safeTotal:@$pct]:0)"
    }

    fun resolve(chapters: List<SpineChapter>, cfi: String?): ResolvedCfiTarget? {
        val raw = cfi?.trim().orEmpty()
        if (raw.isEmpty() || chapters.isEmpty()) return null

        if (raw.startsWith("chapter:", ignoreCase = true)) {
            val idx = raw.substringAfter(':').trim().toIntOrNull() ?: return null
            return ResolvedCfiTarget(idx.coerceIn(0, chapters.lastIndex), 0f, null)
        }

        val inner = raw.removePrefix("epubcfi(").removeSuffix(")").trim()
        val spineMatch = Regex("""/6/(\d+)(?:\[([^\]]+)\])?""").find(inner)
        var resolvedIndex: Int? = null

        if (spineMatch != null) {
            val assertion = spineMatch.groupValues.getOrNull(2)?.takeIf { it.isNotBlank() }
            if (assertion != null) {
                val byPath = chapters.indexOfFirst {
                    sanitizeAssertion(it.assetPath).equals(assertion, ignoreCase = true)
                }
                if (byPath >= 0) resolvedIndex = byPath
            }
            if (resolvedIndex == null) {
                val step = spineMatch.groupValues[1].toIntOrNull()
                if (step != null && step >= 2) {
                    resolvedIndex = ((step / 2) - 1).coerceIn(0, chapters.lastIndex)
                }
            }
        }

        val targetIndex = resolvedIndex ?: return null

        val anchorMatch = Regex("""!/4/([A-Za-z0-9_.:-]+)""").find(inner)
        val anchorId = anchorMatch?.groupValues?.getOrNull(1)?.takeIf {
            !it.startsWith("2[") && it.toIntOrNull() == null
        }

        val subPageMatch = Regex("""\[(\d+)/(\d+):@(\d+)\]""").find(inner)
        val progress = if (subPageMatch != null) {
            val pct = subPageMatch.groupValues[3].toIntOrNull()
            if (pct != null) {
                (pct / 10000f).coerceIn(0f, 1f)
            } else {
                val cur = subPageMatch.groupValues[1].toIntOrNull() ?: 0
                val tot = (subPageMatch.groupValues[2].toIntOrNull() ?: 1).coerceAtLeast(1)
                if (tot <= 1) 0f else (cur.toFloat() / tot.toFloat()).coerceIn(0f, 1f)
            }
        } else {
            0f
        }

        return ResolvedCfiTarget(
            chapterIndex = targetIndex,
            progressFraction = progress,
            anchorId = anchorId
        )
    }
}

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

    private val snapshotLock = Any()

    fun captureTurnSnapshot() {
        val req = snapshotRequester ?: return
        val captured = runCatching { req() }.getOrNull() ?: return
        if (captured.isRecycled) return
        synchronized(snapshotLock) {
            val prev = _curlSnapshot.value
            _curlSnapshot.value = captured
            if (prev != null && prev !== captured && !prev.isRecycled) {
                runCatching { prev.recycle() }
            }
        }
    }

    fun clearCurlSnapshot() {
        synchronized(snapshotLock) {
            val prev = _curlSnapshot.value
            _curlSnapshot.value = null
            if (prev != null && !prev.isRecycled) {
                runCatching { prev.recycle() }
            }
        }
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

    private val turnMutex = Mutex()

    override suspend fun open(uri: Uri, locator: Locator?) {
        val archive = ComicArchiveReader(context, uri, format)
        val (meta, tocList) = archive.openIndex()
        reader = archive
        _metadata.value = meta
        _toc.value = tocList
        val initialIdx = (locator?.pageIndex ?: 0).coerceIn(0, (archive.pageCount - 1).coerceAtLeast(0))
        updatePage(initialIdx)
    }

    override suspend fun next(): Boolean = turnMutex.withLock {
        val total = reader?.pageCount ?: return@withLock false
        val step = stepSize()
        val nextIdx = (_locator.value.pageIndex + step).coerceAtMost(total - 1)
        if (nextIdx == _locator.value.pageIndex) return@withLock false
        if (needsCurlSnapshot()) captureTurnSnapshot()
        lastTurnDirection = 1
        _turnEpoch.value += 1
        updatePage(nextIdx)
        true
    }

    override suspend fun prev(): Boolean = turnMutex.withLock {
        val step = stepSize()
        val prevIdx = (_locator.value.pageIndex - step).coerceAtLeast(0)
        if (prevIdx == _locator.value.pageIndex) return@withLock false
        if (needsCurlSnapshot()) captureTurnSnapshot()
        lastTurnDirection = -1
        _turnEpoch.value += 1
        updatePage(prevIdx)
        true
    }

    override suspend fun goTo(locator: Locator) = turnMutex.withLock {
        val total = reader?.pageCount ?: return@withLock
        val idx = locator.pageIndex.coerceIn(0, (total - 1).coerceAtLeast(0))
        lastTurnDirection = 0
        _turnEpoch.value += 1
        updatePage(idx)
    }

    private fun needsCurlSnapshot(): Boolean =
        settingsRepo.animationSettings.value.pageTurnAnimation == PageTurnAnimation.CURL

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

    private val hostScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var measureJob: Job? = null

    @Volatile
    var webViewRef: WebView? = null

    @Volatile
    var lastSelectedText: String = ""

    @Volatile
    var currentSubPageIndex: Int = 0

    @Volatile
    var currentSubPageTotal: Int = 1

    @Volatile
    var pendingStartAtEnd: Boolean = false

    @Volatile
    var pendingProgress: Float = 0f

    @Volatile
    var pendingAnchorId: String? = null

    private val _currentHtml = MutableStateFlow("")
    val currentHtml: StateFlow<String> = _currentHtml.asStateFlow()

    override suspend fun open(uri: Uri, locator: Locator?) {
        val eng = ReflowableBookEngine(context, uri, format)
        eng.isJsAllowedFlag = settingsRepo.securitySettings.value.allowBookJs
        val (meta, tocList) = eng.open()
        engine = eng
        memory.registerResource(eng) { it.close() }
        _metadata.value = meta
        _toc.value = tocList

        val resolved: ResolvedCfiTarget? = ReflowableCfiHelper.resolve(eng.chapters, locator?.cfi)
        val targetChapter = (resolved?.chapterIndex ?: locator?.chapterIndex ?: 0)
            .coerceIn(0, (eng.chapters.size - 1).coerceAtLeast(0))
        val targetRatio = (resolved?.progressFraction?.takeIf { it > 0f }
            ?: locator?.scrollOffsetRatio
            ?: 0f).coerceIn(0f, 1f)

        loadChapter(
            index = targetChapter,
            scrollRatio = targetRatio,
            anchorId = resolved?.anchorId
        )
        scheduleChapterMeasurement(eng, delayMs = 150L)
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

    suspend fun loadChapter(
        index: Int,
        scrollRatio: Float = 0f,
        startAtEnd: Boolean = false,
        anchorId: String? = null
    ) {
        val eng = engine ?: return
        val clamped = index.coerceIn(0, (eng.chapters.size - 1).coerceAtLeast(0))
        val clampedRatio = scrollRatio.coerceIn(0f, 1f)
        val settings = settingsRepo.rflSettings.value
        val tb = settingsRepo.toolbarSettings.value
        val allowJs = settingsRepo.securitySettings.value.allowBookJs
        eng.isJsAllowedFlag = allowJs

        currentSubPageIndex = 0
        currentSubPageTotal = 1
        pendingStartAtEnd = startAtEnd
        pendingProgress = if (startAtEnd) 1f else clampedRatio
        pendingAnchorId = anchorId

        val html = withContext(Dispatchers.IO) {
            eng.getStyledChapterHtml(
                chapterIndex = clamped,
                settings = settings,
                allowBookJs = allowJs,
                targetContrastRatio = tb.contrastRatio,
                eyeComfort = tb.eyeComfortMode
            )
        }
        _currentHtml.value = html

        val total = eng.chapters.size.coerceAtLeast(1)
        val title = eng.chapters.getOrNull(clamped)?.title ?: "Chapter ${clamped + 1}"
        val cfi = ReflowableCfiHelper.build(
            chapters = eng.chapters,
            chapterIndex = clamped,
            subPageIndex = 0,
            subPageTotal = 1,
            progressFraction = pendingProgress,
            anchorId = anchorId
        ).ifBlank { "chapter:$clamped" }

        _locator.value = Locator(
            progressFraction = ((clamped + pendingProgress) / total.toFloat()).coerceIn(0f, 1f),
            chapterIndex = clamped,
            scrollOffsetRatio = pendingProgress,
            cfi = cfi,
            chapterTitle = title
        )
    }

    fun updateSubPageState(pageIdx: Int, totalPages: Int) {
        val safeTotal = totalPages.coerceAtLeast(1)
        val safeIdx = pageIdx.coerceIn(0, safeTotal - 1)
        currentSubPageIndex = safeIdx
        currentSubPageTotal = safeTotal

        val eng = engine
        val totalCh = (eng?.chapters?.size ?: 1).coerceAtLeast(1)
        val ratio = if (safeTotal <= 1) 0f else safeIdx.toFloat() / safeTotal.toFloat()
        val ch = _locator.value.chapterIndex
        val updatedCfi = eng?.let {
            ReflowableCfiHelper.build(
                chapters = it.chapters,
                chapterIndex = ch,
                subPageIndex = safeIdx,
                subPageTotal = safeTotal,
                progressFraction = ratio
            )
        }?.takeIf { it.isNotBlank() } ?: _locator.value.cfi

        chapterMeasurer.reportLiveChapterPages(ch, safeTotal)
        _locator.value = _locator.value.copy(
            progressFraction = ((ch + ratio) / totalCh.toFloat()).coerceIn(0f, 1f),
            scrollOffsetRatio = ratio,
            cfi = updatedCfi
        )
    }

    override suspend fun next(): Boolean {
        val s = settingsRepo.rflSettings.value
        val wv = webViewRef
        val wantCurl = needsCurlSnapshot() && curlSnapshot.value == null

        if (s.displayMode == RflDisplayMode.PAGE && wv != null) {
            val movedInChapter = withContext(Dispatchers.Main) {
                if (wantCurl) captureTurnSnapshot()
                evaluateJsBoolean(wv, "window.krazyNextSubPage && window.krazyNextSubPage()")
            }
            if (movedInChapter) {
                lastTurnDirection = 1
                _turnEpoch.value += 1
                return true
            }
            if (wantCurl) clearCurlSnapshot()
        }

        val total = engine?.chapters?.size ?: return false
        val current = _locator.value.chapterIndex
        if (current + 1 >= total) return false
        lastTurnDirection = 1
        _turnEpoch.value += 1
        loadChapter(current + 1)
        return true
    }

    override suspend fun prev(): Boolean {
        val s = settingsRepo.rflSettings.value
        val wv = webViewRef
        val wantCurl = needsCurlSnapshot() && curlSnapshot.value == null

        if (s.displayMode == RflDisplayMode.PAGE && wv != null) {
            val movedInChapter = withContext(Dispatchers.Main) {
                if (wantCurl) captureTurnSnapshot()
                evaluateJsBoolean(wv, "window.krazyPrevSubPage && window.krazyPrevSubPage()")
            }
            if (movedInChapter) {
                lastTurnDirection = -1
                _turnEpoch.value += 1
                return true
            }
            if (wantCurl) clearCurlSnapshot()
        }

        val current = _locator.value.chapterIndex
        if (current <= 0) return false
        lastTurnDirection = -1
        _turnEpoch.value += 1
        loadChapter(current - 1, startAtEnd = true)
        return true
    }

    private fun needsCurlSnapshot(): Boolean =
        settingsRepo.animationSettings.value.pageTurnAnimation == PageTurnAnimation.CURL

    override suspend fun goTo(locator: Locator) {
        val eng = engine
        val resolved: ResolvedCfiTarget? = eng?.let { ReflowableCfiHelper.resolve(it.chapters, locator.cfi) }
        val targetChapter = resolved?.chapterIndex ?: locator.chapterIndex
        val targetRatio = resolved?.progressFraction?.takeIf { it > 0f } ?: locator.scrollOffsetRatio
        lastTurnDirection = 0
        _turnEpoch.value += 1
        loadChapter(
            index = targetChapter,
            scrollRatio = targetRatio,
            anchorId = resolved?.anchorId
        )
    }

    override fun applySettings() {
        super.applySettings()
        engine?.let { eng ->
            scheduleChapterMeasurement(eng, delayMs = 200L)
        }
    }

    private fun scheduleChapterMeasurement(eng: ReflowableBookEngine, delayMs: Long) {
        measureJob?.cancel()
        val settingsSnapshot = settingsRepo.rflSettings.value
        val chaptersSnapshot = eng.chapters
        measureJob = hostScope.launch(Dispatchers.Default) {
            delay(delayMs)
            chapterMeasurer.measureAll(chaptersSnapshot, settingsSnapshot, 412, 860)
        }
    }

    override suspend fun selectedText(): String? = lastSelectedText.takeIf { it.isNotBlank() }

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
                        if (cont.isActive) cont.resume(cleaned)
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
        withContext(Dispatchers.Main) {
            suspendCancellableCoroutine { cont ->
                try {
                    wv.evaluateJavascript("(function(){ try { return !!($script); } catch (e) { return false; } })()") { result ->
                        if (cont.isActive) cont.resume(result == "true")
                    }
                } catch (_: Throwable) {
                    if (cont.isActive) cont.resume(false)
                }
            }
        }

    override fun release() {
        measureJob?.cancel()
        hostScope.cancel()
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

    private val turnMutex = Mutex()

    override suspend fun open(uri: Uri, locator: Locator?) {
        val eng = FxlDocumentEngine(context, uri, format)
        val (meta, tocList) = eng.open()
        engine = eng
        _metadata.value = meta
        _toc.value = tocList
        val target = (locator?.pageIndex ?: 0).coerceIn(0, (eng.pageCount - 1).coerceAtLeast(0))
        updatePage(target)
    }

    override suspend fun next(): Boolean = turnMutex.withLock {
        val total = engine?.pageCount ?: return@withLock false
        val step = if (isTwoPage()) {
            if (isSkipCover() && _locator.value.pageIndex == 0) 1 else 2
        } else 1
        val nextIdx = (_locator.value.pageIndex + step).coerceAtMost(total - 1)
        if (nextIdx == _locator.value.pageIndex) return@withLock false
        if (needsCurlSnapshot()) captureTurnSnapshot()
        lastTurnDirection = 1
        _turnEpoch.value += 1
        updatePage(nextIdx)
        true
    }

    override suspend fun prev(): Boolean = turnMutex.withLock {
        val step = if (isTwoPage()) 2 else 1
        val prevIdx = (_locator.value.pageIndex - step).coerceAtLeast(0)
        if (prevIdx == _locator.value.pageIndex) return@withLock false
        if (needsCurlSnapshot()) captureTurnSnapshot()
        lastTurnDirection = -1
        _turnEpoch.value += 1
        updatePage(prevIdx)
        true
    }

    override suspend fun goTo(locator: Locator) = turnMutex.withLock {
        val total = engine?.pageCount ?: return@withLock
        lastTurnDirection = 0
        _turnEpoch.value += 1
        updatePage(locator.pageIndex.coerceIn(0, (total - 1).coerceAtLeast(0)))
    }

    private fun needsCurlSnapshot(): Boolean =
        settingsRepo.animationSettings.value.pageTurnAnimation == PageTurnAnimation.CURL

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
