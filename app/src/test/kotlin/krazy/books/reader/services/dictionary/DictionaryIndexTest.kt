package krazy.books.reader.services.dictionary

import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class DictionaryIndexTest {

    private val tempDirs = mutableListOf<File>()

    private fun tempDir(): File = Files.createTempDirectory("kdx-test").toFile().apply {
        mkdirs()
        tempDirs.add(this)
    }

    @After
    fun cleanupTempDirs() {
        tempDirs.forEach { runCatching { it.deleteRecursively() } }
        tempDirs.clear()
    }

    private fun build(
        dir: File,
        vararg entries: Pair<String, LongArray>
    ): File {
        val builder = DictionaryIndexBuilder(
            dir,
            DICTIONARY_INDEX_KIND_SPARSE,
            DictionaryFormat.STARDICT,
            1_234L,
            5_678L
        )
        entries.forEach { (key, payload) -> builder.add(key, payload) }
        val target = File(dir, "sample.kdx")
        assertTrue(builder.build(target))
        return target
    }

    @Test
    fun `builder round trips keys payload and header metadata`() {
        val dir = tempDir()
        val file = build(
            dir,
            "apple" to longArrayOf(10),
            "Banana" to longArrayOf(20),
            "cherry" to longArrayOf(30)
        )
        val index = DictionaryIndex.open(file)
        requireNotNull(index)
        index.use {
            assertEquals(3, it.count)
            assertEquals(DictionaryFormat.STARDICT, it.format)
            assertEquals(DICTIONARY_INDEX_KIND_SPARSE, it.kind)
            assertEquals(1_234L, it.sourceSize)
            assertEquals(5_678L, it.sourceModified)

            assertEquals("apple", it.recordAt(0)?.original)
            assertEquals("Banana", it.recordAt(1)?.original)
            assertEquals(20L, it.recordAt(1)?.payload?.get(0))
            assertNull(it.recordAt(3))
        }
    }

    @Test
    fun `lower bound anchor and prefix use folded keys`() {
        val dir = tempDir()
        val file = build(
            dir,
            "apple" to longArrayOf(0),
            "banana" to longArrayOf(1),
            "cherry" to longArrayOf(2)
        )
        DictionaryIndex.open(file)!!.use { index ->
            val banana = collationKey("BANANA").toByteArray()
            assertEquals(1, index.lowerBound(banana))
            assertEquals(1, index.anchor(banana)?.first ?: -1)
            assertEquals("banana", index.anchor(banana)?.second?.original)

            val blueberry = collationKey("blueberry").toByteArray()
            assertEquals(1, index.anchor(blueberry)?.first ?: -1)
            assertEquals("banana", index.anchor(blueberry)?.second?.original)

            val b = index.prefixEntries(collationKey("b").toByteArray(), 10)
            assertEquals(listOf("banana"), b.map { it.original })

            val ba = index.prefixEntries(collationKey("ba").toByteArray(), 10)
            assertArrayEquals(longArrayOf(1), ba.single().payload)
        }
    }

    @Test
    fun `candidate blocks include the preceding anchor`() {
        val dir = tempDir()
        val file = build(
            dir,
            "apple" to longArrayOf(0),
            "banana" to longArrayOf(1),
            "cherry" to longArrayOf(2)
        )
        DictionaryIndex.open(file)!!.use { index ->
            val candidates = index.candidateBlocks(collationKey("banana").toByteArray(), 16)
            assertEquals(listOf("apple", "banana"), candidates.map { it.original })
        }
    }

    @Test
    fun `cancelled build leaves no target or run files`() {
        val dir = tempDir()
        val builder = DictionaryIndexBuilder(
            dir,
            DICTIONARY_INDEX_KIND_ENTRY,
            DictionaryFormat.BABYLON,
            1L,
            1L
        )
        builder.add("apple", longArrayOf(7))
        val target = File(dir, "cancelled.kdx")
        assertFalse(builder.build(target) { false })
        assertFalse(target.exists())
        assertFalse(dir.listFiles().orEmpty().any { it.name.startsWith("kdx_run_") })
    }

    @Test
    fun `cancel discards pending entries`() {
        val dir = tempDir()
        val builder = DictionaryIndexBuilder(
            dir,
            DICTIONARY_INDEX_KIND_ENTRY,
            DictionaryFormat.BABYLON,
            1L,
            1L
        )
        builder.add("apple", longArrayOf(7))
        builder.cancel()
        assertFalse(builder.build(File(dir, "empty.kdx")))
        assertEquals(0, dir.listFiles().orEmpty().size)
    }
}
