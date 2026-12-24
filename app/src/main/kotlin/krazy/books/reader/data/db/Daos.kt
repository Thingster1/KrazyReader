package krazy.books.reader.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

data class FormatCountTuple(
    val format: String,
    val count: Int
)

data class MetadataValueCount(
    val value: String,
    val count: Int
)

@Dao
interface BookDao {
    @Query("SELECT * FROM books ORDER BY timeAddedLibrary DESC")
    fun observeAllBooks(): Flow<List<BookEntity>>

    @Query("SELECT * FROM books WHERE isMissing = 1")
    fun observeMissingBooks(): Flow<List<BookEntity>>

    @Query("SELECT format, COUNT(*) as count FROM books WHERE isMissing = 0 GROUP BY format ORDER BY count DESC")
    fun observeFormatCounts(): Flow<List<FormatCountTuple>>

    @Query("SELECT * FROM books WHERE id = :id LIMIT 1")
    fun observeBookById(id: Long): Flow<BookEntity?>

    @Query("SELECT * FROM books WHERE uriString = :uriString LIMIT 1")
    fun observeBookByUri(uriString: String): Flow<BookEntity?>

    @Query("SELECT * FROM books WHERE id = :id LIMIT 1")
    suspend fun getBookById(id: Long): BookEntity?

    @Query("SELECT * FROM books WHERE uriString = :uriString LIMIT 1")
    suspend fun getBookByUri(uriString: String): BookEntity?

    @Query("SELECT author AS value, COUNT(*) AS count FROM books WHERE isMissing = 0 AND author <> '' GROUP BY author ORDER BY author COLLATE NOCASE")
    fun observeAuthorCounts(): Flow<List<MetadataValueCount>>

    @Query("SELECT series AS value, COUNT(*) AS count FROM books WHERE isMissing = 0 AND series <> '' GROUP BY series ORDER BY series COLLATE NOCASE")
    fun observeSeriesCounts(): Flow<List<MetadataValueCount>>

    @Query("SELECT genre AS value, COUNT(*) AS count FROM books WHERE isMissing = 0 AND genre <> '' GROUP BY genre ORDER BY genre COLLATE NOCASE")
    fun observeGenreCounts(): Flow<List<MetadataValueCount>>

    @Query("SELECT publisher AS value, COUNT(*) AS count FROM books WHERE isMissing = 0 AND publisher <> '' GROUP BY publisher ORDER BY publisher COLLATE NOCASE")
    fun observePublisherCounts(): Flow<List<MetadataValueCount>>

    @Query("SELECT year AS value, COUNT(*) AS count FROM books WHERE isMissing = 0 AND year <> '' GROUP BY year ORDER BY year COLLATE NOCASE")
    fun observeYearCounts(): Flow<List<MetadataValueCount>>

    @Query(
        """
        WITH RECURSIVE split(tag, rest) AS (
            SELECT '', tagsCsv || ',' FROM books WHERE isMissing = 0 AND tagsCsv <> ''
            UNION ALL
            SELECT trim(substr(rest, 1, instr(rest, ',') - 1)), substr(rest, instr(rest, ',') + 1)
            FROM split WHERE rest <> ''
        )
        SELECT tag AS value, COUNT(*) AS count FROM split
        WHERE tag <> '' GROUP BY tag ORDER BY tag COLLATE NOCASE
        """
    )
    fun observeTagCounts(): Flow<List<MetadataValueCount>>

    @Query("SELECT * FROM books WHERE author = :value AND isMissing = 0 ORDER BY title COLLATE NOCASE")
    fun observeBooksByAuthor(value: String): Flow<List<BookEntity>>

    @Query("SELECT * FROM books WHERE series = :value AND isMissing = 0 ORDER BY title COLLATE NOCASE")
    fun observeBooksBySeries(value: String): Flow<List<BookEntity>>

    @Query("SELECT * FROM books WHERE genre = :value AND isMissing = 0 ORDER BY title COLLATE NOCASE")
    fun observeBooksByGenre(value: String): Flow<List<BookEntity>>

    @Query("SELECT * FROM books WHERE publisher = :value AND isMissing = 0 ORDER BY title COLLATE NOCASE")
    fun observeBooksByPublisher(value: String): Flow<List<BookEntity>>

    @Query("SELECT * FROM books WHERE year = :value AND isMissing = 0 ORDER BY title COLLATE NOCASE")
    fun observeBooksByYear(value: String): Flow<List<BookEntity>>

    @Query(
        """
        SELECT * FROM books WHERE isMissing = 0
        AND (',' || replace(tagsCsv, ' ', '') || ',') LIKE '%,' || replace(:value, ' ', '') || ',%'
        ORDER BY title COLLATE NOCASE
        """
    )
    fun observeBooksByTag(value: String): Flow<List<BookEntity>>

    @Query("UPDATE books SET status = :status, statusManual = :manual WHERE id = :bookId")
    suspend fun updateBookStatus(bookId: Long, status: BookStatus, manual: Boolean)

    @Query("UPDATE books SET description = :description WHERE id = :bookId")
    suspend fun updateBookDescription(bookId: Long, description: String)

