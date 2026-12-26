package krazy.books.reader.ui.library

import android.Manifest
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.automirrored.filled.ViewList
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Book
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.LibraryAdd
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.MenuBook
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.ViewColumn
import androidx.compose.material.icons.filled.Workspaces
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.lifecycleScope
import krazy.books.reader.KrazyApplication
import krazy.books.reader.R
import krazy.books.reader.data.db.BookEntity
import krazy.books.reader.data.db.resolvedSeriesNumber
import krazy.books.reader.engine.reflowable.ContrastAndTexture
import krazy.books.reader.model.BookFormat
import krazy.books.reader.model.LibraryBgMode
import krazy.books.reader.model.LibraryGroupBy
import krazy.books.reader.model.LibrarySettings
import krazy.books.reader.model.LibrarySortBy
import krazy.books.reader.model.LibraryToolbarAction
import krazy.books.reader.model.LibraryToolbarMode
import krazy.books.reader.model.LibraryViewMode
import krazy.books.reader.services.crash.CrashLog
import krazy.books.reader.services.crash.CrashReporter
import krazy.books.reader.services.permissions.AppPermissions
import krazy.books.reader.services.security.SecurityManager
import krazy.books.reader.services.sync.CloudSyncManager
import krazy.books.reader.services.sync.OAuthBridge
import krazy.books.reader.ui.companion.CompanionOverlay
import krazy.books.reader.ui.companion.CompanionTab
import krazy.books.reader.ui.components.BookDescriptionText
import krazy.books.reader.ui.components.CoverImage
import krazy.books.reader.ui.components.CrashReportDialog
import krazy.books.reader.ui.components.KrazyOutlinedChip
import krazy.books.reader.ui.components.KrazyTooltipIconButton
import krazy.books.reader.ui.components.MetadataLinkText
import krazy.books.reader.ui.components.MetadataShelfField
import krazy.books.reader.ui.components.PermissionsRequestDialog
import krazy.books.reader.ui.components.SecurityLockOverlay
import krazy.books.reader.ui.components.SeriesAndNumberLink
import krazy.books.reader.ui.components.ShelfLinkQuery
import krazy.books.reader.ui.components.StorageWalkerFullScreen
import krazy.books.reader.ui.components.StorageWalkerMode
import krazy.books.reader.ui.reader.KmcBottomSheet
import krazy.books.reader.ui.reader.ReaderActivity
import krazy.books.reader.ui.theme.KrazyTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.withContext
import java.io.File

@OptIn(ExperimentalMaterial3Api::class)
class LibraryActivity : FragmentActivity() {

    private val viewModel: LibraryViewModel by viewModels()
    private lateinit var app: KrazyApplication

    private var pendingSdrBook: BookEntity? = null
    private var pendingSdrExportName: String? = null
    private var pendingSdrExportContent: String? = null

