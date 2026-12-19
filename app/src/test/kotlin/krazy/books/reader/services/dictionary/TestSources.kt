package krazy.books.reader.services.dictionary

import java.io.ByteArrayInputStream
import java.io.InputStream

/** In-memory [DictionarySource] used by the dictionary unit tests. */
internal class ByteArrayDictionarySource(
    private val data: ByteArray,
    override val size: Long = data.size.toLong()
) : DictionarySource {

    override fun readAt(offset: Long, length: Int): ByteArray {
        if (offset < 0 || length <= 0 || offset >= data.size) return ByteArray(0)
        val start = offset.toInt()
        val end = minOf(start + length, data.size)
        return data.copyOfRange(start, end)
    }

    override fun openStream(): InputStream = ByteArrayInputStream(data)

    override fun close() {}
}
