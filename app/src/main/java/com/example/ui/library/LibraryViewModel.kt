package com.example.ui.library

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.FolioApplication
import com.example.data.db.BookEntity
import com.example.data.db.BookShelfCrossRef
import com.example.data.db.FormatCountTuple
import com.example.data.db.ShelfEntity
import com.example.model.BookFormat
import com.example.model.LibraryBgMode
import com.example.model.LibrarySettings
import com.example.model.LibrarySortBy
import com.example.model.LibraryViewMode
import com.example.model.Locator
import com.example.services.sync.CloudProvider
import com.example.services.sync.CloudSyncManager
import com.example.ui.components.MetadataShelfField
import com.example.ui.components.ShelfLinkQuery
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

class LibraryViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as FolioApplication
    private val bookDao = app.database.bookDao()
    private val shelfDao = app.database.shelfDao()
    private val companionDao = app.database.companionDao()
    private val folderDao = app.database.folderWatcherDao()
    private val settingsRepo = app.settingsRepository
    private val scanner = app.libraryScanner
    private val json = Json { ignoreUnknownKeys = true }

    val librarySettings: StateFlow<LibrarySettings> = settingsRepo.librarySettings
    val securitySettings = settingsRepo.securitySettings

    val allBooks = bookDao.observeAllBooks()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val missingBooks = bookDao.observeMissingBooks()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val formatCounts: StateFlow<List<FormatCountTuple>> = bookDao.observeFormatCounts()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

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

    private val _activeShelfLink = MutableStateFlow<ShelfLinkQuery?>(null)
    val activeShelfLink = _activeShelfLink.asStateFlow()

    private val _activeCustomShelfId = MutableStateFlow<Long?>(null)
    val activeCustomShelfId = _activeCustomShelfId.asStateFlow()

    private val _statusMessage = MutableStateFlow<String?>(null)
    val statusMessage = _statusMessage.asStateFlow()

    private val _showMissingFilesPopup = MutableStateFlow(false)
    val showMissingFilesPopup = _showMissingFilesPopup.asStateFlow()

    private val _isScanning = MutableStateFlow(false)
    val isScanning = _isScanning.asStateFlow()

    @OptIn(ExperimentalCoroutinesApi::class)
    private val customShelfBooks = _activeCustomShelfId.flatMapLatest { shelfId ->
        if (shelfId == null) allBooks else shelfDao.observeBooksInShelf(shelfId)
    }

    val displayedBooks: StateFlow<List<BookEntity>> = combine(
        customShelfBooks,
        librarySettings,
        _searchQuery,
        _activeShelfLink
    ) { books, settings, query, shelfLink ->
        var filtered = books.filter { !it.isMissing }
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
        val sorted = when (settings.sortBy) {
            LibrarySortBy.TITLE -> filtered.sortedBy { it.title.lowercase() }
            LibrarySortBy.AUTHOR -> filtered.sortedBy { it.author.lowercase() }
            LibrarySortBy.SERIES -> filtered.sortedBy { it.series.lowercase() }
            LibrarySortBy.GENRE -> filtered.sortedBy { it.genre.lowercase() }
            LibrarySortBy.YEAR -> filtered.sortedBy { it.year }
            LibrarySortBy.PUBLISHER -> filtered.sortedBy { it.publisher.lowercase() }
            LibrarySortBy.TIME_MODIFIED -> filtered.sortedBy { it.timeModified }
            LibrarySortBy.TIME_ADDED_LIBRARY -> filtered.sortedBy { it.timeAddedLibrary }
            LibrarySortBy.TIME_ADDED_DEVICE -> filtered.sortedBy { it.timeAddedDevice }
        }
        if (settings.sortAscending) sorted else sorted.reversed()
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    fun setSearchQuery(q: String) {
        _searchQuery.value = q
    }

    fun openShelfLink(link: ShelfLinkQuery?) {
        _activeShelfLink.value = link
        _activeCustomShelfId.value = null
    }

    fun selectCustomShelf(shelfId: Long?) {
        _activeCustomShelfId.value = shelfId
        _activeShelfLink.value = null
    }

    fun updateViewMode(mode: LibraryViewMode) {
        viewModelScope.launch { settingsRepo.updateLibrarySettings { it.copy(viewMode = mode) } }
    }

    fun updateSort(sortBy: LibrarySortBy, ascending: Boolean) {
        viewModelScope.launch {
            settingsRepo.updateLibrarySettings { it.copy(sortBy = sortBy, sortAscending = ascending) }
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

    fun assignBookToShelf(bookId: Long, shelfId: Long) {
        viewModelScope.launch {
            shelfDao.addBookToShelf(BookShelfCrossRef(bookId, shelfId))
        }
    }

    /**
     * Retains timeModified for metadata editing as required by Library manager spec.
     */
    fun updateBookMetadata(book: BookEntity) {
        viewModelScope.launch {
            bookDao.updateBook(book.copy(timeModified = System.currentTimeMillis()))
            _statusMessage.value = "Updated metadata for \"${book.title}\""
        }
    }

    fun downloadRemoteBook(url: String) {
        viewModelScope.launch {
            val fileName = url.substringAfterLast('/').substringBefore('?').ifBlank { "remote_book.epub" }
            val dest = File(app.filesDir, "remote/$fileName").apply { parentFile?.mkdirs() }
            _statusMessage.value = "Streaming download started..."
            val res = CloudSyncManager.downloadWithResume(url, dest)
            res.onSuccess { file ->
                importBookUri(Uri.fromFile(file))
            }.onFailure { err ->
                _statusMessage.value = "Stream error: ${err.message}"
            }
        }
    }

    fun syncCloud(provider: CloudProvider, endpoint: String, token: String) {
        viewModelScope.launch {
            val res = CloudSyncManager.syncReadingData(
                provider = provider,
                endpointOrFolder = endpoint,
                bearerToken = token,
                books = allBooks.value,
                bookmarks = allBookmarks.value
            )
            _statusMessage.value = res.getOrElse { "Sync failed: ${it.message}" }
        }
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

    fun clearStatus() {
        _statusMessage.value = null
    }
}