    private val pickBgImageLauncher = registerForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            runCatching {
                contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            viewModel.addCustomWallpaper(uri)
        }
    }

    override fun onResume() {
        super.onResume()
        CrashReporter.setProcessStateSummary(this, "library", null, "browsing")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        app = application as KrazyApplication
        applyShelfIntentExtras(intent)
        handleOAuthIntent(intent)

        setContent {
            val groupedBooks by viewModel.groupedBooks.collectAsState()
            val books by viewModel.displayedBooks.collectAsState()
            val totalMatchingCount by viewModel.totalMatchingCount.collectAsState()
            val hasMoreBatches by viewModel.hasMoreBatches.collectAsState()
            val allBooks by viewModel.allBooks.collectAsState()
            val missingBooks by viewModel.missingBooks.collectAsState()
            val formatCounts by viewModel.formatCounts.collectAsState()
            val shelves by viewModel.shelves.collectAsState()
            val watchedFolders by viewModel.watchedFolders.collectAsState()
            val allBookmarks by viewModel.allBookmarks.collectAsState()
            val recentSessions by viewModel.recentSessions.collectAsState()
            val libSettings by viewModel.librarySettings.collectAsState()
            val secSettings by viewModel.securitySettings.collectAsState()
            val toolbarSettings by viewModel.toolbarSettings.collectAsState()
            val readerTheme by viewModel.readerTheme.collectAsState()
            val readerPageBackground by viewModel.readerPageBackground.collectAsState()
            val rflSettings by viewModel.rflSettings.collectAsState()
            val audioSettings by viewModel.audioSettings.collectAsState()
            val extractedPalette by viewModel.extractedPalette.collectAsState()
            val searchQuery by viewModel.searchQuery.collectAsState()
            val activeShelfLink by viewModel.activeShelfLink.collectAsState()
            val activeStatusFilter by viewModel.activeStatusFilter.collectAsState()
            val shelfValueCounts by viewModel.shelfValueCounts.collectAsState()
            val activeCustomShelfId by viewModel.activeCustomShelfId.collectAsState()
            val activeGroupDrill by viewModel.activeGroupDrill.collectAsState()
            val showMissingPopup by viewModel.showMissingFilesPopup.collectAsState()
            val isScanning by viewModel.isScanning.collectAsState()
            val statusMessage by viewModel.statusMessage.collectAsState()

            LaunchedEffect(statusMessage) {
                if (statusMessage != null) {
                    delay(5000)
                    viewModel.clearStatus()
                }
            }

            var pendingCrashLogs by remember { mutableStateOf<List<CrashLog>?>(null) }
            LaunchedEffect(Unit) {
                val crashLogs = withContext(Dispatchers.IO) {
                    CrashReporter.loadPendingCrashLogs(this@LibraryActivity)
                }
                if (!crashLogs.isNullOrEmpty()) {
                    pendingCrashLogs = crashLogs
                }
            }

            var unlocked by remember { mutableStateOf(!secSettings.passwordEnabled || app.isSessionUnlocked) }
            LaunchedEffect(secSettings.passwordEnabled) {
                if (!secSettings.passwordEnabled) unlocked = true
            }

            var showShelfMenu by remember { mutableStateOf(false) }
            var contextMenuBook by remember { mutableStateOf<BookEntity?>(null) }
            var infoBookId by remember { mutableStateOf<Long?>(null) }
            var addToShelfBook by remember { mutableStateOf<BookEntity?>(null) }
            var deleteConfirmBook by remember { mutableStateOf<BookEntity?>(null) }
            val addToShelfShelfIds by remember(addToShelfBook?.id) {
                addToShelfBook?.let { viewModel.observeShelfIdsForBook(it.id) } ?: flowOf(emptyList<Long>())
            }.collectAsState(initial = emptyList())
            var batchEditRequest by remember { mutableStateOf<ShelfBatchEditRequest?>(null) }
            var showFoldersPanel by remember { mutableStateOf(false) }
            var showSyncPanel by remember {
                mutableStateOf(intent.getStringExtra(EXTRA_BROWSER_URL) != null)
            }
            var showThemePanel by remember { mutableStateOf(false) }
            var showCompanion by remember { mutableStateOf(false) }
            var showKmcSheet by remember { mutableStateOf(false) }
            var showDictionaryDialog by remember { mutableStateOf(false) }
            var showFabQuickMenu by remember { mutableStateOf(false) }
            var walkerRequest by remember { mutableStateOf<StorageWalkerMode?>(null) }
            var walkerPurpose by remember { mutableStateOf("") } // "book", "folder", "kmc", "fonts", "sdr_import", "sdr_export"
            var editingBook by remember { mutableStateOf<BookEntity?>(null) }
            var showArrangeSortMenu by remember { mutableStateOf(false) }
            var arrangeEditLevel by remember { mutableIntStateOf(1) } // 1 = Parent, 2 = Child

            val lifecycleOwner = LocalLifecycleOwner.current
            var hasAllFilesAccess by remember { mutableStateOf(AppPermissions.hasAllFilesAccess(this@LibraryActivity)) }
            var hasPostNotifications by remember { mutableStateOf(AppPermissions.hasPostNotificationsPermission(this@LibraryActivity)) }
            var showPermissionsDialog by remember { mutableStateOf(false) }
            var requestedRuntimeOnLaunch by remember { mutableStateOf(false) }
            var notifPromptAttempts by remember { mutableIntStateOf(0) }

            val refreshPermissionsState = {
                hasAllFilesAccess = AppPermissions.hasAllFilesAccess(this@LibraryActivity)
                hasPostNotifications = AppPermissions.hasPostNotificationsPermission(this@LibraryActivity)
                if (hasAllFilesAccess && hasPostNotifications) {
                    showPermissionsDialog = false
                }
            }

            val runtimePermissionsLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.RequestMultiplePermissions()
            ) {
                refreshPermissionsState()
                if (!hasAllFilesAccess || !hasPostNotifications) {
                    showPermissionsDialog = true
                }
            }

            val permissionSettingsLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.StartActivityForResult()
            ) {
                refreshPermissionsState()
            }

            DisposableEffect(lifecycleOwner) {
                val observer = LifecycleEventObserver { _, event ->
                    if (event == Lifecycle.Event.ON_RESUME) {
                        refreshPermissionsState()
                    }
                }
                lifecycleOwner.lifecycle.addObserver(observer)
                onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
            }

            LaunchedEffect(unlocked) {
                if (unlocked && !requestedRuntimeOnLaunch) {
                    requestedRuntimeOnLaunch = true
                    val needed = AppPermissions.runtimePermissionsNeeded(this@LibraryActivity)
                    if (needed.isNotEmpty()) {
                        notifPromptAttempts++
                        runtimePermissionsLauncher.launch(needed)
                    } else if (!AppPermissions.hasAllRequiredPermissions(this@LibraryActivity)) {
                        showPermissionsDialog = true
                    }
                }
            }

            BackHandler(
                enabled = showPermissionsDialog ||
                    walkerRequest != null ||
                    showKmcSheet ||
                    showFabQuickMenu ||
                    showCompanion ||
                    showFoldersPanel ||
                    showSyncPanel ||
                    showThemePanel ||
                    editingBook != null ||
                    batchEditRequest != null ||
                    contextMenuBook != null ||
                    infoBookId != null ||
                    addToShelfBook != null ||
                    deleteConfirmBook != null ||
                    showShelfMenu ||
                    activeGroupDrill != null ||
                    activeCustomShelfId != null ||
                    activeStatusFilter != null ||
                    activeShelfLink != null
            ) {
                when {
                    showPermissionsDialog -> showPermissionsDialog = false
                    walkerRequest != null -> walkerRequest = null
                    showKmcSheet -> showKmcSheet = false
                    showFabQuickMenu -> showFabQuickMenu = false
                    batchEditRequest != null -> batchEditRequest = null
                    contextMenuBook != null -> contextMenuBook = null
                    infoBookId != null -> infoBookId = null
                    addToShelfBook != null -> addToShelfBook = null
                    deleteConfirmBook != null -> deleteConfirmBook = null
                    showShelfMenu -> showShelfMenu = false
                    editingBook != null -> editingBook = null
                    showCompanion -> showCompanion = false
                    showFoldersPanel -> showFoldersPanel = false
                    showSyncPanel -> showSyncPanel = false
                    showThemePanel -> showThemePanel = false
                    activeGroupDrill != null -> viewModel.clearGroupDrill()
                    activeCustomShelfId != null -> viewModel.selectCustomShelf(null)
                    activeStatusFilter != null -> viewModel.selectStatusShelf(null)
                    activeShelfLink != null -> viewModel.openShelfLink(null)
                }
            }

            KrazyTheme(
                toolbarSettings = toolbarSettings,
                librarySettings = libSettings,
                extractedPalette = extractedPalette
            ) {
                if (!unlocked && secSettings.passwordEnabled) {
                    SecurityLockOverlay(
                        securitySettings = secSettings,
                        canUseBiometric = SecurityManager.canAuthenticateBiometric(this@LibraryActivity),
                        onRequestBiometric = {
                            SecurityManager.showBiometricPrompt(
                                activity = this@LibraryActivity,
                                title = getString(R.string.security_unlock_title),
                                subtitle = "Authenticate to access your Krazy Reader books",
                                onSuccess = {
                                    app.isSessionUnlocked = true
                                    unlocked = true
                                },
                                onError = {}
                            )
                        },
                        onUnlocked = {
                            app.isSessionUnlocked = true
                            unlocked = true
                        }
                    )
                } else {
                    val bgColor = when (libSettings.bgMode) {
                        LibraryBgMode.CUSTOM_COLOR -> Color(libSettings.bgColorHex)
                        else -> MaterialTheme.colorScheme.background
                    }

                    val wallpaperBmp by produceState<Bitmap?>(
                        initialValue = null,
                        libSettings.bgMode,
                        libSettings.selectedWallpaperPreset,
                        libSettings.bgImageUri
                    ) {
                        value = withContext(Dispatchers.IO) {
                            ContrastAndTexture.resolveWallpaperBitmap(this@LibraryActivity, libSettings)
                        }
                    }

                    Box(modifier = Modifier.fillMaxSize().background(bgColor)) {
                        val activeBmp = wallpaperBmp
                        if ((libSettings.bgMode == LibraryBgMode.IMAGE_DIRECT || libSettings.bgMode == LibraryBgMode.IMAGE_ADAPTIVE) &&
                            activeBmp != null && !activeBmp.isRecycled
                        ) {
                            Image(
                                bitmap = activeBmp.asImageBitmap(),
                                contentDescription = null,
                                contentScale = ContentScale.FillBounds,
                                alpha = if (libSettings.bgMode == LibraryBgMode.IMAGE_ADAPTIVE) 0.22f else 1f,
                                modifier = Modifier.fillMaxSize()
                            )
                        }

                        Scaffold(
                            containerColor = Color.Transparent,
                            floatingActionButton = {
                                FloatingActionButton(
                                    onClick = { showFabQuickMenu = !showFabQuickMenu },
                                    containerColor = MaterialTheme.colorScheme.primary,
                                    contentColor = MaterialTheme.colorScheme.onPrimary,
                                    modifier = Modifier.testTag("import_book_fab")
                                ) {
                                    Icon(
                                        if (showFabQuickMenu) Icons.Default.Close else Icons.Default.Add,
                                        contentDescription = getString(R.string.import_book)
                                    )
                                }
                            },
                            bottomBar = {
                                LibraryConfigurableBottomBar(
                                    libSettings = libSettings,
                                    showBooksActive = showShelfMenu,
                                    showFoldersActive = showFoldersPanel,
                                    showSyncActive = showSyncPanel,
                                    showCompanionActive = showCompanion,
                                    showThemeActive = showThemePanel,
                                    onSelectAction = { action ->
                                        when (action) {
                                            LibraryToolbarAction.BOOKS -> showShelfMenu = !showShelfMenu
                                            LibraryToolbarAction.FOLDERS -> showFoldersPanel = true
                                            LibraryToolbarAction.SYNC -> showSyncPanel = true
                                            LibraryToolbarAction.COMPANION -> showCompanion = true
                                            LibraryToolbarAction.THEME -> showThemePanel = true
                                        }
                                    }
                                )
                            }
                        ) { innerPadding ->
                            Column(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(innerPadding)
                            ) {
                                // Clean top bar: Books header + KMC + View Mode + single top-right Arrange & Sort dropdown
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 16.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "Krazy Library",
                                        style = MaterialTheme.typography.headlineMedium,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                    if (activeShelfLink != null || activeStatusFilter != null || activeGroupDrill != null || activeCustomShelfId != null) {
                                        KrazyTooltipIconButton(
                                            tooltip = "Clear active filter",
                                            onClick = { viewModel.selectAllBooks() },
                                            modifier = Modifier.testTag("clear_books_filter_button")
                                        ) {
                                            Icon(Icons.Default.Close, contentDescription = "Clear filter")
                                        }
                                    }
                                    KrazyTooltipIconButton(
                                        tooltip = "Open KMC Audio Player",
                                        onClick = { showKmcSheet = true },
                                        modifier = Modifier.testTag("library_kmc_button")
                                    ) {
                                        Icon(Icons.Default.LibraryMusic, contentDescription = "Open KMC Media Player")
                                    }
                                    KrazyTooltipIconButton(
                                        tooltip = "Manage dictionaries",
                                        onClick = { showDictionaryDialog = true },
                                        modifier = Modifier.testTag("library_dictionary_button")
                                    ) {
                                        Icon(Icons.Default.MenuBook, contentDescription = "Manage dictionaries")
                                    }
                                    KrazyTooltipIconButton(
                                        tooltip = "Switch view layout",
                                        onClick = {
                                            val next = when (libSettings.viewMode) {
                                                LibraryViewMode.GRID -> LibraryViewMode.COLUMNED
                                                LibraryViewMode.COLUMNED -> LibraryViewMode.LIST
                                                LibraryViewMode.LIST -> LibraryViewMode.GRID
                                            }
                                            viewModel.updateViewMode(next)
                                        },
                                        modifier = Modifier.testTag("view_mode_switcher")
                                    ) {
                                        Icon(
                                            when (libSettings.viewMode) {
                                                LibraryViewMode.GRID -> Icons.Default.GridView
                                                LibraryViewMode.COLUMNED -> Icons.Default.ViewColumn
                                                LibraryViewMode.LIST -> Icons.AutoMirrored.Filled.ViewList
                                            },
                                            contentDescription = "Switch Books View"
                                        )
                                    }

                                    // Single top-right Arrangement (Parent 1 / Child 2) + Sort + ASC/DESC dropdown
                                    Box {
                                        KrazyTooltipIconButton(
                                            tooltip = "Group arrangement & sort",
                                            onClick = { showArrangeSortMenu = true },
                                            modifier = Modifier.testTag("sort_arrangement_button")
                                        ) {
                                            Icon(Icons.AutoMirrored.Filled.Sort, contentDescription = "Arrange & Sort")
                                        }
                                        DropdownMenu(
                                            expanded = showArrangeSortMenu,
                                            onDismissRequest = { showArrangeSortMenu = false },
                                            modifier = Modifier.widthIn(min = 316.dp, max = 368.dp)
                                        ) {
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .padding(horizontal = 12.dp, vertical = 4.dp),
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Text(
                                                    "Arrange & Sort",
                                                    style = MaterialTheme.typography.titleSmall,
                                                    fontWeight = FontWeight.Bold,
                                                    modifier = Modifier.weight(1f)
                                                )
                                                IconButton(
                                                    onClick = { viewModel.updateSort(libSettings.sortBy, true) },
                                                    modifier = Modifier.size(36.dp).testTag("sort_asc_button")
                                                ) {
                                                    Icon(
                                                        Icons.Default.ArrowUpward,
                                                        contentDescription = "Sort Ascending",
                                                        tint = if (libSettings.sortAscending) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                                        modifier = Modifier.size(18.dp)
                                                    )
                                                }
                                                IconButton(
                                                    onClick = { viewModel.updateSort(libSettings.sortBy, false) },
                                                    modifier = Modifier.size(36.dp).testTag("sort_desc_button")
                                                ) {
                                                    Icon(
                                                        Icons.Default.ArrowDownward,
                                                        contentDescription = "Sort Descending",
                                                        tint = if (!libSettings.sortAscending) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                                        modifier = Modifier.size(18.dp)
                                                    )
                                                }
                                            }
                                            HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .height(IntrinsicSize.Min)
                                                    .padding(horizontal = 8.dp, vertical = 4.dp)
                                            ) {
                                                // Left Column: Parent (1) & Child (2) Group Switchers
                                                Column(
                                                    modifier = Modifier
                                                        .weight(1f)
                                                        .padding(end = 6.dp),
                                                    verticalArrangement = Arrangement.spacedBy(2.dp)
                                                ) {
                                                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                                        Surface(
                                                            shape = RoundedCornerShape(6.dp),
                                                            color = Color.Transparent,
                                                            border = BorderStroke(
                                                                if (arrangeEditLevel == 1) 2.dp else 1.dp,
                                                                if (arrangeEditLevel == 1) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
                                                            ),
                                                            modifier = Modifier
                                                                .weight(1f)
                                                                .clickable { arrangeEditLevel = 1 }
                                                                .testTag("group1_switcher")
                                                        ) {
                                                            Text(
                                                                "1:${libSettings.group1.label}",
                                                                style = MaterialTheme.typography.labelSmall,
                                                                fontWeight = if (arrangeEditLevel == 1) FontWeight.Bold else FontWeight.Medium,
                                                                maxLines = 1,
                                                                overflow = TextOverflow.Ellipsis,
                                                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 5.dp)
                                                            )
                                                        }
                                                        Surface(
                                                            shape = RoundedCornerShape(6.dp),
                                                            color = Color.Transparent,
                                                            border = BorderStroke(
                                                                if (arrangeEditLevel == 2) 2.dp else 1.dp,
                                                                if (arrangeEditLevel == 2) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
                                                            ),
                                                            modifier = Modifier
                                                                .weight(1f)
                                                                .clickable { arrangeEditLevel = 2 }
                                                                .testTag("group2_switcher")
                                                        ) {
                                                            Text(
                                                                "2:${libSettings.group2.label}",
                                                                style = MaterialTheme.typography.labelSmall,
                                                                fontWeight = if (arrangeEditLevel == 2) FontWeight.Bold else FontWeight.Medium,
                                                                maxLines = 1,
                                                                overflow = TextOverflow.Ellipsis,
                                                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 5.dp)
                                                            )
                                                        }
                                                    }
                                                    Spacer(Modifier.height(4.dp))
                                                    val activeGroup = if (arrangeEditLevel == 1) libSettings.group1 else libSettings.group2
                                                    LibraryGroupBy.entries.forEach { g ->
                                                        val selected = g == activeGroup
                                                        Row(
                                                            modifier = Modifier
                                                                .fillMaxWidth()
                                                                .clickable {
                                                                    if (arrangeEditLevel == 1) viewModel.setGroup1(g) else viewModel.setGroup2(g)
                                                                }
                                                                .padding(horizontal = 6.dp, vertical = 6.dp),
                                                            verticalAlignment = Alignment.CenterVertically
                                                        ) {
                                                            Text(
                                                                g.label,
                                                                style = MaterialTheme.typography.bodySmall,
                                                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                                                                color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                                                modifier = Modifier.weight(1f)
                                                            )
                                                            if (selected) {
                                                                Icon(
                                                                    Icons.Default.Check,
                                                                    contentDescription = null,
                                                                    tint = MaterialTheme.colorScheme.primary,
                                                                    modifier = Modifier.size(14.dp)
                                                                )
                                                            }
                                                        }
                                                    }
                                                }

                                                VerticalDivider(modifier = Modifier.fillMaxHeight())

                                                // Right Column: Sort Attribute
                                                Column(
                                                    modifier = Modifier
                                                        .weight(1f)
                                                        .padding(start = 6.dp),
                                                    verticalArrangement = Arrangement.spacedBy(2.dp)
                                                ) {
                                                    Text(
                                                        "Sort By",
                                                        style = MaterialTheme.typography.labelSmall,
                                                        fontWeight = FontWeight.Bold,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp)
                                                    )
                                                    LibrarySortBy.entries.forEach { sort ->
                                                        val selected = sort == libSettings.sortBy
                                                        Row(
                                                            modifier = Modifier
                                                                .fillMaxWidth()
                                                                .clickable {
                                                                    viewModel.updateSort(sort, libSettings.sortAscending)
                                                                    showArrangeSortMenu = false
                                                                }
                                                                .padding(horizontal = 6.dp, vertical = 5.dp)
                                                                .testTag("sort_option_${sort.name.lowercase()}"),
                                                            verticalAlignment = Alignment.CenterVertically
                                                        ) {
                                                            Text(
                                                                sort.name.replace('_', ' '),
                                                                style = MaterialTheme.typography.bodySmall,
                                                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                                                                color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                                                maxLines = 1,
                                                                overflow = TextOverflow.Ellipsis,
                                                                modifier = Modifier.weight(1f)
                                                            )
                                                            if (selected) {
                                                                Icon(
                                                                    Icons.Default.Check,
                                                                    contentDescription = null,
                                                                    tint = MaterialTheme.colorScheme.primary,
                                                                    modifier = Modifier.size(14.dp)
                                                                )
                                                            }
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }

                                // Debounced Search (250ms) with dynamic visible book count inside trailing slot
                                OutlinedTextField(
                                    value = searchQuery,
                                    onValueChange = viewModel::setSearchQuery,
                                    placeholder = { Text("Search...") },
                                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                                    trailingIcon = {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            modifier = Modifier.padding(end = 6.dp)
                                        ) {
                                            Text(
                                                text = "$totalMatchingCount",
                                                style = MaterialTheme.typography.labelMedium,
                                                fontWeight = FontWeight.Bold,
                                                color = MaterialTheme.colorScheme.primary,
                                                modifier = Modifier
                                                    .padding(horizontal = 6.dp)
                                                    .testTag("visible_book_count_badge")
                                            )
                                            if (searchQuery.isNotBlank()) {
                                                IconButton(
                                                    onClick = { viewModel.setSearchQuery("") },
                                                    modifier = Modifier.size(32.dp)
                                                ) {
                                                    Icon(Icons.Default.Close, contentDescription = "Clear search", modifier = Modifier.size(16.dp))
                                                }
                                            }
                                        }
                                    },
                                    singleLine = true,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 16.dp)
                                        .testTag("library_search_input")
                                )

                                Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                                    Column(modifier = Modifier.fillMaxSize()) {
                                val currentShelfLabel = when {
                                    activeShelfLink != null -> "${activeShelfLink!!.field.label}: ${activeShelfLink!!.value}"
                                    activeStatusFilter != null -> activeStatusFilter!!.label
                                    activeCustomShelfId != null -> shelves.firstOrNull { it.id == activeCustomShelfId }?.name ?: "Collection"
                                    else -> "All Books"
                                }
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = Color.Transparent,
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 16.dp, vertical = 4.dp)
                                        .clickable { showShelfMenu = true }
                                        .testTag("shelf_dropdown_button")
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(
                                            Icons.Default.Workspaces,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(18.dp)
                                        )
                                        Spacer(Modifier.width(8.dp))
                                        Text(
                                            text = "Shelf: $currentShelfLabel",
                                            style = MaterialTheme.typography.labelLarge,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f)
                                        )
                                        Icon(
                                            Icons.Default.ExpandMore,
                                            contentDescription = "Open shelves",
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }

                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .horizontalScroll(rememberScrollState())
                                        .padding(horizontal = 16.dp, vertical = 6.dp),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    KrazyOutlinedChip(
                                        label = "All",
                                        selected = libSettings.filterFormat == "ALL",
                                        onClick = { viewModel.updateFormatFilter("ALL") }
                                    )
                                    formatCounts.forEach { tuple ->
                                        KrazyOutlinedChip(
                                            label = "${tuple.format}: ${tuple.count}",
                                            selected = libSettings.filterFormat == tuple.format,
                                            onClick = { viewModel.updateFormatFilter(tuple.format) }
                                        )
                                    }
                                }

                                // First-run /0/Krazy Reader setup prompt
                                if (!libSettings.krazyDirPromptHandled && watchedFolders.isEmpty()) {
                                    Surface(
                                        shape = RoundedCornerShape(12.dp),
                                        color = Color.Transparent,
                                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 16.dp, vertical = 4.dp)
                                            .testTag("krazy_dir_setup_banner")
                                    ) {
                                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                            Text(
                                                "Set up default /0/Krazy Reader folder?",
                                                style = MaterialTheme.typography.titleSmall,
                                                fontWeight = FontWeight.SemiBold
                                            )
                                            Text(
                                                "Create & mount /0/Krazy Reader for downloaded books and auto-indexing.",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                Button(onClick = { viewModel.ensureKrazyReaderFolderAndScan() }) {
                                                    Text("Create & Scan")
                                                }
                                                OutlinedButton(onClick = { viewModel.markKrazyDirPromptHandled() }) {
                                                    Text("Later")
                                                }
                                            }
                                        }
                                    }
                                }

                                if (!hasAllFilesAccess || !hasPostNotifications) {
                                    Surface(
                                        shape = RoundedCornerShape(10.dp),
                                        color = Color.Transparent,
                                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 16.dp, vertical = 4.dp)
                                            .testTag("library_permissions_banner")
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            Icon(
                                                Icons.Default.Security,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.primary,
                                                modifier = Modifier.size(18.dp)
                                            )
                                            val missingSummary = buildList {
                                                if (!hasAllFilesAccess) add("All Files Access")
                                                if (!hasPostNotifications) add("Notifications")
                                            }.joinToString(" & ")
                                            Text(
                                                text = "$missingSummary permission needed",
                                                style = MaterialTheme.typography.labelMedium,
                                                modifier = Modifier.weight(1f)
                                            )
                                            TextButton(
                                                onClick = { showPermissionsDialog = true },
                                                modifier = Modifier.testTag("open_permissions_dialog_button")
                                            ) {
                                                Text("Grant")
                                            }
                                        }
                                    }
                                }

                                // Books Collection with PullToRefreshBox & 128-batch loading
                                PullToRefreshBox(
                                    isRefreshing = isScanning,
                                    onRefresh = { viewModel.scanAllFolders() },
                                    modifier = Modifier.weight(1f).fillMaxWidth()
                                ) {
                                    if (books.isEmpty()) {
                                        EmptyLibraryState(
                                            onImportBook = {
                                                walkerPurpose = "book"
                                                walkerRequest = StorageWalkerMode.PICK_BOOK
                                            },
                                            onWatchFolder = {
                                                walkerPurpose = "folder"
                                                walkerRequest = StorageWalkerMode.PICK_FOLDER
                                            }
                                        )
                                    } else {
                                        LibraryBooksCollection(
                                            groupedBooks = groupedBooks,
                                            flatBooksCount = books.size,
                                            hasMoreBatches = hasMoreBatches,
                                            viewMode = libSettings.viewMode,
                                            gridColumns = libSettings.gridColumns,
                                            listCoverWidthFraction = libSettings.listCoverWidthFraction(),
                                            savedScrollPercentage = libSettings.scrollPercentage,
                                            onScrollPercentageChanged = viewModel::saveScrollPercentage,
                                            onLoadMoreBatch = viewModel::loadMoreBatch,
                                            onToggleGroupDrill = viewModel::toggleGroupDrill,
                                            onOpenBook = { book -> launchReaderForBook(book) },
                                            onLongPressBook = { book -> contextMenuBook = book },
                                            onOpenShelf = { link -> viewModel.openShelfLink(link) }
                                        )
                                    }
                                }
                                    }
                                    if (showShelfMenu) {
                                        ShelfMenuSheet(
                                            activeShelfLink = activeShelfLink,
                                            activeStatus = activeStatusFilter,
                                            activeCustomShelfId = activeCustomShelfId,
                                            shelves = shelves,
                                            counts = shelfValueCounts,
                                            onSelectAll = {
                                                viewModel.selectAllBooks()
                                                showShelfMenu = false
                                            },
                                            onSelectStatus = { status ->
                                                viewModel.selectStatusShelf(status)
                                                showShelfMenu = false
                                            },
                                            onSelectShelfLink = { link ->
                                                viewModel.openShelfLink(link)
                                                showShelfMenu = false
                                            },
                                            onSelectCustomShelf = { shelfId ->
                                                viewModel.selectCustomShelf(shelfId)
                                                showShelfMenu = false
                                            },
                                            onCreateShelf = { name -> viewModel.createShelf(name) },
                                            onBatchEdit = { request ->
                                                showShelfMenu = false
                                                batchEditRequest = request
                                            },
                                            onDismiss = { showShelfMenu = false },
                                            modifier = Modifier.fillMaxSize()
                                        )
                                    }
                                }
                            }
                        }

                        // Status banner
                        statusMessage?.let { msg ->
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = MaterialTheme.colorScheme.surface,
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary),
                                modifier = Modifier
                                    .align(Alignment.TopCenter)
                                    .statusBarsPadding()
                                    .padding(top = 12.dp)
                                    .clickable { viewModel.clearStatus() }
                            ) {
                                Text(
                                    msg,
                                    color = MaterialTheme.colorScheme.primary,
                                    style = MaterialTheme.typography.labelMedium,
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                                )
                            }
                        }

                        // Bottom-corner Add Item Quick View: mounted folder names + bin icon + single book & mount folder
                        if (showFabQuickMenu) {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(Color.Black.copy(alpha = 0.35f))
                                    .clickable { showFabQuickMenu = false },
                                contentAlignment = Alignment.BottomEnd
                            ) {
                                Card(
                                    modifier = Modifier
                                        .navigationBarsPadding()
                                        .padding(end = 16.dp, bottom = 148.dp, start = 24.dp)
                                        .widthIn(max = 340.dp)
                                        .fillMaxWidth()
                                        .clickable(enabled = false) {}
                                        .testTag("fab_quick_view_menu"),
                                    shape = RoundedCornerShape(16.dp),
                                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                                ) {
                                    Column(
                                        modifier = Modifier.padding(14.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Text(
                                            "Mounted Folders (${watchedFolders.size})",
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                        if (watchedFolders.isEmpty()) {
                                            Text(
                                                "No mounted folders yet",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        } else {
                                            watchedFolders.take(5).forEach { folder ->
                                                Surface(
                                                    shape = RoundedCornerShape(8.dp),
                                                    color = Color.Transparent,
                                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                                                    modifier = Modifier.fillMaxWidth()
                                                ) {
                                                    Row(
                                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                                        verticalAlignment = Alignment.CenterVertically
                                                    ) {
                                                        Icon(
                                                            Icons.Default.FolderOpen,
                                                            contentDescription = null,
                                                            modifier = Modifier.size(18.dp),
                                                            tint = MaterialTheme.colorScheme.primary
                                                        )
                                                        Spacer(Modifier.width(8.dp))
                                                        Column(modifier = Modifier.weight(1f)) {
                                                            Text(
                                                                folder.displayName,
                                                                style = MaterialTheme.typography.bodyMedium,
                                                                maxLines = 1,
                                                                overflow = TextOverflow.Ellipsis
                                                            )
                                                            Text(
                                                                "${folder.bookCount} books",
                                                                style = MaterialTheme.typography.labelSmall,
                                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                                            )
                                                        }
                                                        IconButton(
                                                            onClick = {
                                                                viewModel.removeWatchedFolder(folder.uriString, folder.displayName)
                                                            },
                                                            modifier = Modifier.testTag("quick_remove_folder_${folder.uriString.hashCode()}")
                                                        ) {
                                                            Icon(
                                                                Icons.Default.Delete,
                                                                contentDescription = "Remove ${folder.displayName}",
                                                                tint = MaterialTheme.colorScheme.error
                                                            )
                                                        }
                                                    }
                                                }
                                            }
                                        }

                                        HorizontalDivider()

                                        Button(
                                            onClick = {
                                                showFabQuickMenu = false
                                                walkerPurpose = "book"
                                                walkerRequest = StorageWalkerMode.PICK_BOOK
                                            },
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .testTag("quick_add_single_book")
                                        ) {
                                            Icon(Icons.Default.LibraryAdd, contentDescription = null, modifier = Modifier.size(18.dp))
                                            Spacer(Modifier.width(8.dp))
                                            Text("Add Single Book")
                                        }
                                        OutlinedButton(
                                            onClick = {
                                                showFabQuickMenu = false
                                                walkerPurpose = "folder"
                                                walkerRequest = StorageWalkerMode.PICK_FOLDER
                                            },
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .testTag("quick_mount_folder")
                                        ) {
                                            Icon(Icons.Default.CreateNewFolder, contentDescription = null, modifier = Modifier.size(18.dp))
                                            Spacer(Modifier.width(8.dp))
                                            Text("Mount Folder")
                                        }
                                    }
                                }
                            }
                        }

                        if (showMissingPopup && missingBooks.isNotEmpty()) {
                            MissingFilesLibraryPanel(
                                missingBooks = missingBooks,
                                onRescanParent = viewModel::rescanMissingParentFolders,
                                onScanAllDirectories = viewModel::scanAllFolders,
                                onIgnoreUnlisted = viewModel::ignoreMissingFiles,
                                onDismiss = viewModel::dismissMissingPopup
                            )
                        }

                        if (showFoldersPanel) {
                            FolderWatcherFullScreenView(
                                watchedFolders = watchedFolders,
                                kmcFolders = libSettings.kmcFolders,
                                rflSettings = rflSettings,
                                formatCounts = formatCounts,
                                isScanning = isScanning,
                                onAddBookFolder = {
                                    walkerPurpose = "folder"
                                    walkerRequest = StorageWalkerMode.PICK_FOLDER
                                },
                                onRemoveBookFolder = { folder ->
                                    viewModel.removeWatchedFolder(folder.uriString, folder.displayName)
                                },
                                onAddKmcFolder = {
                                    walkerPurpose = "kmc"
                                    walkerRequest = StorageWalkerMode.PICK_KMC_FOLDER
                                },
                                onRemoveKmcFolder = { path -> viewModel.removeKmcFolder(path) },
                                onPickFontsFolder = {
                                    walkerPurpose = "fonts"
                                    walkerRequest = StorageWalkerMode.PICK_FONT_FOLDER
                                },
                                onClearFontsFolder = { viewModel.setFontsFolder("") },
                                onScanAll = viewModel::scanAllFolders,
                                onDismiss = { showFoldersPanel = false }
                            )
                        }

                        // Full-Screen Sync & Book Browser View
                        if (showSyncPanel) {
                            SyncFullScreenView(
                                initialUrl = intent.getStringExtra(EXTRA_BROWSER_URL),
                                onBookDownloaded = { uri -> viewModel.importBookUri(uri) },
                                onSyncCloud = { p, ep, tok, apiKey -> viewModel.syncCloud(p, ep, tok, apiKey) },
                                onStreamUrl = { url -> viewModel.downloadRemoteBook(url) },
                                onDismiss = { showSyncPanel = false }
                            )
                        }

                        if (showThemePanel) {
                            LibraryThemePanel(
                                settings = libSettings,
                                toolbarSettings = toolbarSettings,
                                readerTheme = readerTheme,
                                onUpdateTheme = { m, hex -> viewModel.updateThemeSettings(m, hex) },
                                onApplyWallpaperPreset = viewModel::applyWallpaperPreset,
                                onApplyCustomWallpaper = viewModel::applyCustomWallpaper,
                                onRemoveCustomWallpaper = viewModel::removeCustomWallpaper,
                                onApplyTheme = viewModel::applyTheme,
                                onWallpaperMenuLeftChange = viewModel::setWallpaperMenuOnLeft,
                                onListCoverSizeChange = viewModel::setListCoverSizePoint,
                                onGridColumnsChange = viewModel::setGridColumns,
                                onToolbarModeChange = viewModel::setToolbarMode,
                                onMoveToolbarAction = viewModel::moveToolbarAction,
                                onPickBackgroundImage = {
                                    pickBgImageLauncher.launch(
                                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                    )
                                },
                                onDismiss = { showThemePanel = false }
                            )
                        }

                        editingBook?.let { target ->
                            MetadataEditorPanel(
                                book = target,
                                shelves = shelves,
                                onSaveBook = viewModel::updateBookMetadata,
                                onAssignShelf = viewModel::assignBookToShelf,
                                onExportKoReaderSdr = { b ->
                                    val bms = allBookmarks.filter { it.bookId == b.id }
                                    pendingSdrExportContent = CloudSyncManager.exportKoReaderLua(b, bms)
                                    pendingSdrExportName = "metadata.${b.format.lowercase()}.lua"
                                    walkerPurpose = "sdr_export"
                                    walkerRequest = StorageWalkerMode.PICK_EXPORT_FOLDER
                                },
                                onImportKoReaderSdr = { b ->
                                    pendingSdrBook = b
                                    walkerPurpose = "sdr_import"
                                    walkerRequest = StorageWalkerMode.PICK_ANY_FILE
                                },
                                onDismiss = { editingBook = null }
                            )
                        }

                        contextMenuBook?.let { book ->
                            BookContextMenu(
                                book = book,
                                onDismiss = { contextMenuBook = null },
                                onBookInfo = {
                                    contextMenuBook = null
                                    infoBookId = book.id
                                },
                                onEdit = {
                                    contextMenuBook = null
                                    editingBook = book
                                },
                                onStatusSelected = { status ->
                                    contextMenuBook = null
                                    viewModel.updateBookStatus(book.id, status)
                                },
                                onAddToShelf = {
                                    contextMenuBook = null
                                    addToShelfBook = book
                                },
                                onShare = {
                                    contextMenuBook = null
                                    shareBook(book)
                                },
                                onDelete = {
                                    contextMenuBook = null
                                    deleteConfirmBook = book
                                }
                            )
                        }

                        addToShelfBook?.let { book ->
                            AddToShelfDialog(
                                bookTitle = book.title,
                                shelves = shelves,
                                selectedShelfIds = addToShelfShelfIds.toSet(),
                                onToggleShelf = { shelfId, checked ->
                                    viewModel.setBookOnShelf(book.id, shelfId, checked)
                                },
                                onCreateShelf = { name ->
                                    viewModel.createShelfAndAssign(book.id, name)
                                },
                                onDone = { addToShelfBook = null },
                                onDismiss = { addToShelfBook = null }
                            )
                        }

                        deleteConfirmBook?.let { book ->
                            DeleteBookConfirmDialog(
                                bookTitle = book.title,
                                onConfirm = {
                                    deleteConfirmBook = null
                                    viewModel.deleteBook(book)
                                },
                                onDismiss = { deleteConfirmBook = null }
                            )
                        }

                        infoBookId?.let { id ->
                            val liveBook = allBooks.firstOrNull { it.id == id }
                            if (liveBook != null) {
                                BookInfoFullScreen(
                                    book = liveBook,
                                    onDismiss = { infoBookId = null },
                                    onOpenShelf = { link ->
                                        infoBookId = null
                                        viewModel.openShelfLink(link)
                                    },
                                    onStatusSelected = { status ->
                                        viewModel.updateBookStatus(id, status)
                                    },
                                    onEdit = {
                                        infoBookId = null
                                        editingBook = liveBook
                                    }
                                )
                            } else if (allBooks.isNotEmpty()) {
                                LaunchedEffect(id) { infoBookId = null }
                            }
                        }

                        batchEditRequest?.let { request ->
                            ShelfBatchEditDialog(
                                request = request,
                                onConfirm = { value ->
                                    viewModel.applyShelfBatchEdit(request, value)
                                    batchEditRequest = null
                                },
                                onDismiss = { batchEditRequest = null }
                            )
                        }

                        if (showCompanion) {
                            CompanionOverlay(
                                isInsideReader = false,
                                currentBook = null,
                                allBooks = allBooks,
                                bookmarks = allBookmarks,
                                chapterStats = emptyList(),
                                tocEntries = emptyList(),
                                extractedImageNames = emptyList(),
                                recentSessions = recentSessions,
                                dictionaryEngine = app.dictionaryEngine,
                                initialTab = CompanionTab.LIBRARY_STATS,
                                onNavigateToLocator = {},
                                onDeleteBookmark = viewModel::deleteCompanionBookmark,
                                onSaveMarkdownNoteWithMeta = { bId, exId, title, payload, hl ->
                                    viewModel.saveCompanionNote(bId, exId, title, payload, hl)
                                },
                                onImportNotionMarkdown = viewModel::importNotionNotes,
                                onOpenBook = { book ->
                                    showCompanion = false
                                    launchReaderForBook(book)
                                },
                                onOpenShelf = { link ->
                                    showCompanion = false
                                    viewModel.openShelfLink(link)
                                },
                                onLongPressDictResult = {},
                                onDismiss = { showCompanion = false }
                            )
                        }

                        if (showKmcSheet) {
                            KmcBottomSheet(
                                kmcFolders = libSettings.kmcFolders,
                                audioSettings = audioSettings,
                                onAddKmcFolder = {
                                    walkerPurpose = "kmc"
                                    walkerRequest = StorageWalkerMode.PICK_KMC_FOLDER
                                },
                                onRemoveKmcFolder = { path -> viewModel.removeKmcFolder(path) },
                                onDismiss = { showKmcSheet = false }
                            )
                        }

                        if (showDictionaryDialog) {
                            DictionaryManagementDialog(
                                app = app,
                                onDismiss = { showDictionaryDialog = false },
                                onAddMore = {
                                    showDictionaryDialog = false
                                    walkerPurpose = "dictionary"
                                    walkerRequest = StorageWalkerMode.PICK_ANY_FILE
                                }
                            )
                        }

                        // Full-screen Custom Storage File & Folder Walker
                        walkerRequest?.let { mode ->
                            val title = when (walkerPurpose) {
                                "folder" -> "Mount Book Folder"
                                "kmc" -> "Mount KMC Media Folder"
                                "fonts" -> "Select Custom Fonts Folder"
                                "sdr_import" -> "Import KOReader .sdr"
                                "sdr_export" -> "Export .sdr to Folder"
                                else -> "Open Book File"
                            }
                            StorageWalkerFullScreen(
                                mode = mode,
                                title = title,
                                onFilePicked = { uri ->
                                    when (walkerPurpose) {
                                        "dictionary" -> {
                                            val name = uri.lastPathSegment ?: "dictionary"
                                            lifecycleScope.launch {
                                                app.dictionaryEngine.importDictionaryUris(listOf(uri to name))
                                            }
                                        }
                                        "sdr_import" -> {
                                            pendingSdrBook?.let { viewModel.importKoReaderSdr(it, uri) }
                                            pendingSdrBook = null
                                        }
                                        else -> viewModel.importBookUri(uri)
                                    }
                                    walkerRequest = null
                                },
                                onFolderPicked = { folderUri ->
                                    when (walkerPurpose) {
                                        "kmc" -> viewModel.addKmcFolder(folderUri.path ?: folderUri.toString())
                                        "fonts" -> viewModel.setFontsFolder(folderUri.path ?: folderUri.toString())
                                        "sdr_export" -> {
                                            val dirPath = folderUri.path
                                            val name = pendingSdrExportName ?: "metadata.lua"
                                            val content = pendingSdrExportContent
                                            if (dirPath != null && content != null) {
                                                runCatching { File(dirPath, name).writeText(content) }
                                            }
                                            pendingSdrExportContent = null
                                            pendingSdrExportName = null
                                        }
                                        else -> viewModel.addWatchedFolder(folderUri)
                                    }
                                    walkerRequest = null
                                },
                                onFilesPicked = { uris ->
                                    when (walkerPurpose) {
                                        "dictionary" -> {
                                            val pending = uris.map { uri ->
                                                uri to (uri.lastPathSegment ?: "dictionary")
                                            }
                                            lifecycleScope.launch {
                                                app.dictionaryEngine.importDictionaryUris(pending)
                                            }
                                        }
                                        else -> uris.forEach { uri ->
                                            when (walkerPurpose) {
                                            "sdr_import" -> {
                                                if (pendingSdrBook != null) {
                                                    viewModel.importKoReaderSdr(pendingSdrBook!!, uri)
                                                }
                                            }
                                            else -> viewModel.importBookUri(uri)
                                            }
                                        }
                                    }
                                    pendingSdrBook = null
                                    walkerRequest = null
                                },
                                onFoldersPicked = { uris ->
                                    uris.forEach { folderUri ->
                                        val path = folderUri.path ?: folderUri.toString()
                                        when (walkerPurpose) {
                                            "kmc" -> viewModel.addKmcFolder(path)
                                            "fonts" -> viewModel.setFontsFolder(path)
                                            else -> viewModel.addWatchedFolder(folderUri)
                                        }
                                    }
                                    walkerRequest = null
                                },
                                onDismiss = { walkerRequest = null }
                            )
                        }

                        if (showPermissionsDialog) {
                            PermissionsRequestDialog(
                                hasAllFilesAccess = hasAllFilesAccess,
                                hasPostNotifications = hasPostNotifications,
                                onRequestAllFilesAccess = {
                                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                                        runCatching {
                                            permissionSettingsLauncher.launch(
                                                AppPermissions.buildAllFilesAccessIntent(this@LibraryActivity)
                                            )
                                        }.onFailure {
                                            permissionSettingsLauncher.launch(
                                                AppPermissions.buildAllFilesFallbackIntent()
                                            )
                                        }
                                    } else {
                                        val needed = AppPermissions.runtimePermissionsNeeded(this@LibraryActivity)
                                        if (needed.isNotEmpty()) {
                                            runtimePermissionsLauncher.launch(needed)
                                        } else {
                                            permissionSettingsLauncher.launch(
                                                AppPermissions.buildAppDetailsSettingsIntent(this@LibraryActivity)
                                            )
                                        }
                                    }
                                },
                                onRequestPostNotifications = {
                                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                        val shouldOpenSettings = notifPromptAttempts > 1 &&
                                            !shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS)
                                        if (shouldOpenSettings) {
                                            permissionSettingsLauncher.launch(
                                                AppPermissions.buildNotificationSettingsIntent(this@LibraryActivity)
                                            )
                                        } else {
                                            notifPromptAttempts++
                                            runtimePermissionsLauncher.launch(
                                                arrayOf(Manifest.permission.POST_NOTIFICATIONS)
                                            )
                                        }
                                    } else {
                                        permissionSettingsLauncher.launch(
                                            AppPermissions.buildNotificationSettingsIntent(this@LibraryActivity)
                                        )
                                    }
                                },
                                onDismiss = { showPermissionsDialog = false }
                            )
                        }

                        val crashLogs = pendingCrashLogs
                        if (unlocked && crashLogs != null && crashLogs.isNotEmpty()) {
                            CrashReportDialog(
                                logs = crashLogs,
                                onDismiss = {
                                    CrashReporter.markHandled(this@LibraryActivity)
                                    pendingCrashLogs = null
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
        applyShelfIntentExtras(intent)
        handleOAuthIntent(intent)
    }

    private fun handleOAuthIntent(intent: Intent?) {
        val uri = intent?.data ?: return
        if (uri.scheme != "krazyreader" || uri.host != "oauth") return
        lifecycleScope.launch {
            val result = OAuthBridge.handleCallback(this@LibraryActivity, uri)
            result.onSuccess {
                viewModel.syncCloud(
                    when (uri.pathSegments.firstOrNull()) {
                        "google" -> CloudProvider.GOOGLE_DRIVE
                        "microsoft" -> CloudProvider.ONEDRIVE
                        else -> CloudProvider.CUSTOM_SERVER
                    },
                    "",
                    it,
                    ""
                )
            }.onFailure { error ->
                viewModel.setStatusMessage("OAuth sign-in failed: ${error.message}")
            }
        }
    }

    private fun applyShelfIntentExtras(intent: Intent?) {
        val fieldName = intent?.getStringExtra(EXTRA_SHELF_FIELD) ?: return
        val value = intent.getStringExtra(EXTRA_SHELF_VALUE) ?: return
        val field = runCatching { MetadataShelfField.valueOf(fieldName) }.getOrNull() ?: return
        viewModel.openShelfLink(ShelfLinkQuery(field, value))
    }

    private fun launchReaderForBook(book: BookEntity) {
        val intent = ReaderActivity.createLaunchIntent(this, Uri.parse(book.uriString), book.id)
        startActivity(intent)
    }

    private fun shareBook(book: BookEntity) {
        val text = buildString {
            append(book.title)
            if (book.author.isNotBlank()) append(" by ${book.author}")
            append("\n")
            append(book.uriString)
        }
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, book.title)
            putExtra(Intent.EXTRA_TEXT, text)
        }
        startActivity(Intent.createChooser(sendIntent, "Share book"))
    }

    companion object {
        const val EXTRA_SHELF_FIELD = "extra_shelf_field"
        const val EXTRA_SHELF_VALUE = "extra_shelf_value"
        const val EXTRA_BROWSER_URL = "extra_browser_url"
    }
}

