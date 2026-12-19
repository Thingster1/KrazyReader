package krazy.books.reader.services.dictionary

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

class DictionaryBglTest {

    @Test
    fun `stream parses classic entry blocks`() {
        val first = block(1, classic("apple", "A fruit"))
        val second = block(1, classic("banana", "Yellow fruit", "bananas"))
        val stream = ByteArrayInputStream(first + second)

        val entries = mutableListOf<BglEntry>()
        val metadata = streamBglEntries(stream, "fallback") { entries += it }

        assertEquals(2, entries.size)
        assertEquals("apple", entries[0].headword)
        assertEquals("A fruit", entries[0].definition)
        assertEquals("banana", entries[1].headword)
        assertEquals(listOf("bananas"), entries[1].alternates)
        assertEquals("fallback", metadata.name)
    }

    @Test
    fun `index records block offsets and resolve replays matches`() {
        val first = block(1, classic("apple", "A fruit"))
        val second = block(1, classic("banana", "Yellow fruit"))
        val bytes = first + second

        val offsets = mutableListOf<Long>()
        val headwords = mutableListOf<String>()
        indexBglEntries(ByteArrayInputStream(bytes), "fallback") { entry, offset ->
            offsets += offset
            headwords += entry.headword
        }

        assertEquals(listOf("apple", "banana"), headwords)
        assertEquals(listOf(0L, first.size.toLong()), offsets)

        val resolved = mutableListOf<BglEntry>()
        resolveBglEntriesAt(ByteArrayInputStream(bytes), offsets) { resolved += it }
        assertEquals(headwords, resolved.map { it.headword })
        assertEquals(listOf("A fruit", "Yellow fruit"), resolved.map { it.definition })
    }

    private fun block(type: Int, payload: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        if (payload.size <= 11) {
            out.write(type or ((payload.size + 4) shl 4))
        } else {
            out.write(type or (1 shl 4))
            out.write((payload.size shr 8) and 0xFF)
            out.write(payload.size and 0xFF)
        }
        out.write(payload)
        return out.toByteArray()
    }

    private fun classic(word: String, definition: String, alternate: String? = null): ByteArray {
        val wordBytes = word.toByteArray(Charsets.ISO_8859_1)
        val definitionBytes = definition.toByteArray(Charsets.ISO_8859_1)
        val out = ByteArrayOutputStream()
        out.write(wordBytes.size)
        out.write(wordBytes)
        out.write((definitionBytes.size shr 8) and 0xFF)
        out.write(definitionBytes.size and 0xFF)
        out.write(definitionBytes)
        if (alternate != null) {
            val alternateBytes = alternate.toByteArray(Charsets.ISO_8859_1)
            out.write(alternateBytes.size)
            out.write(alternateBytes)
        }
        return out.toByteArray()
    }
}
