package com.example.data.scanner

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Process
import android.provider.OpenableColumns
import androidx.documentfile.provider.DocumentFile
import com.example.data.db.BookDao
import com.example.data.db.BookEntity
import com.example.data.db.FolderWatcherDao
import com.example.data.db.WatchedFolderEntity
import com.example.engine.reflowable.MobiParser
import com.example.model.BookFormat
import com.example.model.FormatSniffer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class ScanSummary(
    val addedCount: Int,
    val missingBooks: List<BookEntity>
)

/**
 * Background library scanner operating at THREAD_PRIORITY_BACKGROUND.
 * Writes incrementally to Room DB while UI observes reactive Flows,
 * takes persistent SAF URI permissions, and detects missing files after scan completion.
 */
class LibraryScanner(
    private val context: Context,
    private val bookDao: BookDao,
    private val folderWatcherDao: FolderWatcherDao
) {

    suspend fun importSingleBook(uri: Uri, takePermission: Boolean = true): BookEntity? =
        withContext(Dispatchers.IO) {
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
            if (takePermission && uri.scheme == "content") {
                runCatching {
                    context.contentResolver.takePersistableUriPermission(
                        uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
                }
            }
            val existing = bookDao.getBookByUri(uri.toString())
            if (existing != null) {
                if (existing.isMissing) bookDao.setBookMissing(existing.id, false)
                return@withContext existing
            }
            val entity = extractBookEntity(uri, parentFolderUri = "") ?: return@withContext null
            val id = bookDao.insertBook(entity)
            if (id > 0) entity.copy(id = id) else bookDao.getBookByUri(uri.toString())
        }

    suspend fun addAndScanWatchedFolder(treeUri: Uri): ScanSummary = withContext(Dispatchers.IO) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
        runCatching {
            context.contentResolver.takePersistableUriPermission(
                treeUri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        }
        val docTree = DocumentFile.fromTreeUri(context, treeUri)
        val displayName = docTree?.name ?: treeUri.lastPathSegment ?: "Watched Folder"
        folderWatcherDao.upsertFolder(
            WatchedFolderEntity(
                uriString = treeUri.toString(),
                displayName = displayName,
                lastScannedAt = System.currentTimeMillis(),
                bookCount = 0
            )
        )
        scanFolders(listOf(treeUri.toString()))
    }

    suspend fun scanAllWatchedFolders(): ScanSummary = withContext(Dispatchers.IO) {
        val folders = folderWatcherDao.getAllFoldersSnapshot().map { it.uriString }
        scanFolders(folders)
    }

    suspend fun scanFolders(folderUris: List<String>): ScanSummary = withContext(Dispatchers.IO) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
        var added = 0
        for (folderStr in folderUris) {
            val treeUri = runCatching { Uri.parse(folderStr) }.getOrNull() ?: continue
            val root = DocumentFile.fromTreeUri(context, treeUri) ?: continue
            var folderBookCount = 0
            walkDocumentTree(root) { file ->
                val uriStr = file.uri.toString()
                val existing = bookDao.getBookByUri(uriStr)
                if (existing == null) {
                    val entity = extractBookEntity(
                        uri = file.uri,
                        parentFolderUri = folderStr,
                        fileNameOverride = file.name,
                        sizeOverride = file.length(),
                        modifiedOverride = file.lastModified()
                    )
                    if (entity != null) {
                        bookDao.insertBook(entity)
                        added++
                        folderBookCount++
                    }
                } else {
                    if (existing.isMissing) bookDao.setBookMissing(existing.id, false)
                    folderBookCount++
                }
            }
            folderWatcherDao.upsertFolder(
                WatchedFolderEntity(
                    uriString = folderStr,
                    displayName = root.name ?: folderStr,
                    lastScannedAt = System.currentTimeMillis(),
                    bookCount = folderBookCount
                )
            )
        }

        val missing = detectMissingFiles()
        ScanSummary(addedCount = added, missingBooks = missing)
    }

    suspend fun detectMissingFiles(): List<BookEntity> = withContext(Dispatchers.IO) {
        val all = bookDao.getAllBooksSnapshot()
        val missing = mutableListOf<BookEntity>()
        for (book in all) {
            val uri = runCatching { Uri.parse(book.uriString) }.getOrNull()
            val exists = if (uri == null) false else checkUriAccessible(uri)
            if (!exists) {
                if (!book.isMissing) bookDao.setBookMissing(book.id, true)
                missing.add(book.copy(isMissing = true))
            } else if (book.isMissing) {
                bookDao.setBookMissing(book.id, false)
            }
        }
        missing
    }

    private fun checkUriAccessible(uri: Uri): Boolean {
        return runCatching {
            if (uri.scheme == "file") {
                uri.path?.let { java.io.File(it).exists() } ?: false
            } else {
                context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { true } ?: false
            }
        }.getOrDefault(false)
    }

    private suspend fun walkDocumentTree(dir: DocumentFile, onFile: suspend (DocumentFile) -> Unit) {
        val children = runCatching { dir.listFiles() }.getOrNull() ?: return
        for (child in children) {
            if (child.isDirectory) {
                walkDocumentTree(child, onFile)
            } else if (child.isFile) {
                val ext = child.name?.substringAfterLast('.', "")?.lowercase().orEmpty()
                if (ext in BookFormat.allSupportedExtensions) {
                    onFile(child)
                }
            }
        }
    }

    private fun extractBookEntity(
        uri: Uri,
        parentFolderUri: String,
        fileNameOverride: String? = null,
        sizeOverride: Long? = null,
        modifiedOverride: Long? = null
    ): BookEntity? {
        val resolver = context.contentResolver
        val fileName = fileNameOverride ?: FormatSniffer.resolveDisplayName(resolver, uri) ?: "Book"
        val format = FormatSniffer.sniff(resolver, uri, displayNameOverride = fileName) ?: return null

        val sizeBytes = sizeOverride ?: querySizeBytes(uri)
        val now = System.currentTimeMillis()
        var title = fileName.substringBeforeLast('.').ifBlank { fileName }
        var author = "Unknown Author"
        var publisher = ""
        var genre = ""
        var year = ""

        if (format == BookFormat.MOBI) {
            runCatching {
                val mobiMeta = MobiParser.extractMetadataOnly(resolver, uri, title).metadata
                title = mobiMeta.title
                author = mobiMeta.author
                publisher = mobiMeta.publisher
                genre = mobiMeta.genre
                year = mobiMeta.year
            }
        }

        return BookEntity(
            uriString = uri.toString(),
            fileName = fileName,
            parentFolderUri = parentFolderUri,
            title = title,
            author = author,
            genre = genre,
            publisher = publisher,
            year = year,
            format = format.name,
            fileSizeBytes = sizeBytes,
            coverCacheKey = "${uri}_${format.name}",
            timeModified = modifiedOverride?.takeIf { it > 0 } ?: now,
            timeAddedLibrary = now,
            timeAddedDevice = modifiedOverride?.takeIf { it > 0 } ?: now
        )
    }

    private fun querySizeBytes(uri: Uri): Long {
        return runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getLong(0) else 0L
            } ?: 0L
        }.getOrDefault(0L)
    }
}
