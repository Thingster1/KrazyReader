package krazy.books.reader.ui.library

import android.app.Application
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import krazy.books.reader.KrazyApplication
import krazy.books.reader.data.db.BookEntity
import krazy.books.reader.data.db.BookShelfCrossRef
import krazy.books.reader.data.db.BookStatus
import krazy.books.reader.data.db.BookmarkEntity
import krazy.books.reader.data.db.FormatCountTuple
import krazy.books.reader.data.db.MetadataValueCount
import krazy.books.reader.data.db.ShelfEntity
import krazy.books.reader.data.db.WatchedFolderEntity
import krazy.books.reader.data.db.resolvedSeriesNumber
import krazy.books.reader.data.db.seriesGroupName
import krazy.books.reader.data.scanner.StorageVolumeEnumerator
import krazy.books.reader.engine.common.NaturalOrderComparator
import krazy.books.reader.engine.reflowable.AdaptivePaletteSource
import krazy.books.reader.engine.reflowable.ContrastAndTexture
import krazy.books.reader.engine.reflowable.ExtractedPaletteColors
import krazy.books.reader.engine.reflowable.WallpaperPreset
import krazy.books.reader.model.LibraryBgMode
import krazy.books.reader.model.LibraryGroupBy
import krazy.books.reader.model.LibrarySettings
import krazy.books.reader.model.LibrarySortBy
import krazy.books.reader.model.LibraryToolbarAction
import krazy.books.reader.model.LibraryToolbarMode
import krazy.books.reader.model.LibraryViewMode
import krazy.books.reader.model.Locator
import krazy.books.reader.model.RflSettings
import krazy.books.reader.model.ReaderPageBackgroundSettings
import krazy.books.reader.model.ReaderThemeSettings
import krazy.books.reader.model.RflWallpaperMode
import krazy.books.reader.model.ToolbarAppearanceMode
import krazy.books.reader.model.withReaderTheme
import krazy.books.reader.services.sync.CloudProvider
import krazy.books.reader.services.sync.CloudSyncManager
import krazy.books.reader.ui.components.MetadataShelfField
import krazy.books.reader.ui.components.ShelfLinkQuery
import krazy.books.reader.ui.components.ApplyScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

data class BookChildGroup(
    val title: String?,
    val books: List<BookEntity>
)

data class BookParentGroup(
    val title: String?,
    val children: List<BookChildGroup>
)

