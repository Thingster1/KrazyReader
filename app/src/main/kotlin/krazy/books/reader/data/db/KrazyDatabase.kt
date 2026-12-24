package krazy.books.reader.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverter
import androidx.room.TypeConverters
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

class KrazyConverters {
    @TypeConverter
    fun fromBookStatus(value: BookStatus): String = value.name

    @TypeConverter
    fun toBookStatus(value: String?): BookStatus =
        runCatching { BookStatus.valueOf(value.orEmpty()) }.getOrDefault(BookStatus.TO_BE_READ)
}

@Database(
    entities = [
        BookEntity::class,
        ShelfEntity::class,
        BookShelfCrossRef::class,
        BookmarkEntity::class,
        ChapterStatEntity::class,
        WatchedFolderEntity::class,
        ReadingSessionEntity::class,
        TempArtifactEntity::class
    ],
    version = 3,
    exportSchema = false
)
@TypeConverters(KrazyConverters::class)
abstract class KrazyDatabase : RoomDatabase() {
    abstract fun bookDao(): BookDao
    abstract fun shelfDao(): ShelfDao
    abstract fun companionDao(): CompanionDao
    abstract fun folderWatcherDao(): FolderWatcherDao

    companion object {
        @Volatile
        private var INSTANCE: KrazyDatabase? = null

        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE books ADD COLUMN description TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE books ADD COLUMN status TEXT NOT NULL DEFAULT 'TO_BE_READ'")
                db.execSQL("ALTER TABLE books ADD COLUMN statusManual INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE books ADD COLUMN coverPath TEXT NOT NULL DEFAULT ''")
                db.execSQL(
                    """
                    UPDATE books SET status = CASE
                        WHEN progressFraction > 0 OR lastReadAt > 0 THEN 'READING'
                        ELSE 'TO_BE_READ'
                    END
                    """.trimIndent()
                )
            }
        }

        private val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE books ADD COLUMN seriesNumber TEXT NOT NULL DEFAULT ''")
            }
        }

        fun getInstance(context: Context): KrazyDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    KrazyDatabase::class.java,
                    "krazy_library.db"
                )
                    .addMigrations(MIGRATION_1_2, MIGRATION_2_3)
                    .build()
                    .also { INSTANCE = it }
            }
        }
    }
}
