package com.example.data.scanner

import android.content.Context
import android.graphics.pdf.PdfRenderer
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.util.Xml
import com.example.engine.common.BoundedStreams
import com.example.engine.common.SeekableFdChannel
import com.example.engine.reflowable.MobiParser
import com.example.model.BookFormat
import com.github.junrar.Archive
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import org.apache.commons.compress.archivers.sevenz.SevenZFile
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.archivers.zip.ZipFile
import org.jsoup.Jsoup
import org.xmlpull.v1.XmlPullParser
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.util.Locale

data class ExtractedLibraryMetadata(
    val title: String,
    val author: String = "Unknown Author",
    val series: String = "",
    val genre: String = "",
    val publisher: String = "",
    val year: String = "",
    val tagsCsv: String = "",
    val totalPages: Int = 1,
    val totalChapters: Int = 1
)

/**
 * Fast, streaming metadata extractor used by LibraryScanner so every supported format
 * populates rich library metadata (title, author, series, genre, publisher, year, tags, counts)
 * without loading full document bodies into memory.
 */
object LibraryMetadataExtractor {

    fun extract(
        context: Context,
        uri: Uri,
        format: BookFormat,
        fallbackTitle: String
    ): ExtractedLibraryMetadata {
        return runCatching {
            when (format) {
                BookFormat.EPUB -> extractEpubMetadata(context, uri, fallbackTitle)
                BookFormat.MOBI -> {
                    val m = MobiParser.extractMetadataOnly(context.contentResolver, uri, fallbackTitle).metadata
                    ExtractedLibraryMetadata(
                        title = m.title.ifBlank { fallbackTitle },
                        author = m.author.ifBlank { "Unknown Author" },
                        series = m.series,
                        genre = m.genre,
                        publisher = m.publisher,
                        year = m.year
                    )
                }
                BookFormat.FB2 -> extractFb2Metadata(context, uri, fallbackTitle)
                BookFormat.CBZ, BookFormat.CBR, BookFormat.CBT, BookFormat.CB7 ->
                    extractComicMetadata(context, uri, format, fallbackTitle)
                BookFormat.PDF -> extractPdfMetadata(context, uri, fallbackTitle)
                BookFormat.DOCX -> extractDocxMetadata(context, uri, fallbackTitle)
                BookFormat.ODT, BookFormat.FODT -> extractOdtMetadata(context, uri, format == BookFormat.FODT, fallbackTitle)
                BookFormat.HTML, BookFormat.XHTML, BookFormat.MHTML -> extractHtmlMetadata(context, uri, fallbackTitle)
                BookFormat.SVG -> extractSvgMetadata(context, uri, fallbackTitle)
                BookFormat.AUDIO -> extractAudioMetadata(context, uri, fallbackTitle)
                else -> ExtractedLibraryMetadata(title = fallbackTitle)
            }
        }.getOrElse {
            ExtractedLibraryMetadata(title = fallbackTitle)
        }
    }

    private fun extractEpubMetadata(context: Context, uri: Uri, fallbackTitle: String): ExtractedLibraryMetadata {
        var channel: SeekableFdChannel? = null
        var spooled: File? = null
        return try {
            val zf = if (uri.scheme == "file" && uri.path != null) {
                ZipFile.builder().setFile(File(uri.path!!)).get()
            } else {
                channel = SeekableFdChannel.open(context.contentResolver, uri)
                if (channel != null) {
                    ZipFile.builder().setSeekableByteChannel(channel).get()
                } else {
                    spooled = BoundedStreams.spoolToTempFileIfNeeded(context.contentResolver, uri, context.cacheDir, "meta_epub_")
                    ZipFile.builder().setFile(spooled).get()
                }
            }
            zf.use { zip ->
                val containerEntry = zip.getEntry("META-INF/container.xml") ?: return ExtractedLibraryMetadata(fallbackTitle)
                val containerBytes = zip.getInputStream(containerEntry).use { BoundedStreams.readBoundedBytes(it, 256 * 1024) }
                val opfPath = parseContainerOpfPath(containerBytes) ?: return ExtractedLibraryMetadata(fallbackTitle)
                val opfEntry = zip.getEntry(opfPath) ?: return ExtractedLibraryMetadata(fallbackTitle)
                val opfBytes = zip.getInputStream(opfEntry).use { BoundedStreams.readBoundedBytes(it, 2 * 1024 * 1024) }
                parseOpfMetadata(opfBytes, fallbackTitle)
            }
        } finally {
            runCatching { channel?.close() }
            runCatching { spooled?.delete() }
        }
    }

