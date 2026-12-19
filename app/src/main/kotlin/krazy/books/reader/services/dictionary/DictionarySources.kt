package krazy.books.reader.services.dictionary

import android.content.Context
import android.net.Uri
import krazy.books.reader.engine.common.SeekableFdChannel
import java.io.BufferedInputStream
import java.io.Closeable
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

/**
 * Random-access view over a dictionary file. Dictionaries are opened in place
 * (content:// or file://) and only the requested byte ranges are read. Nothing
 * is ever copied into a temporary file.
 *
 * [size] is `-1` when the provider cannot report a length; callers must not use
 * it for allocation or bounds when that happens.
 */
internal interface DictionarySource : Closeable {
    val size: Long
    fun readAt(offset: Long, length: Int): ByteArray
    fun openStream(): InputStream
}

internal object DictionarySources {

    fun open(context: Context, uriString: String): DictionarySource {
        val uri = Uri.parse(uriString)
        val scheme = uri.scheme?.lowercase()
        if (scheme == null || scheme == "file") {
            val path = uri.path ?: uriString
            val file = File(path)
            if (file.isFile) return FileDictionarySource(file)
        }
        return UriDictionarySource.open(context, uri)
    }
}

/**
 * Keeps a bounded number of sources open and hands them out with a lease. The
 * source's positional reads are safe to share; the lease prevents the pool from
 * closing a source while a lookup is using it.
 */
internal class DictionarySourcePool(
    private val context: Context,
    private val maxOpen: Int = 12,
    private val onEvict: ((String) -> Unit)? = null
) {
    private class Entry(
        val source: DictionarySource,
        var leases: Int,
        var lastUsed: Long,
        var closeWhenFree: Boolean = false
    )

    private val lock = Any()
    private val entries = HashMap<String, Entry>()

    fun <T> withSource(uri: String, block: (DictionarySource) -> T): T {
        val entry = synchronized(lock) {
            val now = System.nanoTime()
            val current = entries.getOrPut(uri) {
                Entry(DictionarySources.open(context, uri), 0, now)
            }
            current.leases++
            current.lastUsed = now
            current
        }
        try {
            return block(entry.source)
        } finally {
            synchronized(lock) {
                entry.leases = (entry.leases - 1).coerceAtLeast(0)
                entry.lastUsed = System.nanoTime()
                if (entry.closeWhenFree && entry.leases == 0) {
                    closeLocked(uri, entry)
                } else {
                    evictLocked()
                }
            }
        }
    }

    /** Long-lived lease used by cached parsers so their source is not evicted. */
    fun retain(uri: String): DictionarySource {
        return synchronized(lock) {
            val now = System.nanoTime()
            val entry = entries.getOrPut(uri) {
                Entry(DictionarySources.open(context, uri), 0, now)
            }
            entry.leases++
            entry.lastUsed = now
            entry.source
        }
    }

    fun release(uri: String) {
        synchronized(lock) {
            val entry = entries[uri] ?: return
            entry.leases = (entry.leases - 1).coerceAtLeast(0)
            entry.lastUsed = System.nanoTime()
            if (entry.closeWhenFree && entry.leases == 0) {
                closeLocked(uri, entry)
            } else {
                evictLocked()
            }
        }
    }

    fun invalidate(vararg uris: String) {
        val evicted = ArrayList<String>(uris.size)
        synchronized(lock) {
            for (uri in uris) {
                val entry = entries.remove(uri) ?: continue
                runCatching { entry.source.close() }
                evicted += uri
            }
        }
        evicted.forEach { onEvict?.invoke(it) }
    }

    private fun evictLocked() {
        if (entries.size <= maxOpen) return
        val candidates = entries.entries
            .filter { it.value.leases == 0 }
            .sortedBy { it.value.lastUsed }
        var overflow = entries.size - maxOpen
        for (candidate in candidates) {
            if (overflow <= 0) break
            entries.remove(candidate.key)
            runCatching { candidate.value.source.close() }
            overflow--
            onEvict?.invoke(candidate.key)
        }
    }

    private fun closeLocked(uri: String, entry: Entry) {
        entries.remove(uri)
        runCatching { entry.source.close() }
        onEvict?.invoke(uri)
    }
}

private class FileDictionarySource(private val file: File) : DictionarySource {
    private val randomAccess = RandomAccessFile(file, "r")
    private val channel: FileChannel = randomAccess.channel
    override val size: Long = file.length()

    override fun readAt(offset: Long, length: Int): ByteArray {
        if (offset < 0 || length <= 0) return ByteArray(0)
        if (size >= 0 && offset >= size) return ByteArray(0)
        val actual = if (size >= 0) {
            minOf(length.toLong(), size - offset).toInt()
        } else {
            length
        }
        if (actual <= 0) return ByteArray(0)
        val buffer = ByteBuffer.allocate(actual)
        var position = offset
        while (buffer.hasRemaining()) {
            val read = channel.read(buffer, position)
            if (read <= 0) break
            position += read
        }
        return buffer.array().copyOf(buffer.position())
    }

    override fun openStream(): InputStream = FileInputStream(file)

    override fun close() {
        runCatching { randomAccess.close() }
    }
}

private class UriDictionarySource private constructor(
    private val context: Context,
    private val uri: Uri,
    private val channel: SeekableFdChannel?
) : DictionarySource {
    override val size: Long = channel?.size() ?: lengthOf(context, uri)

    @Synchronized
    override fun readAt(offset: Long, length: Int): ByteArray {
        if (offset < 0 || length <= 0) return ByteArray(0)
        if (size >= 0 && offset >= size) return ByteArray(0)
        val actual = if (size >= 0) {
            minOf(length.toLong(), size - offset).toInt()
        } else {
            length
        }
        if (actual <= 0) return ByteArray(0)
        val seekable = channel
        if (seekable != null) {
            seekable.position(offset)
            val buffer = ByteBuffer.allocate(actual)
            while (buffer.hasRemaining()) {
                val read = seekable.read(buffer)
                if (read <= 0) break
            }
            return buffer.array().copyOf(buffer.position())
        }
        return readAtThroughStream(context, uri, offset, actual)
    }

    override fun openStream(): InputStream =
        context.contentResolver.openInputStream(uri)
            ?: throw IllegalStateException("Unable to open stream for $uri")

    override fun close() {
        runCatching { channel?.close() }
    }

    companion object {
        fun open(context: Context, uri: Uri): DictionarySource {
            val channel = runCatching {
                SeekableFdChannel.open(context.contentResolver, uri)
            }.getOrNull()
            return UriDictionarySource(context, uri, channel)
        }

        private fun lengthOf(context: Context, uri: Uri): Long {
            val descriptorLength = runCatching {
                context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length }
            }.getOrNull()
            return descriptorLength?.takeIf { it > 0 } ?: -1L
        }

        private fun readAtThroughStream(
            context: Context,
            uri: Uri,
            offset: Long,
            length: Int
        ): ByteArray {
            val raw = context.contentResolver.openInputStream(uri) ?: return ByteArray(0)
            return BufferedInputStream(raw, STREAM_BUFFER_BYTES).use { input ->
                if (!skipFully(input, offset)) return ByteArray(0)
                readExact(input, length) ?: ByteArray(0)
            }
        }
    }
}

private const val STREAM_BUFFER_BYTES = 64 * 1024
