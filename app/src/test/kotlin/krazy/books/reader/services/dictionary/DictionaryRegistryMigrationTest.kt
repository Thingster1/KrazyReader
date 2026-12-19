package krazy.books.reader.services.dictionary

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class DictionaryRegistryMigrationTest {

    @Test
    fun `migrates a v1 registry without losing rows`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val file = freshDatabaseFile(context)

        val legacy = SQLiteDatabase.openOrCreateDatabase(file, null)
        legacy.execSQL(
            """
            CREATE TABLE dictionaries (
                id TEXT PRIMARY KEY NOT NULL,
                name TEXT NOT NULL,
                format TEXT NOT NULL,
                enabled INTEGER NOT NULL DEFAULT 1,
                author TEXT NOT NULL DEFAULT '',
                description TEXT NOT NULL DEFAULT '',
                language TEXT NOT NULL DEFAULT '',
                entry_count INTEGER NOT NULL DEFAULT 0,
                indexed INTEGER NOT NULL DEFAULT 1,
                sort_order INTEGER NOT NULL DEFAULT 0,
                created_at INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent()
        )
        legacy.execSQL(
            """
            CREATE TABLE dictionary_files (
                dictionary_id TEXT NOT NULL,
                role TEXT NOT NULL,
                uri TEXT NOT NULL,
                name TEXT NOT NULL,
                PRIMARY KEY (dictionary_id, role, uri)
            )
            """.trimIndent()
        )
        legacy.execSQL(
            "INSERT INTO dictionaries (id, name, format, enabled, entry_count, sort_order) " +
                "VALUES ('legacy', 'Legacy', 'STARDICT', 1, 42, 0)"
        )
        legacy.version = 1
        legacy.close()

        val registry = DictionaryRegistryDb(context)
        try {
            val records = registry.loadRecords()
            assertEquals(1, records.size)
            val record = records.single()
            assertEquals("legacy", record.id)
            assertEquals("Legacy", record.name)
            assertEquals(42, record.entryCount)
            assertEquals("", record.indexState)
            assertEquals(-1L, record.sourceSize)
            assertEquals(0L, record.sourceModified)
        } finally {
            registry.close()
        }
    }

    @Test
    fun `new index columns round trip through the registry`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        freshDatabaseFile(context)

        val registry = DictionaryRegistryDb(context)
        try {
            registry.upsertRecord(
                DictionaryRecord(
                    id = "dict",
                    name = "Dictionary",
                    format = "STARDICT",
                    enabled = true,
                    author = "Author",
                    description = "Description",
                    language = "en",
                    entryCount = 7,
                    indexed = true,
                    sortOrder = 0,
                    files = listOf(DictionaryFileRef("ifo", "file:///tmp/x.ifo", "x.ifo")),
                    indexState = "ready",
                    sourceSize = 99L,
                    sourceModified = 123L
                )
            )

            val loaded = registry.loadRecord("dict")
            requireNotNull(loaded)
            assertEquals("ready", loaded.indexState)
            assertEquals(99L, loaded.sourceSize)
            assertEquals(123L, loaded.sourceModified)
            assertEquals(1, loaded.files.size)
            assertEquals("ifo", loaded.files.single().role)
        } finally {
            registry.close()
        }
    }

    private fun freshDatabaseFile(context: Context): File {
        val directory = DictionaryRegistryDb.resolveStorageDir(context)
        directory.mkdirs()
        val file = File(directory, "krazy_dict_registry.db")
        File(file.path + "-wal").delete()
        File(file.path + "-shm").delete()
        file.delete()
        assertTrue(directory.isDirectory)
        return file
    }
}