@OptIn(FlowPreview::class, ExperimentalCoroutinesApi::class)
class LibraryViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as KrazyApplication
    private val bookDao = app.database.bookDao()
    private val shelfDao = app.database.shelfDao()
    private val companionDao = app.database.companionDao()
    private val folderDao = app.database.folderWatcherDao()
    private val settingsRepo = app.settingsRepository
    private val scanner = app.libraryScanner
    private val json = Json { ignoreUnknownKeys = true }

    val librarySettings: StateFlow<LibrarySettings> = settingsRepo.librarySettings
    val securitySettings = settingsRepo.securitySettings
    val toolbarSettings = settingsRepo.toolbarSettings
    val readerTheme: StateFlow<ReaderThemeSettings> = settingsRepo.readerTheme
    val readerPageBackground: StateFlow<ReaderPageBackgroundSettings> = settingsRepo.readerPageBackground
    val rflSettings: StateFlow<RflSettings> = settingsRepo.rflSettings
    val audioSettings = settingsRepo.audioSettings

    val allBooks = bookDao.observeAllBooks()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val missingBooks = bookDao.observeMissingBooks()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val formatCounts: StateFlow<List<FormatCountTuple>> = bookDao.observeFormatCounts()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val shelfValueCounts: StateFlow<Map<MetadataShelfField, List<MetadataValueCount>>> =
        allBooks.map { books ->
            val visible = books.filter { !it.isMissing }
            mapOf(
                MetadataShelfField.AUTHOR to countValues(visible) { b -> listOf(b.author) },
                MetadataShelfField.SERIES to countValues(visible) { b -> listOf(b.series) },
                MetadataShelfField.GENRE to countValues(visible) { b -> listOf(b.genre) },
                MetadataShelfField.PUBLISHER to countValues(visible) { b -> listOf(b.publisher) },
                MetadataShelfField.YEAR to countValues(visible) { b -> listOf(b.year) },
                MetadataShelfField.TAG to countValues(visible) { b ->
                    b.tagsCsv.split(',').map { it.trim() }.filter { it.isNotEmpty() }
                }
            )
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())

    val shelves = shelfDao.observeAllShelves()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val watchedFolders = folderDao.observeWatchedFolders()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val allBookmarks = companionDao.observeAllBookmarks()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val recentSessions = companionDao.observeRecentSessions()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _searchQuery = MutableStateFlow("")
    val searchQuery = _searchQuery.asStateFlow()

    private val debouncedSearch: StateFlow<String> = _searchQuery
        .debounce(250L)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), "")

    private val _batchLimit = MutableStateFlow(128)
    val batchLimit = _batchLimit.asStateFlow()

    private val _activeShelfLink = MutableStateFlow<ShelfLinkQuery?>(null)
    val activeShelfLink = _activeShelfLink.asStateFlow()

    private val _activeStatusFilter = MutableStateFlow<BookStatus?>(null)
    val activeStatusFilter = _activeStatusFilter.asStateFlow()

    private val _activeCustomShelfId = MutableStateFlow<Long?>(null)
    val activeCustomShelfId = _activeCustomShelfId.asStateFlow()

    private val _activeGroupDrill = MutableStateFlow<Pair<String?, String?>?>(null)
    val activeGroupDrill = _activeGroupDrill.asStateFlow()

    private val _statusMessage = MutableStateFlow<String?>(null)
    val statusMessage = _statusMessage.asStateFlow()

    private val _showMissingFilesPopup = MutableStateFlow(false)
    val showMissingFilesPopup = _showMissingFilesPopup.asStateFlow()

    private val _isScanning = MutableStateFlow(false)
    val isScanning = _isScanning.asStateFlow()

    private val _extractedPalette = MutableStateFlow<ExtractedPaletteColors?>(null)
    val extractedPalette: StateFlow<ExtractedPaletteColors?> = _extractedPalette.asStateFlow()

    init {
        viewModelScope.launch(Dispatchers.IO) {
            var cachedSource: AdaptivePaletteSource? = null
            var cachedImageKey: Pair<String, String>? = null
            combine(librarySettings, toolbarSettings) { lib, tb -> lib to tb }.collect { (lib, tb) ->
                if (lib.bgMode == LibraryBgMode.IMAGE_ADAPTIVE ||
                    lib.bgMode == LibraryBgMode.IMAGE_DIRECT
                ) {
                    val imageKey = lib.bgImageUri to lib.selectedWallpaperPreset
                    if (cachedImageKey != imageKey) {
                        cachedSource = ContrastAndTexture.resolveAdaptivePaletteSource(app, lib)
                        cachedImageKey = imageKey
                    }
                    _extractedPalette.value = cachedSource?.let { source ->
                        ContrastAndTexture.deriveAdaptivePalette(
                            source,
                            targetRatio = tb.contrastRatio,
                            eyeComfort = tb.eyeComfortMode
                        )
                    }
                } else {
                    cachedSource = null
                    cachedImageKey = null
                    _extractedPalette.value = null
                }
            }
        }
    }

    private val customShelfBooks = _activeCustomShelfId.flatMapLatest { shelfId ->
        if (shelfId == null) allBooks else shelfDao.observeBooksInShelf(shelfId)
    }

    private val filteredAndSortedBooks: StateFlow<List<BookEntity>> = combine(
        customShelfBooks,
        librarySettings,
        debouncedSearch,
        _activeShelfLink,
        _activeGroupDrill,
        watchedFolders,
        _activeStatusFilter
    ) { arr ->
        @Suppress("UNCHECKED_CAST")
        val books = arr[0] as List<BookEntity>
        val settings = arr[1] as LibrarySettings
        val query = arr[2] as String
        val shelfLink = arr[3] as ShelfLinkQuery?
        @Suppress("UNCHECKED_CAST")
        val groupDrill = arr[4] as Pair<String?, String?>?
        @Suppress("UNCHECKED_CAST")
        val folders = arr[5] as List<WatchedFolderEntity>
        val statusFilter = arr[6] as BookStatus?

        var filtered = books.filter { !it.isMissing }.distinctBy { it.id }
        if (statusFilter != null) {
            filtered = filtered.filter { it.status == statusFilter }
        }
        if (settings.filterFormat != "ALL") {
            filtered = filtered.filter { it.format == settings.filterFormat }
        }
        if (query.isNotBlank()) {
            filtered = filtered.filter {
                it.title.contains(query, ignoreCase = true) ||
                    it.author.contains(query, ignoreCase = true) ||
                    it.series.contains(query, ignoreCase = true)
            }
        }
        if (shelfLink != null) {
            filtered = filtered.filter { book ->
                when (shelfLink.field) {
                    MetadataShelfField.AUTHOR -> book.author.equals(shelfLink.value, ignoreCase = true)
                    MetadataShelfField.SERIES -> book.series.equals(shelfLink.value, ignoreCase = true)
                    MetadataShelfField.GENRE -> book.genre.equals(shelfLink.value, ignoreCase = true)
                    MetadataShelfField.PUBLISHER -> book.publisher.equals(shelfLink.value, ignoreCase = true)
                    MetadataShelfField.YEAR -> book.year.equals(shelfLink.value, ignoreCase = true)
                    MetadataShelfField.TAG -> book.tagsCsv.split(',').any { it.trim().equals(shelfLink.value, ignoreCase = true) }
                }
            }
        }
        if (groupDrill != null) {
            val folderNames = folders.associate { it.uriString to it.displayName }
            val (targetParent, targetChild) = groupDrill
            filtered = filtered.filter { book ->
                val parentOk = targetParent == null || groupKeyFor(book, settings.group1, folderNames) == targetParent
                val childOk = targetChild == null || groupKeyFor(book, settings.group2, folderNames) == targetChild
                parentOk && childOk
            }
        }
        val sorted = sortBooks(filtered, settings.sortBy)
        if (settings.sortAscending) sorted else sorted.reversed()
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val totalMatchingCount: StateFlow<Int> = combine(filteredAndSortedBooks) { arr ->
        arr[0].size
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)

    /**
     * Batch-limited books list (batches of 128).
     */
    val displayedBooks: StateFlow<List<BookEntity>> = combine(
        filteredAndSortedBooks,
        _batchLimit
    ) { list, limit ->
        list.take(limit)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val hasMoreBatches: StateFlow<Boolean> = combine(
        filteredAndSortedBooks,
        _batchLimit
    ) { list, limit ->
        list.size > limit
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    /**
     * Hierarchical Group 1 (Parent) & Group 2 (Child) view data.
     */
    val groupedBooks: StateFlow<List<BookParentGroup>> = combine(
        displayedBooks,
        librarySettings,
        watchedFolders
    ) { books, settings, folders ->
        buildParentChildGroups(
            books = books,
            group1 = settings.group1,
            group2 = settings.group2,
            sortBy = settings.sortBy,
            ascending = settings.sortAscending,
            folders = folders
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    fun loadMoreBatch() {
        _batchLimit.value += 128
    }

    fun setSearchQuery(q: String) {
        _searchQuery.value = q
        _batchLimit.value = 128
    }

    fun openShelfLink(link: ShelfLinkQuery?) {
        _activeShelfLink.value = link
        _activeStatusFilter.value = null
        _activeCustomShelfId.value = null
        _activeGroupDrill.value = null
        _batchLimit.value = 128
    }

    fun selectCustomShelf(shelfId: Long?) {
        _activeCustomShelfId.value = shelfId
        _activeShelfLink.value = null
        _activeStatusFilter.value = null
        _activeGroupDrill.value = null
        _batchLimit.value = 128
    }

    fun selectStatusShelf(status: BookStatus?) {
        _activeStatusFilter.value = status
        _activeShelfLink.value = null
        _activeCustomShelfId.value = null
        _activeGroupDrill.value = null
        _batchLimit.value = 128
    }

    fun selectAllBooks() {
        _activeShelfLink.value = null
        _activeStatusFilter.value = null
        _activeCustomShelfId.value = null
        _activeGroupDrill.value = null
        _batchLimit.value = 128
    }

    fun updateBookStatus(bookId: Long, status: BookStatus) {
        viewModelScope.launch {
            bookDao.updateBookStatus(bookId, status, manual = true)
        }
    }

    fun deleteBook(book: BookEntity) {
        viewModelScope.launch {
            companionDao.deleteReadingSessionsForBook(book.id)
            bookDao.deleteBookById(book.id)
            _statusMessage.value = "Deleted \"${book.title}\""
        }
    }

    fun applyShelfBatchEdit(request: ShelfBatchEditRequest, newValue: String) {
        viewModelScope.launch {
            val visibleBooks = allBooks.value.filter { !it.isMissing }
            val targets = when {
                request.status != null -> visibleBooks.filter { it.status == request.status }
                request.field != null && request.oldValue != null ->
                    visibleBooks.filter { matchesShelfValue(it, request.field, request.oldValue) }
                request.field != null -> visibleBooks
                else -> emptyList()
            }
            if (targets.isEmpty()) return@launch
            val now = System.currentTimeMillis()
            targets.forEach { book ->
                val updated = when {
                    request.status != null -> book.copy(
                        status = runCatching { BookStatus.valueOf(newValue) }.getOrDefault(book.status),
                        statusManual = true
                    )
                    request.field != null -> applyBatchField(book, request.field, request.oldValue, newValue)
                    else -> book
                }
                bookDao.updateBook(updated.copy(timeModified = now))
            }
            _statusMessage.value = "Updated ${targets.size} book(s)"
        }
    }

    fun toggleGroupDrill(parentTitle: String?, childTitle: String?) {
        val next = parentTitle to childTitle
        _activeGroupDrill.value = if (_activeGroupDrill.value == next) null else next
        _batchLimit.value = 128
    }

    fun clearGroupDrill() {
        _activeGroupDrill.value = null
    }

    fun updateViewMode(mode: LibraryViewMode) {
        viewModelScope.launch { settingsRepo.updateLibrarySettings { it.copy(viewMode = mode) } }
    }

    fun updateSort(sortBy: LibrarySortBy, ascending: Boolean) {
        viewModelScope.launch {
            settingsRepo.updateLibrarySettings { it.copy(sortBy = sortBy, sortAscending = ascending) }
        }
    }

    fun setGroup1(group: LibraryGroupBy) {
        viewModelScope.launch {
            settingsRepo.updateLibrarySettings { it.copy(group1 = group) }
        }
    }

    fun setGroup2(group: LibraryGroupBy) {
        viewModelScope.launch {
            settingsRepo.updateLibrarySettings { it.copy(group2 = group) }
        }
    }

    fun setListCoverSizePoint(point: Int) {
        viewModelScope.launch {
            settingsRepo.updateLibrarySettings { it.copy(listCoverSizePoint = point.coerceIn(1, 25)) }
        }
    }

    fun setGridColumns(columns: Int) {
        viewModelScope.launch {
            settingsRepo.updateLibrarySettings { it.copy(gridColumns = columns.coerceIn(2, 10)) }
        }
    }

    fun setToolbarMode(mode: LibraryToolbarMode) {
        viewModelScope.launch {
            settingsRepo.updateLibrarySettings { it.copy(toolbarMode = mode) }
        }
    }

    fun moveToolbarAction(index: Int, delta: Int) {
        viewModelScope.launch {
            settingsRepo.updateLibrarySettings { s ->
                val list = s.toolbarOrder.ifEmpty { LibraryToolbarAction.entries }.toMutableList()
                val target = index + delta
                if (index in list.indices && target in list.indices) {
                    val item = list.removeAt(index)
                    list.add(target, item)
                }
                s.copy(toolbarOrder = list)
            }
        }
    }

    fun updateFormatFilter(format: String) {
        viewModelScope.launch { settingsRepo.updateLibrarySettings { it.copy(filterFormat = format) } }
    }

    fun saveScrollPercentage(pct: Float) {
        viewModelScope.launch { settingsRepo.updateLibrarySettings { it.copy(scrollPercentage = pct) } }
    }

    fun updateThemeSettings(mode: LibraryBgMode, colorHex: Long? = null, imageUri: String? = null) {
        viewModelScope.launch {
            settingsRepo.updateLibrarySettings {
                it.copy(
                    bgMode = mode,
                    bgColorHex = colorHex ?: it.bgColorHex,
                    bgImageUri = imageUri ?: it.bgImageUri
                )
            }
        }
    }

    fun addCustomWallpaper(uri: Uri) {
        val uriStr = uri.toString()
        viewModelScope.launch {
            settingsRepo.updateLibrarySettings { s ->
                val list = if (uriStr in s.customWallpaperUris) s.customWallpaperUris else s.customWallpaperUris + uriStr
                s.copy(
                    bgMode = if (s.bgMode == LibraryBgMode.IMAGE_ADAPTIVE ||
                        s.bgMode == LibraryBgMode.IMAGE_DIRECT
                    ) s.bgMode else LibraryBgMode.IMAGE_ADAPTIVE,
                    bgImageUri = uriStr,
                    customWallpaperUris = list
                )
            }
        }
    }

    fun applyWallpaperPreset(preset: WallpaperPreset, scope: ApplyScope) {
        viewModelScope.launch {
            if (scope == ApplyScope.LIBRARY || scope == ApplyScope.BOTH) {
                settingsRepo.updateLibrarySettings {
                    it.copy(
                        bgMode = if (it.bgMode == LibraryBgMode.IMAGE_ADAPTIVE ||
                            it.bgMode == LibraryBgMode.IMAGE_DIRECT
                        ) it.bgMode else LibraryBgMode.IMAGE_ADAPTIVE,
                        selectedWallpaperPreset = preset.id,
                        bgImageUri = ""
                    )
                }
            }
            if (scope == ApplyScope.READER || scope == ApplyScope.BOTH) {
                settingsRepo.updateReaderPageBackground {
                    it.copy(
                        wallpaperMode = RflWallpaperMode.DIRECT,
                        wallpaperPresetId = preset.id,
                        wallpaperCustomUri = ""
                    )
                }
            }
        }
    }

    fun applyCustomWallpaper(uriStr: String, scope: ApplyScope) {
        viewModelScope.launch {
            if (scope == ApplyScope.LIBRARY || scope == ApplyScope.BOTH) {
                settingsRepo.updateLibrarySettings {
                    it.copy(
                        bgMode = if (it.bgMode == LibraryBgMode.IMAGE_ADAPTIVE ||
                            it.bgMode == LibraryBgMode.IMAGE_DIRECT
                        ) it.bgMode else LibraryBgMode.IMAGE_ADAPTIVE,
                        bgImageUri = uriStr
                    )
                }
            }
            if (scope == ApplyScope.READER || scope == ApplyScope.BOTH) {
                settingsRepo.updateReaderPageBackground {
                    it.copy(
                        wallpaperMode = RflWallpaperMode.DIRECT,
                        wallpaperCustomUri = uriStr,
                        wallpaperPresetId = ""
                    )
                }
            }
        }
    }

    fun removeCustomWallpaper(uriStr: String) {
        viewModelScope.launch {
            settingsRepo.updateLibrarySettings { s ->
                val updated = s.customWallpaperUris - uriStr
                val nextActive = if (s.bgImageUri == uriStr) "" else s.bgImageUri
                s.copy(customWallpaperUris = updated, bgImageUri = nextActive)
            }
            settingsRepo.updateReaderPageBackground { bg ->
                if (bg.wallpaperCustomUri == uriStr) {
                    bg.copy(wallpaperCustomUri = "", wallpaperMode = RflWallpaperMode.NONE)
                } else bg
            }
        }
    }

    fun applyTheme(theme: ReaderThemeSettings, scope: ApplyScope) {
        viewModelScope.launch {
            if (scope == ApplyScope.LIBRARY || scope == ApplyScope.BOTH) {
                settingsRepo.updateToolbarSettings { it.withReaderTheme(theme) }
            }
            if (scope == ApplyScope.READER || scope == ApplyScope.BOTH) {
                settingsRepo.updateReaderTheme { theme }
            }
        }
    }

    fun updateContrastRatio(ratio: Float) {
        viewModelScope.launch {
            settingsRepo.updateToolbarSettings { it.copy(contrastRatio = ratio.coerceIn(4.5f, 14f)) }
        }
    }

    fun toggleEyeComfort(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepo.updateToolbarSettings { it.copy(eyeComfortMode = enabled) }
        }
    }

    fun setWallpaperMenuOnLeft(left: Boolean) {
        viewModelScope.launch {
            settingsRepo.updateToolbarSettings { it.copy(wallpaperMenuOnLeft = left) }
        }
    }

    fun importBookUri(uri: Uri) {
        viewModelScope.launch {
            val imported = scanner.importSingleBook(uri, takePermission = true)
            _statusMessage.value = if (imported != null) {
                "Added \"${imported.title}\" (${imported.format})"
            } else {
                "Unsupported file format"
            }
        }
    }

    fun addWatchedFolder(treeUri: Uri) {
        viewModelScope.launch {
            _isScanning.value = true
            val summary = scanner.addAndScanWatchedFolder(treeUri)
            _isScanning.value = false
            _statusMessage.value = "Mounted folder: +${summary.addedCount} books"
            if (summary.missingBooks.isNotEmpty()) _showMissingFilesPopup.value = true
        }
    }

    fun removeWatchedFolder(folderUriString: String, displayName: String) {
        viewModelScope.launch {
            scanner.removeWatchedFolder(folderUriString)
            _statusMessage.value = "Removed mounted folder \"$displayName\""
        }
    }

    fun addKmcFolder(path: String) {
        viewModelScope.launch {
            settingsRepo.updateLibrarySettings { s ->
                if (path in s.kmcFolders) s else s.copy(kmcFolders = s.kmcFolders + path)
            }
            _statusMessage.value = "Mounted KMC folder"
        }
    }

    fun removeKmcFolder(path: String) {
        viewModelScope.launch {
            settingsRepo.updateLibrarySettings { s ->
                s.copy(kmcFolders = s.kmcFolders - path)
            }
            _statusMessage.value = "Removed KMC folder"
        }
    }

    fun setFontsFolder(path: String) {
        viewModelScope.launch {
            settingsRepo.updateRflSettings { it.copy(fontsFolderPath = path) }
            _statusMessage.value = if (path.isBlank()) "Cleared Fonts folder" else "Fonts folder set"
        }
    }

    fun ensureKrazyReaderFolderAndScan() {
        viewModelScope.launch {
            val folder = withContext(Dispatchers.IO) {
                StorageVolumeEnumerator.defaultKrazyReaderFolder(app)
            }
            if (folder != null) {
                withContext(Dispatchers.IO) {
                    if (!folder.exists()) folder.mkdirs()
                }
                settingsRepo.updateLibrarySettings { it.copy(krazyDirPromptHandled = true) }
                if (folder.exists()) {
                    addWatchedFolder(Uri.fromFile(folder))
                } else {
                    _statusMessage.value = "Grant storage access to create /0/Krazy Reader"
                }
            }
        }
    }

    fun markKrazyDirPromptHandled() {
        viewModelScope.launch {
            settingsRepo.updateLibrarySettings { it.copy(krazyDirPromptHandled = true) }
        }
    }

    fun scanAllFolders() {
        viewModelScope.launch {
            _isScanning.value = true
            val summary = scanner.scanAllWatchedFolders()
            _isScanning.value = false
            _statusMessage.value = "Scan complete: +${summary.addedCount} books"
            if (summary.missingBooks.isNotEmpty()) _showMissingFilesPopup.value = true
        }
    }

    fun rescanMissingParentFolders() {
        viewModelScope.launch {
            _isScanning.value = true
            val parents = missingBooks.value.map { it.parentFolderUri }.filter { it.isNotBlank() }.distinct()
            val summary = scanner.scanFolders(parents)
            _isScanning.value = false
            _showMissingFilesPopup.value = summary.missingBooks.isNotEmpty()
            _statusMessage.value = "Parent rescan finished"
        }
    }

    fun ignoreMissingFiles() {
        viewModelScope.launch {
            bookDao.deleteAllMissingBooks()
            _showMissingFilesPopup.value = false
            _statusMessage.value = "Ignored missing unlisted files"
        }
    }

    fun dismissMissingPopup() {
        _showMissingFilesPopup.value = false
    }

    fun createShelf(name: String) {
        if (name.isBlank()) return
        viewModelScope.launch {
            shelfDao.insertShelf(ShelfEntity(name = name.trim()))
        }
    }

    fun createShelfAndAssign(bookId: Long, name: String) {
        if (name.isBlank()) return
        viewModelScope.launch {
            val shelfId = shelfDao.insertShelf(ShelfEntity(name = name.trim()))
            if (shelfId > 0L) {
                shelfDao.addBookToShelf(BookShelfCrossRef(bookId, shelfId))
            }
        }
    }

    fun observeShelfIdsForBook(bookId: Long) = shelfDao.observeShelfIdsForBook(bookId)

    fun setBookOnShelf(bookId: Long, shelfId: Long, onShelf: Boolean) {
        viewModelScope.launch {
            if (onShelf) {
                shelfDao.addBookToShelf(BookShelfCrossRef(bookId, shelfId))
            } else {
                shelfDao.removeBookFromShelf(bookId, shelfId)
            }
        }
    }

    fun assignBookToShelf(bookId: Long, shelfId: Long) {
        viewModelScope.launch {
            shelfDao.addBookToShelf(BookShelfCrossRef(bookId, shelfId))
        }
    }

    fun updateBookMetadata(book: BookEntity) {
        viewModelScope.launch {
            bookDao.updateBook(book.copy(timeModified = System.currentTimeMillis()))
            _statusMessage.value = "Updated metadata for \"${book.title}\""
        }
    }

    fun downloadRemoteBook(url: String) {
        viewModelScope.launch {
            val fileName = url.substringAfterLast('/').substringBefore('?').ifBlank { "remote_book.epub" }
            val folder = withContext(Dispatchers.IO) {
                StorageVolumeEnumerator.defaultDownloadsFolder(app)
                    ?.apply { mkdirs() }
                    ?.takeIf { it.exists() && it.canWrite() }
                    ?: File(app.filesDir, "remote").apply { mkdirs() }
            }
            val dest = File(folder, fileName)
            _statusMessage.value = "Downloading $fileName..."
            val res = CloudSyncManager.downloadWithResume(url, dest)
            res.onSuccess { file ->
                importBookUri(Uri.fromFile(file))
            }.onFailure { err ->
                _statusMessage.value = "Download error: ${err.message}"
            }
        }
    }

    fun syncCloud(provider: CloudProvider, endpoint: String, token: String, supabaseApiKey: String) {
        viewModelScope.launch {
            val res = CloudSyncManager.syncReadingData(
                provider = provider,
                endpointOrFolder = endpoint,
                bearerToken = token,
                books = allBooks.value,
                bookmarks = allBookmarks.value,
                supabaseApiKey = supabaseApiKey
            )
            _statusMessage.value = res.getOrElse { "Sync failed: ${it.message}" }
        }
    }

    fun setStatusMessage(message: String) {
        _statusMessage.value = message
    }

    fun importKoReaderSdr(book: BookEntity, sdrUri: Uri) {
        viewModelScope.launch {
            val text = withContext(Dispatchers.IO) {
                app.contentResolver.openInputStream(sdrUri)?.bufferedReader()?.readText().orEmpty()
            }
            val payload = CloudSyncManager.importKoReaderLua(text)
            val loc = Locator(progressFraction = payload.percentFinished, cfi = payload.lastXpointer)
            bookDao.updateReadingProgress(
                bookId = book.id,
                progress = payload.percentFinished,
                locatorJson = json.encodeToString(loc),
                lastReadAt = System.currentTimeMillis(),
                deltaTimeMs = 0L,
                pagesRead = book.pagesRead,
                totalPages = book.totalPages,
                totalChapters = book.totalChapters
            )
            _statusMessage.value = "Imported KOReader .sdr (${(payload.percentFinished * 100).toInt()}%, ${payload.bookmarks.size} bookmarks)"
        }
    }

    fun saveCompanionNote(
        bookId: Long,
        existingId: Long? = null,
        title: String,
        notePayload: String,
        highlightHex: Long = 0xFFDBEAFE
    ) {
        viewModelScope.launch {
            val (_, body) = CloudSyncManager.decodeNotePayload(notePayload)
            companionDao.insertBookmark(
                BookmarkEntity(
                    id = existingId ?: 0L,
                    bookId = bookId,
                    locatorJson = "{}",
                    chapterTitle = title.ifBlank { "Reader Note" },
                    excerpt = body.take(180),
                    note = notePayload,
                    highlightColorHex = highlightHex,
                    isBookmark = false
                )
            )
            _statusMessage.value = if (existingId != null && existingId > 0L) "Note updated" else "Note saved"
        }
    }

    fun deleteCompanionBookmark(id: Long) {
        viewModelScope.launch {
            companionDao.deleteBookmark(id)
        }
    }

    fun importNotionNotes(bookId: Long, markdownText: String) {
        val parsed = CloudSyncManager.importNotionMarkdownNotes(markdownText)
        if (parsed.isEmpty()) return
        viewModelScope.launch {
            parsed.forEach { (title, body) ->
                val payload = CloudSyncManager.encodeNotePayload(
                    CloudSyncManager.NoteStyleMeta(title = title),
                    body
                )
                companionDao.insertBookmark(
                    BookmarkEntity(
                        bookId = bookId,
                        locatorJson = "{}",
                        chapterTitle = title,
                        excerpt = body.take(180),
                        note = payload,
                        isBookmark = false
                    )
                )
            }
            _statusMessage.value = "Imported ${parsed.size} Notion note(s)"
        }
    }

    fun clearStatus() {
        _statusMessage.value = null
    }

    private fun matchesShelfValue(book: BookEntity, field: MetadataShelfField, value: String): Boolean =
        when (field) {
            MetadataShelfField.AUTHOR -> book.author.equals(value, ignoreCase = true)
            MetadataShelfField.SERIES -> book.series.equals(value, ignoreCase = true)
            MetadataShelfField.GENRE -> book.genre.equals(value, ignoreCase = true)
            MetadataShelfField.PUBLISHER -> book.publisher.equals(value, ignoreCase = true)
            MetadataShelfField.YEAR -> book.year.equals(value, ignoreCase = true)
            MetadataShelfField.TAG -> book.tagsCsv.split(',').any { it.trim().equals(value, ignoreCase = true) }
        }

    private fun unknownValueFor(field: MetadataShelfField): String = when (field) {
        MetadataShelfField.AUTHOR -> "Unknown Author"
        MetadataShelfField.SERIES -> "Unknown Series"
        MetadataShelfField.GENRE -> "Unknown Genre"
        MetadataShelfField.PUBLISHER -> "Unknown Publisher"
        MetadataShelfField.YEAR -> "Unknown Year"
        MetadataShelfField.TAG -> "Unknown Tags"
    }

    private fun applyBatchField(
        book: BookEntity,
        field: MetadataShelfField,
        oldValue: String?,
        newValue: String
    ): BookEntity {
        val value = newValue.trim().ifBlank { unknownValueFor(field) }
        return when (field) {
            MetadataShelfField.AUTHOR -> book.copy(author = value)
            MetadataShelfField.SERIES -> book.copy(series = value)
            MetadataShelfField.GENRE -> book.copy(genre = value)
            MetadataShelfField.PUBLISHER -> book.copy(publisher = value)
            MetadataShelfField.YEAR -> book.copy(year = value)
            MetadataShelfField.TAG -> {
                val parts = book.tagsCsv.split(',')
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                    .toMutableList()
                if (oldValue != null) {
                    val index = parts.indexOfFirst { it.equals(oldValue, ignoreCase = true) }
                    if (index >= 0) parts[index] = value else parts.add(value)
                } else if (parts.none { it.equals(value, ignoreCase = true) }) {
                    parts.add(value)
                }
                val deduped = parts.distinctBy { it.lowercase() }
                book.copy(tagsCsv = deduped.joinToString(", "))
            }
        }
    }

    private fun countValues(
        books: List<BookEntity>,
        selector: (BookEntity) -> List<String>
    ): List<MetadataValueCount> {
        val counts = linkedMapOf<String, Pair<String, Int>>()
        books.forEach { book ->
            selector(book).map { it.trim() }.filter { it.isNotEmpty() }.forEach { raw ->
                val key = raw.lowercase()
                val existing = counts[key]
                counts[key] = if (existing == null) raw to 1 else existing.first to (existing.second + 1)
            }
        }
        return counts.values
            .map { MetadataValueCount(it.first, it.second) }
            .sortedWith { a, b -> NaturalOrderComparator.compare(a.value, b.value) }
    }

    private fun compareSeriesNumbers(a: String, b: String): Int {
        if (a.isBlank() && b.isBlank()) return 0
        if (a.isBlank()) return 1
        if (b.isBlank()) return -1
        val da = a.toDoubleOrNull()
        val db = b.toDoubleOrNull()
        return if (da != null && db != null) da.compareTo(db) else NaturalOrderComparator.compare(a, b)
    }

    private fun sortBooks(list: List<BookEntity>, sortBy: LibrarySortBy): List<BookEntity> = when (sortBy) {
        LibrarySortBy.TITLE -> list.sortedWith { a, b -> NaturalOrderComparator.compare(a.title, b.title) }
        LibrarySortBy.AUTHOR -> list.sortedWith { a, b -> NaturalOrderComparator.compare(a.author, b.author) }
        LibrarySortBy.SERIES -> list.sortedWith { a, b ->
            val seriesCmp = NaturalOrderComparator.compare(a.seriesGroupName(), b.seriesGroupName())
            if (seriesCmp != 0) seriesCmp
            else compareSeriesNumbers(a.resolvedSeriesNumber(), b.resolvedSeriesNumber())
        }
        LibrarySortBy.GENRE -> list.sortedWith { a, b -> NaturalOrderComparator.compare(a.genre, b.genre) }
        LibrarySortBy.YEAR -> list.sortedWith { a, b -> NaturalOrderComparator.compare(a.year, b.year) }
        LibrarySortBy.PUBLISHER -> list.sortedWith { a, b -> NaturalOrderComparator.compare(a.publisher, b.publisher) }
        LibrarySortBy.TIME_MODIFIED -> list.sortedBy { it.timeModified }
        LibrarySortBy.TIME_ADDED_LIBRARY -> list.sortedBy { it.timeAddedLibrary }
        LibrarySortBy.TIME_ADDED_DEVICE -> list.sortedBy { it.timeAddedDevice }
    }

    private fun groupKeyFor(
        book: BookEntity,
        g: LibraryGroupBy,
        folderNames: Map<String, String>
    ): String = when (g) {
        LibraryGroupBy.NONE -> ""
        LibraryGroupBy.TITLE -> book.title.firstOrNull()?.uppercaseChar()?.toString() ?: "#"
        LibraryGroupBy.FOLDER -> resolveFolderGroupLabel(book, folderNames)
        LibraryGroupBy.AUTHOR -> book.author.ifBlank { "Unknown Author" }
        LibraryGroupBy.SERIES -> book.seriesGroupName()
        LibraryGroupBy.GENRE -> book.genre.ifBlank { "Uncategorized" }
        LibraryGroupBy.YEAR -> book.year.ifBlank { "Unknown Year" }
        LibraryGroupBy.PUBLISHER -> book.publisher.ifBlank { "Unknown Publisher" }
    }

    private fun buildParentChildGroups(
        books: List<BookEntity>,
        group1: LibraryGroupBy,
        group2: LibraryGroupBy,
        sortBy: LibrarySortBy,
        ascending: Boolean,
        folders: List<WatchedFolderEntity>
    ): List<BookParentGroup> {
        if (group1 == LibraryGroupBy.NONE && group2 == LibraryGroupBy.NONE) {
            return listOf(BookParentGroup(title = null, children = listOf(BookChildGroup(null, books))))
        }
        val folderNames = folders.associate { it.uriString to it.displayName }

        val effectiveParent = if (group1 != LibraryGroupBy.NONE) group1 else group2
        val effectiveChild = if (group1 != LibraryGroupBy.NONE && group2 != LibraryGroupBy.NONE && group2 != group1) group2 else LibraryGroupBy.NONE

        val parentMap = books.groupBy { groupKeyFor(it, effectiveParent, folderNames) }
        val sortedParentKeys = parentMap.keys
            .sortedWith(NaturalOrderComparator)
            .let { if (ascending) it else it.reversed() }

        return sortedParentKeys.map { pKey ->
            val pBooks = parentMap[pKey].orEmpty()
            val children = if (effectiveChild == LibraryGroupBy.NONE) {
                val childSorted = sortBooks(pBooks, sortBy).let { if (ascending) it else it.reversed() }
                listOf(BookChildGroup(null, childSorted))
            } else {
                val cMap = pBooks.groupBy { groupKeyFor(it, effectiveChild, folderNames) }
                val sortedChildKeys = cMap.keys
                    .sortedWith(NaturalOrderComparator)
                    .let { if (ascending) it else it.reversed() }
                sortedChildKeys.map { cKey ->
                    val cBooks = sortBooks(cMap[cKey].orEmpty(), sortBy).let { if (ascending) it else it.reversed() }
                    BookChildGroup(cKey, cBooks)
                }
            }
            BookParentGroup(title = pKey, children = children)
        }
    }

    /**
     * Distinguishes main mounted folder vs subfolders cleanly when grouping by Folder.
     */
    private fun resolveFolderGroupLabel(book: BookEntity, folderNames: Map<String, String>): String {
        val rootUri = book.parentFolderUri
        val rootLabel = folderNames[rootUri] ?: "Single Imports"
        if (rootUri.isBlank()) return rootLabel
        val rootPath = runCatching { Uri.parse(rootUri).path?.trimEnd('/') }.getOrNull() ?: return rootLabel
        val bookParent = runCatching { File(Uri.parse(book.uriString).path ?: "").parent?.trimEnd('/') }.getOrNull() ?: return rootLabel
        if (bookParent == rootPath || !bookParent.startsWith(rootPath)) return rootLabel
        val subRel = bookParent.removePrefix(rootPath).trimStart('/')
        return if (subRel.isBlank()) rootLabel else "$rootLabel / $subRel"
    }
}
