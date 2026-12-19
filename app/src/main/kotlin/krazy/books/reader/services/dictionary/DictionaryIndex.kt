package krazy.books.reader.services.dictionary

import android.content.Context
import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.util.PriorityQueue

internal const val DICTIONARY_INDEX_KIND_ENTRY = 0
internal const val DICTIONARY_INDEX_KIND_SPARSE = 1
internal const val DICTIONARY_INDEX_KIND_MDICT_BLOCK = 2

private const val INDEX_MAGIC = 0x4B445831
private const val INDEX_FORMAT_VERSION = 1
private const val INDEX_PAYLOAD_LONGS = 6
private const val INDEX_HEADER_BYTES = 36
private const val INDEX_OFFSET_BYTES = 8
private const val INDEX_MAX_KEY_BYTES = 64 * 1024
private const val INDEX_BUILD_CHUNK = 50_000

/**
 * A small, derived sidecar index. It is never a copy of the dictionary: it
 * stores only normalized lookup keys plus the location payload needed to find
 * the source entry. It is safe to delete at any time and is rebuilt on demand.
 */
internal class DictionaryIndex private constructor(
    private val channel: FileChannel,
    val kind: Int,
    val format: DictionaryFormat,
    val sourceSize: Long,
    val sourceModified: Long,
    val count: Int
) : Closeable {

    data class Record(
        val folded: ByteArray,
        val original: String,
        val payload: LongArray
    )

    override fun close() {
        runCatching { channel.close() }
    }

    fun recordAt(index: Int): Record? {
        if (index < 0 || index >= count) return null
        val tablePos = INDEX_HEADER_BYTES.toLong() + index.toLong() * INDEX_OFFSET_BYTES
        val offsetBytes = readFullyAt(tablePos, INDEX_OFFSET_BYTES) ?: return null
        val recordOffset = readLongBe(offsetBytes, 0, 8)
        if (recordOffset < 0) return null
        val head = readFullyAt(recordOffset, 8) ?: return null
        val foldedLen = readIntBe(head, 0, 4)
        val originalLen = readIntBe(head, 4, 4)
        if (foldedLen < 0 || foldedLen > INDEX_MAX_KEY_BYTES ||
            originalLen < 0 || originalLen > INDEX_MAX_KEY_BYTES
        ) {
            return null
        }
        val bodyLen = foldedLen + originalLen + INDEX_PAYLOAD_LONGS * 8
        val body = readFullyAt(recordOffset + 8, bodyLen) ?: return null
        var pos = 0
        val folded = body.copyOfRange(pos, pos + foldedLen)
        pos += foldedLen
        val originalBytes = body.copyOfRange(pos, pos + originalLen)
        pos += originalLen
        val payload = LongArray(INDEX_PAYLOAD_LONGS)
        for (i in payload.indices) {
            payload[i] = readLongBe(body, pos, 8)
            pos += 8
        }
        return Record(folded, String(originalBytes, Charsets.UTF_8), payload)
    }

    fun lowerBound(folded: ByteArray): Int {
        var low = 0
        var high = count
        while (low < high) {
            val mid = (low + high) ushr 1
            val record = recordAt(mid)
            if (record == null || compareBytes(record.folded, folded) < 0) {
                low = mid + 1
            } else {
                high = mid
            }
        }
        return low
    }

    fun anchor(folded: ByteArray): Pair<Int, Record>? {
        val lower = lowerBound(folded)
        if (lower < count) {
            val exact = recordAt(lower)
            if (exact != null && compareBytes(exact.folded, folded) == 0) {
                return lower to exact
            }
        }
        val candidate = lower - 1
        if (candidate < 0) return null
        val record = recordAt(candidate) ?: return null
        return candidate to record
    }

    fun prefixEntries(prefix: ByteArray, limit: Int): List<Record> {
        if (limit <= 0 || count <= 0) return emptyList()
        val out = ArrayList<Record>(minOf(limit, 32))
        var index = lowerBound(prefix)
        while (index < count && out.size < limit) {
            val record = recordAt(index) ?: break
            if (!record.folded.startsWithBytes(prefix)) break
            out += record
            index++
        }
        return out
    }

    fun candidateBlocks(prefix: ByteArray, maxBlocks: Int): List<Record> {
        if (maxBlocks <= 0 || count <= 0) return emptyList()
        val lower = lowerBound(prefix)
        val firstCandidate = if (lower > 0) lower - 1 else 0
        val out = ArrayList<Record>(minOf(maxBlocks, 16))
        var index = firstCandidate
        while (index < count && out.size < maxBlocks) {
            val record = recordAt(index) ?: break
            if (index > firstCandidate) {
                if (!record.folded.startsWithBytes(prefix) &&
                    compareBytes(record.folded, prefix) > 0
                ) {
                    break
                }
            }
            out += record
            index++
        }
        return out
    }

    private fun readFullyAt(position: Long, length: Int): ByteArray? {
        if (position < 0 || length < 0) return null
        if (length == 0) return ByteArray(0)
        val buffer = ByteBuffer.allocate(length)
        var pos = position
        while (buffer.hasRemaining()) {
            val read = channel.read(buffer, pos)
            if (read <= 0) return null
            pos += read
        }
        return buffer.array()
    }

    companion object {
        fun open(file: File): DictionaryIndex? {
            if (!file.isFile) return null
            val channel = runCatching { FileChannel.open(file.toPath()) }.getOrNull() ?: return null
            val header = ByteBuffer.allocate(INDEX_HEADER_BYTES)
            var pos = 0L
            while (header.hasRemaining()) {
                val read = channel.read(header, pos)
                if (read <= 0) {
                    runCatching { channel.close() }
                    return null
                }
                pos += read
            }
            val bytes = header.array()
            if (readIntBe(bytes, 0, 4) != INDEX_MAGIC ||
                readIntBe(bytes, 4, 4) != INDEX_FORMAT_VERSION
            ) {
                runCatching { channel.close() }
                return null
            }
            val kind = readIntBe(bytes, 8, 4)
            val formatOrdinal = readIntBe(bytes, 12, 4)
            val format = DictionaryFormat.values().getOrNull(formatOrdinal)
            if (format == null) {
                runCatching { channel.close() }
                return null
            }
            val sourceSize = readLongBe(bytes, 16, 8)
            val sourceModified = readLongBe(bytes, 24, 8)
            val count = readIntBe(bytes, 32, 4)
            if (count < 0) {
                runCatching { channel.close() }
                return null
            }
            return DictionaryIndex(channel, kind, format, sourceSize, sourceModified, count)
        }
    }
}

