package krazy.books.reader.engine.common

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import krazy.books.reader.model.ReaderException
import net.sf.sevenzipjbinding.ArchiveFormat
import net.sf.sevenzipjbinding.ExtractOperationResult
import net.sf.sevenzipjbinding.IInArchive
import net.sf.sevenzipjbinding.IInStream
import net.sf.sevenzipjbinding.IOutCreateArchiveZip
import net.sf.sevenzipjbinding.IOutCreateCallback
import net.sf.sevenzipjbinding.IOutItemZip
import net.sf.sevenzipjbinding.ISequentialInStream
import net.sf.sevenzipjbinding.ISequentialOutStream
import net.sf.sevenzipjbinding.ISeekableStream
import net.sf.sevenzipjbinding.PropID
import net.sf.sevenzipjbinding.SevenZip
import net.sf.sevenzipjbinding.SevenZipException
import net.sf.sevenzipjbinding.impl.InputStreamSequentialInStream
import net.sf.sevenzipjbinding.impl.OutItemFactory
import net.sf.sevenzipjbinding.impl.RandomAccessFileInStream
import net.sf.sevenzipjbinding.impl.RandomAccessFileOutStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer

data class SevenZipEntry(
    val index: Int,
    val path: String,
    val size: Long,
    val isDirectory: Boolean
)

data class SevenZipOutputItem(val path: String, val data: ByteArray)

class SevenZipArchive internal constructor(
    private val archive: IInArchive,
    private val stream: Closeable?,
    private val ownedFile: File?,
    val entries: List<SevenZipEntry>
) : Closeable {

    fun find(path: String): SevenZipEntry? =
        entries.firstOrNull { it.path == path }
            ?: entries.firstOrNull { it.path.equals(path, ignoreCase = true) }

    fun findAny(predicate: (SevenZipEntry) -> Boolean): SevenZipEntry? = entries.firstOrNull(predicate)

    // 7-Zip's native archive handle is not thread-safe. WebView fires many
    // shouldInterceptRequest calls concurrently (one per image/font), so every
    // extraction has to be serialized or entries intermittently fail to load.
    @Synchronized
    fun read(entry: SevenZipEntry, maxBytes: Int = BoundedStreams.DEFAULT_MAX_ENTRY_BYTES): ByteArray {
        if (entry.isDirectory) throw ReaderException.CorruptArchive("Cannot read directory entry: ${entry.path}")
        val sink = CollectingOutStream(maxBytes)
        val result = archive.extractSlow(entry.index, sink)
        if (result != ExtractOperationResult.OK) {
            throw ReaderException.CorruptArchive("Failed to extract ${entry.path}: $result")
        }
        if (sink.overflow) {
            throw ReaderException.OversizeOrTimeout("Entry ${entry.path} exceeded $maxBytes byte safety limit")
        }
        return sink.bytes()
    }

    fun read(path: String, maxBytes: Int = BoundedStreams.DEFAULT_MAX_ENTRY_BYTES): ByteArray? {
        val entry = find(path) ?: return null
        return read(entry, maxBytes)
    }

    @Synchronized
    override fun close() {
        runCatching { archive.close() }
        runCatching { stream?.close() }
        ownedFile?.delete()
    }

    private class CollectingOutStream(private val maxBytes: Int) : ISequentialOutStream {
        private val buffer = ByteArrayOutputStream()
        private val unlimited = maxBytes <= 0 || maxBytes == Int.MAX_VALUE
        var overflow: Boolean = false
            private set

        @Synchronized
        override fun write(data: ByteArray): Int {
            if (overflow) return data.size
            if (!unlimited && buffer.size().toLong() + data.size > maxBytes.toLong()) {
                overflow = true
                buffer.reset()
                return data.size
            }
            buffer.write(data, 0, data.size)
            return data.size
        }

        fun bytes(): ByteArray = buffer.toByteArray()
    }
}

object SevenZipArchives {

    @Volatile
    private var initialized: Boolean = false

