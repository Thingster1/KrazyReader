package com.example.ui.library

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.automirrored.filled.ViewList
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Book
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudSync
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.ViewColumn
import androidx.compose.material.icons.filled.Workspaces
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import coil.compose.AsyncImage
import com.example.FolioApplication
import com.example.R
import com.example.data.db.BookEntity
import com.example.model.BookFormat
import com.example.model.LibraryBgMode
import com.example.model.LibrarySortBy
import com.example.model.LibraryViewMode
import com.example.services.security.SecurityManager
import com.example.services.sync.CloudSyncManager
import com.example.ui.companion.CompanionOverlay
import com.example.ui.companion.CompanionTab
import com.example.ui.components.CoverImage
import com.example.ui.components.MetadataLinkText
import com.example.ui.components.MetadataShelfField
import com.example.ui.components.SecurityLockOverlay
import com.example.ui.components.ShelfLinkQuery
import com.example.ui.reader.ReaderActivity
import com.example.ui.theme.FolioTheme
import kotlinx.coroutines.flow.debounce

class LibraryActivity : FragmentActivity() {

    private val viewModel: LibraryViewModel by viewModels()
    private lateinit var app: FolioApplication

    private var pendingSdrBook: BookEntity? = null
    private var pendingSdrExportContent: String? = null