    @Query("SELECT * FROM books")
    suspend fun getAllBooksSnapshot(): List<BookEntity>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertBook(book: BookEntity): Long

    @Update
    suspend fun updateBook(book: BookEntity)

    @Query(
        """
        UPDATE books
        SET progressFraction = :progress,
            nativeLocatorJson = :locatorJson,
            lastReadAt = :lastReadAt,
            readingTimeMs = readingTimeMs + :deltaTimeMs,
            pagesRead = :pagesRead,
            totalPages = :totalPages,
            totalChapters = :totalChapters
        WHERE id = :bookId
        """
    )
    suspend fun updateReadingProgress(
        bookId: Long,
        progress: Float,
        locatorJson: String,
        lastReadAt: Long,
        deltaTimeMs: Long,
        pagesRead: Int,
        totalPages: Int,
        totalChapters: Int
    )

    @Query("UPDATE books SET isMissing = :missing WHERE id = :bookId")
    suspend fun setBookMissing(bookId: Long, missing: Boolean)

    @Query("DELETE FROM books WHERE id = :bookId")
    suspend fun deleteBookById(bookId: Long)

    @Query("DELETE FROM books WHERE parentFolderUri = :folderUri")
    suspend fun deleteBooksByFolder(folderUri: String)

    @Query("DELETE FROM books WHERE isMissing = 1")
    suspend fun deleteAllMissingBooks()
}

@Dao
interface ShelfDao {
    @Query("SELECT * FROM shelves ORDER BY name ASC")
    fun observeAllShelves(): Flow<List<ShelfEntity>>

    @Query(
        """
        SELECT DISTINCT b.* FROM books b
        INNER JOIN book_shelf_cross_ref ref ON b.id = ref.bookId
        WHERE ref.shelfId = :shelfId AND b.isMissing = 0
        ORDER BY b.title ASC
        """
    )
    fun observeBooksInShelf(shelfId: Long): Flow<List<BookEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertShelf(shelf: ShelfEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun addBookToShelf(crossRef: BookShelfCrossRef)

    @Query("SELECT shelfId FROM book_shelf_cross_ref WHERE bookId = :bookId")
    fun observeShelfIdsForBook(bookId: Long): Flow<List<Long>>

    @Query("DELETE FROM book_shelf_cross_ref WHERE bookId = :bookId AND shelfId = :shelfId")
    suspend fun removeBookFromShelf(bookId: Long, shelfId: Long)

    @Query("DELETE FROM shelves WHERE id = :shelfId")
    suspend fun deleteShelf(shelfId: Long)
}

@Dao
interface CompanionDao {
    @Query("SELECT * FROM bookmarks WHERE bookId = :bookId ORDER BY createdAt DESC")
    fun observeBookmarksForBook(bookId: Long): Flow<List<BookmarkEntity>>

    @Query("SELECT * FROM bookmarks WHERE bookId = :bookId AND isBookmark = 0 ORDER BY createdAt DESC")
    fun observeNotesForBook(bookId: Long): Flow<List<BookmarkEntity>>

    @Query("SELECT * FROM bookmarks ORDER BY createdAt DESC")
    fun observeAllBookmarks(): Flow<List<BookmarkEntity>>

    @Query("SELECT * FROM bookmarks WHERE isBookmark = 0 ORDER BY createdAt DESC")
    fun observeAllNotes(): Flow<List<BookmarkEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertBookmark(bookmark: BookmarkEntity): Long

    @Query("DELETE FROM bookmarks WHERE id = :id")
    suspend fun deleteBookmark(id: Long)

    @Query("SELECT * FROM chapter_stats WHERE bookId = :bookId ORDER BY chapterIndex ASC")
    fun observeChapterStats(bookId: Long): Flow<List<ChapterStatEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertChapterStats(stats: List<ChapterStatEntity>)

    @Insert
    suspend fun insertReadingSession(session: ReadingSessionEntity)

    @Query("SELECT * FROM reading_sessions ORDER BY startedAt DESC LIMIT 200")
    fun observeRecentSessions(): Flow<List<ReadingSessionEntity>>

    @Query("DELETE FROM reading_sessions WHERE bookId = :bookId")
    suspend fun deleteReadingSessionsForBook(bookId: Long)

    @Query("DELETE FROM reading_sessions")
    suspend fun deleteAllReadingSessions()
}

@Dao
interface FolderWatcherDao {
    @Query("SELECT * FROM watched_folders ORDER BY displayName ASC")
    fun observeWatchedFolders(): Flow<List<WatchedFolderEntity>>

    @Query("SELECT * FROM watched_folders")
    suspend fun getAllFoldersSnapshot(): List<WatchedFolderEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertFolder(folder: WatchedFolderEntity)

    @Query("DELETE FROM watched_folders WHERE uriString = :uriString")
    suspend fun deleteFolder(uriString: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun trackTempArtifact(artifact: TempArtifactEntity)

    @Query("SELECT * FROM temp_artifacts")
    suspend fun getAllTempArtifacts(): List<TempArtifactEntity>

    @Query("DELETE FROM temp_artifacts WHERE filePath = :path")
    suspend fun deleteTempArtifact(path: String)
}