    @Synchronized
    fun ensureInitialized() {
        if (initialized) return
        runCatching { System.loadLibrary("7-Zip-JBinding") }
        runCatching { SevenZip.initLoadedLibraries() }.getOrElse {
            throw ReaderException.CorruptArchive("7-Zip native engine unavailable: ${it.message}", it)
        }
        initialized = true
    }

    fun open(
        context: Context,
        uri: Uri,
        cacheDir: File,
        prefix: String,
        format: ArchiveFormat? = null
    ): SevenZipArchive {
        ensureInitialized()
        val channel = SeekableFdChannel.open(context.contentResolver, uri)
        if (channel != null) {
            val direct = runCatching { openStream(SeekableChannelInStream(channel), channel, null, format) }
            if (direct.isSuccess) return direct.getOrThrow()
            runCatching { channel.close() }
        }
        val temp = BoundedStreams.spoolToTempFileIfNeeded(context.contentResolver, uri, cacheDir, prefix)
        return openFile(temp, format, ownsFile = true)
    }

    fun open(
        resolver: ContentResolver,
        uri: Uri,
        cacheDir: File,
        prefix: String,
        format: ArchiveFormat? = null
    ): SevenZipArchive {
        ensureInitialized()
        val channel = SeekableFdChannel.open(resolver, uri)
        if (channel != null) {
            val direct = runCatching { openStream(SeekableChannelInStream(channel), channel, null, format) }
            if (direct.isSuccess) return direct.getOrThrow()
            runCatching { channel.close() }
        }
        val temp = BoundedStreams.spoolToTempFileIfNeeded(resolver, uri, cacheDir, prefix)
        return openFile(temp, format, ownsFile = true)
    }

