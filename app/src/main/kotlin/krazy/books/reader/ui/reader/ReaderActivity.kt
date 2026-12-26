package krazy.books.reader.ui.reader

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.RectF
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import krazy.books.reader.KrazyApplication
import krazy.books.reader.R
import krazy.books.reader.data.db.BookEntity
import krazy.books.reader.data.db.BookStatus
import krazy.books.reader.data.db.BookmarkEntity
import krazy.books.reader.data.db.ChapterStatEntity
import krazy.books.reader.data.db.ReadingSessionEntity
import krazy.books.reader.engine.fxl.PdfToEpubConverter
import krazy.books.reader.engine.reflowable.ChapterMeasurement
import krazy.books.reader.engine.reflowable.MeasuredTocEntry
import krazy.books.reader.engine.reflowable.ReaderSurfacePalette
import krazy.books.reader.engine.reflowable.ReaderSurfaceResolver
import krazy.books.reader.engine.reflowable.WallpaperPreset
import krazy.books.reader.engine.reflowable.effectiveThemeForRendering
import krazy.books.reader.model.BookFormat
import krazy.books.reader.model.ComicColorMode
import krazy.books.reader.model.FormatSniffer
import krazy.books.reader.model.LibraryBgMode
import krazy.books.reader.model.Locator
import krazy.books.reader.model.PageDirection
import krazy.books.reader.model.QuickStat
import krazy.books.reader.model.ReaderException
import krazy.books.reader.model.ReaderThemeSettings
import krazy.books.reader.model.RflWallpaperMode
import krazy.books.reader.model.ToolbarAppearanceMode
import krazy.books.reader.model.ViewerCategory
import krazy.books.reader.model.withReaderTheme
import krazy.books.reader.services.audio.AudioPlayerController
import krazy.books.reader.services.audio.TtsChapterItem
import krazy.books.reader.services.crash.CrashLog
import krazy.books.reader.services.crash.CrashLogLevel
import krazy.books.reader.services.crash.CrashReporter
import krazy.books.reader.services.dictionary.DictionaryDefinition
import krazy.books.reader.services.permissions.AppPermissions
import krazy.books.reader.ui.companion.CompanionOverlay
import krazy.books.reader.ui.companion.CompanionTab
import krazy.books.reader.ui.components.CrashReportDialog
import krazy.books.reader.ui.components.DictionaryPager
import krazy.books.reader.ui.components.ShelfLinkQuery
import krazy.books.reader.ui.components.StorageWalkerFullScreen
import krazy.books.reader.ui.components.StorageWalkerMode
import krazy.books.reader.ui.components.ApplyScope
import krazy.books.reader.ui.library.LibraryActivity
import krazy.books.reader.ui.reader.viewers.ActiveViewerHost
import krazy.books.reader.ui.reader.viewers.AudioViewerHost
import krazy.books.reader.ui.reader.viewers.AudioViewerSurface
import krazy.books.reader.ui.reader.viewers.ComicViewerHost
import krazy.books.reader.ui.reader.viewers.ComicViewerSurface
import krazy.books.reader.ui.reader.viewers.CustomSelectionMenuBar
import krazy.books.reader.ui.reader.viewers.FxlViewerHost
import krazy.books.reader.ui.reader.viewers.FxlViewerSurface
import krazy.books.reader.ui.reader.viewers.ReflowableViewerHost
import krazy.books.reader.ui.reader.viewers.ReflowableViewerSurface
import krazy.books.reader.ui.theme.KrazyTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import kotlin.math.roundToInt

/** Neutral library settings so the reader never inherits the library palette (removed in L2). */
private val ReaderNeutralLibrarySettings = krazy.books.reader.model.LibrarySettings(bgMode = LibraryBgMode.THEME)

/**
 * Global Rule #1 & #2:
 * Every viewer runs inside ReaderActivity. All launches (Books Library or external intents)
 * pass through ReaderActivity's intent receiver first. ReaderActivity contains NO rendering logic —
 * it owns tap/swipe controls, preferences, toolbars, KMC/TTS wiring, and overlays.
 */
class ReaderActivity : FragmentActivity() {

    private lateinit var app: KrazyApplication
    private val json = Json { ignoreUnknownKeys = true }

    private val activeHostFlow = MutableStateFlow<ActiveViewerHost?>(null)
    private val currentBookFlow = MutableStateFlow<BookEntity?>(null)
    private val loadingFlow = MutableStateFlow(true)
    private val errorMessageFlow = MutableStateFlow<String?>(null)
    private val readerCrashLogsFlow = MutableStateFlow<List<CrashLog>?>(null)
    private val finishedPromptFlow = MutableStateFlow<BookEntity?>(null)

    private var bookObserverJob: Job? = null
    private var originalPdfUri: Uri? = null
    private var reflowTempEpubFile: File? = null
    private val showSaveReflowPromptFlow = MutableStateFlow(false)
    @Volatile
    private var processBookFormat: String? = null
    @Volatile
    private var processOpenStage: String = "created"
    private var sessionStartMs: Long = System.currentTimeMillis()
    private var pagesTurnedInSession: Int = 0

    // Guards against double-recording a reading session (pause/destroy/re-open races).
    private val sessionRecordingLock = Any()
    private var sessionRecorded: Boolean = false

    private val requestNotificationsLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { }

    private val pickWallpaperLauncher = registerForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            runCatching {
                contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val uriStr = uri.toString()
            lifecycleScope.launch {
                app.settingsRepository.updateLibrarySettings { s ->
                    val list = if (uriStr in s.customWallpaperUris) s.customWallpaperUris else s.customWallpaperUris + uriStr
                    s.copy(customWallpaperUris = list)
                }
                activeHostFlow.value?.applySettings()
            }
        }
    }

    private fun ensurePostNotificationsRequested() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            !AppPermissions.hasPostNotificationsPermission(this)
        ) {
            requestNotificationsLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    override fun onResume() {
        super.onResume()
        updateProcessState(processOpenStage)
    }

    private fun updateProcessState(stage: String, format: String? = processBookFormat) {
        processOpenStage = stage
        if (!format.isNullOrBlank()) processBookFormat = format
        CrashReporter.setProcessStateSummary(
            applicationContext,
            "reader",
            processBookFormat,
            processOpenStage
        )
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        app = application as KrazyApplication
        sessionStartMs = System.currentTimeMillis()
        updateProcessState("launching")
        CrashReporter.logReader(
            CrashLogLevel.INFO,
            "ReaderActivity",
            "onCreate intent=${intent?.action} data=${intent?.data} type=${intent?.type}"
        )

        loadPendingCrashReports()
        handleIncomingIntent(intent)

        setContent {
            val host by activeHostFlow.collectAsState()
            val book by currentBookFlow.collectAsState()
            val isLoading by loadingFlow.collectAsState()
            val errorMessage by errorMessageFlow.collectAsState()
            val readerCrashLogs by readerCrashLogsFlow.collectAsState()
            val showSaveReflowPrompt by showSaveReflowPromptFlow.collectAsState()
            val finishedPrompt by finishedPromptFlow.collectAsState()

            val comicSettings by app.settingsRepository.comicSettings.collectAsState()
            val rflSettings by app.settingsRepository.rflSettings.collectAsState()
            val animationSettings by app.settingsRepository.animationSettings.collectAsState()
            val pdfSettings by app.settingsRepository.pdfSettings.collectAsState()
            val djvuSettings by app.settingsRepository.djvuSettings.collectAsState()
            val xpsSettings by app.settingsRepository.xpsSettings.collectAsState()
            val svgSettings by app.settingsRepository.svgSettings.collectAsState()
            val audioSettings by app.settingsRepository.audioSettings.collectAsState()
            val toolbarSettings by app.settingsRepository.toolbarSettings.collectAsState()
            val readerTheme by app.settingsRepository.readerTheme.collectAsState()
            val pageBackground by app.settingsRepository.readerPageBackground.collectAsState()
            val readerPalette by produceState<ReaderSurfacePalette?>(
                initialValue = null,
                readerTheme,
                pageBackground
            ) {
                value = ReaderSurfaceResolver.resolve(this@ReaderActivity, pageBackground, readerTheme)
            }
            val effectiveReaderBgHex = readerPalette?.surfaceHex ?: pageBackground.primaryBgColorHex()
            val effectiveReaderTheme = remember(readerTheme, readerPalette) {
                readerTheme.effectiveThemeForRendering(readerPalette)
            }
            val themedToolbar = remember(toolbarSettings, effectiveReaderTheme) {
                toolbarSettings.withReaderTheme(effectiveReaderTheme)
            }
            val securitySettings by app.settingsRepository.securitySettings.collectAsState()
            val librarySettings by app.settingsRepository.librarySettings.collectAsState()

            val allBooks by app.database.bookDao().observeAllBooks().collectAsState(initial = emptyList())
            val bookmarks by (book?.id?.let { app.database.companionDao().observeBookmarksForBook(it) }
                ?: app.database.companionDao().observeAllBookmarks()).collectAsState(initial = emptyList())
            val chapterStats by (book?.id?.let { app.database.companionDao().observeChapterStats(it) }
                ?: MutableStateFlow(emptyList())).collectAsState(initial = emptyList())
            val recentSessions by app.database.companionDao().observeRecentSessions().collectAsState(initial = emptyList())
            val loadedDictionaries by app.dictionaryEngine.loadedDictionaries.collectAsState()

            var toolbarsVisible by remember { mutableStateOf(false) }
            var showSettingsSheet by remember { mutableStateOf(false) }
            var showTocOverlay by remember { mutableStateOf(false) }
            var showCompanionOverlay by remember { mutableStateOf(false) }
            var companionInitialTab by remember { mutableStateOf(CompanionTab.BOOKMARKS) }
            var showKmcSheet by remember { mutableStateOf(false) }
            var selectedTextPopup by remember { mutableStateOf<String?>(null) }
            var selectionRect by remember { mutableStateOf<RectF?>(null) }
            var readerWidthPx by remember { mutableStateOf(0) }
            var readerHeightPx by remember { mutableStateOf(0) }
            val density = LocalDensity.current
            var dictLookupQuery by remember { mutableStateOf("") }
            var dictResultsPopup by remember { mutableStateOf<List<DictionaryDefinition>?>(null) }
            var dictContextMenuTarget by remember { mutableStateOf<DictionaryDefinition?>(null) }
            var inAppNotice by remember { mutableStateOf<String?>(null) }
            var readerWalkerMode by remember { mutableStateOf<StorageWalkerMode?>(null) }
            var readerWalkerPurpose by remember { mutableStateOf("") } // "dict", "save_reflow", "fonts", "kmc"

            BackHandler(
                enabled = readerWalkerMode != null ||
                    showKmcSheet ||
                    showTocOverlay ||
                    showCompanionOverlay ||
                    showSettingsSheet ||
                    dictResultsPopup != null
            ) {
                when {
                    readerWalkerMode != null -> readerWalkerMode = null
                    dictResultsPopup != null -> dictResultsPopup = null
                    showKmcSheet -> showKmcSheet = false
                    showSettingsSheet -> showSettingsSheet = false
                    showTocOverlay -> showTocOverlay = false
                    showCompanionOverlay -> showCompanionOverlay = false
                }
            }

            BackHandler(
                enabled = readerWalkerMode == null &&
                    !showKmcSheet &&
                    !showTocOverlay &&
                    !showCompanionOverlay &&
                    !showSettingsSheet &&
                    reflowTempEpubFile != null
            ) {
                showSaveReflowPromptFlow.value = true
            }

            KrazyTheme(
                toolbarSettings = themedToolbar,
                librarySettings = ReaderNeutralLibrarySettings,
                syncedViewerBgHex = effectiveReaderBgHex,
                syncedViewerPalette = readerPalette
            ) {
                Surface(modifier = Modifier.fillMaxSize()) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .onGloballyPositioned {
                                readerWidthPx = it.size.width
                                readerHeightPx = it.size.height
                            }
                    ) {
                        when {
                            isLoading -> {
                                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                        CircularProgressIndicator()
                                        Spacer(Modifier.height(12.dp))
                                        Text("Opening document...", style = MaterialTheme.typography.bodyMedium)
                                    }
                                }
                            }
                            errorMessage != null -> {
                                RecoverableErrorView(
                                    message = errorMessage!!,
                                    onBackToLibrary = { navigateToLibrary(null) }
                                )
                            }
                            host != null -> {
                                val active = host!!
                                val locator by active.locatorFlow.collectAsState()
                                val meta by active.metadataFlow.collectAsState()
                                val displayMeta = book?.let { b ->
                                    meta.copy(
                                        title = b.title,
                                        author = b.author,
                                        series = b.series,
                                        genre = b.genre,
                                        publisher = b.publisher,
                                        year = b.year,
                                        tags = b.tagsCsv.split(',').map { it.trim() }.filter { it.isNotEmpty() },
                                        description = b.description
                                    )
                                } ?: meta
                                val toc by active.tocFlow.collectAsState()
                                // Only subscribe to measurement flows while an overlay actually
                                // shows them. Background page-count updates must not recompose the
                                // whole reader (or its WebView host) during page turns.
                                val showMeasurementFlows = showTocOverlay || showCompanionOverlay
                                val measuredToc: List<MeasuredTocEntry> = if (showMeasurementFlows) {
                                    if (active is ReflowableViewerHost) {
                                        active.measuredTocFlow.collectAsState().value
                                    } else {
                                        toc.map { entry ->
                                            MeasuredTocEntry(
                                                entry = entry,
                                                chapterIndex = entry.locator.chapterIndex,
                                                startPage = (entry.locator.pageIndex + 1).coerceAtLeast(1),
                                                pages = 1,
                                                wordCount = entry.wordCount
                                            )
                                        }
                                    }
                                } else {
                                    emptyList()
                                }
                                val chapterMeasurements: List<ChapterMeasurement> =
                                    if (showCompanionOverlay && active is ReflowableViewerHost) {
                                        active.chapterIndex.measurements.collectAsState().value
                                    } else {
                                        emptyList()
                                    }

                                // Connect notification & KMC Next/Prev chapter queue callbacks + continuous TTS page-advance
                                AudioPlayerController.onTtsChapterSwitchCallback = { chapterIdx ->
                                    lifecycleScope.launch {
                                        val title = toc.firstOrNull { it.locator.chapterIndex == chapterIdx }?.title
                                            ?: "Chapter ${chapterIdx + 1}"
                                        active.goTo(Locator(chapterIndex = chapterIdx, chapterTitle = title))
                                        persistPosition(active)
                                        if (active is ReflowableViewerHost) delay(240)
                                        val queuePos = toc.indexOfFirst { it.locator.chapterIndex == chapterIdx }
                                            .coerceAtLeast(0)
                                        val spoken = when (active) {
                                            is ReflowableViewerHost -> active.extractVisibleTtsText()
                                            is FxlViewerHost -> active.engine?.extractPageText(chapterIdx).orEmpty()
                                            else -> title
                                        }
                                        AudioPlayerController.updateTtsChapterContent(
                                            rawText = spoken.ifBlank { title },
                                            queuePos = queuePos,
                                            title = title
                                        )
                                    }
                                }
                                AudioPlayerController.onTtsPageFinishedCallback = {
                                    lifecycleScope.launch {
                                        val moved = active.next()
                                        if (moved) {
                                            pagesTurnedInSession++
                                            persistPosition(active)
                                            if (active is ReflowableViewerHost) delay(240)
                                            val newLoc = active.currentLocator()
                                            val spoken = when (active) {
                                                is ReflowableViewerHost -> active.extractVisibleTtsText()
                                                is FxlViewerHost -> active.engine?.extractPageText(newLoc.pageIndex).orEmpty()
                                                else -> ""
                                            }
                                            AudioPlayerController.continueTtsPage(
                                                rawPageText = spoken,
                                                title = newLoc.chapterTitle
                                            )
                                        } else {
                                            AudioPlayerController.continueTtsPage(rawPageText = "")
                                        }
                                    }
                                }
                                AudioPlayerController.onManualPageNavigated = {
                                    if (AudioPlayerController.state.value.isTtsActive) {
                                        lifecycleScope.launch {
                                            val current = active.currentLocator()
                                            val queuePos = toc.indexOfFirst {
                                                it.locator.chapterIndex == current.chapterIndex
                                            }.coerceAtLeast(0)
                                            val text = when (active) {
                                                is ReflowableViewerHost -> active.extractVisibleTtsText()
                                                is FxlViewerHost ->
                                                    active.engine?.extractPageText(current.pageIndex).orEmpty()
                                                else -> ""
                                            }
                                            AudioPlayerController.updateTtsChapterContent(
                                                rawText = text.ifBlank { current.chapterTitle },
                                                queuePos = queuePos,
                                                title = current.chapterTitle
                                            )
                                        }
                                    }
                                }

                                val onPrev = {
                                    lifecycleScope.launch {
                                        if (active.prev()) {
                                            pagesTurnedInSession++
                                            AudioPlayerController.onManualPageNavigated?.invoke()
                                            persistPosition(active)
                                        }
                                    }
                                    Unit
                                }
                                val onNext = {
                                    lifecycleScope.launch {
                                        if (active.next()) {
                                            pagesTurnedInSession++
                                            AudioPlayerController.onManualPageNavigated?.invoke()
                                            persistPosition(active)
                                        }
                                    }
                                    Unit
                                }
                                val onToggleToolbars = { toolbarsVisible = !toolbarsVisible }

                                when (active) {
                                    is ComicViewerHost -> ComicViewerSurface(
                                        host = active,
                                        comicSettings = comicSettings,
                                        animationSettings = animationSettings,
                                        rflBgThemeHex = effectiveReaderBgHex,
                                        tapToTurnPages = toolbarSettings.tapToTurnPages,
                                        swipeToTurnPages = toolbarSettings.swipeToTurnPages,
                                        toolbarSettings = toolbarSettings,
                                        onTapLeft = onPrev,
                                        onTapCenter = onToggleToolbars,
                                        onTapRight = onNext
                                    )
                                    is ReflowableViewerHost -> ReflowableViewerSurface(
                                        host = active,
                                        rflSettings = rflSettings,
                                        animationSettings = animationSettings,
                                        securitySettings = securitySettings,
                                        tapToTurnPages = toolbarSettings.tapToTurnPages,
                                        swipeToTurnPages = toolbarSettings.swipeToTurnPages,
                                        toolbarSettings = toolbarSettings,
                                        readerTheme = readerTheme,
                                        pageBackground = pageBackground,
                                        onTapLeft = onPrev,
                                        onTapCenter = onToggleToolbars,
                                        onTapRight = onNext,
                                        onSelectionChanged = { txt ->
                                            selectedTextPopup = txt.takeIf { it.isNotBlank() }
                                            if (txt.isBlank()) selectionRect = null
                                        },
                                        onSelectionRectChanged = { rect ->
                                            selectionRect = rect
                                        },
                                        onExternalLink = { url ->
                                            val safeUri = runCatching { Uri.parse(url.trim()) }.getOrNull()
                                                ?.takeIf {
                                                    it.scheme?.lowercase() == "http" ||
                                                        it.scheme?.lowercase() == "https"
                                                }
                                            if (safeUri != null) {
                                                startActivity(
                                                    Intent(this@ReaderActivity, LibraryActivity::class.java)
                                                        .putExtra(LibraryActivity.EXTRA_BROWSER_URL, safeUri.toString())
                                                )
                                            } else {
                                                inAppNotice = "Blocked unsafe link scheme."
                                            }
                                        }
                                    )
                                    is FxlViewerHost -> FxlViewerSurface(
                                        host = active,
                                        pdfSettings = pdfSettings,
                                        djvuSettings = djvuSettings,
                                        xpsSettings = xpsSettings,
                                        svgSettings = svgSettings,
                                        animationSettings = animationSettings,
                                        tapToTurnPages = toolbarSettings.tapToTurnPages,
                                        swipeToTurnPages = toolbarSettings.swipeToTurnPages,
                                        toolbarSettings = toolbarSettings,
                                        onTapLeft = onPrev,
                                        onTapCenter = onToggleToolbars,
                                        onTapRight = onNext,
                                        onSelectionChanged = { txt ->
                                            selectedTextPopup = txt.takeIf { it.isNotBlank() }
                                            if (txt.isBlank()) selectionRect = null
                                        },
                                        onSelectionRectChanged = { rect -> selectionRect = rect },
                                        onExternalLink = { url ->
                                            val safeUri = runCatching { Uri.parse(url.trim()) }.getOrNull()
                                                ?.takeIf {
                                                    it.scheme?.lowercase() == "http" ||
                                                        it.scheme?.lowercase() == "https"
                                                }
                                            if (safeUri != null) {
                                                startActivity(
                                                    Intent(this@ReaderActivity, LibraryActivity::class.java)
                                                        .putExtra(LibraryActivity.EXTRA_BROWSER_URL, safeUri.toString())
                                                )
                                            } else {
                                                inAppNotice = "Blocked unsafe link scheme."
                                            }
                                        }
                                    )
                                    is AudioViewerHost -> AudioViewerSurface(
                                        host = active,
                                        uriString = book?.uriString.orEmpty(),
                                        cacheKey = book?.coverCacheKey.orEmpty(),
                                        audioSettings = audioSettings,
                                        onTapCenter = onToggleToolbars
                                    )
                                }

                                // Page count readout badge for ReflowableViewer (zero solid pill fill)
                                if (active is ReflowableViewerHost) {
                                    ReflowablePageCountBadge(
                                        host = active,
                                        toolbarsVisible = toolbarsVisible,
                                        modifier = Modifier
                                            .align(Alignment.BottomEnd)
                                            .padding(14.dp)
                                    )
                                }

                                // Custom selection context menu bar
                                selectedTextPopup?.let { sel ->
                                    CustomSelectionMenuBar(
                                        selectedText = sel,
                                        hasEditableInputFocus = false,
                                        onCopy = { copyToClipboard(it); inAppNotice = "Copied selection" },
                                        onHighlight = { excerpt, colorHex ->
                                            lifecycleScope.launch {
                                                val bId = currentBookFlow.value?.id ?: return@launch
                                                app.database.companionDao().insertBookmark(
                                                    BookmarkEntity(
                                                        bookId = bId,
                                                        locatorJson = json.encodeToString(locator),
                                                        chapterTitle = locator.chapterTitle,
                                                        excerpt = excerpt,
                                                        highlightColorHex = colorHex,
                                                        isBookmark = false
                                                    )
                                                )
                                                inAppNotice = "Highlight saved"
                                            }
                                        },
                                        onDictionaryLookup = { query ->
                                            val fullQuery = query.trim()
                                            val firstWord = fullQuery.split(Regex("\\s+"))
                                                .firstOrNull()
                                                .orEmpty()
                                            dictLookupQuery = fullQuery
                                            lifecycleScope.launch {
                                                var results = app.dictionaryEngine.lookup(fullQuery)
                                                if (results.isEmpty() &&
                                                    firstWord.isNotBlank() &&
                                                    firstWord != fullQuery
                                                ) {
                                                    dictLookupQuery = firstWord
                                                    results = app.dictionaryEngine.lookup(firstWord)
                                                }
                                                dictResultsPopup = results
                                            }
                                        },
                                        onDismiss = {
                                            selectedTextPopup = null
                                            selectionRect = null
                                        },
                                        modifier = Modifier
                                            .align(Alignment.TopStart)
                                            .offset {
                                                val rect = selectionRect
                                                val menuWidthDp = 236f
                                                if (rect == null) {
                                                    val center = readerWidthPx / 2f -
                                                        with(density) { menuWidthDp.dp.toPx() } / 2f
                                                    IntOffset(
                                                        center.toInt().coerceAtLeast(0),
                                                        with(density) { 84.dp.roundToPx() }
                                                    )
                                                } else {
                                                    val marginPx = with(density) { 8.dp.toPx() }
                                                    val menuWidthPx = with(density) { menuWidthDp.dp.toPx() }
                                                    val menuHeightPx = with(density) { 112.dp.toPx() }
                                                    val xPx = (rect.centerX() - menuWidthPx / 2f)
                                                        .coerceIn(marginPx, (readerWidthPx - menuWidthPx - marginPx).coerceAtLeast(marginPx))
                                                    val proposedY = if (rect.top - menuHeightPx - marginPx >= marginPx) {
                                                        rect.top - menuHeightPx - marginPx
                                                    } else {
                                                        rect.bottom + marginPx
                                                    }
                                                    val yPx = proposedY.coerceIn(
                                                        marginPx,
                                                        (readerHeightPx - menuHeightPx - marginPx).coerceAtLeast(marginPx)
                                                    )
                                                    IntOffset(
                                                        xPx.toInt(),
                                                        yPx.toInt()
                                                    )
                                                }
                                            }
                                    )
                                }

                                // Top Toolbar
                                AnimatedVisibility(
                                    visible = toolbarsVisible,
                                    enter = fadeIn(),
                                    exit = fadeOut(),
                                    modifier = Modifier.align(Alignment.TopCenter)
                                ) {
                                    val stats = buildQuickStats(active, book)
                                    ReaderTopToolbar(
                                        uriString = book?.uriString ?: intent.data?.toString().orEmpty(),
                                        cacheKey = book?.coverCacheKey.orEmpty(),
                                        coverPath = book?.coverPath.orEmpty(),
                                        metadata = displayMeta,
                                        quickStats = stats,
                                        onBack = {
                                            if (reflowTempEpubFile != null) {
                                                showSaveReflowPromptFlow.value = true
                                            } else {
                                                finish()
                                            }
                                        },
                                        onOpenShelf = { shelfLink -> navigateToLibrary(shelfLink) }
                                    )
                                }

                                // Bottom Toolbar + Floating Shortcuts
                                AnimatedVisibility(
                                    visible = toolbarsVisible,
                                    enter = fadeIn(),
                                    exit = fadeOut(),
                                    modifier = Modifier.align(Alignment.BottomCenter)
                                ) {
                                    val zoomLock = when (active.category) {
                                        ViewerCategory.COMIC -> comicSettings.zoomLock
                                        ViewerCategory.FXL -> when (active.format) {
                                            BookFormat.PDF -> pdfSettings.zoomLock
                                            BookFormat.DJVU -> djvuSettings.zoomLock
                                            BookFormat.XPS -> xpsSettings.zoomLock
                                            BookFormat.SVG -> svgSettings.zoomLock
                                            else -> false
                                        }
                                        else -> false
                                    }
                                    val direction = when (active.category) {
                                        ViewerCategory.COMIC -> comicSettings.direction
                                        ViewerCategory.REFLOWABLE -> rflSettings.direction
                                        ViewerCategory.FXL -> when (active.format) {
                                            BookFormat.PDF -> pdfSettings.direction
                                            BookFormat.DJVU -> djvuSettings.direction
                                            BookFormat.XPS -> xpsSettings.direction
                                            BookFormat.SVG -> svgSettings.direction
                                            else -> PageDirection.HORIZONTAL
                                        }
                                        ViewerCategory.AUDIO -> PageDirection.HORIZONTAL
                                    }
                                    val nightInvert = when (active.format) {
                                        BookFormat.PDF -> pdfSettings.invertRasterInNightMode
                                        BookFormat.DJVU -> djvuSettings.invertRasterInNightMode
                                        BookFormat.XPS -> xpsSettings.invertRasterInNightMode
                                        BookFormat.SVG -> svgSettings.invertRasterInNightMode
                                        else -> false
                                    }

                                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                        ReaderFloatingShortcuts(
                                            category = active.category,
                                            format = active.format,
                                            zoomLock = zoomLock,
                                            direction = direction,
                                            nightInvert = nightInvert,
                                            comicColorMode = comicSettings.colorMode,
                                            onToggleZoomLock = { toggleZoomLock(active) },
                                            onToggleDirection = { toggleDirection(active) },
                                            onTogglePdfReflow = { triggerPdfReflow() },
                                            onToggleNightInvert = { toggleNightInvert(active.format) },
                                            onCycleComicColorMode = {
                                                lifecycleScope.launch {
                                                    app.settingsRepository.updateComicSettings {
                                                        val next = when (it.colorMode) {
                                                            ComicColorMode.COLOR -> ComicColorMode.BLACK_AND_WHITE
                                                            ComicColorMode.BLACK_AND_WHITE -> ComicColorMode.THEMED_80
                                                            ComicColorMode.THEMED_80 -> ComicColorMode.COLOR
                                                        }
                                                        it.copy(colorMode = next)
                                                    }
                                                }
                                            }
                                        )

                                        ReaderBottomToolbar(
                                            chapterTitle = locator.chapterTitle,
                                            progressFraction = active.progressFraction(),
                                            toolbarSettings = toolbarSettings,
                                            onToggleKmc = { showKmcSheet = !showKmcSheet },
                                            onToggleTts = {
                                                lifecycleScope.launch {
                                                    if (AudioPlayerController.state.value.isTtsActive) {
                                                        AudioPlayerController.stopTts()
                                                    } else {
                                                        val visibleText = active.selectedText()
                                                            ?: when (active) {
                                                                is ReflowableViewerHost -> active.extractVisibleTtsText()
                                                                is FxlViewerHost -> active.engine?.extractPageText(locator.pageIndex)
                                                                else -> null
                                                            }
                                                            ?: displayMeta.title

                                                        val queue = if (toc.isNotEmpty()) {
                                                            toc.map {
                                                                TtsChapterItem(
                                                                    chapterIndex = it.locator.chapterIndex,
                                                                    title = it.title,
                                                                    author = displayMeta.author
                                                                )
                                                            }
                                                        } else {
                                                            listOf(TtsChapterItem(0, displayMeta.title, displayMeta.author))
                                                        }
                                                        val currentQIdx = queue.indexOfFirst {
                                                            it.chapterIndex == locator.chapterIndex
                                                        }.coerceAtLeast(0)

                                                        ensurePostNotificationsRequested()
                                                        AudioPlayerController.startTts(
                                                            context = this@ReaderActivity,
                                                            title = displayMeta.title,
                                                            author = displayMeta.author,
                                                            rawText = visibleText,
                                                            settings = audioSettings,
                                                            chapterQueue = queue,
                                                            currentQueueIndex = currentQIdx
                                                        )
                                                    }
                                                }
                                            },
                                            onToggleToc = { showTocOverlay = !showTocOverlay },
                                            onOpenLibrary = { navigateToLibrary(null) },
                                            onOpenCompanion = {
                                                companionInitialTab = CompanionTab.BOOKMARKS
                                                showCompanionOverlay = true
                                            },
                                            onOpenSettings = { showSettingsSheet = true }
                                        )
                                    }
                                }

                                // KMC Fixed-Height 60% Screen Bottom Sheet
                                if (showKmcSheet) {
                                    KmcBottomSheet(
                                        kmcFolders = librarySettings.kmcFolders,
                                        audioSettings = audioSettings,
                                        onAddKmcFolder = {
                                            readerWalkerPurpose = "kmc"
                                            readerWalkerMode = StorageWalkerMode.PICK_KMC_FOLDER
                                        },
                                        onRemoveKmcFolder = { folder ->
                                            lifecycleScope.launch {
                                                app.settingsRepository.updateLibrarySettings {
                                                    it.copy(kmcFolders = it.kmcFolders - folder)
                                                }
                                            }
                                        },
                                        onDismiss = { showKmcSheet = false }
                                    )
                                }

                                // Settings Sheet
                                if (showSettingsSheet) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .background(Color.Black.copy(alpha = 0.4f))
                                            .clickable { showSettingsSheet = false },
                                        contentAlignment = Alignment.BottomCenter
                                    ) {
                                        Box(modifier = Modifier.clickable(enabled = false) {}) {
                                            ReaderSettingsSheet(
                                                activeCategory = active.category,
                                                activeFormat = active.format,
                                                settingsRepo = app.settingsRepository,
                                                comicSettings = comicSettings,
                                                rflSettings = rflSettings,
                                                animationSettings = animationSettings,
                                                pdfSettings = pdfSettings,
                                                djvuSettings = djvuSettings,
                                                xpsSettings = xpsSettings,
                                                svgSettings = svgSettings,
                                                audioSettings = audioSettings,
                                                toolbarSettings = toolbarSettings,
                                                securitySettings = securitySettings,
                                                librarySettings = librarySettings,
                                                readerTheme = readerTheme,
                                                pageBackground = pageBackground,
                                                onSettingsApplied = { active.applySettings() },
                                                onTriggerPdfReflow = {
                                                    showSettingsSheet = false
                                                    triggerPdfReflow()
                                                },
                                                onImportDictionary = {
                                                    showSettingsSheet = false
                                                    readerWalkerPurpose = "dict"
                                                    readerWalkerMode = StorageWalkerMode.PICK_ANY_FILE
                                                },
                                                onPickFontsFolder = {
                                                    readerWalkerPurpose = "fonts"
                                                    readerWalkerMode = StorageWalkerMode.PICK_FONT_FOLDER
                                                },
                                                onImportWallpaper = {
                                                    pickWallpaperLauncher.launch(
                                                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                                    )
                                                },
                                                onApplyWallpaperPreset = { preset, scope ->
                                                    applyWallpaperPreset(preset, scope)
                                                    active.applySettings()
                                                },
                                                onApplyCustomWallpaper = { uriStr, scope ->
                                                    applyCustomWallpaper(uriStr, scope)
                                                    active.applySettings()
                                                },
                                                onRemoveCustomWallpaper = { uriStr ->
                                                    removeCustomWallpaper(uriStr)
                                                    active.applySettings()
                                                },
                                                onDismiss = { showSettingsSheet = false }
                                            )
                                        }
                                    }
                                }

                                // TOC Overlay
                                if (showTocOverlay) {
                                    TocOverlayPanel(
                                        tocEntries = toc,
                                        currentChapterIndex = locator.chapterIndex,
                                        currentPageIndex = locator.pageIndex,
                                        isComic = active.category == ViewerCategory.COMIC,
                                        toolbarSettings = toolbarSettings,
                                        onToggleViewMode = { mode ->
                                            lifecycleScope.launch {
                                                app.settingsRepository.updateToolbarSettings { it.copy(tocViewMode = mode) }
                                            }
                                        },
                                        onSelectEntry = { entry ->
                                            lifecycleScope.launch {
                                                active.goTo(entry.locator)
                                                AudioPlayerController.onManualPageNavigated?.invoke()
                                                persistPosition(active)
                                            }
                                        },
                                        onDismiss = { showTocOverlay = false },
                                        measuredTocEntries = measuredToc
                                    )
                                }

                                // Companion Overlay
                                if (showCompanionOverlay) {
                                    CompanionOverlay(
                                        isInsideReader = true,
                                        currentBook = book,
                                        allBooks = allBooks,
                                        bookmarks = bookmarks,
                                        chapterStats = chapterStats,
                                        tocEntries = toc,
                                        measuredTocEntries = measuredToc,
                                        chapterMeasurements = chapterMeasurements,
                                        extractedImageNames = (active as? ReflowableViewerHost)?.engine?.extractedImages.orEmpty(),
                                        recentSessions = recentSessions,
                                        dictionaryEngine = app.dictionaryEngine,
                                        initialDictQuery = dictLookupQuery,
                                        initialTab = companionInitialTab,
                                        onNavigateToLocator = { loc ->
                                            lifecycleScope.launch {
                                                active.goTo(loc)
                                                AudioPlayerController.onManualPageNavigated?.invoke()
                                            }
                                        },
                                        onDeleteBookmark = { id ->
                                            lifecycleScope.launch { app.database.companionDao().deleteBookmark(id) }
                                        },
                                        onSaveMarkdownNote = { markdownText ->
                                            val bId = book?.id ?: return@CompanionOverlay
                                            lifecycleScope.launch {
                                                app.database.companionDao().insertBookmark(
                                                    BookmarkEntity(
                                                        bookId = bId,
                                                        locatorJson = json.encodeToString(locator),
                                                        chapterTitle = locator.chapterTitle.ifBlank { "Reader Note" },
                                                        excerpt = markdownText.take(180),
                                                        note = markdownText,
                                                        isBookmark = false
                                                    )
                                                )
                                                inAppNotice = "Note saved"
                                            }
                                        },
                                        onSaveMarkdownNoteWithMeta = { targetBookId, existingId, noteTitleStr, notePayload, hlHex ->
                                            val (_, body) = krazy.books.reader.services.sync.CloudSyncManager.decodeNotePayload(notePayload)
                                            lifecycleScope.launch {
                                                app.database.companionDao().insertBookmark(
                                                    BookmarkEntity(
                                                        id = existingId ?: 0L,
                                                        bookId = targetBookId,
                                                        locatorJson = json.encodeToString(locator),
                                                        chapterTitle = noteTitleStr,
                                                        excerpt = body.take(180),
                                                        note = notePayload,
                                                        highlightColorHex = hlHex,
                                                        isBookmark = false
                                                    )
                                                )
                                                inAppNotice = if (existingId != null) "Note updated" else "Note saved"
                                            }
                                        },
                                        onImportNotionMarkdown = { targetBookId, mdText ->
                                            val parsed = krazy.books.reader.services.sync.CloudSyncManager.importNotionMarkdownNotes(mdText)
                                            lifecycleScope.launch {
                                                parsed.forEach { (title, body) ->
                                                    val payload = krazy.books.reader.services.sync.CloudSyncManager.encodeNotePayload(
                                                        krazy.books.reader.services.sync.CloudSyncManager.NoteStyleMeta(title = title),
                                                        body
                                                    )
                                                    app.database.companionDao().insertBookmark(
                                                        BookmarkEntity(
                                                            bookId = targetBookId,
                                                            locatorJson = json.encodeToString(locator),
                                                            chapterTitle = title,
                                                            excerpt = body.take(180),
                                                            note = payload,
                                                            isBookmark = false
                                                        )
                                                    )
                                                }
                                                inAppNotice = "Imported ${parsed.size} Notion note(s)"
                                            }
                                        },
                                        onOpenBook = { targetBook ->
                                            showCompanionOverlay = false
                                            openUri(Uri.parse(targetBook.uriString), null, targetBook.id)
                                        },
                                        onOpenShelf = { shelf -> navigateToLibrary(shelf) },
                                        onLongPressDictResult = { def -> dictContextMenuTarget = def },
                                        onDismiss = { showCompanionOverlay = false }
                                    )
                                }
                            }
                        }

                        // Dictionary Quick Popup
                        dictResultsPopup?.let { defs ->
                            InAppOverlayCard(
                                title = "Dictionary: $dictLookupQuery",
                                onDismiss = { dictResultsPopup = null }
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(340.dp)
                                ) {
                                    DictionaryPager(
                                        results = defs,
                                        modifier = Modifier.fillMaxSize(),
                                        dictionaries = loadedDictionaries,
                                        emptyText = "No offline definition found for \"$dictLookupQuery\".",
                                        saveLabel = "Actions",
                                        onSaveDefinition = { def ->
                                            dictResultsPopup = null
                                            dictContextMenuTarget = def
                                        },
                                        testTagPrefix = "reader_dict"
                                    )
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedButton(onClick = {
                                        dictResultsPopup = null
                                        companionInitialTab = CompanionTab.DICTIONARY
                                        showCompanionOverlay = true
                                    }) { Text("Open Lexicon") }
                                    Button(onClick = { dictResultsPopup = null }) { Text("Close") }
                                }
                            }
                        }

                        // Long-press dictionary result context menu
                        dictContextMenuTarget?.let { def ->
                            InAppOverlayCard(
                                title = "Definition Actions: ${def.headword}",
                                onDismiss = { dictContextMenuTarget = null }
                            ) {
                                Button(
                                    onClick = {
                                        copyToClipboard("${def.headword}: ${def.definition}")
                                        dictContextMenuTarget = null
                                        inAppNotice = "Definition copied"
                                    },
                                    modifier = Modifier.fillMaxWidth()
                                ) { Text("Copy Definition") }
                                Spacer(Modifier.height(8.dp))
                                OutlinedButton(
                                    onClick = {
                                        lifecycleScope.launch {
                                            currentBookFlow.value?.id?.let { bId ->
                                                app.database.companionDao().insertBookmark(
                                                    BookmarkEntity(
                                                        bookId = bId,
                                                        locatorJson = json.encodeToString(activeHostFlow.value?.currentLocator() ?: Locator()),
                                                        chapterTitle = def.headword,
                                                        excerpt = def.definition,
                                                        note = "Dictionary Vocabulary",
                                                        isBookmark = false
                                                    )
                                                )
                                            }
                                        }
                                        dictContextMenuTarget = null
                                        inAppNotice = "Saved to Notes"
                                    },
                                    modifier = Modifier.fillMaxWidth()
                                ) { Text("Save to Vocabulary Notes") }
                            }
                        }

                        // PDF Reflow exit prompt
                        if (showSaveReflowPrompt) {
                            InAppOverlayCard(
                                title = "Exit PDF Reflow",
                                onDismiss = { showSaveReflowPromptFlow.value = false }
                            ) {
                                Text(
                                    "You are leaving reflowed mode and returning to the rasterised PDF. Would you like to save a copy of the generated EPUB?",
                                    style = MaterialTheme.typography.bodyMedium
                                )
                                Spacer(Modifier.height(12.dp))
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedButton(
                                        onClick = {
                                            val tmp = reflowTempEpubFile
                                            reflowTempEpubFile = null
                                            lifecycleScope.launch {
                                                if (tmp != null) PdfToEpubConverter.deleteTempEpub(tmp, app.database.folderWatcherDao())
                                                finishAfterReflowDecision()
                                            }
                                        },
                                        modifier = Modifier.weight(1f)
                                    ) { Text("Discard Temp") }
                                    Button(
                                        onClick = {
                                            readerWalkerPurpose = "save_reflow"
                                            readerWalkerMode = StorageWalkerMode.PICK_EXPORT_FOLDER
                                        },
                                        modifier = Modifier.weight(1f)
                                    ) { Text("Save EPUB") }
                                }
                            }
                        }

                        // Custom Storage Walker for Dictionary import, Fonts Folder, KMC Folder & Reflowed EPUB export
                        readerWalkerMode?.let { mode ->
                            val walkerTitle = when (readerWalkerPurpose) {
                                "dict" -> "Import Dictionary File"
                                "fonts" -> "Select Custom Fonts Folder"
                                "kmc" -> "Mount KMC Media Folder"
                                else -> "Save Reflowed EPUB"
                            }
                            StorageWalkerFullScreen(
                                mode = mode,
                                title = walkerTitle,
                                onFilePicked = { uri ->
                                    if (readerWalkerPurpose == "dict") {
                                        lifecycleScope.launch {
                                            val name = FormatSniffer.resolveDisplayName(contentResolver, uri) ?: "dict.ifo"
                                            app.dictionaryEngine.importDictionaryUri(uri, name)
                                            inAppNotice = "Imported dictionary: $name"
                                        }
                                    }
                                    readerWalkerMode = null
                                },
                                onFolderPicked = { folderUri ->
                                    when (readerWalkerPurpose) {
                                        "fonts" -> {
                                            val path = folderUri.path ?: folderUri.toString()
                                            lifecycleScope.launch {
                                                app.settingsRepository.updateRflSettings { it.copy(fontsFolderPath = path) }
                                                activeHostFlow.value?.applySettings()
                                                inAppNotice = "Mounted Fonts folder"
                                            }
                                        }
                                        "kmc" -> {
                                            val path = folderUri.path ?: folderUri.toString()
                                            lifecycleScope.launch {
                                                app.settingsRepository.updateLibrarySettings {
                                                    if (path in it.kmcFolders) it else it.copy(kmcFolders = it.kmcFolders + path)
                                                }
                                                inAppNotice = "Mounted KMC folder"
                                            }
                                        }
                                        "save_reflow" -> {
                                            val tmp = reflowTempEpubFile
                                            val dirPath = folderUri.path
                                            if (tmp != null && dirPath != null) {
                                                val name = (currentBookFlow.value?.title ?: "reflowed") + ".epub"
                                                val destFile = File(dirPath, name.replace(Regex("[^a-zA-Z0-9._-]"), "_"))
                                                lifecycleScope.launch {
                                                    withContext(Dispatchers.IO) {
                                                        PdfToEpubConverter.copyEpubToUri(this@ReaderActivity, tmp, Uri.fromFile(destFile))
                                                        PdfToEpubConverter.deleteTempEpub(tmp, app.database.folderWatcherDao())
                                                    }
                                                    reflowTempEpubFile = null
                                                    inAppNotice = "Saved ${destFile.name}"
                                                    finishAfterReflowDecision()
                                                }
                                            }
                                        }
                                    }
                                    readerWalkerMode = null
                                },
                                onFilesPicked = { uris ->
                                    if (readerWalkerPurpose == "dict" && uris.isNotEmpty()) {
                                        lifecycleScope.launch {
                                            val pending = uris.map { uri ->
                                                uri to (FormatSniffer.resolveDisplayName(contentResolver, uri) ?: "dict.ifo")
                                            }
                                            app.dictionaryEngine.importDictionaryUris(pending)
                                            inAppNotice = "Imported ${uris.size} dictionary file(s)"
                                        }
                                    }
                                    readerWalkerMode = null
                                },
                                onDismiss = { readerWalkerMode = null }
                            )
                        }

                        // In-app notice banner
                        inAppNotice?.let { notice ->
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = MaterialTheme.colorScheme.surface,
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary),
                                modifier = Modifier
                                    .align(Alignment.TopCenter)
                                    .padding(top = 48.dp)
                                    .clickable { inAppNotice = null }
                            ) {
                                Text(
                                    notice,
                                    color = MaterialTheme.colorScheme.primary,
                                    style = MaterialTheme.typography.labelMedium,
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                                )
                            }
                        }

                        // Finished-but-at-0% prompt on open
                        finishedPrompt?.let { finishedBook ->
                            InAppOverlayCard(
                                title = "Book Marked Finished",
                                onDismiss = { finishedPromptFlow.value = null }
                            ) {
                                Text(
                                    "\"${finishedBook.title}\" is marked Finished but is at 0% progress. Start reading it again?",
                                    style = MaterialTheme.typography.bodyMedium
                                )
                                Spacer(Modifier.height(12.dp))
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Button(onClick = {
                                        finishedPromptFlow.value = null
                                        lifecycleScope.launch(Dispatchers.IO) {
                                            app.database.bookDao().updateBookStatus(
                                                finishedBook.id,
                                                BookStatus.READING,
                                                true
                                            )
                                        }
                                    }) { Text("Mark as Reading") }
                                    OutlinedButton(onClick = { finishedPromptFlow.value = null }) {
                                        Text("Keep Finished")
                                    }
                                }
                            }
                        }

                        readerCrashLogs?.let { logs ->
                            CrashReportDialog(
                                logs = logs,
                                onDismiss = {
                                    CrashReporter.markHandled(this@ReaderActivity)
                                    readerCrashLogsFlow.value = null
                                }
                            )
                        }
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(intent: Intent?) {
        val uri: Uri? = when (intent?.action) {
            Intent.ACTION_SEND -> intent.getParcelableExtra(Intent.EXTRA_STREAM)
            else -> intent?.data
        }
        if (uri == null) {
            val message = "No document URI supplied to ReaderActivity."
            errorMessageFlow.value = message
            loadingFlow.value = false
            updateProcessState("missing_uri")
            reportReaderFailure(IllegalStateException(message), "Missing document URI")
            return
        }
        updateProcessState("intent_received")
        CrashReporter.logReader(
            CrashLogLevel.INFO,
            "ReaderActivity",
            "Incoming document action=${intent?.action} uri=$uri type=${intent?.type}"
        )
        if (uri.scheme == "content") {
            runCatching {
                contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }
        val bookId = intent?.getLongExtra(EXTRA_BOOK_ID, -1L) ?: -1L
        openUri(uri, intent?.type, bookId.takeIf { it > 0 })
    }

    private fun openUri(uri: Uri, explicitMime: String?, bookId: Long?) {
        loadingFlow.value = true
        errorMessageFlow.value = null
        updateProcessState("sniffing_format")
        CrashReporter.logReader(
            CrashLogLevel.INFO,
            "ReaderActivity",
            "openUri uri=$uri mime=$explicitMime bookId=$bookId"
        )
        lifecycleScope.launch {
            try {
                val oldHost = activeHostFlow.value
                activeHostFlow.value = null
                withContext(Dispatchers.IO) { oldHost?.release() }

                val format = withContext(Dispatchers.IO) {
                    FormatSniffer.sniff(contentResolver, uri, explicitMime)
                } ?: throw ReaderException.UnsupportedFormat("Unsupported or unrecognized file format.")
                updateProcessState("preparing", format.name)
                CrashReporter.logReader(
                    CrashLogLevel.INFO,
                    "ReaderActivity",
                    "Format resolved format=$format category=${format.category}"
                )

                val dbBook = withContext(Dispatchers.IO) {
                    val dao = app.database.bookDao()
                    var resolved: BookEntity? = null
                    if (bookId != null) {
                        resolved = dao.getBookById(bookId)
                        if (resolved == null) resolved = dao.getBookByUri(uri.toString())
                    }
                    if (resolved == null) {
                        resolved = app.libraryScanner.importSingleBook(uri, takePermission = false)
                    }
                    if (resolved != null && !resolved.statusManual &&
                        resolved.status == BookStatus.TO_BE_READ
                    ) {
                        dao.updateBookStatus(resolved.id, BookStatus.READING, false)
                        resolved = resolved.copy(status = BookStatus.READING)
                    }
                    resolved
                }
                currentBookFlow.value = dbBook
                dbBook?.let { resolvedBook ->
                    observeBookFromDatabase(resolvedBook.id)
                    if (resolvedBook.status == BookStatus.FINISHED &&
                        resolvedBook.progressFraction <= 0.001f
                    ) {
                        finishedPromptFlow.value = resolvedBook
                    }
                }
                synchronized(sessionRecordingLock) {
                    sessionRecorded = false
                }
                sessionStartMs = System.currentTimeMillis()
                pagesTurnedInSession = 0

                val savedLocator = dbBook?.nativeLocatorJson?.let {
                    runCatching { json.decodeFromString<Locator>(it) }.getOrNull()
                }

                val host: ActiveViewerHost = when (format.category) {
                    ViewerCategory.COMIC -> ComicViewerHost(this@ReaderActivity, format, app.settingsRepository)
                    ViewerCategory.REFLOWABLE -> ReflowableViewerHost(this@ReaderActivity, format, app.settingsRepository)
                    ViewerCategory.FXL -> FxlViewerHost(this@ReaderActivity, format, app.settingsRepository)
                    ViewerCategory.AUDIO -> AudioViewerHost(this@ReaderActivity, format, app.settingsRepository)
                }

                updateProcessState("opening", format.name)
                withContext(Dispatchers.IO) {
                    host.open(uri, savedLocator)
                }
                updateProcessState("opened", format.name)
                CrashReporter.logReader(
                    CrashLogLevel.INFO,
                    "ReaderActivity",
                    "Document opened host=${host.javaClass.simpleName} format=$format uri=$uri"
                )
                if (host is AudioViewerHost) {
                    ensurePostNotificationsRequested()
                }
                activeHostFlow.value = host
                loadingFlow.value = false
            } catch (e: Throwable) {
                errorMessageFlow.value = e.message ?: getString(R.string.error_corrupt_file)
                loadingFlow.value = false
                updateProcessState("open_failed")
                reportReaderFailure(e, "Failed to open document")
            }
        }
    }

    private fun loadPendingCrashReports() {
        lifecycleScope.launch {
            val logs = runCatching {
                withContext(Dispatchers.IO) {
                    CrashReporter.loadPendingCrashLogs(applicationContext)
                }
            }.onFailure { failure ->
                CrashReporter.logReader(
                    CrashLogLevel.ERROR,
                    "ReaderActivity",
                    "Failed loading pending crash reports",
                    failure
                )
            }.getOrNull()
            if (!logs.isNullOrEmpty()) {
                CrashReporter.logReader(
                    CrashLogLevel.WARN,
                    "ReaderActivity",
                    "Loaded ${logs.size} pending crash report(s)"
                )
                readerCrashLogsFlow.value = logs
            }
        }
    }

    private fun reportReaderFailure(throwable: Throwable, reason: String) {
        CrashReporter.logReader(
            CrashLogLevel.ERROR,
            "ReaderActivity",
            reason,
            throwable
        )
        lifecycleScope.launch {
            val logs = withContext(Dispatchers.IO) {
                val timestamp = System.currentTimeMillis()
                val threadName = "ReaderActivity: $reason"
                val recorded = CrashReporter.recordCrash(
                    context = applicationContext,
                    threadName = threadName,
                    throwable = throwable,
                    timestampMs = timestamp
                )
                val pending = if (recorded != null) {
                    CrashReporter.loadPendingCrashLogs(applicationContext)
                } else {
                    null
                }
                pending?.takeIf { it.isNotEmpty() }
                    ?: listOf(
                        CrashReporter.createCrashLog(
                            context = applicationContext,
                            threadName = threadName,
                            throwable = throwable,
                            timestampMs = timestamp
                        )
                    )
            }
            readerCrashLogsFlow.value = logs
        }
    }

    private fun observeBookFromDatabase(bookId: Long) {
        bookObserverJob?.cancel()
        bookObserverJob = lifecycleScope.launch {
            app.database.bookDao().observeBookById(bookId).collect { entity ->
                if (entity != null) {
                    currentBookFlow.value = entity
                }
            }
        }
    }

    private fun recordReadingSessionOnce(bookId: Long) {
        synchronized(sessionRecordingLock) {
            if (sessionRecorded) return
            sessionRecorded = true
        }
        val pages = pagesTurnedInSession
        if (pages <= 0) return
        val duration = (System.currentTimeMillis() - sessionStartMs).coerceAtLeast(1000L)
        app.appScope.launch(Dispatchers.IO) {
            app.database.companionDao().insertReadingSession(
                ReadingSessionEntity(
                    bookId = bookId,
                    startedAt = sessionStartMs,
                    durationMs = duration,
                    pagesTurned = pages
                )
            )
        }
    }

    private fun triggerPdfReflow() {
        val currentHost = activeHostFlow.value as? FxlViewerHost ?: return
        if (currentHost.format != BookFormat.PDF) return
        val pdfUri = currentBookFlow.value?.uriString?.let { Uri.parse(it) } ?: intent.data ?: return

        originalPdfUri = pdfUri
        loadingFlow.value = true
        updateProcessState("pdf_reflow_converting", "PDF")
        CrashReporter.logReader(
            CrashLogLevel.INFO,
            "ReaderActivity",
            "PDF reflow requested uri=$pdfUri"
        )
        lifecycleScope.launch {
            try {
                reflowTempEpubFile?.let { old ->
                    reflowTempEpubFile = null
                    PdfToEpubConverter.deleteTempEpub(old, app.database.folderWatcherDao())
                }
                val title = currentHost.metadataFlow.value.title
                val author = currentHost.metadataFlow.value.author
                val tempEpub = PdfToEpubConverter.convertToTempEpub(
                    this@ReaderActivity,
                    pdfUri,
                    title,
                    author,
                    app.database.folderWatcherDao()
                )
                reflowTempEpubFile = tempEpub
                withContext(Dispatchers.IO) { currentHost.release() }
                val rflHost = ReflowableViewerHost(this@ReaderActivity, BookFormat.EPUB, app.settingsRepository)
                updateProcessState("pdf_reflow_opening", BookFormat.EPUB.name)
                withContext(Dispatchers.IO) { rflHost.open(Uri.fromFile(tempEpub), null) }
                activeHostFlow.value = rflHost
                loadingFlow.value = false
                updateProcessState("opened", BookFormat.EPUB.name)
                CrashReporter.logReader(
                    CrashLogLevel.INFO,
                    "ReaderActivity",
                    "PDF reflow opened tempEpub=${tempEpub.absolutePath}"
                )
            } catch (e: Throwable) {
                errorMessageFlow.value = "PDF Reflow failed safely: ${e.message}"
                loadingFlow.value = false
                updateProcessState("pdf_reflow_failed")
                reportReaderFailure(e, "PDF reflow failed")
            }
        }
    }

    private fun finishAfterReflowDecision() {
        showSaveReflowPromptFlow.value = false
        val pdfUri = originalPdfUri
        if (pdfUri != null) {
            originalPdfUri = null
            openUri(pdfUri, "application/pdf", currentBookFlow.value?.id)
        } else {
            finish()
        }
    }

    private fun toggleZoomLock(host: ActiveViewerHost) {
        lifecycleScope.launch {
            when (host.category) {
                ViewerCategory.COMIC -> app.settingsRepository.updateComicSettings { it.copy(zoomLock = !it.zoomLock) }
                ViewerCategory.FXL -> when (host.format) {
                    BookFormat.PDF -> app.settingsRepository.updatePdfSettings { it.copy(zoomLock = !it.zoomLock) }
                    BookFormat.DJVU -> app.settingsRepository.updateDjvuSettings { it.copy(zoomLock = !it.zoomLock) }
                    BookFormat.XPS -> app.settingsRepository.updateXpsSettings { it.copy(zoomLock = !it.zoomLock) }
                    BookFormat.SVG -> app.settingsRepository.updateSvgSettings { it.copy(zoomLock = !it.zoomLock) }
                    else -> Unit
                }
                else -> Unit
            }
        }
    }

    private fun toggleDirection(host: ActiveViewerHost) {
        fun flip(d: PageDirection) = if (d == PageDirection.HORIZONTAL) PageDirection.VERTICAL else PageDirection.HORIZONTAL
        lifecycleScope.launch {
            when (host.category) {
                ViewerCategory.COMIC -> app.settingsRepository.updateComicSettings { it.copy(direction = flip(it.direction)) }
                ViewerCategory.REFLOWABLE -> app.settingsRepository.updateRflSettings { it.copy(direction = flip(it.direction)) }
                ViewerCategory.FXL -> when (host.format) {
                    BookFormat.PDF -> app.settingsRepository.updatePdfSettings { it.copy(direction = flip(it.direction)) }
                    BookFormat.DJVU -> app.settingsRepository.updateDjvuSettings { it.copy(direction = flip(it.direction)) }
                    BookFormat.XPS -> app.settingsRepository.updateXpsSettings { it.copy(direction = flip(it.direction)) }
                    BookFormat.SVG -> app.settingsRepository.updateSvgSettings { it.copy(direction = flip(it.direction)) }
                    else -> Unit
                }
                else -> Unit
            }
        }
    }

    private fun toggleNightInvert(format: BookFormat) {
        lifecycleScope.launch {
            when (format) {
                BookFormat.PDF -> app.settingsRepository.updatePdfSettings { it.copy(invertRasterInNightMode = !it.invertRasterInNightMode) }
                BookFormat.DJVU -> app.settingsRepository.updateDjvuSettings { it.copy(invertRasterInNightMode = !it.invertRasterInNightMode) }
                BookFormat.XPS -> app.settingsRepository.updateXpsSettings { it.copy(invertRasterInNightMode = !it.invertRasterInNightMode) }
                BookFormat.SVG -> app.settingsRepository.updateSvgSettings { it.copy(invertRasterInNightMode = !it.invertRasterInNightMode) }
                else -> Unit
            }
        }
    }

    private fun applyWallpaperPreset(preset: WallpaperPreset, scope: ApplyScope) {
        lifecycleScope.launch {
            if (scope == ApplyScope.LIBRARY || scope == ApplyScope.BOTH) {
                app.settingsRepository.updateLibrarySettings {
                    it.copy(
                        selectedWallpaperPreset = preset.id,
                        bgImageUri = ""
                    )
                }
            }
            if (scope == ApplyScope.READER || scope == ApplyScope.BOTH) {
                app.settingsRepository.updateReaderPageBackground {
                    it.copy(
                        wallpaperMode = RflWallpaperMode.DIRECT,
                        wallpaperPresetId = preset.id,
                        wallpaperCustomUri = ""
                    )
                }
            }
            activeHostFlow.value?.applySettings()
        }
    }


    private fun applyCustomWallpaper(uriStr: String, scope: ApplyScope) {
        lifecycleScope.launch {
            if (scope == ApplyScope.LIBRARY || scope == ApplyScope.BOTH) {
                app.settingsRepository.updateLibrarySettings {
                    it.copy(bgImageUri = uriStr)
                }
            }
            if (scope == ApplyScope.READER || scope == ApplyScope.BOTH) {
                app.settingsRepository.updateReaderPageBackground {
                    it.copy(
                        wallpaperMode = RflWallpaperMode.DIRECT,
                        wallpaperCustomUri = uriStr,
                        wallpaperPresetId = ""
                    )
                }
            }
            activeHostFlow.value?.applySettings()
        }
    }

    private fun removeCustomWallpaper(uriStr: String) {
        lifecycleScope.launch {
            app.settingsRepository.updateLibrarySettings { s ->
                val updated = s.customWallpaperUris - uriStr
                val nextActive = if (s.bgImageUri == uriStr) "" else s.bgImageUri
                s.copy(customWallpaperUris = updated, bgImageUri = nextActive)
            }
            app.settingsRepository.updateReaderPageBackground { bg ->
                if (bg.wallpaperCustomUri == uriStr) {
                    bg.copy(wallpaperCustomUri = "", wallpaperMode = RflWallpaperMode.NONE)
                } else bg
            }
            activeHostFlow.value?.applySettings()
        }
    }

    private fun buildQuickStats(host: ActiveViewerHost, book: BookEntity?): List<QuickStat> {
        val loc = host.currentLocator()
        val meta = host.metadataFlow.value
        val pct = "${(host.progressFraction() * 100).roundToInt()}%"
        val pages = "${loc.pageIndex + 1}/${meta.totalPages.coerceAtLeast(1)}"
        val ch = "${loc.chapterIndex + 1}/${meta.totalChapters.coerceAtLeast(1)}"
        val timeMin = "${(book?.readingTimeMs ?: 0L) / 60_000}m"
        val size = "${((book?.fileSizeBytes ?: 0L) / 1024).coerceAtLeast(1)}KB"
        return listOf(
            QuickStat("Done", pct),
            QuickStat("Page", pages),
            QuickStat("Chap", ch),
            QuickStat("Time", timeMin),
            QuickStat("Size", size)
        )
    }

    private var persistPositionJob: Job? = null

    private fun persistPosition(host: ActiveViewerHost, immediate: Boolean = false) {
        if (immediate) {
            persistPositionJob?.cancel()
            persistPositionJob = null
            persistPositionNow(host)
            return
        }
        persistPositionJob?.cancel()
        persistPositionJob = lifecycleScope.launch {
            delay(1500)
            persistPositionNow(host)
        }
    }

    private fun persistPositionNow(host: ActiveViewerHost) {
        val book = currentBookFlow.value ?: return
        val loc = host.currentLocator()
        val meta = host.metadataFlow.value
        val now = System.currentTimeMillis()
        val delta = (now - sessionStartMs).coerceIn(0L, 60_000L)
        sessionStartMs = now
        lifecycleScope.launch(Dispatchers.IO) {
            app.database.bookDao().updateReadingProgress(
                bookId = book.id,
                progress = host.progressFraction().coerceIn(0f, 1f),
                locatorJson = json.encodeToString(loc),
                lastReadAt = now,
                deltaTimeMs = delta,
                pagesRead = (loc.pageIndex + 1).coerceAtLeast(1),
                totalPages = meta.totalPages.coerceAtLeast(1),
                totalChapters = meta.totalChapters.coerceAtLeast(1)
            )
            if (host is ReflowableViewerHost) {
                val stats = host.chapterIndex.measurements.value.map { m ->
                    ChapterStatEntity(
                        bookId = book.id,
                        chapterIndex = m.chapterIndex,
                        title = m.title,
                        wordCount = m.wordCount,
                        estimatedPages = m.estimatedPages,
                        progressFraction = if (loc.chapterIndex >= m.chapterIndex) 1f else 0f
                    )
                }
                if (stats.isNotEmpty()) app.database.companionDao().upsertChapterStats(stats)
            }
        }
    }

    private fun navigateToLibrary(shelfLink: ShelfLinkQuery?) {
        val i = Intent(this, LibraryActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            if (shelfLink != null) {
                putExtra(LibraryActivity.EXTRA_SHELF_FIELD, shelfLink.field.name)
                putExtra(LibraryActivity.EXTRA_SHELF_VALUE, shelfLink.value)
            }
        }
        startActivity(i)
        finish()
    }

    private fun copyToClipboard(text: String) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("Krazy Reader", text))
    }

    override fun onPause() {
        super.onPause()
        activeHostFlow.value?.let { persistPosition(it, immediate = true) }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        activeHostFlow.value?.trimMemory(level)
    }

    override fun onDestroy() {
        AudioPlayerController.onTtsChapterSwitchCallback = null
        AudioPlayerController.onTtsPageFinishedCallback = null
        AudioPlayerController.onManualPageNavigated = null
        activeHostFlow.value?.let { host ->
            persistPosition(host, immediate = true)
            currentBookFlow.value?.id?.let { bId -> recordReadingSessionOnce(bId) }
            app.appScope.launch(Dispatchers.IO) { host.release() }
        }
        bookObserverJob?.cancel()
        reflowTempEpubFile?.let { tmp ->
            reflowTempEpubFile = null
            app.appScope.launch {
                PdfToEpubConverter.deleteTempEpub(tmp, app.database.folderWatcherDao())
            }
        }
        super.onDestroy()
    }

    companion object {
        const val EXTRA_BOOK_ID = "extra_book_id"

        fun createLaunchIntent(context: Context, uri: Uri, bookId: Long? = null): Intent {
            return Intent(context, ReaderActivity::class.java).apply {
                action = Intent.ACTION_VIEW
                data = uri
                if (bookId != null) putExtra(EXTRA_BOOK_ID, bookId)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }
    }
}

