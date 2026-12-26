package krazy.books.reader.engine.reflowable

import android.content.ContentResolver
import android.net.Uri
import android.os.ParcelFileDescriptor
import krazy.books.reader.engine.common.BoundedStreams
import krazy.books.reader.model.BookFormat
import krazy.books.reader.model.BookMetadata
import krazy.books.reader.model.ReaderException
import krazy.books.reader.services.crash.CrashLogLevel
import krazy.books.reader.services.crash.CrashReporter
import krazy.libmobi.MobiHeaderReader
import krazy.libmobi.MobiNative
import java.io.File

/**
 * MOBI/AZW/AZW3 support backed by libmobi (NDK). All low level parsing lives in the
 * packaged native library; this object only adapts libmobi parts to the reflowable engine.
 */
object MobiParser {

    private const val TAG = "MobiParser"
    private const val MAX_COVER_BYTES = 32L * 1024 * 1024

    data class MobiMetadataResult(
        val metadata: BookMetadata,
        val coverBytes: ByteArray?
    )

    data class MobiBookContent(
        val metadata: BookMetadata,
        val htmlChapters: List<Pair<String, String>>,
        val images: Map<String, ByteArray> = emptyMap(),
        val resourceFiles: Map<String, File> = emptyMap(),
        val assetDir: File? = null
    )

    fun extractMetadataOnly(
        resolver: ContentResolver,
        uri: Uri,
        fallbackName: String,
        cacheDir: File,
        includeCover: Boolean = true
    ): MobiMetadataResult {
        readHeaderMetadata(resolver, uri, fallbackName, includeCover)?.let { return it }
        val (file, spooled) = materialize(resolver, uri, cacheDir)
        try {
            MobiHeaderReader.read(file, includeCover)?.let { header ->
                return header.toResult(fallbackName)
            }
            return extractMetadataWithLibmobi(file, fallbackName, cacheDir, includeCover)
        } finally {
            if (spooled) runCatching { file.delete() }
        }
    }

    private fun readHeaderMetadata(
        resolver: ContentResolver,
        uri: Uri,
        fallbackName: String,
        includeCover: Boolean
    ): MobiMetadataResult? {
        val header = runCatching {
            if (uri.scheme == "file") {
                val path = uri.path
                if (!path.isNullOrBlank()) {
                    val file = File(path)
                    if (file.isFile) {
                        return@runCatching MobiHeaderReader.read(file, includeCover)
                    }
                }
            }
            resolver.openFileDescriptor(uri, "r")?.let { descriptor ->
                ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { input ->
                    MobiHeaderReader.read(input.channel, includeCover)
                }
            }
        }.getOrNull() ?: return null

        return header.toResult(fallbackName)
    }

    private fun MobiHeaderReader.Metadata.toResult(fallbackName: String): MobiMetadataResult =
        MobiMetadataResult(
            metadata = BookMetadata(
                title = title.ifBlank { fallbackName },
                author = author.ifBlank { "Unknown Author" },
                publisher = publisher,
                genre = subject,
                year = date.yearOrEmpty(),
                description = description,
                language = language,
                format = BookFormat.MOBI
            ),
            coverBytes = cover
        )

    private fun extractMetadataWithLibmobi(
        file: File,
        fallbackName: String,
        cacheDir: File,
        includeCover: Boolean
    ): MobiMetadataResult {
        val coverFile = if (includeCover) File.createTempFile("mobi_cover_", ".img", cacheDir) else null
        try {
            MobiNative(file).use { book ->
                val m = book.metadata(coverFile)
                val coverBytes = coverFile
                    ?.takeIf { it.length() in 1..MAX_COVER_BYTES }
                    ?.readBytes()
                return MobiMetadataResult(
                    metadata = BookMetadata(
                        title = m.title.ifBlank { fallbackName },
                        author = m.author.ifBlank { "Unknown Author" },
                        publisher = m.publisher,
                        genre = m.subject,
                        year = m.date.yearOrEmpty(),
                        description = m.description,
                        language = m.language,
                        format = BookFormat.MOBI
                    ),
                    coverBytes = coverBytes
                )
            }
        } catch (e: ReaderException) {
            throw e
        } catch (e: LinkageError) {
            CrashReporter.logReader(
                CrashLogLevel.ERROR,
                TAG,
                "libmobi native library failed to load for ${file.name}",
                e
            )
            throw ReaderException.NativeParserFailure(
                "libmobi native library failed to load: ${e.rootMessage()}",
                e
            )
        } catch (t: Throwable) {
            CrashReporter.logReader(
                CrashLogLevel.ERROR,
                TAG,
                "libmobi metadata extraction failed for ${file.name}",
                t
            )
            throw ReaderException.NativeParserFailure(
                "libmobi metadata extraction failed: ${t.rootMessage()}",
                t
            )
        } finally {
            coverFile?.let { runCatching { it.delete() } }
        }
    }

