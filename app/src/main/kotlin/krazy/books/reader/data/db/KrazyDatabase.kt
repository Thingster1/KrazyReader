package krazy.books.reader.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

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
    version = 1,
    exportSchema = false
)
abstract class KrazyDatabase : RoomDatabase() {
    abstract fun bookDao(): BookDao
    abstract fun shelfDao(): ShelfDao
    abstract fun companionDao(): CompanionDao
    abstract fun folderWatcherDao(): FolderWatcherDao

    companion object {
        @Volatile
        private var INSTANCE: KrazyDatabase? = null

        fun getInstance(context: Context): KrazyDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    KrazyDatabase::class.java,
                    "krazy_library.db"
                ).build().also { INSTANCE = it }
            }
        }
    }
}