@Composable
private fun InAppOverlayCard(
    title: String,
    onDismiss: () -> Unit,
    content: @Composable () -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.55f))
            .clickable { onDismiss() },
        contentAlignment = Alignment.Center
    ) {
        Card(
            modifier = Modifier
                .padding(24.dp)
                .widthIn(max = 460.dp)
                .fillMaxWidth()
                .clickable(enabled = false) {},
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Column(modifier = Modifier.padding(20.dp)) {
                Text(title, style = MaterialTheme.typography.titleLarge)
                Spacer(Modifier.height(10.dp))
                content()
                Spacer(Modifier.height(8.dp))
                TextButton(onClick = onDismiss, modifier = Modifier.align(Alignment.End)) {
                    Text("Dismiss")
                }
            }
        }
    }
}

@Composable
private fun RecoverableErrorView(
    message: String,
    onBackToLibrary: () -> Unit
) {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Card(
            modifier = Modifier
                .padding(24.dp)
                .widthIn(max = 420.dp)
                .testTag("recoverable_error_panel"),
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Column(
                modifier = Modifier.padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Icon(Icons.Default.ErrorOutline, contentDescription = "Error", tint = MaterialTheme.colorScheme.error)
                Text("Unable to Open Document", style = MaterialTheme.typography.titleLarge)
                Text(message, style = MaterialTheme.typography.bodyMedium)
                Button(onClick = onBackToLibrary) {
                    Text("Return to Books")
                }
            }
        }
    }
}

@Composable
private fun ReflowablePageCountBadge(
    host: ReflowableViewerHost,
    toolbarsVisible: Boolean,
    modifier: Modifier = Modifier
) {
    if (toolbarsVisible) return
    val liveTotalPages by host.chapterIndex.totalPages.collectAsState()
    val isMeasuring by host.chapterIndex.isMeasuring.collectAsState()
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.88f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        modifier = modifier
    ) {
        Text(
            text = if (isMeasuring) "Measuring… ${liveTotalPages}p" else "${liveTotalPages}p",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
        )
    }
}