/**
 * Borderless customizable bottom toolbar with active bottom underline, Icons.Default.Public for
 * "Books Web", and horizontally scrollable Text + Icons mode so labels never clip.
 */
@Composable
private fun LibraryConfigurableBottomBar(
    libSettings: LibrarySettings,
    showBooksActive: Boolean,
    showFoldersActive: Boolean,
    showSyncActive: Boolean,
    showCompanionActive: Boolean,
    showThemeActive: Boolean,
    onSelectAction: (LibraryToolbarAction) -> Unit
) {
    val actions = libSettings.toolbarOrder.ifEmpty { LibraryToolbarAction.entries }
    val scrollable = libSettings.toolbarMode == LibraryToolbarMode.TEXT_AND_ICONS

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .testTag("library_bottom_bar"),
        color = MaterialTheme.colorScheme.surface
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            HorizontalDivider()
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .then(if (scrollable) Modifier.horizontalScroll(rememberScrollState()) else Modifier)
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                horizontalArrangement = if (scrollable) Arrangement.spacedBy(10.dp) else Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically
            ) {
                actions.forEach { action ->
                    val isSelected = when (action) {
                        LibraryToolbarAction.BOOKS -> showBooksActive
                        LibraryToolbarAction.FOLDERS -> showFoldersActive
                        LibraryToolbarAction.SYNC -> showSyncActive
                        LibraryToolbarAction.COMPANION -> showCompanionActive
                        LibraryToolbarAction.THEME -> showThemeActive
                    }
                    val icon = when (action) {
                        LibraryToolbarAction.BOOKS -> Icons.Default.Workspaces
                        LibraryToolbarAction.FOLDERS -> Icons.Default.FolderOpen
                        LibraryToolbarAction.SYNC -> Icons.Default.Public
                        LibraryToolbarAction.COMPANION -> Icons.Default.Book
                        LibraryToolbarAction.THEME -> Icons.Default.Palette
                    }
                    val contentColor = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface

                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .clickable { onSelectAction(action) }
                            .padding(horizontal = 10.dp, vertical = 6.dp)
                            .testTag("nav_${action.name.lowercase()}")
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            if (libSettings.toolbarMode != LibraryToolbarMode.TEXT) {
                                Icon(icon, contentDescription = action.label, tint = contentColor, modifier = Modifier.size(20.dp))
                            }
                            if (libSettings.toolbarMode != LibraryToolbarMode.ICONS) {
                                Text(
                                    text = action.label,
                                    color = contentColor,
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                    maxLines = 1
                                )
                            }
                        }
                        Spacer(Modifier.height(4.dp))
                        Box(
                            modifier = Modifier
                                .width(if (isSelected) 28.dp else 0.dp)
                                .height(2.dp)
                                .background(if (isSelected) MaterialTheme.colorScheme.primary else Color.Transparent)
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun LibraryBooksCollection(
    groupedBooks: List<BookParentGroup>,
    flatBooksCount: Int,
    hasMoreBatches: Boolean,
    viewMode: LibraryViewMode,
    gridColumns: Int,
    listCoverWidthFraction: Float,
    savedScrollPercentage: Float,
    onScrollPercentageChanged: (Float) -> Unit,
    onLoadMoreBatch: () -> Unit,
    onToggleGroupDrill: (String?, String?) -> Unit,
    onOpenBook: (BookEntity) -> Unit,
    onLongPressBook: (BookEntity) -> Unit,
    onOpenShelf: (ShelfLinkQuery) -> Unit
) {
    if (viewMode == LibraryViewMode.LIST) {
        val listState = rememberLazyListState()
        LaunchedEffect(flatBooksCount) {
            if (flatBooksCount > 0 && savedScrollPercentage > 0.01f) {
                val targetIdx = (savedScrollPercentage * (flatBooksCount - 1)).toInt().coerceIn(0, flatBooksCount - 1)
                listState.scrollToItem(targetIdx)
            }
        }
        LaunchedEffect(listState) {
            snapshotFlow {
                if (flatBooksCount <= 1) 0f
                else listState.firstVisibleItemIndex.toFloat() / (flatBooksCount - 1).coerceAtLeast(1)
            }.debounce(300).collect { onScrollPercentageChanged(it) }
        }
        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.fillMaxSize().testTag("library_list")
        ) {
            groupedBooks.forEachIndexed { parentIndex, parent ->
                if (!parent.title.isNullOrBlank()) {
                    item(key = "p_${parentIndex}_${parent.title}") {
                        Text(
                            text = parent.title,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onToggleGroupDrill(parent.title, null) }
                                .padding(top = 6.dp)
                        )
                    }
                }
                parent.children.forEachIndexed { childIndex, child ->
                    if (!child.title.isNullOrBlank()) {
                        item(key = "c_${parentIndex}_${childIndex}_${child.title}") {
                            Text(
                                text = "${child.title} (${child.books.size})",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onToggleGroupDrill(parent.title, child.title) }
                                    .padding(start = 8.dp, top = 2.dp)
                            )
                        }
                    }
                    itemsIndexed(
                        items = child.books,
                        key = { bookIndex, book -> "b_${parentIndex}_${childIndex}_${bookIndex}_${book.id}" }
                    ) { _, book ->
                        LibraryListCard(book, listCoverWidthFraction, onOpenBook, onLongPressBook, onOpenShelf)
                    }
                }
            }
            if (hasMoreBatches) {
                item(key = "load_more_list") {
                    LaunchedEffect(Unit) { onLoadMoreBatch() }
                    OutlinedButton(onClick = onLoadMoreBatch, modifier = Modifier.fillMaxWidth()) {
                        Text("Load Next 128 Books")
                    }
                }
            }
        }
    } else {
        val gridState = rememberLazyGridState()
        val columns = if (viewMode == LibraryViewMode.COLUMNED) 2 else gridColumns.coerceIn(2, 10)
        LaunchedEffect(flatBooksCount) {
            if (flatBooksCount > 0 && savedScrollPercentage > 0.01f) {
                val targetIdx = (savedScrollPercentage * (flatBooksCount - 1)).toInt().coerceIn(0, flatBooksCount - 1)
                gridState.scrollToItem(targetIdx)
            }
        }
        LaunchedEffect(gridState) {
            snapshotFlow {
                if (flatBooksCount <= 1) 0f
                else gridState.firstVisibleItemIndex.toFloat() / (flatBooksCount - 1).coerceAtLeast(1)
            }.debounce(300).collect { onScrollPercentageChanged(it) }
        }
        LazyVerticalGrid(
            columns = GridCells.Fixed(columns),
            state = gridState,
            contentPadding = PaddingValues(16.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.fillMaxSize().testTag("library_grid")
        ) {
            groupedBooks.forEachIndexed { parentIndex, parent ->
                if (!parent.title.isNullOrBlank()) {
                    item(span = { GridItemSpan(columns) }, key = "gp_${parentIndex}_${parent.title}") {
                        Text(
                            text = parent.title,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onToggleGroupDrill(parent.title, null) }
                                .padding(top = 6.dp)
                        )
                    }
                }
                parent.children.forEachIndexed { childIndex, child ->
                    if (!child.title.isNullOrBlank()) {
                        item(span = { GridItemSpan(columns) }, key = "gc_${parentIndex}_${childIndex}_${child.title}") {
                            Text(
                                text = "${child.title} (${child.books.size})",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onToggleGroupDrill(parent.title, child.title) }
                            )
                        }
                    }
                    itemsIndexed(
                        items = child.books,
                        key = { bookIndex, book -> "b_${parentIndex}_${childIndex}_${bookIndex}_${book.id}" }
                    ) { _, book ->
                        LibraryGridCard(book, onOpenBook, onLongPressBook, onOpenShelf)
                    }
                }
            }
            if (hasMoreBatches) {
                item(span = { GridItemSpan(columns) }, key = "load_more_grid") {
                    LaunchedEffect(Unit) { onLoadMoreBatch() }
                    OutlinedButton(onClick = onLoadMoreBatch, modifier = Modifier.fillMaxWidth()) {
                        Text("Load Next 128 Books")
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun LibraryGridCard(
    book: BookEntity,
    onOpenBook: (BookEntity) -> Unit,
    onLongPressBook: (BookEntity) -> Unit,
    onOpenShelf: (ShelfLinkQuery) -> Unit
) {
    val fmt = runCatching { BookFormat.valueOf(book.format) }.getOrDefault(BookFormat.EPUB)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(
                onClick = { onOpenBook(book) },
                onLongClick = { onLongPressBook(book) }
            )
            .testTag("book_card_${book.id}")
    ) {
        CoverImage(
            uriString = book.uriString,
            format = fmt,
            cacheKey = book.coverCacheKey,
            coverPath = book.coverPath,
            contentDescription = book.title,
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = book.title,
            style = MaterialTheme.typography.titleSmall,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
        MetadataLinkText(
            label = "",
            field = MetadataShelfField.AUTHOR,
            value = book.author,
            onOpenShelf = onOpenShelf
        )
        if (book.series.isNotBlank()) {
            SeriesAndNumberLink(
                series = book.series,
                seriesNumber = book.resolvedSeriesNumber(),
                onOpenShelf = onOpenShelf,
                label = "",
                compact = true
            )
        }
        if (book.progressFraction > 0f) {
            LinearProgressIndicator(
                progress = { book.progressFraction.coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth().padding(top = 3.dp)
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun LibraryListCard(
    book: BookEntity,
    coverWidthFraction: Float,
    onOpenBook: (BookEntity) -> Unit,
    onLongPressBook: (BookEntity) -> Unit,
    onOpenShelf: (ShelfLinkQuery) -> Unit
) {
    val fmt = runCatching { BookFormat.valueOf(book.format) }.getOrDefault(BookFormat.EPUB)
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(
                onClick = { onOpenBook(book) },
                onLongClick = { onLongPressBook(book) }
            )
            .testTag("book_list_card_${book.id}"),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
    ) {
        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val dynamicCoverWidth = (maxWidth * coverWidthFraction).coerceIn(52.dp, 190.dp)
            val showDescription = maxWidth >= 560.dp
            val showGenre = maxWidth >= 380.dp
            val showPublisher = maxWidth >= 500.dp
            val showYear = maxWidth >= 340.dp
            Row(modifier = Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                CoverImage(
                    uriString = book.uriString,
                    format = fmt,
                    cacheKey = book.coverCacheKey,
                    coverPath = book.coverPath,
                    contentDescription = book.title,
                    modifier = Modifier.width(dynamicCoverWidth)
                )
                Spacer(Modifier.width(12.dp))
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        book.title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    MetadataLinkText("", MetadataShelfField.AUTHOR, book.author, onOpenShelf)
                    if (book.series.isNotBlank()) {
                        SeriesAndNumberLink(
                            series = book.series,
                            seriesNumber = book.resolvedSeriesNumber(),
                            onOpenShelf = onOpenShelf,
                            label = "Series",
                            compact = true
                        )
                    }
                    if (showDescription && book.description.isNotBlank()) {
                        BookDescriptionText(
                            markdown = book.description,
                            maxBlocks = 2,
                            maxLinesPerBlock = 2,
                            modifier = Modifier.padding(top = 2.dp)
                        )
                    }
                    if ((showGenre && book.genre.isNotBlank()) ||
                        (showPublisher && book.publisher.isNotBlank()) ||
                        (showYear && book.year.isNotBlank())
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (showGenre && book.genre.isNotBlank()) {
                                MetadataLinkText(
                                    label = "",
                                    field = MetadataShelfField.GENRE,
                                    value = book.genre,
                                    onOpenShelf = onOpenShelf,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                            if (showPublisher && book.publisher.isNotBlank()) {
                                MetadataLinkText(
                                    label = "",
                                    field = MetadataShelfField.PUBLISHER,
                                    value = book.publisher,
                                    onOpenShelf = onOpenShelf,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                            if (showYear && book.year.isNotBlank()) {
                                MetadataLinkText(
                                    label = "",
                                    field = MetadataShelfField.YEAR,
                                    value = book.year,
                                    onOpenShelf = onOpenShelf,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                    }
                    LinearProgressIndicator(
                        progress = { book.progressFraction.coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth().padding(top = 6.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun EmptyLibraryState(
    onImportBook: () -> Unit,
    onWatchFolder: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Image(
            painter = painterResource(id = R.drawable.img_empty_library),
            contentDescription = "Empty Books illustration",
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .fillMaxWidth(0.82f)
                .height(190.dp)
                .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(16.dp))
        )
        Spacer(Modifier.height(18.dp))
        Text("Your Reading Shelf Awaits", style = MaterialTheme.typography.headlineSmall)
        Spacer(Modifier.height(6.dp))
        Text(
            "Import EPUB, PDF, MOBI, CBZ/CBR/CB7, DjVu, XPS, SVG, DOCX, Markdown, or Audiobooks.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(18.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(onClick = onImportBook, modifier = Modifier.testTag("empty_import_button")) {
                Text("Import Book")
            }
            OutlinedButton(onClick = onWatchFolder, modifier = Modifier.testTag("empty_watch_button")) {
                Text("Mount Folder")
            }
        }
    }
}

@Composable
private fun DictionaryManagementDialog(
    app: KrazyApplication,
    onDismiss: () -> Unit,
    onAddMore: () -> Unit
) {
    val dictionaries by app.dictionaryEngine.loadedDictionaries.collectAsState()
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Dictionaries", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                Button(
                    onClick = onAddMore,
                    modifier = Modifier.testTag("dictionary_add_more_button")
                ) {
                    Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Add More")
                }
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (dictionaries.isEmpty()) {
                    Text("No dictionaries loaded. Tap Add More to import dictionary files.", style = MaterialTheme.typography.bodyMedium)
                } else {
                    Text(
                        "Lookup order follows this list from top to bottom. Disable a dictionary to keep it installed but exclude it from results.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    dictionaries.forEachIndexed { index, dict ->
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(dict.name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                                    Text(
                                        "${dict.entryCount} entries",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    if (dict.author.isNotBlank()) {
                                        Text(
                                            "By ${dict.author}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    if (dict.language.isNotBlank()) {
                                        Text(
                                            dict.language,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    if (dict.description.isNotBlank()) {
                                        Text(
                                            dict.description.take(180),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                                IconButton(
                                    enabled = index > 0,
                                    onClick = { app.dictionaryEngine.moveDictionary(dict.id, -1) },
                                    modifier = Modifier.testTag("dictionary_move_up_$index")
                                ) {
                                    Icon(Icons.Default.ArrowUpward, contentDescription = "Move up")
                                }
                                IconButton(
                                    enabled = index < dictionaries.lastIndex,
                                    onClick = { app.dictionaryEngine.moveDictionary(dict.id, 1) },
                                    modifier = Modifier.testTag("dictionary_move_down_$index")
                                ) {
                                    Icon(Icons.Default.ArrowDownward, contentDescription = "Move down")
                                }
                                androidx.compose.material3.Switch(
                                    checked = dict.enabled,
                                    onCheckedChange = { app.dictionaryEngine.setEnabled(dict.id, it) },
                                    modifier = Modifier.testTag("dictionary_enabled_$index")
                                )
                                IconButton(
                                    onClick = { app.dictionaryEngine.removeDictionary(dict.id) },
                                    modifier = Modifier.testTag("dictionary_remove_$index")
                                ) {
                                    Icon(Icons.Default.Delete, contentDescription = "Remove dictionary", tint = MaterialTheme.colorScheme.error)
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            androidx.compose.material3.TextButton(onClick = onDismiss) {
                Text("Close")
            }
        }
    )
}

