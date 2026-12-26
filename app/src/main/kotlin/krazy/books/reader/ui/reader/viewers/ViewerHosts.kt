package krazy.books.reader.ui.reader.viewers

import android.content.Context
import android.graphics.Bitmap
import android.graphics.RectF
import android.net.Uri
import krazy.books.reader.data.preferences.SettingsRepository
import krazy.books.reader.engine.comic.ComicArchiveReader
import krazy.books.reader.engine.common.MemoryManager
import krazy.books.reader.engine.fxl.FxlDocumentEngine
import krazy.books.crengine.RenderedCrenginePage
import krazy.books.reader.engine.reflowable.CrengineBookEngine
import krazy.books.reader.engine.reflowable.CrengineReadingPosition
import krazy.books.reader.engine.reflowable.MeasuredTocEntry
import krazy.books.reader.engine.reflowable.ReaderSurfaceResolver
import krazy.books.reader.engine.reflowable.ReflowThemeSpec
import krazy.books.reader.engine.reflowable.ReflowableChapterIndex
import krazy.books.reader.engine.reflowable.effectiveThemeForRendering
import krazy.books.reader.engine.reflowable.toReflowSpec
import krazy.books.reader.model.BookFormat
import krazy.books.reader.model.BookMetadata
import krazy.books.reader.model.ComicLayoutMode
import krazy.books.reader.model.Locator
import krazy.books.reader.model.PageTurnAnimation
import krazy.books.reader.model.RflSettings
import krazy.books.reader.model.RflWallpaperMode
import krazy.books.reader.model.TocEntry
import krazy.books.reader.model.ViewerCategory
import krazy.books.reader.model.ViewerContract
import krazy.books.reader.services.audio.AudioPlayerController
import krazy.books.reader.services.audio.TtsTextSanitizer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Everything the CREngine surface needs to show one page, published as ONE atomic value.
 * [version] increases on every load; the surface renders each version exactly once.
 */
