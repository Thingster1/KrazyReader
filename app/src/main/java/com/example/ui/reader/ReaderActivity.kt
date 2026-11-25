package com.example.ui.reader

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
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
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import com.example.FolioApplication
import com.example.data.db.BookEntity
import com.example.data.db.BookmarkEntity
import com.example.data.db.ChapterStatEntity
import com.example.data.db.ReadingSessionEntity
import com.example.engine.fxl.PdfToEpubConverter
import com.example.model.BookFormat
import com.example.model.ComicColorMode
import com.example.model.Locator
import com.example.model.PageDirection
import com.example.model.QuickStat
import com.example.model.ReaderException
import com.example.model.ViewerCategory
import com.example.services.audio.AudioPlayerController
import com.example.services.dictionary.DictionaryDefinition
import com.example.services.permissions.AppPermissions
import com.example.services.sync.BrowserBridge
import com.example.ui.companion.CompanionOverlay
import com.example.ui.companion.CompanionTab
import com.example.ui.components.ShelfLinkQuery
import com.example.ui.components.StorageWalkerFullScreen
import com.example.ui.components.StorageWalkerMode
import com.example.ui.library.LibraryActivity
import com.example.ui.reader.viewers.ActiveViewerHost
import com.example.ui.reader.viewers.AudioViewerHost
import com.example.ui.reader.viewers.AudioViewerSurface
import com.example.ui.reader.viewers.ComicViewerHost
import com.example.ui.reader.viewers.ComicViewerSurface
import com.example.ui.reader.viewers.CustomSelectionMenuBar
import com.example.ui.reader.viewers.FxlViewerHost
import com.example.ui.reader.viewers.FxlViewerSurface
import com.example.ui.reader.viewers.ReflowableViewerHost
import com.example.ui.reader.viewers.ReflowableViewerSurface
import com.example.ui.theme.FolioTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import kotlin.math.roundToInt

/**
 * Global Rule #1 & #2:
 * Every viewer runs inside ReaderActivity. All launches (Library or external intents) pass through
 * ReaderActivity's intent receiver first. ReaderActivity contains NO rendering logic — it owns
 * tap/swipe controls, preferences, toolbars, floating shortcuts, and overlays.
 */
class ReaderActivity : FragmentActivity() {

    private lateinit var app: FolioApplication
    private val json = Json { ignoreUnknownKeys = true }

    private val activeHostFlow = MutableStateFlow<ActiveViewerHost?>(null)
    private val currentBookFlow = MutableStateFlow<BookEntity?>(null)
    private val loadingFlow = MutableStateFlow(true)
    private val errorMessageFlow = MutableStateFlow<String?>(null)

    private var originalPdfUri: Uri? = null
    private var reflowTempEpubFile: File? = null
    private val showSaveReflowPromptFlow = MutableStateFlow(false)
    private var sessionStartMs: Long = System.currentTimeMillis()
    private var pagesTurnedInSession: Int = 0

    private val requestNotificationsLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { }

    private fun ensurePostNotificationsRequested() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            !AppPermissions.hasPostNotificationsPermission(this)
        ) {
            requestNotificationsLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        app = application as FolioApplication
        sessionStartMs = System.currentTimeMillis()

        handleIncomingIntent(intent)

        setContent {
            val host by activeHostFlow.collectAsState()
            val book by currentBookFlow.collectAsState()
            val isLoading by loadingFlow.collectAsState()
            val errorMessage by errorMessageFlow.collectAsState()
            val showSaveReflowPrompt by showSaveReflowPromptFlow.collectAsState()

            val comicSettings by app.settingsRepository.comicSettings.collectAsState()
            val rflSettings by app.settingsRepository.rflSettings.collectAsState()
            val pdfSettings by app.settingsRepository.pdfSettings.collectAsState()
            val djvuSettings by app.settingsRepository.djvuSettings.collectAsState()
            val xpsSettings by app.settingsRepository.xpsSettings.collectAsState()
            val svgSettings by app.settingsRepository.svgSettings.collectAsState()
            val audioSettings by app.settingsRepository.audioSettings.collectAsState()
            val toolbarSettings by app.settingsRepository.toolbarSettings.collectAsState()
            val securitySettings by app.settingsRepository.securitySettings.collectAsState()

            val allBooks by app.database.bookDao().observeAllBooks().collectAsState(initial = emptyList())
            val bookmarks by (book?.id?.let { app.database.companionDao().observeBookmarksForBook(it) }
                ?: app.database.companionDao().observeAllBookmarks()).collectAsState(initial = emptyList())
            val chapterStats by (book?.id?.let { app.database.companionDao().observeChapterStats(it) }
                ?: MutableStateFlow(emptyList())).collectAsState(initial = emptyList())
            val recentSessions by app.database.companionDao().observeRecentSessions().collectAsState(initial = emptyList())

            var toolbarsVisible by remember { mutableStateOf(false) }
            var showSettingsSheet by remember { mutableStateOf(false) }
            var showTocOverlay by remember { mutableStateOf(false) }
            var showCompanionOverlay by remember { mutableStateOf(false) }
            var companionInitialTab by remember { mutableStateOf(CompanionTab.BOOKMARKS) }
            var showKmcExpanded by remember { mutableStateOf(false) }
            var selectedTextPopup by remember { mutableStateOf<String?>(null) }
            var dictLookupQuery by remember { mutableStateOf("") }
            var dictResultsPopup by remember { mutableStateOf<List<DictionaryDefinition>?>(null) }
            var dictContextMenuTarget by remember { mutableStateOf<DictionaryDefinition?>(null) }
            var inAppNotice by remember { mutableStateOf<String?>(null) }
            var readerWalkerMode by remember { mutableStateOf<StorageWalkerMode?>(null) }
            var readerWalkerPurpose by remember { mutableStateOf("") } // "dict" or "save_reflow"

            BackHandler(enabled = readerWalkerMode != null || showTocOverlay || showCompanionOverlay || showSettingsSheet || dictResultsPopup != null) {
                when {
                    readerWalkerMode != null -> readerWalkerMode = null
                    dictResultsPopup != null -> dictResultsPopup = null
                    showSettingsSheet -> showSettingsSheet = false
                    showTocOverlay -> showTocOverlay = false
                    showCompanionOverlay -> showCompanionOverlay = false
                }
            }

            BackHandler(enabled = readerWalkerMode == null && !showTocOverlay && !showCompanionOverlay && !showSettingsSheet && reflowTempEpubFile != null) {
                showSaveReflowPromptFlow.value = true
            }

            FolioTheme(
                toolbarSettings = toolbarSettings,
                syncedViewerBgHex = rflSettings.primaryBgColorHex()
            ) {
                Surface(modifier = Modifier.fillMaxSize()) {
                    Box(modifier = Modifier.fillMaxSize()) {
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
                                val toc by active.tocFlow.collectAsState()

                                val onPrev = {
                                    lifecycleScope.launch {
                                        if (active.prev()) {
                                            pagesTurnedInSession++
                                            persistPosition(active)
                                        }
                                    }
                                    Unit
                                }
                                val onNext = {
                                    lifecycleScope.launch {
                                        if (active.next()) {
                                            pagesTurnedInSession++
                                            persistPosition(active)
                                        }
                                    }
                                    Unit
                                }
                                val onToggleToolbars = { toolbarsVisible = !toolbarsVisible }

                                // Render appropriate Viewer composable via ViewerContract host
                                when (active) {
                                    is ComicViewerHost -> ComicViewerSurface(
                                        host = active,
                                        comicSettings = comicSettings,
                                        rflBgThemeHex = rflSettings.primaryBgColorHex(),
                                        tapToTurnPages = toolbarSettings.tapToTurnPages,
                                        swipeToTurnPages = toolbarSettings.swipeToTurnPages,
                                        onTapLeft = onPrev,
                                        onTapCenter = onToggleToolbars,
                                        onTapRight = onNext
                                    )
                                    is ReflowableViewerHost -> ReflowableViewerSurface(
                                        host = active,
                                        rflSettings = rflSettings,
                                        securitySettings = securitySettings,
                                        tapToTurnPages = toolbarSettings.tapToTurnPages,
                                        swipeToTurnPages = toolbarSettings.swipeToTurnPages,
                                        onTapLeft = onPrev,
                                        onTapCenter = onToggleToolbars,
                                        onTapRight = onNext,
                                        onSelectionChanged = { txt ->
                                            selectedTextPopup = txt.takeIf { it.isNotBlank() }
                                        },
                                        onExternalLink = { url ->
                                            val launched = BrowserBridge.openExternalUrl(this@ReaderActivity, url)
                                            if (!launched) inAppNotice = "Blocked unsafe link scheme."
                                        }
                                    )
                                    is FxlViewerHost -> FxlViewerSurface(
                                        host = active,
                                        pdfSettings = pdfSettings,
                                        djvuSettings = djvuSettings,
                                        xpsSettings = xpsSettings,
                                        svgSettings = svgSettings,
                                        tapToTurnPages = toolbarSettings.tapToTurnPages,
                                        swipeToTurnPages = toolbarSettings.swipeToTurnPages,
                                        onTapLeft = onPrev,
                                        onTapCenter = onToggleToolbars,
                                        onTapRight = onNext
                                    )
                                    is AudioViewerHost -> AudioViewerSurface(
                                        host = active,
                                        uriString = book?.uriString.orEmpty(),
                                        cacheKey = book?.coverCacheKey.orEmpty(),
                                        audioSettings = audioSettings,
                                        onTapCenter = onToggleToolbars
                                    )
                                }

                                // Live page count badge for ReflowableViewer (from ChapterMeasurer)
                                if (active is ReflowableViewerHost) {
                                    val liveTotalPages by active.chapterMeasurer.totalPages.collectAsState()
                                    val isMeasuring by active.chapterMeasurer.isMeasuring.collectAsState()
                                    if (!toolbarsVisible) {
                                        Surface(
                                            shape = RoundedCornerShape(50),
                                            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.78f),
                                            modifier = Modifier
                                                .align(Alignment.BottomEnd)
                                                .padding(14.dp)
                                        ) {
                                            Text(
                                                text = if (isMeasuring) "Measuring… ${liveTotalPages}p" else "${liveTotalPages}p",
                                                style = MaterialTheme.typography.labelSmall,
                                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                                            )
                                        }
                                    }
                                }

                                // Custom selection context menu bar
                                selectedTextPopup?.let { sel ->
                                    CustomSelectionMenuBar(
                                        selectedText = sel,
                                        hasEditableInputFocus = false,
                                        onCopy = { copyToClipboard(it); inAppNotice = "Copied selection" },
                                        onHighlight = { excerpt ->
                                            lifecycleScope.launch {
                                                val bId = currentBookFlow.value?.id ?: return@launch
                                                app.database.companionDao().insertBookmark(
                                                    BookmarkEntity(
                                                        bookId = bId,
                                                        locatorJson = json.encodeToString(locator),
                                                        chapterTitle = locator.chapterTitle,
                                                        excerpt = excerpt,
                                                        isBookmark = false
                                                    )
                                                )
                                                inAppNotice = "Highlight saved"
                                            }
                                        },
                                        onDictionaryLookup = { query ->
                                            dictLookupQuery = query.split(' ').firstOrNull().orEmpty()
                                            lifecycleScope.launch {
                                                dictResultsPopup = app.dictionaryEngine.lookup(dictLookupQuery)
                                            }
                                        },
                                        onDismiss = { selectedTextPopup = null },
                                        modifier = Modifier
                                            .align(Alignment.TopCenter)
                                            .padding(top = 84.dp)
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
                                        metadata = meta,
                                        quickStats = stats,
                                        onBack = {
                                            if (reflowTempEpubFile != null) {
                                                showSaveReflowPromptFlow.value = true
                                            } else {
                                                finish()
                                            }
                                        },
                                        onOpenSettings = { showSettingsSheet = true },
                                        onOpenShelf = { shelfLink -> navigateToLibrary(shelfLink) }
                                    )
                                }

                                // Bottom Toolbar + Floating Shortcuts (hidden when toolbar is hidden)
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
                                            showKmcExpanded = showKmcExpanded,
                                            onToggleKmc = { showKmcExpanded = !showKmcExpanded },
                                            onToggleTts = {
                                                lifecycleScope.launch {
                                                    if (AudioPlayerController.state.value.isTtsActive) {
                                                        AudioPlayerController.stopTts()
                                                    } else {
                                                        val text = active.selectedText()
                                                            ?: (active as? ReflowableViewerHost)?.currentHtml?.value
                                                                ?.replace(Regex("<[^>]+>"), " ")
                                                            ?: meta.title
                                                        ensurePostNotificationsRequested()
                                                        AudioPlayerController.startTts(
                                                            this@ReaderActivity,
                                                            meta.title,
                                                            text,
                                                            audioSettings
                                                        )
                                                    }
                                                }
                                            },
                                            onToggleToc = { showTocOverlay = !showTocOverlay },
                                            onOpenLibrary = { navigateToLibrary(null) },
                                            onOpenCompanion = {
                                                companionInitialTab = CompanionTab.BOOKMARKS
                                                showCompanionOverlay = true
                                            }
                                        )
                                    }
                                }

                                // Settings Sheet
                                if (showSettingsSheet) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .background(androidx.compose.ui.graphics.Color.Black.copy(alpha = 0.4f))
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
                                                pdfSettings = pdfSettings,
                                                djvuSettings = djvuSettings,
                                                xpsSettings = xpsSettings,
                                                svgSettings = svgSettings,
                                                audioSettings = audioSettings,
                                                toolbarSettings = toolbarSettings,
                                                securitySettings = securitySettings,
                                                onSettingsApplied = { active.applySettings() },
                                                onTriggerPdfReflow = {
                                                    showSettingsSheet = false
                                                    triggerPdfReflow()
                                                },
                                                onImportDictionary = {
                                                    readerWalkerPurpose = "dict"
                                                    readerWalkerMode = StorageWalkerMode.PICK_ANY_FILE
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
                                                persistPosition(active)
                                            }
                                        },
                                        onDismiss = { showTocOverlay = false }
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
                                        extractedImageNames = (active as? ReflowableViewerHost)?.engine?.extractedImages.orEmpty(),
                                        recentSessions = recentSessions,
                                        dictionaryEngine = app.dictionaryEngine,
                                        initialDictQuery = dictLookupQuery,
                                        initialTab = companionInitialTab,
                                        onNavigateToLocator = { loc ->
                                            lifecycleScope.launch { active.goTo(loc) }
                                        },
                                        onDeleteBookmark = { id ->
                                            lifecycleScope.launch { app.database.companionDao().deleteBookmark(id) }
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
                                if (defs.isEmpty()) {
                                    Text("No offline definition found for \"$dictLookupQuery\".")
                                } else {
                                    defs.take(3).forEach { def ->
                                        Card(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clickable { dictContextMenuTarget = def },
                                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
                                        ) {
                                            Column(Modifier.padding(10.dp)) {
                                                Text("${def.headword} (${def.format.name})", style = MaterialTheme.typography.titleSmall)
                                                Text(def.definition, style = MaterialTheme.typography.bodySmall)
                                            }
                                        }
                                        Spacer(Modifier.height(6.dp))
                                    }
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

                        // PDF Reflow exit prompt: return to rasterised state + offer to save EPUB copy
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

                        // Custom Storage Walker for Dictionary import & Reflowed EPUB export
                        readerWalkerMode?.let { mode ->
                            StorageWalkerFullScreen(
                                mode = mode,
                                title = if (readerWalkerPurpose == "dict") "Import Dictionary File" else "Save Reflowed EPUB",
                                onFilePicked = { uri ->
                                    if (readerWalkerPurpose == "dict") {
                                        lifecycleScope.launch {
                                            val name = com.example.model.FormatSniffer.resolveDisplayName(contentResolver, uri) ?: "dict.ifo"
                                            app.dictionaryEngine.importDictionaryUri(uri, name)
                                            inAppNotice = "Imported dictionary: $name"
                                        }
                                    }
                                    readerWalkerMode = null
                                },
                                onFolderPicked = { folderUri ->
                                    if (readerWalkerPurpose == "save_reflow") {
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
                                    readerWalkerMode = null
                                },
                                onDismiss = { readerWalkerMode = null }
                            )
                        }

                        // Soft in-app notice pill (zero Toasts!)
                        inAppNotice?.let { notice ->
                            Surface(
                                shape = RoundedCornerShape(50),
                                color = MaterialTheme.colorScheme.inverseSurface,
                                modifier = Modifier
                                    .align(Alignment.TopCenter)
                                    .padding(top = 48.dp)
                                    .clickable { inAppNotice = null }
                            ) {
                                Text(
                                    notice,
                                    color = MaterialTheme.colorScheme.inverseOnSurface,
                                    style = MaterialTheme.typography.labelMedium,
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                                )
                            }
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
            errorMessageFlow.value = "No document URI supplied to ReaderActivity."
            loadingFlow.value = false
            return
        }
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
        lifecycleScope.launch {
            try {
                // Release previous viewer deterministically before switching
                activeHostFlow.value?.release()
                activeHostFlow.value = null

                val format = withContext(Dispatchers.IO) {
                    com.example.model.FormatSniffer.sniff(contentResolver, uri, explicitMime)
                } ?: throw ReaderException.UnsupportedFormat("Unsupported or unrecognized file format.")

                val dbBook = withContext(Dispatchers.IO) {
                    if (bookId != null) app.database.bookDao().getBookById(bookId)
                    else app.libraryScanner.importSingleBook(uri, takePermission = false)
                }
                currentBookFlow.value = dbBook

                val savedLocator = dbBook?.nativeLocatorJson?.let {
                    runCatching { json.decodeFromString<Locator>(it) }.getOrNull()
                }

                val host: ActiveViewerHost = when (format.category) {
                    ViewerCategory.COMIC -> ComicViewerHost(this@ReaderActivity, format, app.settingsRepository)
                    ViewerCategory.REFLOWABLE -> ReflowableViewerHost(this@ReaderActivity, format, app.settingsRepository)
                    ViewerCategory.FXL -> FxlViewerHost(this@ReaderActivity, format, app.settingsRepository)
                    ViewerCategory.AUDIO -> AudioViewerHost(this@ReaderActivity, format, app.settingsRepository)
                }

                withContext(Dispatchers.IO) {
                    host.open(uri, savedLocator)
                }
                if (host is AudioViewerHost) {
                    ensurePostNotificationsRequested()
                }
                activeHostFlow.value = host
                loadingFlow.value = false
            } catch (e: Throwable) {
                errorMessageFlow.value = e.message ?: getString(com.example.R.string.error_corrupt_file)
                loadingFlow.value = false
            }
        }
    }

    private fun triggerPdfReflow() {
        val currentHost = activeHostFlow.value as? FxlViewerHost ?: return
        if (currentHost.format != BookFormat.PDF) return
        val pdfUri = currentBookFlow.value?.uriString?.let { Uri.parse(it) } ?: intent.data ?: return

        originalPdfUri = pdfUri
        loadingFlow.value = true
        lifecycleScope.launch {
            try {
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
                currentHost.release()
                val rflHost = ReflowableViewerHost(this@ReaderActivity, BookFormat.EPUB, app.settingsRepository)
                withContext(Dispatchers.IO) { rflHost.open(Uri.fromFile(tempEpub), null) }
                activeHostFlow.value = rflHost
                loadingFlow.value = false
            } catch (e: Throwable) {
                errorMessageFlow.value = "PDF Reflow failed safely: ${e.message}"
                loadingFlow.value = false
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

    private fun buildQuickStats(host: ActiveViewerHost, book: BookEntity?): List<QuickStat> {
        val loc = host.currentLocator()
        val meta = host.metadataFlow.value
        val pct = "${(host.progressFraction() * 100).roundToInt()}%"
        val pages = "${loc.pageIndex + 1}/${meta.totalPages.coerceAtLeast(1)}"
        val ch = "${loc.chapterIndex + 1}/${meta.totalChapters.coerceAtLeast(1)}"
        val timeMin = "${(book?.readingTimeMs ?: 0L) / 60_000}m"
        val fmt = meta.format.displayLabel
        val size = "${((book?.fileSizeBytes ?: 0L) / 1024).coerceAtLeast(1)}KB"
        return listOf(
            QuickStat("Done", pct),
            QuickStat("Page", pages),
            QuickStat("Chap", ch),
            QuickStat("Time", timeMin),
            QuickStat("Fmt", fmt),
            QuickStat("Size", size)
        )
    }

    private fun persistPosition(host: ActiveViewerHost) {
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
                val stats = host.chapterMeasurer.measurements.value.map { m ->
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
        activeHostFlow.value?.let { persistPosition(it) }
    }

    override fun onDestroy() {
        activeHostFlow.value?.let { host ->
            persistPosition(host)
            val bId = currentBookFlow.value?.id
            if (bId != null && pagesTurnedInSession > 0) {
                lifecycleScope.launch(Dispatchers.IO) {
                    app.database.companionDao().insertReadingSession(
                        ReadingSessionEntity(
                            bookId = bId,
                            startedAt = sessionStartMs,
                            durationMs = 1000L,
                            pagesTurned = pagesTurnedInSession
                        )
                    )
                }
            }
            host.release()
        }
        reflowTempEpubFile?.let { tmp ->
            if (!isChangingConfigurations) tmp.delete()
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
            .background(androidx.compose.ui.graphics.Color.Black.copy(alpha = 0.55f))
            .clickable { onDismiss() },
        contentAlignment = Alignment.Center
    ) {
        Card(
            modifier = Modifier
                .padding(24.dp)
                .widthIn(max = 460.dp)
                .fillMaxWidth()
                .clickable(enabled = false) {},
            shape = RoundedCornerShape(20.dp)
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
            shape = RoundedCornerShape(20.dp)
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
                    Text("Return to Library")
                }
            }
        }
    }
}