internal class DictionaryIndexBuilder(
    private val directory: File,
    private val kind: Int,
    private val format: DictionaryFormat,
    private val sourceSize: Long,
    private val sourceModified: Long
) {
    private class Entry(val folded: ByteArray, val original: String, val payload: LongArray)

    private class RunCursor(val stream: DataInputStream) {
        var current: Entry? = readEntry(stream)
    }

    private val pending = ArrayList<Entry>(1024)
    private val runs = ArrayList<File>()
    private var total = 0

    fun add(rawKey: String, payload: LongArray) {
        val folded = collationKey(rawKey)
        if (folded.isBlank()) return
        val padded = LongArray(INDEX_PAYLOAD_LONGS)
        for (i in 0 until minOf(payload.size, padded.size)) padded[i] = payload[i]
        pending += Entry(folded.toByteArray(Charsets.UTF_8), rawKey, padded)
        if (pending.size >= INDEX_BUILD_CHUNK) spill()
    }

    /** Drops any spilled runs and unflushed entries without writing an index. */
    fun cancel() {
        pending.clear()
        runs.forEach { runCatching { it.delete() } }
        runs.clear()
        total = 0
    }

    fun build(target: File, isActive: () -> Boolean = { true }): Boolean {
        if (pending.isNotEmpty()) spill()
        if (runs.isEmpty() || total == 0) return false
        val temp = File(target.parentFile, target.name + ".tmp")
        runCatching { temp.delete() }
        val offsets = LongArray(total)
        var written = 0
        var cancelled = false
        RandomAccessFile(temp, "rw").use { out ->
            val dataStart = INDEX_HEADER_BYTES.toLong() + total.toLong() * INDEX_OFFSET_BYTES
            out.seek(dataStart)
            mergeRuns(isActive) { entry ->
                if (!isActive()) {
                    cancelled = true
                    return@mergeRuns false
                }
                offsets[written] = out.filePointer
                writeEntry(out, entry)
                written++
                true
            }
            if (!cancelled) {
                out.seek(INDEX_HEADER_BYTES.toLong())
                for (index in 0 until written) out.writeLong(offsets[index])
                out.seek(0)
                out.writeInt(INDEX_MAGIC)
                out.writeInt(INDEX_FORMAT_VERSION)
                out.writeInt(kind)
                out.writeInt(format.ordinal)
                out.writeLong(sourceSize)
                out.writeLong(sourceModified)
                out.writeInt(written)
            }
        }
        runs.forEach { runCatching { it.delete() } }
        runs.clear()
        if (cancelled || written != total) {
            runCatching { temp.delete() }
            return false
        }
        runCatching { target.delete() }
        return runCatching { temp.renameTo(target) }.getOrDefault(false) && target.isFile
    }

    private fun spill() {
        if (pending.isEmpty()) return
        pending.sortWith(ENTRY_COMPARATOR)
        directory.mkdirs()
        val run = File.createTempFile("kdx_run_", ".tmp", directory)
        DataOutputStream(BufferedOutputStream(FileOutputStream(run))).use { out ->
            for (entry in pending) writeEntry(out, entry)
        }
        runs += run
        total += pending.size
        pending.clear()
    }

    private fun mergeRuns(
        isActive: () -> Boolean,
        emit: (Entry) -> Boolean
    ) {
        val queue = PriorityQueue<RunCursor>(Comparator { a, b ->
            val left = a.current
            val right = b.current
            when {
                left == null && right == null -> 0
                left == null -> 1
                right == null -> -1
                else -> ENTRY_COMPARATOR.compare(left, right)
            }
        })
        val openStreams = ArrayList<DataInputStream>(runs.size)
        try {
            for (run in runs) {
                val stream = DataInputStream(FileInputStream(run))
                openStreams += stream
                val cursor = RunCursor(stream)
                if (cursor.current != null) queue += cursor
            }
            while (queue.isNotEmpty()) {
                if (!isActive()) return
                val cursor = queue.poll()
                val entry = cursor.current ?: continue
                if (!emit(entry)) return
                cursor.current = readEntry(cursor.stream)
                if (cursor.current != null) queue += cursor
            }
        } finally {
            openStreams.forEach { runCatching { it.close() } }
        }
    }

    companion object {
        private val ENTRY_COMPARATOR = Comparator<Entry> { a, b ->
            val comparison = compareBytes(a.folded, b.folded)
            if (comparison != 0) comparison else a.original.compareTo(b.original)
        }

        private fun readEntry(input: DataInputStream): Entry? {
            return try {
                val foldedLen = input.readInt()
                val originalLen = input.readInt()
                if (foldedLen < 0 || foldedLen > INDEX_MAX_KEY_BYTES ||
                    originalLen < 0 || originalLen > INDEX_MAX_KEY_BYTES
                ) {
                    return null
                }
                val folded = ByteArray(foldedLen)
                input.readFully(folded)
                val original = ByteArray(originalLen)
                input.readFully(original)
                val payload = LongArray(INDEX_PAYLOAD_LONGS) { input.readLong() }
                Entry(folded, String(original, Charsets.UTF_8), payload)
            } catch (_: EOFException) {
                null
            } catch (_: Exception) {
                null
            }
        }

        private fun writeEntry(out: DataOutputStream, entry: Entry) {
            out.writeInt(entry.folded.size)
            out.writeInt(entry.original.toByteArray(Charsets.UTF_8).size)
            out.write(entry.folded)
            out.write(entry.original.toByteArray(Charsets.UTF_8))
            for (value in entry.payload) out.writeLong(value)
        }

        private fun writeEntry(out: RandomAccessFile, entry: Entry) {
            val original = entry.original.toByteArray(Charsets.UTF_8)
            out.writeInt(entry.folded.size)
            out.writeInt(original.size)
            out.write(entry.folded)
            out.write(original)
            for (value in entry.payload) out.writeLong(value)
        }
    }
}

internal class DictionaryIndexStore(private val context: Context) {

    private val indexDirectory: File by lazy {
        File(context.noBackupFilesDir, "dictionary_index").apply { mkdirs() }
    }

    fun directory(): File = indexDirectory

    fun fileFor(id: String): File = File(indexDirectory, "$id.kdx")

    fun openValid(
        record: DictionaryRecord,
        sourceSize: Long,
        sourceModified: Long
    ): DictionaryIndex? {
        val index = DictionaryIndex.open(fileFor(record.id)) ?: return null
        val format = runCatching { DictionaryFormat.valueOf(record.format) }.getOrNull()
        if (format == null ||
            index.format != format ||
            index.sourceSize != sourceSize ||
            index.sourceModified != sourceModified
        ) {
            runCatching { index.close() }
            return null
        }
        return index
    }

    fun delete(id: String) {
        runCatching { fileFor(id).delete() }
    }
}