data class LoadedChapterPage(
    val pageIndex: Int = 0,
    val totalPages: Int = 1,
    val version: Int = 0,
    val startAtEnd: Boolean = false,
    val progress: Float = 0f,
    val anchorId: String? = null
)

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
    private val turnLock = Any()

    protected fun advanceTurn(direction: Int) {
        synchronized(turnLock) {
            lastTurnDirection = direction
            _turnEpoch.value = _turnEpoch.value + 1
        }
    }

    protected fun primeTurnDirection(direction: Int) {
        lastTurnDirection = direction
    }

    fun captureTurnSnapshot(): Boolean {
        val req = synchronized(snapshotLock) { snapshotRequester }
        val captured = req?.let { runCatching { it() }.getOrNull() }
        return synchronized(snapshotLock) {
            if (captured == null || captured.isRecycled) {
                _curlSnapshot.value = null
                false
            } else {
                _curlSnapshot.value = captured
                true
            }
        }
    }

    fun clearCurlSnapshot(expected: Bitmap? = null) {
        synchronized(snapshotLock) {
            if (expected == null || _curlSnapshot.value === expected) {
                _curlSnapshot.value = null
            }
        }
    }

    override fun currentLocator(): Locator = _locator.value
    override fun progressFraction(): Float = _locator.value.progressFraction
    override fun toc(): List<TocEntry> = _toc.value
    override fun applySettings() {
        _settingsTick.value += 1
    }

    open fun trimMemory(level: Int) {}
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
        advanceTurn(1)
        updatePage(nextIdx)
        true
    }

    override suspend fun prev(): Boolean = turnMutex.withLock {
        val step = stepSize()
        val prevIdx = (_locator.value.pageIndex - step).coerceAtLeast(0)
        if (prevIdx == _locator.value.pageIndex) return@withLock false
        if (needsCurlSnapshot()) captureTurnSnapshot()
        advanceTurn(-1)
        updatePage(prevIdx)
        true
    }

    override suspend fun goTo(locator: Locator) = turnMutex.withLock {
        val total = reader?.pageCount ?: return@withLock
        val idx = locator.pageIndex.coerceIn(0, (total - 1).coerceAtLeast(0))
        clearCurlSnapshot()
        advanceTurn(0)
        updatePage(idx)
    }

    private fun needsCurlSnapshot(): Boolean =
        settingsRepo.animationSettings.value.pageTurnAnimation != PageTurnAnimation.NONE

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

    var engine: CrengineBookEngine? = null
        private set
    val chapterIndex = ReflowableChapterIndex()
    val memory = MemoryManager()

    private val stateLock = Any()
    private val turnMutex = Mutex()
    private var pageVersion: Int = 0
    private var pendingLocator: Locator? = null
    private var chapterIndexLayoutVersion = -1

    @Volatile
    var lastSelectedText: String = ""

    @Volatile
    var currentSubPageIndex: Int = 0

    @Volatile
    var currentSubPageTotal: Int = 1

    private val _chapterPage = MutableStateFlow(LoadedChapterPage())
    val chapterPage: StateFlow<LoadedChapterPage> = _chapterPage.asStateFlow()

    val measuredTocFlow: StateFlow<List<MeasuredTocEntry>> = chapterIndex.measuredTocFlow

    override suspend fun open(uri: Uri, locator: Locator?) {
        val eng = CrengineBookEngine.acquire(context, uri, format)
        val (meta, tocList) = eng.open()
        engine = eng
        memory.registerResource(eng) { it.close() }
        memory.registerTrimmable(eng)
        // Register CREngine native handle for explicit eviction on close/switch
        memory.registerNativeDocument(eng.nativeHandle, uri.toString(), format.name)
        pendingLocator = locator
        chapterIndexLayoutVersion = -1
        _metadata.value = meta
        _toc.value = tocList
        val initialPage = (locator?.pageIndex ?: 0).coerceAtLeast(0)
        synchronized(stateLock) {
            currentSubPageIndex = initialPage
            currentSubPageTotal = 1
            _chapterPage.value = LoadedChapterPage(
                pageIndex = initialPage,
                totalPages = 1,
                version = pageVersion
            )
        }
    }

    suspend fun currentThemeSpec(): ReflowThemeSpec {
        val theme = settingsRepo.readerTheme.value
        val pageBackground = settingsRepo.readerPageBackground.value
        val palette = ReaderSurfaceResolver.resolve(context, pageBackground, theme)
        return theme.effectiveThemeForRendering(palette).toReflowSpec(palette)
    }

    override fun applySettings() {
        super.applySettings()
        synchronized(stateLock) {
            pageVersion += 1
            _chapterPage.value = _chapterPage.value.copy(version = pageVersion)
        }
    }

    suspend fun onSettingsChanged(newSettings: RflSettings, newAllowBookJs: Boolean) {
        applySettings()
    }

    private fun titleForPage(page: Int, toc: List<TocEntry>, fallback: String): String {
        var title = fallback
        for (entry in toc) {
            if (entry.locator.pageIndex <= page) title = entry.title else break
        }
        return title
    }

    private fun publishPage(page: Int, totalPages: Int) {
        val safeTotal = totalPages.coerceAtLeast(1)
        val safePage = page.coerceIn(0, safeTotal - 1)
        val toc = _toc.value
        val tocIndex = if (toc.isEmpty()) 0 else {
            toc.indexOfLast { it.locator.pageIndex <= safePage }.coerceAtLeast(0)
        }
        val title = titleForPage(safePage, toc, _metadata.value.title)
        val ratio = CrengineReadingPosition.fractionForPage(safePage, safeTotal)
        synchronized(stateLock) {
            pageVersion += 1
            currentSubPageIndex = safePage
            currentSubPageTotal = safeTotal
            _chapterPage.value = LoadedChapterPage(
                pageIndex = safePage,
                totalPages = safeTotal,
                version = pageVersion,
                progress = ratio
            )
            _locator.value = Locator(
                progressFraction = ratio,
                chapterIndex = tocIndex,
                pageIndex = safePage,
                entryIndex = tocIndex,
                cfi = "page:$safePage",
                scrollOffsetRatio = if (safeTotal <= 1) 0f else safePage.toFloat() / safeTotal.toFloat(),
                chapterTitle = title
            )
            if (_metadata.value.totalPages != safeTotal) {
                _metadata.value = _metadata.value.copy(totalPages = safeTotal)
            }
        }
    }

    private fun needsTurnSnapshot(): Boolean =
        settingsRepo.animationSettings.value.pageTurnAnimation != PageTurnAnimation.NONE

    override suspend fun next(): Boolean = turnMutex.withLock {
        val eng = engine
        if (eng == null) {
            clearCurlSnapshot()
            return@withLock false
        }
        val current = _chapterPage.value.pageIndex
        val total = eng.pageCount.coerceAtLeast(1)
        if (current + 1 >= total) {
            clearCurlSnapshot()
            return@withLock false
        }
        primeTurnDirection(1)
        if (needsTurnSnapshot()) captureTurnSnapshot() else clearCurlSnapshot()
        val moved = withContext(Dispatchers.IO) { eng.goToPage(current + 1) }
        if (!moved) {
            clearCurlSnapshot()
            return@withLock false
        }
        publishPage(eng.currentPage, eng.pageCount)
        advanceTurn(1)
        true
    }

    override suspend fun prev(): Boolean = turnMutex.withLock {
        val eng = engine
        if (eng == null) {
            clearCurlSnapshot()
            return@withLock false
        }
        val current = _chapterPage.value.pageIndex
        if (current <= 0) {
            clearCurlSnapshot()
            return@withLock false
        }
        primeTurnDirection(-1)
        if (needsTurnSnapshot()) captureTurnSnapshot() else clearCurlSnapshot()
        val moved = withContext(Dispatchers.IO) { eng.goToPage(current - 1) }
        if (!moved) {
            clearCurlSnapshot()
            return@withLock false
        }
        publishPage(eng.currentPage, eng.pageCount)
        advanceTurn(-1)
        true
    }

    override suspend fun goTo(locator: Locator) = turnMutex.withLock {
        clearCurlSnapshot()
        val eng = engine ?: return@withLock
        if (pendingLocator != null && eng.pageCount <= 1) {
            pendingLocator = locator
            return@withLock
        }
        val total = eng.pageCount.coerceAtLeast(1)
        val page = CrengineReadingPosition.pageForLocator(locator, total, eng.tocEntries)
        advanceTurn(0)
        withContext(Dispatchers.IO) { eng.goToPage(page) }
        publishPage(eng.currentPage, eng.pageCount)
    }

    suspend fun loadChapter(
        index: Int,
        scrollRatio: Float = 0f,
        startAtEnd: Boolean = false,
        anchorId: String? = null
    ) {
        val eng = engine ?: return
        val page = eng.tocPageForChapter(index)
        goTo(Locator(pageIndex = page, chapterIndex = index, cfi = "page:$page"))
    }

    suspend fun renderPageBitmap(width: Int, height: Int): RenderedCrenginePage? = turnMutex.withLock {
        val eng = engine ?: return@withLock null
        if (width <= 0 || height <= 0) return@withLock null
        val settings = settingsRepo.rflSettings.value
        val theme = currentThemeSpec()
        val density = context.resources.displayMetrics.density.coerceAtLeast(1f)
        val pageBg = settingsRepo.readerPageBackground.value
        val bgImagePath = when {
            pageBg.wallpaperMode == RflWallpaperMode.DIRECT && pageBg.wallpaperCustomUri.isNotBlank() ->
                pageBg.wallpaperCustomUri
            pageBg.backgroundType == krazy.books.reader.model.RflBackgroundType.IMAGE &&
                pageBg.backgroundImageUri.isNotBlank() -> pageBg.backgroundImageUri
            else -> null
        }
        val requestedPage = _chapterPage.value.pageIndex
        val rendered = try {
            withContext(Dispatchers.IO) {
                val total = eng.prepareLayout(
                    width,
                    height,
                    settings,
                    theme,
                    density,
                    bgImagePath,
                    onPaginationLayoutStarted = { chapterIndex.beginLayout() }
                )
                if (eng.layoutVersion != chapterIndexLayoutVersion) {
                    chapterIndex.updateFromToc(eng.tocEntries, total)
                    chapterIndexLayoutVersion = eng.layoutVersion
                }
                val pending = pendingLocator
                val target = if (pending != null) {
                    pendingLocator = null
                    CrengineReadingPosition.pageForLocator(pending, total, eng.tocEntries)
                } else {
                    requestedPage.coerceIn(0, (total - 1).coerceAtLeast(0))
                }
                if (eng.currentPage != target) eng.goToPage(target)
                eng.renderPage(requestedPage, width, height, settings, theme, density)
            }
        } finally {
            if (chapterIndex.isMeasuring.value) chapterIndex.cancelLayout()
        } ?: return@withLock null
        val updatedToc = eng.tocEntries
        if (updatedToc != _toc.value) _toc.value = updatedToc
        val meta = eng.metadata
        if (meta.totalChapters != _metadata.value.totalChapters ||
            meta.totalPages != _metadata.value.totalPages
        ) {
            _metadata.value = _metadata.value.copy(
                totalChapters = meta.totalChapters,
                totalPages = meta.totalPages
            )
        }
        publishPage(rendered.pageIndex, rendered.totalPages)
        rendered
    }

    suspend fun followLink(href: String): Boolean = turnMutex.withLock {
        val eng = engine ?: return@withLock false
        val ok = withContext(Dispatchers.IO) { eng.followLink(href) }
        if (ok) {
            publishPage(eng.currentPage, eng.pageCount)
            advanceTurn(0)
        }
        ok
    }

    suspend fun linkAt(x: Int, y: Int): String = withContext(Dispatchers.IO) {
        engine?.linkAt(x, y).orEmpty()
    }

    override suspend fun selectedText(): String? = lastSelectedText.takeIf { it.isNotBlank() }

    suspend fun extractVisibleTtsText(includeCode: Boolean = false): String {
        val raw = withContext(Dispatchers.IO) {
            engine?.currentPageText().orEmpty()
        }
        return TtsTextSanitizer.extractVisibleProse(raw)
    }

    override fun trimMemory(level: Int) {
        clearCurlSnapshot()
        memory.trimMemory(level)
    }

    override fun release() {
        clearCurlSnapshot()
        chapterIndex.release()
        // Explicitly evict CREngine native document before destroying the manager
        engine?.let { eng ->
            memory.evictNativeDocument(eng.nativeHandle)
        }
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
        advanceTurn(1)
        updatePage(nextIdx)
        true
    }

    override suspend fun prev(): Boolean = turnMutex.withLock {
        val step = if (isTwoPage()) 2 else 1
        val prevIdx = (_locator.value.pageIndex - step).coerceAtLeast(0)
        if (prevIdx == _locator.value.pageIndex) return@withLock false
        if (needsCurlSnapshot()) captureTurnSnapshot()
        advanceTurn(-1)
        updatePage(prevIdx)
        true
    }

    override suspend fun goTo(locator: Locator) = turnMutex.withLock {
        val total = engine?.pageCount ?: return@withLock
        clearCurlSnapshot()
        advanceTurn(0)
        updatePage(locator.pageIndex.coerceIn(0, (total - 1).coerceAtLeast(0)))
    }

    private fun needsCurlSnapshot(): Boolean =
        settingsRepo.animationSettings.value.pageTurnAnimation != PageTurnAnimation.NONE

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

    suspend fun selectTextAt(normalizedX: Float, normalizedY: Float): FxlDocumentEngine.PdfSelection? =
        engine?.selectTextAt(_locator.value.pageIndex, normalizedX, normalizedY)

    suspend fun linkAt(normalizedX: Float, normalizedY: Float): String? =
        engine?.linkAt(_locator.value.pageIndex, normalizedX, normalizedY)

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