    fun openInputStream(
        input: InputStream,
        cacheDir: File,
        prefix: String,
        format: ArchiveFormat? = null
    ): SevenZipArchive {
        ensureInitialized()
        val temp = File.createTempFile(prefix, ".tmp", cacheDir)
        runCatching {
            FileOutputStream(temp).use { output ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val read = input.read(buf)
                    if (read <= 0) break
                    output.write(buf, 0, read)
                }
            }
        }.getOrElse {
            temp.delete()
            throw it
        }
        return openFile(temp, format, ownsFile = true)
    }

    fun openBytes(bytes: ByteArray, format: ArchiveFormat? = null): SevenZipArchive {
        ensureInitialized()
        return openStream(ByteArrayInStream(bytes), null, null, format)
    }

    fun openFile(file: File, format: ArchiveFormat? = null, ownsFile: Boolean = false): SevenZipArchive {
        ensureInitialized()
        val randomAccessFile = RandomAccessFile(file, "r")
        return runCatching {
            openStream(RandomAccessFileInStream(randomAccessFile), randomAccessFile, file.takeIf { ownsFile }, format)
        }.getOrElse {
            runCatching { randomAccessFile.close() }
            if (ownsFile) file.delete()
            throw it
        }
    }

    fun writeZip(file: File, items: List<SevenZipOutputItem>) {
        ensureInitialized()
        val mimeIndex = items.indexOfFirst { it.path == "mimetype" }
        require(mimeIndex >= 0) { "ZIP output requires a mimetype entry" }
        val ordered = ArrayList<SevenZipOutputItem>(items.size)
        ordered.add(items[mimeIndex])
        items.forEachIndexed { idx, item ->
            if (idx != mimeIndex && item.path != "mimetype") ordered.add(item)
        }

        var randomAccessFile: RandomAccessFile? = null
        var outStream: RandomAccessFileOutStream? = null
        var outArchive: IOutCreateArchiveZip? = null
        try {
            randomAccessFile = RandomAccessFile(file, "rw")
            randomAccessFile.setLength(0L)
            outStream = RandomAccessFileOutStream(randomAccessFile)
            val archive = SevenZip.openOutArchiveZip()
            outArchive = archive
            archive.setLevel(0)
            archive.createArchive(outStream, ordered.size, object : IOutCreateCallback<IOutItemZip> {
                override fun setTotal(total: Long) = Unit
                override fun setCompleted(complete: Long) = Unit
                override fun setOperationResult(operationResultOk: Boolean) {
                    if (!operationResultOk) throw SevenZipException("7-Zip could not write archive entry")
                }

                override fun getItemInformation(
                    index: Int,
                    outItemFactory: OutItemFactory<IOutItemZip>
                ): IOutItemZip {
                    val item = outItemFactory.createOutItem()
                    item.setPropertyPath(ordered[index].path)
                    item.setDataSize(ordered[index].data.size.toLong())
                    return item
                }

                override fun getStream(index: Int): ISequentialInStream =
                    InputStreamSequentialInStream(ByteArrayInputStream(ordered[index].data))
            })
            archive.close()
            outArchive = null
            outStream.close()
            outStream = null
            randomAccessFile.close()
            randomAccessFile = null
        } catch (t: Throwable) {
            runCatching { outArchive?.close() }
            runCatching { outStream?.close() }
            runCatching { randomAccessFile?.close() }
            runCatching { file.delete() }
            throw t
        }
    }

    private fun openStream(
        inStream: IInStream,
        streamResource: Closeable?,
        ownedFile: File?,
        format: ArchiveFormat?
    ): SevenZipArchive {
        val archive = SevenZip.openInArchive(format, inStream)
        try {
            val entries = (0 until archive.numberOfItems).mapNotNull { index ->
                val rawPath = archive.getStringProperty(index, PropID.PATH).orEmpty()
                val path = rawPath.replace('\\', '/').trimStart('/')
                val isDirectory = archive.getProperty(index, PropID.IS_FOLDER) as? Boolean ?: false
                val size = (archive.getProperty(index, PropID.SIZE) as? Long) ?: -1L
                SevenZipEntry(index, path, size.coerceAtLeast(0), isDirectory)
            }
            return SevenZipArchive(archive, streamResource, ownedFile, entries)
        } catch (e: Throwable) {
            runCatching { archive.close() }
            runCatching { streamResource?.close() }
            ownedFile?.delete()
            throw e
        }
    }

    private class SeekableChannelInStream(private val channel: SeekableFdChannel) : IInStream {
        @Synchronized
        override fun read(data: ByteArray): Int {
            if (data.isEmpty()) return 0
            val read = channel.read(ByteBuffer.wrap(data))
            return if (read <= 0) 0 else read
        }

        @Synchronized
        override fun seek(offset: Long, seekOrigin: Int): Long {
            val target = when (seekOrigin) {
                ISeekableStream.SEEK_SET -> offset
                ISeekableStream.SEEK_CUR -> channel.position() + offset
                ISeekableStream.SEEK_END -> channel.size() + offset
                else -> throw SevenZipException("Unsupported seek origin: $seekOrigin")
            }
            channel.position(target.coerceAtLeast(0))
            return channel.position()
        }

        override fun close() = Unit
    }

    private class ByteArrayInStream(private val bytes: ByteArray) : IInStream {
        private var position: Long = 0

        @Synchronized
        override fun read(data: ByteArray): Int {
            if (data.isEmpty() || position >= bytes.size) return 0
            val remaining = bytes.size.toLong() - position
            val count = minOf(data.size.toLong(), remaining).toInt()
            System.arraycopy(bytes, position.toInt(), data, 0, count)
            position += count
            return count
        }

        @Synchronized
        override fun seek(offset: Long, seekOrigin: Int): Long {
            val target = when (seekOrigin) {
                ISeekableStream.SEEK_SET -> offset
                ISeekableStream.SEEK_CUR -> position + offset
                ISeekableStream.SEEK_END -> bytes.size.toLong() + offset
                else -> throw SevenZipException("Unsupported seek origin: $seekOrigin")
            }
            position = target.coerceIn(0L, bytes.size.toLong())
            return position
        }

        override fun close() = Unit
    }
}
