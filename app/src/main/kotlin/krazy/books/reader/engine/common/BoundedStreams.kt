package krazy.books.reader.engine.common

import android.content.ContentResolver
import android.net.Uri
import android.os.ParcelFileDescriptor
import krazy.books.reader.model.ReaderException
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.channels.SeekableByteChannel

class SeekableFdChannel private constructor(
    private val pfd: ParcelFileDescriptor,
    private val fis: FileInputStream,
    private val channel: FileChannel
) : SeekableByteChannel, Closeable {

    override fun isOpen(): Boolean = channel.isOpen

    override fun close() {
        runCatching { channel.close() }
        runCatching { fis.close() }
        runCatching { pfd.close() }
    }

    override fun read(dst: ByteBuffer): Int = channel.read(dst)

    override fun write(src: ByteBuffer): Int {
        throw UnsupportedOperationException("Read-only channel")
    }

    override fun position(): Long = channel.position()

    override fun position(newPosition: Long): SeekableByteChannel {
        channel.position(newPosition)
        return this
    }

    override fun size(): Long = channel.size()

    override fun truncate(size: Long): SeekableByteChannel {
        throw UnsupportedOperationException("Read-only channel")
    }

    companion object {
        fun open(resolver: ContentResolver, uri: Uri): SeekableFdChannel? {
            val pfd = runCatching { resolver.openFileDescriptor(uri, "r") }.getOrNull() ?: return null
            return runCatching {
                val fis = FileInputStream(pfd.fileDescriptor)
                val channel = fis.channel
                channel.size()
                SeekableFdChannel(pfd, fis, channel)
            }.onFailure {
                runCatching { pfd.close() }
            }.getOrNull()
        }
    }
}

object BoundedStreams {
    const val DEFAULT_MAX_ENTRY_BYTES = Int.MAX_VALUE

    fun readUnboundedBytes(input: InputStream, initialCapacity: Int = 64 * 1024): ByteArray {
        val out = ByteArrayOutputStream(initialCapacity.coerceAtLeast(16 * 1024))
        val buf = ByteArray(64 * 1024)
        while (true) {
            val read = input.read(buf)
            if (read <= 0) break
            out.write(buf, 0, read)
        }
        return out.toByteArray()
    }

    fun readBoundedBytes(input: InputStream, maxBytes: Int = DEFAULT_MAX_ENTRY_BYTES): ByteArray {
        if (maxBytes <= 0 || maxBytes == Int.MAX_VALUE) {
            return readUnboundedBytes(input)
        }
        val out = ByteArrayOutputStream()
        val buf = ByteArray(64 * 1024)
        var total = 0L
        val limit = maxBytes.toLong()
        while (true) {
            val read = input.read(buf)
            if (read <= 0) break
            total += read
            if (total > limit) {
                throw ReaderException.OversizeOrTimeout("Entry exceeded $maxBytes byte safety limit")
            }
            out.write(buf, 0, read)
        }
        return out.toByteArray()
    }

    fun spoolToTempFileIfNeeded(resolver: ContentResolver, uri: Uri, cacheDir: File, prefix: String): File {
        val tempFile = File.createTempFile(prefix, ".tmp", cacheDir)
        resolver.openInputStream(uri)?.use { input ->
            FileOutputStream(tempFile).use { output ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val read = input.read(buf)
                    if (read <= 0) break
                    output.write(buf, 0, read)
                }
            }
        } ?: throw ReaderException.CorruptArchive("Unable to open stream for $uri")
        return tempFile
    }
}

object NaturalOrderComparator : Comparator<String> {
    private val chunkRegex = Regex("(\\d+)|(\\D+)")

    override fun compare(a: String, b: String): Int {
        val chunksA = chunkRegex.findAll(a.lowercase()).map { it.value }.toList()
        val chunksB = chunkRegex.findAll(b.lowercase()).map { it.value }.toList()
        val count = minOf(chunksA.size, chunksB.size)
        for (i in 0 until count) {
            val ca = chunksA[i]
            val cb = chunksB[i]
            val cmp = if (ca[0].isDigit() && cb[0].isDigit()) {
                val na = ca.toBigIntegerOrNull()
                val nb = cb.toBigIntegerOrNull()
                if (na != null && nb != null) na.compareTo(nb) else ca.compareTo(cb)
            } else {
                ca.compareTo(cb)
            }
            if (cmp != 0) return cmp
        }
        return chunksA.size.compareTo(chunksB.size)
    }
}