    fun parseBookChapters(
        resolver: ContentResolver,
        uri: Uri,
        fallbackName: String,
        chapterByteThresholdBytes: Int,
        cacheDir: File
    ): MobiBookContent {
        val (file, spooled) = materialize(resolver, uri, cacheDir)
        val assetDir = File(cacheDir, "mobi_${System.nanoTime()}")
        if (!assetDir.mkdirs() && !assetDir.isDirectory) {
            runCatching { assetDir.deleteRecursively() }
            if (spooled) runCatching { file.delete() }
            throw ReaderException.CorruptArchive("Cannot create MOBI work directory")
        }
        try {
            MobiNative(file).use { book ->
                val meta = book.metadata(null)
                val parts = book.extractParts(assetDir)
                if (parts.isEmpty()) {
                    throw ReaderException.CorruptArchive("libmobi extracted no MOBI content")
                }

                val markup = parts.filter { it.isMarkup() }.sortedBy { it.uid }
                if (markup.isEmpty()) {
                    throw ReaderException.CorruptArchive("MOBI contains no markup parts")
                }

                val resourceFiles = LinkedHashMap<String, File>()
                parts.asSequence()
                    .filter { !it.isMarkup() }
                    .forEach { part ->
                        resourceFiles[part.file.name] = part.file
                    }

                val chapters = ArrayList<Pair<String, String>>()
                for (part in markup) {
                    val rawHtml = part.file.readText(Charsets.UTF_8)
                    val title = HtmlSplitter.extractXhtmlTitle(rawHtml) ?: fallbackName
                    chapters.addAll(
                        HtmlSplitter.splitHtmlToChapters(
                            rawHtml = rawHtml,
                            fallbackTitle = title,
                            byteThreshold = chapterByteThresholdBytes
                        )
                    )
                }
                if (chapters.isEmpty()) {
                    throw ReaderException.CorruptArchive("MOBI markup is empty")
                }

                val metadata = BookMetadata(
                    title = meta.title.ifBlank { fallbackName },
                    author = meta.author.ifBlank { "Unknown Author" },
                    publisher = meta.publisher,
                    genre = meta.subject,
                    year = meta.date.yearOrEmpty(),
                    description = meta.description,
                    language = meta.language,
                    format = BookFormat.MOBI,
                    totalChapters = chapters.size
                )
                return MobiBookContent(
                    metadata = metadata,
                    htmlChapters = chapters,
                    resourceFiles = resourceFiles,
                    assetDir = assetDir
                )
            }
        } catch (e: ReaderException) {
            runCatching { assetDir.deleteRecursively() }
            throw e
        } catch (e: LinkageError) {
            runCatching { assetDir.deleteRecursively() }
            CrashReporter.logReader(
                CrashLogLevel.ERROR,
                TAG,
                "libmobi native library failed to load for ${file.name}",
                e
            )
            throw ReaderException.NativeParserFailure(
                "libmobi native library failed to load: ${e.rootMessage()}",
                e
            )
        } catch (t: Throwable) {
            runCatching { assetDir.deleteRecursively() }
            CrashReporter.logReader(
                CrashLogLevel.ERROR,
                TAG,
                "libmobi parsing failed for ${file.name}",
                t
            )
            throw ReaderException.NativeParserFailure(
                "libmobi parsing failed: ${t.rootMessage()}",
                t
            )
        } finally {
            if (spooled) runCatching { file.delete() }
        }
    }

    private fun materialize(resolver: ContentResolver, uri: Uri, cacheDir: File): Pair<File, Boolean> {
        if (uri.scheme == "file") {
            val path = uri.path
            if (!path.isNullOrBlank()) {
                val f = File(path)
                if (f.isFile) return f to false
            }
        }
        val temp = BoundedStreams.spoolToTempFileIfNeeded(resolver, uri, cacheDir, "mobi_in_")
        return temp to true
    }

    private fun Throwable.rootMessage(): String {
        var current: Throwable? = this
        var last: Throwable = this
        while (current != null) {
            last = current
            current = current.cause
        }
        return last.message?.takeIf { it.isNotBlank() } ?: last.javaClass.simpleName
    }

    private fun String.yearOrEmpty(): String {
        if (isBlank()) return ""
        return Regex("\\d{4}").find(this)?.value ?: take(4)
    }
}