    private val openBookLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) viewModel.importBookUri(uri)
    }

    private val watchFolderLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { treeUri ->
        if (treeUri != null) viewModel.addWatchedFolder(treeUri)
    }

    // Zero-permission Photo Picker for Library background image
    private val pickBgImageLauncher = registerForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            viewModel.updateThemeSettings(LibraryBgMode.IMAGE_ADAPTIVE, imageUri = uri.toString())
        }
    }

    private val importSdrLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        val target = pendingSdrBook
        if (uri != null && target != null) {
            viewModel.importKoReaderSdr(target, uri)
        }
        pendingSdrBook = null
    }

    private val exportSdrLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("text/plain")
    ) { uri ->
        val content = pendingSdrExportContent
        if (uri != null && content != null) {
            runCatching {
                contentResolver.openOutputStream(uri)?.use { it.write(content.toByteArray()) }
            }
        }
        pendingSdrExportContent = null
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        app = application as FolioApplication
        applyShelfIntentExtras(intent)

        setContent {
            val books by viewModel.displayedBooks.collectAsState()
            val allBooks by viewModel.allBooks.collectAsState()
            val missingBooks by viewModel.missingBooks.collectAsState()
            val formatCounts by viewModel.formatCounts.collectAsState()
            val shelves by viewModel.shelves.collectAsState()
            val watchedFolders by viewModel.watchedFolders.collectAsState()
            val allBookmarks by viewModel.allBookmarks.collectAsState()
            val recentSessions by viewModel.recentSessions.collectAsState()
            val libSettings by viewModel.librarySettings.collectAsState()
            val secSettings by viewModel.securitySettings.collectAsState()
            val toolbarSettings by app.settingsRepository.toolbarSettings.collectAsState()
            val searchQuery by viewModel.searchQuery.collectAsState()
            val activeShelfLink by viewModel.activeShelfLink.collectAsState()
            val showMissingPopup by viewModel.showMissingFilesPopup.collectAsState()
            val isScanning by viewModel.isScanning.collectAsState()
            val statusMessage by viewModel.statusMessage.collectAsState()

            var unlocked by remember { mutableStateOf(!secSettings.passwordEnabled || app.isSessionUnlocked) }
            LaunchedEffect(secSettings.passwordEnabled) {
                if (!secSettings.passwordEnabled) unlocked = true
            }

            var showShelvesRow by remember { mutableStateOf(false) }
            var showFoldersPanel by remember { mutableStateOf(false) }
            var showSyncPanel by remember { mutableStateOf(false) }
            var showThemePanel by remember { mutableStateOf(false) }
            var showCompanion by remember { mutableStateOf(false) }
            var editingBook by remember { mutableStateOf<BookEntity?>(null) }
            var showSortMenu by remember { mutableStateOf(false) }
            var newShelfName by remember { mutableStateOf("") }

            BackHandler(enabled = showCompanion || showFoldersPanel || showSyncPanel || showThemePanel || editingBook != null || activeShelfLink != null) {
                when {
                    editingBook != null -> editingBook = null
                    showCompanion -> showCompanion = false
                    showFoldersPanel -> showFoldersPanel = false
                    showSyncPanel -> showSyncPanel = false
                    showThemePanel -> showThemePanel = false
                    activeShelfLink != null -> viewModel.openShelfLink(null)
                }
            }

            FolioTheme(toolbarSettings = toolbarSettings) {
                if (!unlocked && secSettings.passwordEnabled) {
                    SecurityLockOverlay(
                        securitySettings = secSettings,
                        canUseBiometric = SecurityManager.canAuthenticateBiometric(this@LibraryActivity),
                        onRequestBiometric = {
                            SecurityManager.showBiometricPrompt(
                                activity = this@LibraryActivity,
                                title = getString(R.string.security_unlock_title),
                                subtitle = "Authenticate to access your Folio library",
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

                    Box(modifier = Modifier.fillMaxSize().background(bgColor)) {
                        if ((libSettings.bgMode == LibraryBgMode.IMAGE_DIRECT || libSettings.bgMode == LibraryBgMode.IMAGE_ADAPTIVE) &&
                            libSettings.bgImageUri.isNotBlank()
                        ) {
                            AsyncImage(
                                model = Uri.parse(libSettings.bgImageUri),
                                contentDescription = null,
                                contentScale = ContentScale.Crop,
                                alpha = if (libSettings.bgMode == LibraryBgMode.IMAGE_ADAPTIVE) 0.20f else 0.85f,
                                modifier = Modifier.fillMaxSize()
                            )
                        }

                        Scaffold(
                            containerColor = Color.Transparent,
                            floatingActionButton = {
                                FloatingActionButton(
                                    onClick = { openBookLauncher.launch(arrayOf("*/*")) },
                                    modifier = Modifier.testTag("import_book_fab")
                                ) {
                                    Icon(Icons.Default.Add, contentDescription = getString(R.string.import_book))
                                }
                            },
                            bottomBar = {
                                // Library bottom toolbar row: Shelves toggle, Folders, Sync, Companion, Theme
                                NavigationBar(modifier = Modifier.navigationBarsPadding()) {
                                    NavigationBarItem(
                                        selected = showShelvesRow,
                                        onClick = { showShelvesRow = !showShelvesRow },
                                        icon = { Icon(Icons.Default.Workspaces, contentDescription = "Shelves") },
                                        label = { Text("Shelves") },
                                        modifier = Modifier.testTag("nav_shelves")
                                    )
                                    NavigationBarItem(
                                        selected = showFoldersPanel,
                                        onClick = { showFoldersPanel = true },
                                        icon = { Icon(Icons.Default.FolderOpen, contentDescription = "Folders") },
                                        label = { Text("Folders") },
                                        modifier = Modifier.testTag("nav_folders")
                                    )
                                    NavigationBarItem(
                                        selected = showSyncPanel,
                                        onClick = { showSyncPanel = true },
                                        icon = { Icon(Icons.Default.CloudSync, contentDescription = "Sync") },
                                        label = { Text("Sync") },
                                        modifier = Modifier.testTag("nav_sync")
                                    )
                                    NavigationBarItem(
                                        selected = showCompanion,
                                        onClick = { showCompanion = true },
                                        icon = { Icon(Icons.Default.Book, contentDescription = "Companion") },
                                        label = { Text("Companion") },
                                        modifier = Modifier.testTag("nav_companion")
                                    )
                                    NavigationBarItem(
                                        selected = showThemePanel,
                                        onClick = { showThemePanel = true },
                                        icon = { Icon(Icons.Default.Palette, contentDescription = "Theme") },
                                        label = { Text("Theme") },
                                        modifier = Modifier.testTag("nav_theme")
                                    )
                                }
                            }
                        ) { innerPadding ->
                            Column(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(innerPadding)
                                    .statusBarsPadding()
                            ) {
                                // Top bar + View Mode switcher + Sort menu
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 16.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = activeShelfLink?.let { "${it.field.label}: ${it.value}" } ?: "Folio Library",
                                            style = MaterialTheme.typography.headlineMedium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = "${books.size} titles • Long-press a book to edit metadata",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    if (activeShelfLink != null) {
                                        IconButton(onClick = { viewModel.openShelfLink(null) }) {
                                            Icon(Icons.Default.Close, contentDescription = "Clear shelf filter")
                                        }
                                    }
                                    IconButton(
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
                                            contentDescription = "Switch Library View"
                                        )
                                    }
                                    Box {
                                        IconButton(onClick = { showSortMenu = true }, modifier = Modifier.testTag("sort_button")) {
                                            Icon(Icons.AutoMirrored.Filled.Sort, contentDescription = "Sort Books")
                                        }
                                        DropdownMenu(expanded = showSortMenu, onDismissRequest = { showSortMenu = false }) {
                                            LibrarySortBy.entries.forEach { sort ->
                                                DropdownMenuItem(
                                                    text = { Text(sort.name.replace('_', ' ')) },
                                                    onClick = {
                                                        val asc = if (libSettings.sortBy == sort) !libSettings.sortAscending else true
                                                        viewModel.updateSort(sort, asc)
                                                        showSortMenu = false
                                                    }
                                                )
                                            }
                                        }
                                    }
                                }

                                // Search & Format Filter Row
                                OutlinedTextField(
                                    value = searchQuery,
                                    onValueChange = viewModel::setSearchQuery,
                                    placeholder = { Text("Search title, author, or series...") },
                                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                                    singleLine = true,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 16.dp)
                                        .testTag("library_search_input")
                                )

                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .horizontalScroll(rememberScrollState())
                                        .padding(horizontal = 16.dp, vertical = 8.dp),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    FilterChip(
                                        selected = libSettings.filterFormat == "ALL",
                                        onClick = { viewModel.updateFormatFilter("ALL") },
                                        label = { Text("All") }
                                    )
                                    formatCounts.forEach { tuple ->
                                        FilterChip(
                                            selected = libSettings.filterFormat == tuple.format,
                                            onClick = { viewModel.updateFormatFilter(tuple.format) },
                                            label = { Text("${tuple.format} (${tuple.count})") }
                                        )
                                    }
                                }

                                // Toggleable Shelves Parent Bar
                                if (showShelvesRow) {
                                    Card(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 16.dp, vertical = 4.dp),
                                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
                                    ) {
                                        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                OutlinedTextField(
                                                    value = newShelfName,
                                                    onValueChange = { newShelfName = it },
                                                    placeholder = { Text("New shelf name") },
                                                    singleLine = true,
                                                    modifier = Modifier.weight(1f)
                                                )
                                                Button(onClick = {
                                                    viewModel.createShelf(newShelfName)
                                                    newShelfName = ""
                                                }) { Text("Create") }
                                            }
                                            Row(
                                                modifier = Modifier.horizontalScroll(rememberScrollState()),
                                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                                            ) {
                                                shelves.forEach { shelf ->
                                                    FilterChip(
                                                        selected = false,
                                                        onClick = { viewModel.selectCustomShelf(shelf.id) },
                                                        label = { Text(shelf.name) }
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }

                                // Library Books Content with percentage scroll persistence
                                if (books.isEmpty()) {
                                    EmptyLibraryState(
                                        onImportBook = { openBookLauncher.launch(arrayOf("*/*")) },
                                        onWatchFolder = { watchFolderLauncher.launch(null) }
                                    )
                                } else {
                                    LibraryBooksCollection(
                                        books = books,
                                        viewMode = libSettings.viewMode,
                                        savedScrollPercentage = libSettings.scrollPercentage,
                                        onScrollPercentageChanged = viewModel::saveScrollPercentage,
                                        onOpenBook = { book -> launchReaderForBook(book) },
                                        onLongPressBook = { book -> editingBook = book },
                                        onOpenShelf = { link -> viewModel.openShelfLink(link) }
                                    )
                                }
                            }
                        }

                        // In-app non-Toast status pill
                        statusMessage?.let { msg ->
                            Surface(
                                shape = RoundedCornerShape(50),
                                color = MaterialTheme.colorScheme.inverseSurface,
                                modifier = Modifier
                                    .align(Alignment.TopCenter)
                                    .statusBarsPadding()
                                    .padding(top = 12.dp)
                                    .clickable { viewModel.clearStatus() }
                            ) {
                                Text(
                                    msg,
                                    color = MaterialTheme.colorScheme.inverseOnSurface,
                                    style = MaterialTheme.typography.labelMedium,
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                                )
                            }
                        }

                        // Library-only Missing Files Popup
                        if (showMissingPopup && missingBooks.isNotEmpty()) {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                MissingFilesLibraryPanel(
                                    missingBooks = missingBooks,
                                    onRescanParent = viewModel::rescanMissingParentFolders,
                                    onScanAllDirectories = viewModel::scanAllFolders,
                                    onIgnoreUnlisted = viewModel::ignoreMissingFiles,
                                    onDismiss = viewModel::dismissMissingPopup
                                )
                            }
                        }

                        if (showFoldersPanel) {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                FolderWatcherPanel(
                                    watchedFolders = watchedFolders,
                                    formatCounts = formatCounts,
                                    isScanning = isScanning,
                                    onAddFolder = { watchFolderLauncher.launch(null) },
                                    onScanAll = viewModel::scanAllFolders,
                                    onDismiss = { showFoldersPanel = false }
                                )
                            }
                        }

                        if (showSyncPanel) {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                CloudAndSyncPanel(
                                    onSync = { p, ep, tok -> viewModel.syncCloud(p, ep, tok) },
                                    onStreamUrl = { url -> viewModel.downloadRemoteBook(url) },
                                    onDismiss = { showSyncPanel = false }
                                )
                            }
                        }

                        if (showThemePanel) {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                LibraryThemePanel(
                                    settings = libSettings,
                                    onUpdateTheme = { m, hex -> viewModel.updateThemeSettings(m, hex) },
                                    onPickBackgroundImage = {
                                        pickBgImageLauncher.launch(
                                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                        )
                                    },
                                    onDismiss = { showThemePanel = false }
                                )
                            }
                        }

                        editingBook?.let { target ->
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                MetadataEditorPanel(
                                    book = target,
                                    shelves = shelves,
                                    onSaveBook = viewModel::updateBookMetadata,
                                    onAssignShelf = viewModel::assignBookToShelf,
                                    onExportKoReaderSdr = { b ->
                                        val bms = allBookmarks.filter { it.bookId == b.id }
                                        pendingSdrExportContent = CloudSyncManager.exportKoReaderLua(b, bms)
                                        exportSdrLauncher.launch("metadata.${b.format.lowercase()}.lua")
                                    },
                                    onImportKoReaderSdr = { b ->
                                        pendingSdrBook = b
                                        importSdrLauncher.launch(arrayOf("*/*"))
                                    },
                                    onDismiss = { editingBook = null }
                                )
                            }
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
                                onDeleteBookmark = {},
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
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        applyShelfIntentExtras(intent)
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

    companion object {
        const val EXTRA_SHELF_FIELD = "extra_shelf_field"
        const val EXTRA_SHELF_VALUE = "extra_shelf_value"
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun LibraryBooksCollection(
    books: List<BookEntity>,
    viewMode: LibraryViewMode,
    savedScrollPercentage: Float,
    onScrollPercentageChanged: (Float) -> Unit,
    onOpenBook: (BookEntity) -> Unit,
    onLongPressBook: (BookEntity) -> Unit,
    onOpenShelf: (ShelfLinkQuery) -> Unit
) {
    if (viewMode == LibraryViewMode.LIST) {
        val listState = rememberLazyListState()
        LaunchedEffect(books.size) {
            if (books.isNotEmpty() && savedScrollPercentage > 0.01f) {
                val targetIdx = (savedScrollPercentage * (books.size - 1)).toInt().coerceIn(0, books.lastIndex)
                listState.scrollToItem(targetIdx)
            }
        }
        LaunchedEffect(listState) {
            snapshotFlow {
                if (books.size <= 1) 0f
                else listState.firstVisibleItemIndex.toFloat() / (books.size - 1).coerceAtLeast(1)
            }.debounce(300).collect { onScrollPercentageChanged(it) }
        }
        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.fillMaxSize().testTag("library_list")
        ) {
            items(books, key = { it.id }) { book ->
                LibraryListCard(book, onOpenBook, onLongPressBook, onOpenShelf)
            }
        }
    } else {
        val gridState = rememberLazyGridState()
        val columns = if (viewMode == LibraryViewMode.COLUMNED) 2 else 3
        LaunchedEffect(books.size) {
            if (books.isNotEmpty() && savedScrollPercentage > 0.01f) {
                val targetIdx = (savedScrollPercentage * (books.size - 1)).toInt().coerceIn(0, books.lastIndex)
                gridState.scrollToItem(targetIdx)
            }
        }
        LaunchedEffect(gridState) {
            snapshotFlow {
                if (books.size <= 1) 0f
                else gridState.firstVisibleItemIndex.toFloat() / (books.size - 1).coerceAtLeast(1)
            }.debounce(300).collect { onScrollPercentageChanged(it) }
        }
        LazyVerticalGrid(
            columns = GridCells.Fixed(columns),
            state = gridState,
            contentPadding = PaddingValues(16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
            modifier = Modifier.fillMaxSize().testTag("library_grid")
        ) {
            items(books, key = { it.id }) { book ->
                LibraryGridCard(book, onOpenBook, onLongPressBook, onOpenShelf)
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
    onOpenBook: (BookEntity) -> Unit,
    onLongPressBook: (BookEntity) -> Unit,
    onOpenShelf: (ShelfLinkQuery) -> Unit
) {
    val fmt = runCatching { BookFormat.valueOf(book.format) }.getOrDefault(BookFormat.EPUB)
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(
                onClick = { onOpenBook(book) },
                onLongClick = { onLongPressBook(book) }
            )
            .testTag("book_list_card_${book.id}"),
        shape = RoundedCornerShape(14.dp)
    ) {
        Row(modifier = Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            CoverImage(
                uriString = book.uriString,
                format = fmt,
                cacheKey = book.coverCacheKey,
                contentDescription = book.title,
                modifier = Modifier.width(60.dp)
            )
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(book.title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                MetadataLinkText("", MetadataShelfField.AUTHOR, book.author, onOpenShelf)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(book.format, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                    if (book.series.isNotBlank()) MetadataLinkText("Series", MetadataShelfField.SERIES, book.series, onOpenShelf)
                    if (book.year.isNotBlank()) MetadataLinkText("", MetadataShelfField.YEAR, book.year, onOpenShelf)
                }
                LinearProgressIndicator(
                    progress = { book.progressFraction.coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth().padding(top = 6.dp)
                )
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
            contentDescription = "Empty library illustration",
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .fillMaxWidth(0.82f)
                .height(190.dp)
                .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(20.dp))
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
            androidx.compose.material3.OutlinedButton(onClick = onWatchFolder, modifier = Modifier.testTag("empty_watch_button")) {
                Text("Watch Folder")
            }
        }
    }
}
