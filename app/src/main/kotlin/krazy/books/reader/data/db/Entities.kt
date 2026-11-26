package krazy.books.reader.data.db

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "books",
    indices = [
        Index(value = ["uriString"], unique = true),
        Index(value = ["author"]),
        Index(value = ["series"]),
        Index(value = ["genre"]),
        Index(value = ["format"])
    ]
)
data class BookEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val uriString: String,
    val fileName: String,
    val parentFolderUri: String = "",
    val title: String,
    val author: String = "Unknown Author",
    val series: String = "",
    val genre: String = "",
    val publisher: String = "",
    val year: String = "",
    val tagsCsv: String = "",
    val format: String,
    val fileSizeBytes: Long = 0L,
    val coverCacheKey: String = "",
    val progressFraction: Float = 0f,
    val nativeLocatorJson: String = "{}",
    val readingTimeMs: Long = 0L,
    val pagesRead: Int = 0,
    val totalPages: Int = 1,
    val totalChapters: Int = 1,
    val wordCount: Int = 0,
    val isRfxl: Boolean = false,
    val isMissing: Boolean = false,
    val lastReadAt: Long = 0L,
    val timeModified: Long = System.currentTimeMillis(),
    val timeAddedLibrary: Long = System.currentTimeMillis(),
    val timeAddedDevice: Long = System.currentTimeMillis()
)

@Entity(tableName = "shelves")
data class ShelfEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val description: String = "",
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "book_shelf_cross_ref",
    primaryKeys = ["bookId", "shelfId"],
    foreignKeys = [
        ForeignKey(
            entity = BookEntity::class,
            parentColumns = ["id"],
            childColumns = ["bookId"],
            onDelete = ForeignKey.CASCADE
        ),
        ForeignKey(
            entity = ShelfEntity::class,
            parentColumns = ["id"],
            childColumns = ["shelfId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("shelfId")]
)
data class BookShelfCrossRef(
    val bookId: Long,
    val shelfId: Long
)

@Entity(
    tableName = "bookmarks",
    foreignKeys = [
        ForeignKey(
            entity = BookEntity::class,
            parentColumns = ["id"],
            childColumns = ["bookId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("bookId")]
)
data class BookmarkEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val bookId: Long,
    val locatorJson: String,
    val chapterTitle: String,
    val excerpt: String,
    val note: String = "",
    val highlightColorHex: Long = 0xFFDBEAFE,
    val isBookmark: Boolean = true,
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "chapter_stats",
    primaryKeys = ["bookId", "chapterIndex"],
    foreignKeys = [
        ForeignKey(
            entity = BookEntity::class,
            parentColumns = ["id"],
            childColumns = ["bookId"],
            onDelete = ForeignKey.CASCADE
        )
    ]
)
data class ChapterStatEntity(
    val bookId: Long,
    val chapterIndex: Int,
    val title: String,
    val wordCount: Int = 0,
    val estimatedPages: Int = 1,
    val readingTimeMs: Long = 0L,
    val progressFraction: Float = 0f
)

@Entity(tableName = "watched_folders")
data class WatchedFolderEntity(
    @PrimaryKey val uriString: String,
    val displayName: String,
    val lastScannedAt: Long = 0L,
    val bookCount: Int = 0
)

@Entity(
    tableName = "reading_sessions",
    foreignKeys = [
        ForeignKey(
            entity = BookEntity::class,
            parentColumns = ["id"],
            childColumns = ["bookId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("bookId")]
)
data class ReadingSessionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val bookId: Long,
    val startedAt: Long,
    val durationMs: Long,
    val pagesTurned: Int
)

@Entity(tableName = "temp_artifacts")
data class TempArtifactEntity(
    @PrimaryKey val filePath: String,
    val sourceUri: String,
    val createdAt: Long = System.currentTimeMillis()
)
