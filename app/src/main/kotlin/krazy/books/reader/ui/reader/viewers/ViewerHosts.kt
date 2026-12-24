package krazy.books.reader.ui.reader.viewers

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.util.Log
import android.webkit.WebView
import androidx.webkit.WebViewAssetLoader
import krazy.books.reader.data.preferences.SettingsRepository
import krazy.books.reader.engine.comic.ComicArchiveReader
import krazy.books.reader.engine.common.MemoryManager
import krazy.books.reader.engine.fxl.FxlDocumentEngine
import krazy.books.crengine.RenderedCrenginePage
import krazy.books.reader.engine.reflowable.CrengineBookEngine
import krazy.books.reader.engine.reflowable.ChapterMeasurement
import krazy.books.reader.engine.reflowable.ChapterMeasurer
import krazy.books.reader.engine.reflowable.MeasuredTocEntry
import krazy.books.reader.engine.reflowable.ReflowThemeCss
import krazy.books.reader.engine.reflowable.ReaderSurfaceResolver
import krazy.books.reader.engine.reflowable.ReflowThemeSpec
import krazy.books.reader.engine.reflowable.SpineChapter
import krazy.books.reader.engine.reflowable.buildMeasuredTocFlow
import krazy.books.reader.engine.reflowable.effectiveThemeForRendering
import krazy.books.reader.engine.reflowable.toReflowSpec
import krazy.books.reader.model.BookFormat
import krazy.books.reader.model.BookMetadata
import krazy.books.reader.model.ComicLayoutMode
import krazy.books.reader.model.HyphenationMode
import krazy.books.reader.model.Locator
import krazy.books.reader.model.PageTurnAnimation
import krazy.books.reader.model.RflDisplayMode
import krazy.books.reader.model.RflFontFace
import krazy.books.reader.model.RflSettings
import krazy.books.reader.model.SettingValue
import krazy.books.reader.model.TocEntry
import krazy.books.reader.model.ViewerCategory
import krazy.books.reader.model.ViewerContract
import krazy.books.reader.services.audio.AudioPlayerController
import krazy.books.reader.services.audio.TtsTextSanitizer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resume
import kotlin.math.roundToInt

private data class ResolvedCfiTarget(
    val chapterIndex: Int,
    val progressFraction: Float,
    val anchorId: String?
)

/**
 * Everything the WebView needs to show one chapter, published as ONE atomic value.
 * Previously the HTML and the locator were separate flows, so the WebView could load the new
 * HTML against the old chapter index and then load it a second time, losing the start position.
 * [version] increases on every load; the surface loads each version exactly once.
 */
data class LoadedChapterPage(
    val pageIndex: Int = 0,
    val totalPages: Int = 1,
    val version: Int = 0,
    val startAtEnd: Boolean = false,
    val progress: Float = 0f,
    val anchorId: String? = null
)

internal data class RflLayoutSnapshot(
    val fontFace: SettingValue<RflFontFace>,
    val fontSizeEm: SettingValue<Float>,
    val lineHeightEm: SettingValue<Float>,
    val paragraphSpacingEm: SettingValue<Float>,
    val paragraphIndentEm: SettingValue<Float>,
    val marginTopRem: SettingValue<Float>,
    val marginBottomRem: SettingValue<Float>,
    val marginLeftRem: SettingValue<Float>,
    val marginRightRem: SettingValue<Float>,
    val syncOppositeMargins: Boolean,
    val hyphenation: Boolean,
    val hyphenationMode: HyphenationMode,
    val hyphenationLanguage: String,
    val fontsFolderPath: String,
    val customFontFamily: String,
    val customFontPath: String,
    val displayMode: RflDisplayMode,
    val columns: Int,
    val scrollPageBreaks: Boolean
) {
    companion object {
        fun from(settings: RflSettings): RflLayoutSnapshot = RflLayoutSnapshot(
            fontFace = settings.fontFace,
            fontSizeEm = settings.fontSizeEm,
            lineHeightEm = settings.lineHeightEm,
            paragraphSpacingEm = settings.paragraphSpacingEm,
            paragraphIndentEm = settings.paragraphIndentEm,
            marginTopRem = settings.marginTopRem,
            marginBottomRem = settings.marginBottomRem,
            marginLeftRem = settings.marginLeftRem,
            marginRightRem = settings.marginRightRem,
            syncOppositeMargins = settings.syncOppositeMargins,
            hyphenation = settings.hyphenation,
            hyphenationMode = settings.hyphenationMode,
            hyphenationLanguage = settings.hyphenationLanguage,
            fontsFolderPath = settings.fontsFolderPath,
            customFontFamily = settings.customFontFamily,
            customFontPath = settings.customFontPath,
            displayMode = settings.displayMode,
            columns = settings.columns,
            scrollPageBreaks = settings.scrollPageBreaks
        )
    }
}

