package krazy.books.reader.data.db

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

enum class BookStatus {
    TO_BE_READ,
    READING,
    FINISHED;

    val label: String
        get() = when (this) {
            TO_BE_READ -> "To Be Read"
            READING -> "Reading"
            FINISHED -> "Finished"
        }
}

@Entity(
    tableName = "books",
    indices = [
        Index(value = ["uriString"], unique = true),
        Index(value = ["author"]),
        Index(value = ["series"]),
        Index(value = ["genre"]),
        Index(value = ["format"]),
        Index(value = ["status"])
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
    val seriesNumber: String = "",
    val genre: String = "",
    val publisher: String = "",
    val year: String = "",
    val tagsCsv: String = "",
    val description: String = "",
    val format: String,
    val status: BookStatus = BookStatus.TO_BE_READ,
    val statusManual: Boolean = false,
    val fileSizeBytes: Long = 0L,
    val coverCacheKey: String = "",
    val coverPath: String = "",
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

private val SERIES_HASH_NUMBER_REGEX = Regex(
    """(?:#|book\s*|bk\.?\s*|vol(?:ume)?\.?\s*)(\d+(?:\.\d+)?)""",
    RegexOption.IGNORE_CASE
)
private val SERIES_TRAILING_NUMBER_REGEX = Regex("""\s+(\d+(?:\.\d+)?)\s*$""")

fun BookEntity.resolvedSeriesNumber(): String {
    val direct = seriesNumber.trim()
    if (direct.isNotEmpty()) return direct
    SERIES_HASH_NUMBER_REGEX.findAll(series).lastOrNull()?.groupValues?.getOrNull(1)?.let { return it }
    SERIES_TRAILING_NUMBER_REGEX.find(series.trim())?.groupValues?.getOrNull(1)?.let { return it }
    return ""
}

fun BookEntity.seriesGroupName(): String = series.trim().ifBlank { "Standalone" }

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
