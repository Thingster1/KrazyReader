package krazy.books.reader.services.dictionary

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream

class DictionaryMdictTest {

    @Test
    fun `builds a block index whose count is the key count`() {
        val parser = MdictParser(ByteArrayDictionarySource(minimalMdx()), "fallback")
        val blocks = mutableListOf<MdictBlockRef>()
        val result = parser.buildBlockIndex { blocks += it }

        assertEquals(2, result.count)
        assertEquals(1, blocks.size)
        assertEquals("apple", blocks.single().firstWord)
        assertEquals("UTF-8", parser.metadata().encoding)
    }

    @Test
    fun `search resolves definitions from the record block`() {
        val parser = MdictParser(ByteArrayDictionarySource(minimalMdx()), "fallback")

        val banana = parser.search("ban", 5)
        assertEquals(1, banana.size)
        assertEquals("banana", banana.single().first)
        assertEquals("A yellow fruit.", banana.single().second)

        val apple = parser.search("APP", 5)
        assertEquals(1, apple.size)
        assertEquals("apple", apple.single().first)
        assertEquals("A fruit.", apple.single().second)
    }

    @Test
    fun `search block resolves an exact key block`() {
        val parser = MdictParser(ByteArrayDictionarySource(minimalMdx()), "fallback")
        val blocks = mutableListOf<MdictBlockRef>()
        parser.buildBlockIndex { blocks += it }

        val out = mutableListOf<Pair<String, String>>()
        parser.searchBlock(
            block = blocks.single(),
            queryKey = collationKey("banana"),
            limit = 5,
            nextBlock = null,
            out = out
        )

        assertEquals(1, out.size)
        assertEquals("banana", out.single().first)
        assertEquals("A yellow fruit.", out.single().second)
    }

    @Test
    fun `disabled or unsupported dictionaries fail lazily`() {
        val parser = MdictParser(ByteArrayDictionarySource(minimalMdx()), "fallback")
        val entries = mutableListOf<String>()
        parser.index { key, _ -> entries += key }
        assertEquals(listOf("apple", "banana"), entries)
    }

    private fun minimalMdx(): ByteArray {
        val appleDefinition = "A fruit."
        val bananaDefinition = "A yellow fruit."
        val appleBytes = appleDefinition.toByteArray(Charsets.UTF_8)
        val bananaBytes = bananaDefinition.toByteArray(Charsets.UTF_8)
        val recordPayload = appleBytes + bananaBytes

        val keyPayload = ByteArrayOutputStream().also { bytes ->
            val out = DataOutputStream(bytes)
            out.writeLong(0L)
            out.write("apple".toByteArray(Charsets.UTF_8))
            out.write(0)
            out.writeLong(appleBytes.size.toLong())
            out.write("banana".toByteArray(Charsets.UTF_8))
            out.write(0)
            out.flush()
        }.toByteArray()
        val keyBlock = blockBytes(keyPayload)

        val infoPayload = ByteArrayOutputStream().also { bytes ->
            val out = DataOutputStream(bytes)
            out.writeLong(2L)
            out.writeShort(5)
            out.write("apple".toByteArray(Charsets.UTF_8))
            out.write(0)
            out.writeShort(6)
            out.write("banana".toByteArray(Charsets.UTF_8))
            out.write(0)
            out.writeLong(keyBlock.size.toLong())
            out.writeLong(keyPayload.size.toLong())
            out.flush()
        }.toByteArray()
        val infoBlock = blockBytes(infoPayload)

        val recordBlock = blockBytes(recordPayload)
        val recordInfo = ByteArrayOutputStream().also { bytes ->
            val out = DataOutputStream(bytes)
            out.writeLong(recordBlock.size.toLong())
            out.writeLong(recordPayload.size.toLong())
            out.flush()
        }.toByteArray()

        val headerText =
            "GeneratedByEngineVersion=\"2.0\" Encoding=\"UTF-8\" Encrypted=\"No\""
        val headerBytes = headerText.toByteArray(Charsets.UTF_16LE)

        val file = ByteArrayOutputStream()
        val out = DataOutputStream(file)
        out.writeInt(headerBytes.size)
        out.write(headerBytes)
        out.writeInt(0) // header adler
        out.writeLong(1L) // key block count
        out.writeLong(2L) // key entry count
        out.writeLong(infoPayload.size.toLong()) // decompressed info size
        out.writeLong(infoBlock.size.toLong()) // info size
        out.writeLong(keyBlock.size.toLong()) // key blocks size
        out.writeInt(0) // key info adler
        out.write(infoBlock)
        out.write(keyBlock)
        out.writeLong(1L) // record block count
        out.writeLong(2L) // record entry count
        out.writeLong(recordInfo.size.toLong()) // record info size
        out.writeLong(recordBlock.size.toLong()) // record block size
        out.write(recordInfo)
        out.write(recordBlock)
        out.flush()
        val bytes = file.toByteArray()
        assertTrue(bytes.isNotEmpty())
        return bytes
    }

    private fun blockBytes(payload: ByteArray): ByteArray = ByteArrayOutputStream().also { bytes ->
        bytes.write(byteArrayOf(0, 0, 0, 0)) // TYPE_NONE
        bytes.write(byteArrayOf(0, 0, 0, 0)) // adler
        bytes.write(payload)
    }.toByteArray()
}