internal fun RflSettings.layoutSnapshot(): RflLayoutSnapshot = RflLayoutSnapshot.from(this)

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
            val payload = raw.substringAfter(':').trim()
            val idx = payload.substringBefore('#').trim().toIntOrNull() ?: return null
            val anchor = payload.substringAfter('#', "").trim().takeIf { it.isNotBlank() }
            return ResolvedCfiTarget(idx.coerceIn(0, chapters.lastIndex), 0f, anchor)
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
    val chapterMeasurer = ChapterMeasurer()
    val memory = MemoryManager()

    private val hostScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val stateLock = Any()
    private val turnMutex = Mutex()
    private var pageVersion: Int = 0

    @Volatile
    var lastSelectedText: String = ""

    @Volatile
    var currentSubPageIndex: Int = 0

    @Volatile
    var currentSubPageTotal: Int = 1

    private val _chapterPage = MutableStateFlow(LoadedChapterPage())
    val chapterPage: StateFlow<LoadedChapterPage> = _chapterPage.asStateFlow()

    private val _chapterReady = MutableStateFlow(false)
    val chapterReady: StateFlow<Boolean> = _chapterReady.asStateFlow()

    val measuredTocFlow: StateFlow<List<MeasuredTocEntry>> =
        combine(_toc, _chapterPage) { toc, page ->
            val total = page.totalPages.coerceAtLeast(1)
            toc.mapIndexed { idx, entry ->
                val start = entry.locator.pageIndex.coerceIn(0, total - 1)
                val nextStart = toc.getOrNull(idx + 1)?.locator?.pageIndex
                    ?.coerceIn(start, total) ?: total
                MeasuredTocEntry(
                    entry = entry,
                    chapterIndex = idx,
                    startPage = start + 1,
                    pages = (nextStart - start).coerceAtLeast(1),
                    wordCount = entry.wordCount
                )
            }
        }.stateIn(
            hostScope,
            SharingStarted.Eagerly,
            emptyList()
        )

    override suspend fun open(uri: Uri, locator: Locator?) {
        val eng = CrengineBookEngine(context, uri, format)
        val (meta, tocList) = eng.open()
        engine = eng
        memory.registerResource(eng) { it.close() }
        memory.registerTrimmable(eng)
        _metadata.value = meta
        _toc.value = tocList
        val targetPage = resolveInitialPage(eng, tocList, locator)
        eng.goToPage(targetPage)
        publishPage(eng.currentPage, eng.pageCount, startAtEnd = false, progress = fractionForPage(eng.currentPage, eng.pageCount))
    }

    private fun resolveInitialPage(
        eng: CrengineBookEngine,
        toc: List<TocEntry>,
        locator: Locator?
    ): Int {
        val total = eng.pageCount.coerceAtLeast(1)
        if (locator == null) return 0
        val cfiPage = locator.cfi.takeIf { it.startsWith("page:") }
            ?.removePrefix("page:")?.toIntOrNull()
        if (cfiPage != null) return cfiPage.coerceIn(0, total - 1)
        if (locator.pageIndex in 1 until total) return locator.pageIndex
        if (locator.chapterIndex > 0) {
            val tocPage = toc.getOrNull(locator.chapterIndex)?.locator?.pageIndex
            if (tocPage != null) return tocPage.coerceIn(0, total - 1)
        }
        val ratio = when {
            locator.progressFraction > 0f -> locator.progressFraction
            locator.scrollOffsetRatio > 0f -> locator.scrollOffsetRatio
            else -> 0f
        }
        return (ratio.coerceIn(0f, 1f) * (total - 1)).roundToInt().coerceIn(0, total - 1)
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

    fun markChapterReady(version: Int): Boolean {
        synchronized(stateLock) {
            if (version != pageVersion) return false
            _chapterReady.value = true
            return true
        }
    }

    private fun fractionForPage(page: Int, total: Int): Float =
        if (total <= 1) 0f else page.toFloat() / (total - 1).toFloat()

    private fun titleForPage(page: Int, toc: List<TocEntry>, fallback: String): String {
        var title = fallback
        for (entry in toc) {
            if (entry.locator.pageIndex <= page) title = entry.title else break
        }
        return title
    }

    private fun publishPage(
        page: Int,
        totalPages: Int,
        startAtEnd: Boolean = false,
        progress: Float? = null
    ) {
        val safeTotal = totalPages.coerceAtLeast(1)
        val safePage = page.coerceIn(0, safeTotal - 1)
        val toc = _toc.value
        val tocIndex = toc.indexOfLast { it.locator.pageIndex <= safePage }.coerceAtLeast(0)
        val title = titleForPage(safePage, toc, _metadata.value.title)
        val ratio = progress ?: fractionForPage(safePage, safeTotal)
        synchronized(stateLock) {
            pageVersion += 1
            currentSubPageIndex = safePage
            currentSubPageTotal = safeTotal
            _chapterReady.value = true
            _chapterPage.value = LoadedChapterPage(
                pageIndex = safePage,
                totalPages = safeTotal,
                version = pageVersion,
                startAtEnd = startAtEnd,
                progress = ratio
            )
            _locator.value = Locator(
                progressFraction = ratio.coerceIn(0f, 1f),
                chapterIndex = tocIndex,
                pageIndex = safePage,
                entryIndex = tocIndex,
                cfi = "page:$safePage",
                scrollOffsetRatio = if (safeTotal <= 1) 0f else safePage.toFloat() / safeTotal.toFloat(),
                chapterTitle = title
            )
            val meta = _metadata.value
            if (meta.totalPages != safeTotal) {
                _metadata.value = meta.copy(totalPages = safeTotal)
            }
        }
        syncChapterMeasurements(toc, safeTotal)
    }

    private fun syncChapterMeasurements(toc: List<TocEntry>, totalPages: Int) {
        if (toc.isEmpty()) {
            chapterMeasurer.reportExternalMeasurements(emptyList(), totalPages)
            return
        }
        val safeTotal = totalPages.coerceAtLeast(1)
        val list = toc.mapIndexed { idx, entry ->
            val start = entry.locator.pageIndex.coerceIn(0, safeTotal - 1)
            val nextStart = toc.getOrNull(idx + 1)?.locator?.pageIndex
                ?.coerceIn(start, safeTotal) ?: safeTotal
            ChapterMeasurement(
                chapterIndex = idx,
                title = entry.title,
                estimatedPages = (nextStart - start).coerceAtLeast(1),
                wordCount = entry.wordCount,
                isLiveMeasured = true
            )
        }
        chapterMeasurer.reportExternalMeasurements(list, safeTotal)
    }

    fun updateSubPageState(pageIdx: Int, totalPages: Int, version: Int = 0) {
        val safeTotal = totalPages.coerceAtLeast(1)
        val safePage = pageIdx.coerceIn(0, safeTotal - 1)
        val toc = _toc.value
        synchronized(stateLock) {
            if (version > 0 && version != pageVersion) return
            if (safePage == currentSubPageIndex && safeTotal == currentSubPageTotal) return
            currentSubPageIndex = safePage
            currentSubPageTotal = safeTotal
            val current = _chapterPage.value
            _chapterPage.value = current.copy(pageIndex = safePage, totalPages = safeTotal)
            val tocIndex = toc.indexOfLast { it.locator.pageIndex <= safePage }.coerceAtLeast(0)
            _locator.value = _locator.value.copy(
                pageIndex = safePage,
                chapterIndex = tocIndex,
                entryIndex = tocIndex,
                progressFraction = fractionForPage(safePage, safeTotal),
                scrollOffsetRatio = if (safeTotal <= 1) 0f else safePage.toFloat() / safeTotal.toFloat(),
                cfi = "page:$safePage",
                chapterTitle = titleForPage(safePage, toc, _metadata.value.title)
            )
            if (_metadata.value.totalPages != safeTotal) {
                _metadata.value = _metadata.value.copy(totalPages = safeTotal)
            }
        }
        syncChapterMeasurements(toc, safeTotal)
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
        eng.goToPage(current + 1)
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
        eng.goToPage(current - 1)
        publishPage(eng.currentPage, eng.pageCount)
        advanceTurn(-1)
        true
    }

    override suspend fun goTo(locator: Locator) = turnMutex.withLock {
        clearCurlSnapshot()
        val eng = engine ?: return@withLock
        val total = eng.pageCount.coerceAtLeast(1)
        val toc = _toc.value
        val cfiPage = locator.cfi.takeIf { it.startsWith("page:") }
            ?.removePrefix("page:")?.toIntOrNull()
        val page = when {
            cfiPage != null -> cfiPage
            locator.pageIndex in 0 until total && (locator.pageIndex > 0 || locator.chapterIndex == 0) -> locator.pageIndex
            locator.chapterIndex in toc.indices -> toc[locator.chapterIndex].locator.pageIndex
            locator.progressFraction > 0f -> (locator.progressFraction.coerceIn(0f, 1f) * (total - 1)).roundToInt()
            else -> 0
        }.coerceIn(0, total - 1)
        advanceTurn(0)
        eng.goToPage(page)
        publishPage(eng.currentPage, eng.pageCount)
        Unit
    }

    suspend fun loadChapter(
        index: Int,
        scrollRatio: Float = 0f,
        startAtEnd: Boolean = false,
        anchorId: String? = null
    ) {
        val page = engine?.tocPageForChapter(index) ?: 0
        goTo(Locator(pageIndex = page, chapterIndex = index, cfi = "page:$page"))
    }

    suspend fun renderPageBitmap(width: Int, height: Int): RenderedCrenginePage? {
        val eng = engine ?: return null
        if (width <= 0 || height <= 0) return null
        val settings = settingsRepo.rflSettings.value
        val theme = currentThemeSpec()
        val density = context.resources.displayMetrics.density.coerceAtLeast(1f)
        val targetPage = _chapterPage.value.pageIndex
        return kotlinx.coroutines.withContext(Dispatchers.IO) {
            eng.renderPage(targetPage, width, height, settings, theme, density)
        }
    }

    suspend fun followLink(href: String): Boolean = turnMutex.withLock {
        val eng = engine ?: return@withLock false
        val ok = eng.followLink(href)
        if (ok) {
            val total = eng.pageCount.coerceAtLeast(1)
            publishPage(eng.currentPage, total)
        }
        ok
    }

    override suspend fun selectedText(): String? = lastSelectedText.takeIf { it.isNotBlank() }

    suspend fun extractVisibleTtsText(includeCode: Boolean = false): String {
        val raw = kotlinx.coroutines.withContext(Dispatchers.IO) {
            engine?.currentPageText().orEmpty()
        }
        return TtsTextSanitizer.extractVisibleProse(raw)
    }

    override fun trimMemory(level: Int) {
        clearCurlSnapshot()
        chapterMeasurer.pauseFor(1500)
        memory.trimMemory(level)
    }

    override fun release() {
        hostScope.cancel()
        clearCurlSnapshot()
        chapterMeasurer.release()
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