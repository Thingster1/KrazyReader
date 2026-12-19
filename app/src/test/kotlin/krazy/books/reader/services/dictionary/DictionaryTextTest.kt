package krazy.books.reader.services.dictionary

import android.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class DictionaryTextTest {

    @Test
    fun `collation key folds case and strips diacritics`() {
        assertEquals("cafe", collationKey("Café"))
        assertEquals(collationKey("naive"), collationKey("NAÏVE"))
        assertEquals("straße", collationKey("Straße"))
    }

    @Test
    fun `compare bytes is unsigned lexicographic`() {
        assertTrue(compareBytes(byteArrayOf(1, 2), byteArrayOf(1, 3)) < 0)
        assertTrue(compareBytes(byteArrayOf(1, 3), byteArrayOf(1, 2)) > 0)
        assertEquals(0, compareBytes(byteArrayOf(1, 2), byteArrayOf(1, 2)))
        assertTrue(compareBytes(byteArrayOf(1), byteArrayOf(1, 0)) < 0)
    }

    @Test
    fun `startsWithBytes respects prefix length`() {
        assertTrue("banana".toByteArray().startsWithBytes("ban".toByteArray()))
        assertTrue("ban".toByteArray().startsWithBytes("banana".toByteArray()).not())
        assertTrue("".toByteArray().startsWithBytes(ByteArray(0)))
    }

    @Test
    fun `decode dict number handles plain decimal`() {
        assertEquals(123L, decodeDictNumber("123"))
        assertEquals(-5L, decodeDictNumber(" -5 "))
        assertNull(decodeDictNumber(""))
    }

    @Test
    fun `decode dict number handles big endian base64`() {
        val bytes = byteArrayOf(0, 0, 0, 0, 0, 0, 0, 42)
        val encoded = Base64.encodeToString(bytes, Base64.NO_WRAP)
        assertEquals(42L, decodeDictNumber(encoded))
    }

    @Test
    fun `parse dict index line reads word offset and size`() {
        val entry = parseDictIndexLine("word\t10\t5")
        requireNotNull(entry)
        assertEquals("word", entry.word)
        assertEquals(10L, entry.offset)
        assertEquals(5, entry.size)

        val noSize = parseDictIndexLine("token\t99")
        requireNotNull(noSize)
        assertEquals(99L, noSize.offset)
        assertEquals(-1, noSize.size)

        assertNull(parseDictIndexLine("# comment"))
        assertNull(parseDictIndexLine("noseparator"))
    }

    @Test
    fun `normalize keeps markup while render strips it`() {
        val raw = normalizeDefinitionText("<b>Hello</b> &amp; bye")
        assertEquals("<b>Hello</b> &amp; bye", raw)
        assertEquals("Hello & bye", renderDefinitionText(raw))
    }
}
