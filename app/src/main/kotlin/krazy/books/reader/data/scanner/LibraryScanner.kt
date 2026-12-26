package krazy.books.reader.data.scanner

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Process
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import androidx.documentfile.provider.DocumentFile
import krazy.books.reader.data.db.BookDao
import krazy.books.reader.data.db.BookEntity
import krazy.books.reader.data.db.FolderWatcherDao
import krazy.books.reader.data.db.WatchedFolderEntity
import krazy.books.reader.model.BookFormat
import krazy.books.reader.model.FormatSniffer
import krazy.books.reader.services.permissions.AppPermissions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import java.io.File

data class ScanSummary(
    val addedCount: Int,
    val missingBooks: List<BookEntity>
)

class LibraryScanner(
    private val context: Context,
    private val bookDao: BookDao,
    private val folderWatcherDao: FolderWatcherDao
) {

    suspend fun importSingleBook(uri: Uri, takePermission: Boolean = true): BookEntity? =
        withContext(Dispatchers.IO) {
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
            runCatching {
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
                    return@runCatching existing
                }
                val fileOverride = if (uri.scheme == "file" && uri.path != null) File(uri.path!!) else null
                val entity = extractBookEntity(
                    uri = uri,
                    parentFolderUri = "",
                    fileNameOverride = fileOverride?.name,
                    sizeOverride = fileOverride?.length(),
                    modifiedOverride = fileOverride?.lastModified()
                ) ?: return@runCatching null
                val id = bookDao.insertBook(entity)
                if (id > 0) entity.copy(id = id) else bookDao.getBookByUri(uri.toString())
            }.getOrNull()
        }

    suspend fun addAndScanWatchedFolder(folderUri: Uri): ScanSummary = withContext(Dispatchers.IO) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
        if (folderUri.scheme == "content") {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    folderUri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
        }
        val displayName = runCatching { resolveFolderDisplayName(folderUri) }.getOrNull() ?: "Watched Folder"
        runCatching {
            folderWatcherDao.upsertFolder(
                WatchedFolderEntity(
                    uriString = folderUri.toString(),
                    displayName = displayName,
                    lastScannedAt = System.currentTimeMillis(),
                    bookCount = 0
                )
            )
        }
        scanFolders(listOf(folderUri.toString()))
    }

    suspend fun removeWatchedFolder(folderUriString: String) = withContext(Dispatchers.IO) {
        folderWatcherDao.deleteFolder(folderUriString)
        bookDao.deleteBooksByFolder(folderUriString)
    }

    suspend fun scanAllWatchedFolders(): ScanSummary = withContext(Dispatchers.IO) {
        val folders = runCatching {
            folderWatcherDao.getAllFoldersSnapshot().map { it.uriString }
        }.getOrDefault(emptyList())
        scanFolders(folders)
    }

    suspend fun scanFolders(folderUris: List<String>): ScanSummary = withContext(SCAN_DISPATCHER) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
        val added = coroutineScope {
            folderUris.map { folderStr ->
                async(SCAN_DISPATCHER) {
                    try {
                        scanSingleFolder(folderStr)
                    } catch (t: Throwable) {
                        if (t is kotlinx.coroutines.CancellationException) throw t
                        0
                    }
                }
            }
                .awaitAll()
                .sum()
        }

        if (added > 0) {
            runCatching {
                AppPermissions.notifyScanComplete(
                    context = context,
                    addedCount = added,
                    folderCount = folderUris.size
                )
            }
        }
        val missing = runCatching { detectMissingFiles() }.getOrDefault(emptyList())
        ScanSummary(addedCount = added, missingBooks = missing)
    }

    private suspend fun scanSingleFolder(folderStr: String): Int {
        val folderUri = runCatching { Uri.parse(folderStr) }.getOrNull() ?: return 0
        var added = 0
        var folderBookCount = 0

        if (folderUri.scheme == "file" || folderUri.scheme == null) {
            val rootDir = File(folderUri.path ?: folderStr)
            if (!rootDir.exists() || !rootDir.isDirectory) return 0
            walkLocalDirectory(rootDir) { file ->
                runCatching {
                    val fileUri = Uri.fromFile(file)
                    val uriStr = fileUri.toString()
                    val existing = bookDao.getBookByUri(uriStr)
                    if (existing == null) {
                        val entity = extractBookEntity(
                            uri = fileUri,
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
            }
            runCatching {
                folderWatcherDao.upsertFolder(
                    WatchedFolderEntity(
                        uriString = folderStr,
                        displayName = rootDir.name.ifBlank { folderStr },
                        lastScannedAt = System.currentTimeMillis(),
                        bookCount = folderBookCount
                    )
                )
            }
        } else {
            val root = runCatching { DocumentFile.fromTreeUri(context, folderUri) }.getOrNull() ?: return 0
            walkDocumentTree(root) { file ->
                runCatching {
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
            }
            runCatching {
                folderWatcherDao.upsertFolder(
                    WatchedFolderEntity(
                        uriString = folderStr,
                        displayName = root.name ?: folderStr,
                        lastScannedAt = System.currentTimeMillis(),
                        bookCount = folderBookCount
                    )
                )
            }
        }
        return added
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

    private fun resolveFolderDisplayName(folderUri: Uri): String {
        if (folderUri.scheme == "file" || folderUri.scheme == null) {
            val f = File(folderUri.path ?: folderUri.toString())
            val canonical = runCatching { f.canonicalPath }.getOrDefault(f.path)
            return if (canonical.endsWith("/emulated/0")) "0 (Device Storage)"
            else f.name.ifBlank { canonical }
        }
        val docTree = runCatching { DocumentFile.fromTreeUri(context, folderUri) }.getOrNull()
        return runCatching { docTree?.name }.getOrNull() ?: folderUri.lastPathSegment ?: "Watched Folder"
    }

    private fun checkUriAccessible(uri: Uri): Boolean {
        return runCatching {
            if (uri.scheme == "file" || uri.scheme == null) {
                uri.path?.let { File(it).exists() } ?: false
            } else {
                context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { true } ?: false
            }
        }.getOrDefault(false)
    }

    private suspend fun walkLocalDirectory(root: File, onFile: suspend (File) -> Unit) {
        val pending = ArrayDeque<File>()
        val visited = HashSet<String>()
        pending.add(root)
        var inspected = 0
        while (pending.isNotEmpty() && inspected++ < MAX_WALK_ENTRIES) {
            val dir = pending.removeFirst()
            val key = runCatching { dir.canonicalPath }.getOrDefault(dir.absolutePath)
            if (!visited.add(key)) continue
            val children = runCatching { dir.listFiles() }.getOrNull() ?: continue
            for (child in children) {
                runCatching {
                    if (child.name.startsWith(".")) return@runCatching
                    if (child.isDirectory) {
                        pending.add(child)
                    } else if (child.isFile) {
                        if (isSupportedFile(child.name)) {
                            runCatching { onFile(child) }
                        }
                    }
                }
            }
        }
    }

    private suspend fun walkDocumentTree(root: DocumentFile, onFile: suspend (DocumentFile) -> Unit) {
        val pending = ArrayDeque<DocumentFile>()
        val visited = HashSet<String>()
        pending.add(root)
        var inspected = 0
        while (pending.isNotEmpty() && inspected++ < MAX_WALK_ENTRIES) {
            val dir = pending.removeFirst()
            val key = runCatching { dir.uri.toString() }.getOrNull()
            if (key != null && !visited.add(key)) continue
            val children = runCatching { dir.listFiles() }.getOrNull() ?: continue
            for (child in children) {
                runCatching {
                    if (child.isDirectory) {
                        pending.add(child)
                    } else if (child.isFile) {
                        if (isSupportedFile(child.name)) {
                            runCatching { onFile(child) }
                        }
                    }
                }
            }
        }
    }

    private fun isSupportedFile(name: String?): Boolean {
        val ext = name?.substringAfterLast('.', "")?.lowercase().orEmpty()
        if (ext == "m3u" || ext == "m3u8") return false
        return ext in BookFormat.allSupportedExtensions
    }

    private fun resolveMimeType(fileName: String?, uri: Uri): String? {
        val ext = fileName?.substringAfterLast('.', "")?.lowercase().orEmpty()
        if (ext.isNotBlank()) {
            runCatching { MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) }
                .getOrNull()?.let { return it }
        }
        return runCatching { context.contentResolver.getType(uri) }.getOrNull()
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
        val format = runCatching {
            FormatSniffer.sniff(
                resolver = resolver,
                uri = uri,
                explicitMime = resolveMimeType(fileName, uri),
                displayNameOverride = fileName
            )
        }.getOrNull() ?: return null

        val sizeBytes = sizeOverride ?: querySizeBytes(uri)
        val now = System.currentTimeMillis()
        val fallbackTitle = fileName.substringBeforeLast('.').ifBlank { fileName }
        val extracted = runCatching {
            LibraryMetadataExtractor.extract(context, uri, format, fallbackTitle)
        }.getOrElse {
            ExtractedLibraryMetadata(title = fallbackTitle)
        }
        val resolvedCover = runCatching {
            CoverResolver.resolveReference(context, uri, format)
        }.getOrNull()
        val coverPath = resolvedCover?.entryPath?.takeIf { it.isNotBlank() } ?: extracted.coverPath
        val coverCacheKey = "${uri}|${format.name}|$coverPath"

        return BookEntity(
            uriString = uri.toString(),
            fileName = fileName,
            parentFolderUri = parentFolderUri,
            title = extracted.title,
            author = extracted.author,
            series = extracted.series,
            seriesNumber = extracted.seriesNumber,
            genre = extracted.genre,
            publisher = extracted.publisher,
            year = extracted.year,
            tagsCsv = extracted.tagsCsv,
            description = extracted.description,
            format = format.name,
            status = krazy.books.reader.data.db.BookStatus.TO_BE_READ,
            statusManual = false,
            fileSizeBytes = sizeBytes,
            coverCacheKey = coverCacheKey,
            coverPath = coverPath,
            totalPages = extracted.totalPages,
            totalChapters = extracted.totalChapters,
            timeModified = modifiedOverride?.takeIf { it > 0 } ?: now,
            timeAddedLibrary = now,
            timeAddedDevice = modifiedOverride?.takeIf { it > 0 } ?: now
        )
    }

    private fun querySizeBytes(uri: Uri): Long {
        if (uri.scheme == "file" && uri.path != null) {
            return runCatching { File(uri.path!!).length() }.getOrDefault(0L)
        }
        return runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getLong(0) else 0L
            } ?: 0L
        }.getOrDefault(0L)
    }

    private companion object {
        val SCAN_DISPATCHER = Dispatchers.IO.limitedParallelism(4)
        const val MAX_WALK_ENTRIES = 200_000
    }
}