    private fun parseContainerOpfPath(bytes: ByteArray): String? {
        val parser = Xml.newPullParser()
        parser.setInput(ByteArrayInputStream(bytes), "UTF-8")
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG && parser.name == "rootfile") {
                return parser.getAttributeValue(null, "full-path")
            }
            event = parser.next()
        }
        return null
    }

    private fun parseOpfMetadata(bytes: ByteArray, fallbackTitle: String): ExtractedLibraryMetadata {
        val parser = Xml.newPullParser()
        parser.setInput(ByteArrayInputStream(bytes), "UTF-8")
        var title = fallbackTitle
        val authors = mutableListOf<String>()
        var publisher = ""
        var year = ""
        val subjects = mutableListOf<String>()
        var series = ""
        var spineCount = 0
        var currentTag = ""
        var metaProp = ""

        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> {
                    val name = parser.name.substringAfter(':').lowercase(Locale.ROOT)
                    currentTag = name
                    when (name) {
                        "meta" -> {
                            metaProp = parser.getAttributeValue(null, "property").orEmpty()
                            val metaName = parser.getAttributeValue(null, "name").orEmpty()
                            val content = parser.getAttributeValue(null, "content").orEmpty()
                            if (metaName == "calibre:series" && content.isNotBlank()) series = content
                        }
                        "itemref" -> spineCount++
                    }
                }
                XmlPullParser.TEXT -> {
                    val text = parser.text?.trim().orEmpty()
                    if (text.isNotEmpty()) {
                        when (currentTag) {
                            "title" -> title = text
                            "creator" -> if (text !in authors) authors.add(text)
                            "publisher" -> if (publisher.isBlank()) publisher = text
                            "date" -> if (year.isBlank()) year = Regex("\\d{4}").find(text)?.value ?: text.take(4)
                            "subject" -> if (text !in subjects) subjects.add(text)
                            "meta" -> if (metaProp == "belongs-to-collection" && series.isBlank()) series = text
                        }
                    }
                }
                XmlPullParser.END_TAG -> {
                    currentTag = ""
                    metaProp = ""
                }
            }
            event = parser.next()
        }

        return ExtractedLibraryMetadata(
            title = title,
            author = authors.joinToString(", ").ifBlank { "Unknown Author" },
            series = series,
            genre = subjects.firstOrNull().orEmpty(),
            publisher = publisher,
            year = year,
            tagsCsv = subjects.drop(1).joinToString(", "),
            totalChapters = spineCount.coerceAtLeast(1)
        )
    }

    private fun extractFb2Metadata(context: Context, uri: Uri, fallbackTitle: String): ExtractedLibraryMetadata {
        context.contentResolver.openInputStream(uri)?.use { stream ->
            val parser = Xml.newPullParser()
            parser.setInput(stream, null)

            var title = fallbackTitle
            var firstName = ""
            var middleName = ""
            var lastName = ""
            val authors = mutableListOf<String>()
            val genres = mutableListOf<String>()
            var series = ""
            var year = ""
            var publisher = ""
            var inTitleInfo = false
            var inPublishInfo = false
            var inAuthor = false
            var currentTag = ""

            var event = parser.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                when (event) {
                    XmlPullParser.START_TAG -> {
                        val name = parser.name.substringAfter(':').lowercase(Locale.ROOT)
                        currentTag = name
                        if (name == "body" || name == "binary") break
                        when (name) {
                            "title-info" -> inTitleInfo = true
                            "publish-info" -> inPublishInfo = true
                            "author" -> if (inTitleInfo) {
                                inAuthor = true
                                firstName = ""
                                middleName = ""
                                lastName = ""
                            }
                            "sequence" -> if (inTitleInfo && series.isBlank()) {
                                series = parser.getAttributeValue(null, "name").orEmpty().trim()
                            }
                        }
                    }
                    XmlPullParser.TEXT -> {
                        val t = parser.text?.trim().orEmpty()
                        if (t.isNotEmpty()) {
                            when {
                                inTitleInfo && currentTag == "book-title" -> title = t
                                inTitleInfo && currentTag == "genre" -> genres.add(t)
                                inTitleInfo && currentTag == "date" && year.isBlank() -> {
                                    year = Regex("\\d{4}").find(t)?.value ?: t.take(4)
                                }
                                inAuthor && currentTag == "first-name" -> firstName = t
                                inAuthor && currentTag == "middle-name" -> middleName = t
                                inAuthor && currentTag == "last-name" -> lastName = t
                                inPublishInfo && currentTag == "publisher" -> publisher = t
                                inPublishInfo && currentTag == "year" && year.isBlank() -> year = t.take(4)
                            }
                        }
                    }
                    XmlPullParser.END_TAG -> {
                        val name = parser.name.substringAfter(':').lowercase(Locale.ROOT)
                        when (name) {
                            "title-info" -> inTitleInfo = false
                            "publish-info" -> inPublishInfo = false
                            "author" -> if (inAuthor) {
                                inAuthor = false
                                val full = listOf(firstName, middleName, lastName).filter { it.isNotBlank() }.joinToString(" ")
                                if (full.isNotBlank()) authors.add(full)
                            }
                        }
                        currentTag = ""
                    }
                }
                event = parser.next()
            }

            return ExtractedLibraryMetadata(
                title = title,
                author = authors.joinToString(", ").ifBlank { "Unknown Author" },
                series = series,
                genre = genres.firstOrNull().orEmpty(),
                publisher = publisher,
                year = year,
                tagsCsv = genres.drop(1).joinToString(", ")
            )
        }
        return ExtractedLibraryMetadata(fallbackTitle)
    }

    private fun extractComicMetadata(
        context: Context,
        uri: Uri,
        format: BookFormat,
        fallbackTitle: String
    ): ExtractedLibraryMetadata {
        var comicInfoBytes: ByteArray? = null
        var imageCount = 0

        when (format) {
            BookFormat.CBZ -> {
                var channel: SeekableFdChannel? = null
                var spooled: File? = null
                try {
                    val zf = if (uri.scheme == "file" && uri.path != null) {
                        ZipFile.builder().setFile(File(uri.path!!)).get()
                    } else {
                        channel = SeekableFdChannel.open(context.contentResolver, uri)
                        if (channel != null) ZipFile.builder().setSeekableByteChannel(channel).get()
                        else {
                            spooled = BoundedStreams.spoolToTempFileIfNeeded(context.contentResolver, uri, context.cacheDir, "meta_cbz_")
                            ZipFile.builder().setFile(spooled).get()
                        }
                    }
                    zf.use { zip ->
                        val entries = zip.entries
                        while (entries.hasMoreElements()) {
                            val e = entries.nextElement()
                            if (e.isDirectory) continue
                            if (e.name.endsWith("ComicInfo.xml", ignoreCase = true)) {
                                zip.getInputStream(e).use { comicInfoBytes = BoundedStreams.readBoundedBytes(it, 512 * 1024) }
                            } else if (isImageFileName(e.name)) {
                                imageCount++
                            }
                        }
                    }
                } finally {
                    runCatching { channel?.close() }
                    runCatching { spooled?.delete() }
                }
            }
            BookFormat.CB7 -> {
                var channel: SeekableFdChannel? = null
                var spooled: File? = null
                try {
                    val sz = if (uri.scheme == "file" && uri.path != null) {
                        SevenZFile.builder().setFile(File(uri.path!!)).get()
                    } else {
                        channel = SeekableFdChannel.open(context.contentResolver, uri)
                        if (channel != null) SevenZFile.builder().setSeekableByteChannel(channel).get()
                        else {
                            spooled = BoundedStreams.spoolToTempFileIfNeeded(context.contentResolver, uri, context.cacheDir, "meta_cb7_")
                            SevenZFile.builder().setFile(spooled).get()
                        }
                    }
                    sz.use { seven ->
                        var e = seven.nextEntry
                        while (e != null) {
                            if (!e.isDirectory) {
                                if (e.name.endsWith("ComicInfo.xml", ignoreCase = true)) {
                                    seven.getInputStream(e).use { comicInfoBytes = BoundedStreams.readBoundedBytes(it, 512 * 1024) }
                                } else if (isImageFileName(e.name)) {
                                    imageCount++
                                }
                            }
                            e = seven.nextEntry
                        }
                    }
                } finally {
                    runCatching { channel?.close() }
                    runCatching { spooled?.delete() }
                }
            }
            BookFormat.CBR -> {
                var spooled: File? = null
                try {
                    val file = if (uri.scheme == "file" && uri.path != null) {
                        File(uri.path!!)
                    } else {
                        spooled = BoundedStreams.spoolToTempFileIfNeeded(context.contentResolver, uri, context.cacheDir, "meta_cbr_")
                        spooled
                    }
                    Archive(file).use { rar ->
                        for (fh in rar.fileHeaders) {
                            if (fh.isDirectory) continue
                            if (fh.fileName.endsWith("ComicInfo.xml", ignoreCase = true)) {
                                rar.getInputStream(fh).use { comicInfoBytes = BoundedStreams.readBoundedBytes(it, 512 * 1024) }
                            } else if (isImageFileName(fh.fileName)) {
                                imageCount++
                            }
                        }
                    }
                } finally {
                    runCatching { spooled?.delete() }
                }
            }
            BookFormat.CBT -> {
                context.contentResolver.openInputStream(uri)?.use { stream ->
                    TarArchiveInputStream(stream).use { tar ->
                        var e = tar.nextEntry
                        while (e != null) {
                            if (!e.isDirectory) {
                                if (e.name.endsWith("ComicInfo.xml", ignoreCase = true)) {
                                    comicInfoBytes = BoundedStreams.readBoundedBytes(tar, 512 * 1024)
                                } else if (isImageFileName(e.name)) {
                                    imageCount++
                                }
                            }
                            e = tar.nextEntry
                        }
                    }
                }
            }
            else -> Unit
        }

        val xmlBytes = comicInfoBytes ?: return ExtractedLibraryMetadata(
            title = fallbackTitle,
            totalPages = imageCount.coerceAtLeast(1)
        )
        return parseComicInfoXml(xmlBytes, fallbackTitle, imageCount)
    }

    private fun parseComicInfoXml(bytes: ByteArray, fallbackTitle: String, pageCount: Int): ExtractedLibraryMetadata {
        val parser = Xml.newPullParser()
        parser.setInput(ByteArrayInputStream(bytes), "UTF-8")
        var title = fallbackTitle
        var series = ""
        var writer = ""
        var publisher = ""
        var genre = ""
        var year = ""
        var tags = ""
        var tag = ""

        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> tag = parser.name.lowercase(Locale.ROOT)
                XmlPullParser.TEXT -> {
                    val v = parser.text?.trim().orEmpty()
                    if (v.isNotEmpty()) {
                        when (tag) {
                            "title" -> title = v
                            "series" -> series = v
                            "writer" -> writer = v
                            "penciller" -> if (writer.isBlank()) writer = v
                            "publisher" -> publisher = v
                            "genre" -> genre = v
                            "year" -> year = v.take(4)
                            "tags" -> tags = v
                        }
                    }
                }
                XmlPullParser.END_TAG -> tag = ""
            }
            event = parser.next()
        }
        return ExtractedLibraryMetadata(
            title = title,
            author = writer.ifBlank { "Unknown Author" },
            series = series,
            genre = genre,
            publisher = publisher,
            year = year,
            tagsCsv = tags,
            totalPages = pageCount.coerceAtLeast(1)
        )
    }

    private fun extractPdfMetadata(context: Context, uri: Uri, fallbackTitle: String): ExtractedLibraryMetadata {
        var title = fallbackTitle
        var author = "Unknown Author"
        var genre = ""
        var publisher = ""
        var year = ""
        var tags = ""
        var pages = 1

        runCatching {
            val pfd: ParcelFileDescriptor? = if (uri.scheme == "file" && uri.path != null) {
                ParcelFileDescriptor.open(File(uri.path!!), ParcelFileDescriptor.MODE_READ_ONLY)
            } else {
                context.contentResolver.openFileDescriptor(uri, "r")
            }
            pfd?.use { fd ->
                PdfRenderer(fd).use { renderer ->
                    pages = renderer.pageCount.coerceAtLeast(1)
                }
            }
        }

        runCatching {
            context.contentResolver.openInputStream(uri)?.use { stream ->
                PDDocument.load(stream, MemoryUsageSetting.setupTempFileOnly()).use { doc ->
                    val info = doc.documentInformation
                    if (!info.title.isNullOrBlank()) title = info.title.trim()
                    if (!info.author.isNullOrBlank()) author = info.author.trim()
                    if (!info.subject.isNullOrBlank()) genre = info.subject.trim()
                    if (!info.producer.isNullOrBlank()) publisher = info.producer.trim()
                    if (!info.keywords.isNullOrBlank()) tags = info.keywords.trim()
                    info.creationDate?.let { cal ->
                        year = cal.get(java.util.Calendar.YEAR).toString()
                    }
                    if (pages <= 1) pages = doc.numberOfPages.coerceAtLeast(1)
                }
            }
        }

        return ExtractedLibraryMetadata(
            title = title,
            author = author,
            genre = genre,
            publisher = publisher,
            year = year,
            tagsCsv = tags,
            totalPages = pages
        )
    }

    private fun extractDocxMetadata(context: Context, uri: Uri, fallbackTitle: String): ExtractedLibraryMetadata {
        var channel: SeekableFdChannel? = null
        var spooled: File? = null
        return try {
            val zf = if (uri.scheme == "file" && uri.path != null) {
                ZipFile.builder().setFile(File(uri.path!!)).get()
            } else {
                channel = SeekableFdChannel.open(context.contentResolver, uri)
                if (channel != null) ZipFile.builder().setSeekableByteChannel(channel).get()
                else {
                    spooled = BoundedStreams.spoolToTempFileIfNeeded(context.contentResolver, uri, context.cacheDir, "meta_docx_")
                    ZipFile.builder().setFile(spooled).get()
                }
            }
            zf.use { zip ->
                val core = zip.getEntry("docProps/core.xml") ?: return ExtractedLibraryMetadata(fallbackTitle)
                val bytes = zip.getInputStream(core).use { BoundedStreams.readBoundedBytes(it, 256 * 1024) }
                parseDublinCoreXml(bytes, fallbackTitle)
            }
        } finally {
            runCatching { channel?.close() }
            runCatching { spooled?.delete() }
        }
    }

    private fun extractOdtMetadata(
        context: Context,
        uri: Uri,
        isFlatXml: Boolean,
        fallbackTitle: String
    ): ExtractedLibraryMetadata {
        if (isFlatXml) {
            context.contentResolver.openInputStream(uri)?.use { stream ->
                val head = BoundedStreams.readBoundedBytes(stream, 64 * 1024)
                return parseDublinCoreXml(head, fallbackTitle)
            }
            return ExtractedLibraryMetadata(fallbackTitle)
        }
        var channel: SeekableFdChannel? = null
        var spooled: File? = null
        return try {
            val zf = if (uri.scheme == "file" && uri.path != null) {
                ZipFile.builder().setFile(File(uri.path!!)).get()
            } else {
                channel = SeekableFdChannel.open(context.contentResolver, uri)
                if (channel != null) ZipFile.builder().setSeekableByteChannel(channel).get()
                else {
                    spooled = BoundedStreams.spoolToTempFileIfNeeded(context.contentResolver, uri, context.cacheDir, "meta_odt_")
                    ZipFile.builder().setFile(spooled).get()
                }
            }
            zf.use { zip ->
                val meta = zip.getEntry("meta.xml") ?: return ExtractedLibraryMetadata(fallbackTitle)
                val bytes = zip.getInputStream(meta).use { BoundedStreams.readBoundedBytes(it, 256 * 1024) }
                parseDublinCoreXml(bytes, fallbackTitle)
            }
        } finally {
            runCatching { channel?.close() }
            runCatching { spooled?.delete() }
        }
    }

    private fun parseDublinCoreXml(bytes: ByteArray, fallbackTitle: String): ExtractedLibraryMetadata {
        val parser = Xml.newPullParser()
        parser.setInput(ByteArrayInputStream(bytes), "UTF-8")
        var title = fallbackTitle
        var author = "Unknown Author"
        var genre = ""
        var year = ""
        var tags = ""
        var currentTag = ""

        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> currentTag = parser.name.substringAfter(':').lowercase(Locale.ROOT)
                XmlPullParser.TEXT -> {
                    val v = parser.text?.trim().orEmpty()
                    if (v.isNotEmpty()) {
                        when (currentTag) {
                            "title" -> title = v
                            "creator", "initial-creator" -> if (author == "Unknown Author") author = v
                            "subject" -> genre = v
                            "keywords" -> tags = v
                            "date", "creation-date", "created" -> if (year.isBlank()) {
                                year = Regex("\\d{4}").find(v)?.value ?: v.take(4)
                            }
                        }
                    }
                }
                XmlPullParser.END_TAG -> currentTag = ""
            }
            event = parser.next()
        }
        return ExtractedLibraryMetadata(
            title = title,
            author = author,
            genre = genre,
            year = year,
            tagsCsv = tags
        )
    }

    private fun extractHtmlMetadata(context: Context, uri: Uri, fallbackTitle: String): ExtractedLibraryMetadata {
        val head = context.contentResolver.openInputStream(uri)?.use {
            BoundedStreams.readBoundedBytes(it, 32 * 1024).toString(Charsets.UTF_8)
        } ?: return ExtractedLibraryMetadata(fallbackTitle)
        val doc = Jsoup.parse(head)
        val title = doc.title().trim().ifBlank { fallbackTitle }
        val author = doc.selectFirst("meta[name=author]")?.attr("content")?.trim()?.ifBlank { "Unknown Author" }
            ?: "Unknown Author"
        val publisher = doc.selectFirst("meta[name=publisher]")?.attr("content")?.trim().orEmpty()
        val keywords = doc.selectFirst("meta[name=keywords]")?.attr("content")?.trim().orEmpty()
        val date = doc.selectFirst("meta[name=date], meta[name=DC.date]")?.attr("content")?.trim().orEmpty()
        return ExtractedLibraryMetadata(
            title = title,
            author = author,
            publisher = publisher,
            year = Regex("\\d{4}").find(date)?.value.orEmpty(),
            tagsCsv = keywords
        )
    }

    private fun extractSvgMetadata(context: Context, uri: Uri, fallbackTitle: String): ExtractedLibraryMetadata {
        val head = context.contentResolver.openInputStream(uri)?.use {
            BoundedStreams.readBoundedBytes(it, 16 * 1024).toString(Charsets.UTF_8)
        } ?: return ExtractedLibraryMetadata(fallbackTitle)
        val title = Regex("<title[^>]*>(.*?)</title>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
            .find(head)?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.isNotBlank() } ?: fallbackTitle
        return ExtractedLibraryMetadata(title = title)
    }

    private fun extractAudioMetadata(context: Context, uri: Uri, fallbackTitle: String): ExtractedLibraryMetadata {
        val retriever = MediaMetadataRetriever()
        return try {
            if (uri.scheme == "file" && uri.path != null) {
                retriever.setDataSource(uri.path)
            } else {
                retriever.setDataSource(context, uri)
            }
            val title = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)?.trim()
                ?.ifBlank { fallbackTitle } ?: fallbackTitle
            val author = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)?.trim()
                ?: retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST)?.trim()
                ?: "Unknown Author"
            val album = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM)?.trim().orEmpty()
            val genre = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_GENRE)?.trim().orEmpty()
            val year = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_YEAR)?.trim()?.take(4).orEmpty()
            ExtractedLibraryMetadata(
                title = title,
                author = author.ifBlank { "Unknown Author" },
                series = album,
                genre = genre,
                year = year
            )
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun isImageFileName(name: String): Boolean {
        val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
        return ext in setOf("jpg", "jpeg", "png", "webp", "gif", "bmp")
    }
}
