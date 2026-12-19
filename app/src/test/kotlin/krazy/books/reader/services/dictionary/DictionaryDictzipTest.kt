package krazy.books.reader.services.dictionary

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotNull
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.Deflater

class DictionaryDictzipTest {

    @Test
    fun `reads across chunk boundaries`() {
        val chunks = listOf("hello wo".toByteArray(), "rld!".toByteArray())
        val bytes = dictzip(chunks, chunkLength = 8)
        val source = ByteArrayDictionarySource(bytes)
        val reader = DictionaryDictzip.open(source, DictionaryBlockCache(), "test")
        assertNotNull(reader)
        requireNotNull(reader)

        assertEquals(16L, reader.size)
        assertArrayEquals("hello world!".toByteArray(), reader.readAt(0, 12))
        assertArrayEquals("wor".toByteArray(), reader.readAt(6, 3))
        assertArrayEquals("rld!".toByteArray(), reader.readAt(8, 4))
        assertArrayEquals(ByteArray(0), reader.readAt(100, 4))
        assertArrayEquals(ByteArray(0), reader.readAt(-1, 4))
    }

    @Test
    fun `rejects streams without an ra extra field`() {
        val plain = byteArrayOf(0x1F, 0x8B.toByte(), 8, 0, 0, 0, 0, 0, 0, 3)
        assertNull(DictionaryDictzip.open(ByteArrayDictionarySource(plain), DictionaryBlockCache(), "x"))
    }

    private fun dictzip(chunks: List<ByteArray>, chunkLength: Int): ByteArray {
        val compressed = chunks.map { deflateRaw(it) }

        val extra = ByteArrayOutputStream()
        extra.write('R'.code)
        extra.write('A'.code)
        val extraLength = 6 + compressed.size * 2
        extra.write(extraLength and 0xFF)
        extra.write((extraLength shr 8) and 0xFF)
        extra.write(1)
        extra.write(0) // VER
        extra.write(chunkLength and 0xFF)
        extra.write((chunkLength shr 8) and 0xFF)
        extra.write(compressed.size and 0xFF)
        extra.write((compressed.size shr 8) and 0xFF)
        for (chunk in compressed) {
            extra.write(chunk.size and 0xFF)
            extra.write((chunk.size shr 8) and 0xFF)
        }
        val extraBytes = extra.toByteArray()

        val out = ByteArrayOutputStream()
        out.write(0x1F)
        out.write(0x8B)
        out.write(8)
        out.write(4) // FEXTRA
        out.write(byteArrayOf(0, 0, 0, 0)) // MTIME
        out.write(0) // XFL
        out.write(3) // OS
        out.write(extraBytes.size and 0xFF)
        out.write((extraBytes.size shr 8) and 0xFF)
        out.write(extraBytes)
        compressed.forEach { out.write(it) }
        return out.toByteArray()
    }

    private fun deflateRaw(data: ByteArray): ByteArray {
        val deflater = Deflater(Deflater.DEFAULT_COMPRESSION, true)
        try {
            deflater.setInput(data)
            deflater.finish()
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(1024)
            while (!deflater.finished()) {
                val read = deflater.deflate(buffer)
                if (read <= 0) break
                out.write(buffer, 0, read)
            }
            return out.toByteArray()
        } finally {
            deflater.end()
        }
    }
}
