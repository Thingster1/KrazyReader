package krazy.books.reader.data.scanner

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.ParcelFileDescriptor
import com.artifex.mupdf.fitz.Document
import com.github.axet.djvulibre.DjvuLibre
import krazy.books.reader.engine.common.BoundedStreams
import krazy.books.reader.engine.common.SevenZipArchives
import krazy.books.reader.engine.reflowable.MobiParser
import krazy.books.reader.model.BookFormat
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.parser.Parser as JsoupXmlParser
import java.io.ByteArrayInputStream
import java.io.File
import java.util.Locale

data class ExtractedLibraryMetadata(
    val title: String,
    val author: String = "Unknown Author",
    val series: String = "",
    val seriesNumber: String = "",
    val genre: String = "",
    val publisher: String = "",
    val year: String = "",
    val tagsCsv: String = "",
    val description: String = "",
    val coverPath: String = "",
    val totalPages: Int = 1,
    val totalChapters: Int = 1
)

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
                    val m = MobiParser.extractMetadataOnly(
                        resolver = context.contentResolver,
                        uri = uri,
                        fallbackName = fallbackTitle,
                        cacheDir = context.cacheDir,
                        includeCover = false
                    ).metadata
                    ExtractedLibraryMetadata(
                        title = m.title.ifBlank { fallbackTitle },
                        author = m.author.ifBlank { "Unknown Author" },
                        series = m.series,
                        genre = m.genre,
                        publisher = m.publisher,
                        year = m.year,
                        description = m.description,
                        coverPath = "mobi:cover"
                    )
                }
                BookFormat.FB2 -> extractFb2Metadata(context, uri, fallbackTitle)
                BookFormat.CBZ, BookFormat.CBR, BookFormat.CBT, BookFormat.CB7 ->
                    extractComicMetadata(context, uri, format, fallbackTitle)
                BookFormat.PDF, BookFormat.XPS -> extractMuPdfMetadata(context, uri, fallbackTitle)
                BookFormat.DJVU -> extractDjvuMetadata(context, uri, fallbackTitle)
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
        SevenZipArchives.open(context, uri, context.cacheDir, "meta_epub_").use { zip ->
            val containerBytes = zip.read("META-INF/container.xml", 256 * 1024)
                ?: return ExtractedLibraryMetadata(fallbackTitle)
            val opfPath = parseContainerOpfPath(containerBytes) ?: return ExtractedLibraryMetadata(fallbackTitle)
            val opfBytes = zip.read(opfPath, 2 * 1024 * 1024) ?: return ExtractedLibraryMetadata(fallbackTitle)
            val parsed = parseOpfMetadata(opfBytes, fallbackTitle, opfPath)
            val resolvedCover = CoverResolver.resolveEpub(zip, readBytes = false)
            return if (resolvedCover != null) {
                parsed.copy(coverPath = resolvedCover.entryPath)
            } else {
                parsed
            }
        }
    }

    private fun Element.localTagName(): String =
        tagName().substringAfter(':').lowercase(Locale.ROOT)

    private fun parseContainerOpfPath(bytes: ByteArray): String? {
        val doc = Jsoup.parse(ByteArrayInputStream(bytes), "UTF-8", "", JsoupXmlParser.xmlParser())
        return doc.allElements.firstOrNull { it.localTagName() == "rootfile" }
            ?.attr("full-path")?.takeIf { it.isNotBlank() }
    }

    private fun parseOpfMetadata(
        bytes: ByteArray,
        fallbackTitle: String,
        opfPath: String = ""
    ): ExtractedLibraryMetadata {
        val doc = Jsoup.parse(ByteArrayInputStream(bytes), "UTF-8", "", JsoupXmlParser.xmlParser())
        var title = fallbackTitle
        val authors = mutableListOf<String>()
        var publisher = ""
        var year = ""
        val subjects = mutableListOf<String>()
        var series = ""
        var seriesNumber = ""
        var seriesCollectionId = ""
        var description = ""
        var spineCount = 0
        var metaCoverId = ""
        var guideCoverHref = ""
        val manifestById = mutableMapOf<String, String>()
        val manifestCoverCandidates = mutableListOf<String>()

        for (el in doc.allElements) {
            when (el.localTagName()) {
                "title" -> el.text().trim().takeIf { it.isNotEmpty() }?.let { title = it }
                "creator" -> el.text().trim().takeIf { it.isNotEmpty() && it !in authors }?.let { authors.add(it) }
                "publisher" -> if (publisher.isBlank()) publisher = el.text().trim()
                "description" -> if (description.isBlank()) {
                    el.text().trim().takeIf { it.isNotEmpty() }?.let { description = it }
                }
                "date" -> if (year.isBlank()) {
                    val v = el.text().trim()
                    if (v.isNotEmpty()) year = Regex("\\d{4}").find(v)?.value ?: v.take(4)
                }
                "subject" -> el.text().trim().takeIf { it.isNotEmpty() && it !in subjects }?.let { subjects.add(it) }
                "item" -> {
                    val id = el.attr("id").trim()
                    val href = el.attr("href").trim()
                    val mediaType = el.attr("media-type").trim()
                    val properties = el.attr("properties").trim()
                    if (id.isNotBlank() && href.isNotBlank()) manifestById[id] = href
                    if (href.isNotBlank() && mediaType.startsWith("image/", ignoreCase = true) &&
                        (properties.split(' ').any { it.equals("cover-image", true) } ||
                            id.contains("cover", true) || href.contains("cover", true))
                    ) {
                        if (properties.split(' ').any { it.equals("cover-image", true) }) {
                            manifestCoverCandidates.add(0, href)
                        } else {
                            manifestCoverCandidates.add(href)
                        }
                    }
                }
                "reference" -> {
                    if (el.attr("type").trim().equals("cover", ignoreCase = true)) {
                        guideCoverHref = el.attr("href").trim()
                    }
                }
                "meta" -> {
                    val prop = el.attr("property").trim()
                    val name = el.attr("name").trim()
                    val content = el.attr("content").trim()
                    when {
                        name == "calibre:series" && content.isNotBlank() -> series = content
                        name == "calibre:series_index" && content.isNotBlank() -> seriesNumber = content
                        prop == "belongs-to-collection" && series.isBlank() -> {
                            el.text().trim().takeIf { it.isNotBlank() }?.let {
                                series = it
                                seriesCollectionId = el.attr("id").trim()
                            }
                        }
                        prop == "group-position" -> {
                            val pos = content.ifBlank { el.text().trim() }
                            if (pos.isNotBlank()) {
                                val refines = el.attr("refines").trim().removePrefix("#")
                                if (seriesCollectionId.isBlank() || refines.isBlank() || refines == seriesCollectionId) {
                                    seriesNumber = pos
                                }
                            }
                        }
                        name.equals("cover", ignoreCase = true) && content.isNotBlank() -> {
                            metaCoverId = content
                        }
                    }
                }
                "itemref" -> spineCount++
            }
        }

        val coverHref = manifestCoverCandidates.firstOrNull()
            ?: manifestById[metaCoverId]
            ?: guideCoverHref.takeIf { it.isNotBlank() }
            ?: ""
        val coverPath = if (coverHref.isNotBlank()) {
            val baseDir = opfPath.substringBeforeLast('/', "")
            val clean = coverHref.substringBefore('#').substringBefore('?')
            if (clean.startsWith("/")) clean.trimStart('/')
            else if (baseDir.isBlank()) clean
            else normalizeRelativePath("$baseDir/$clean")
        } else ""

        return ExtractedLibraryMetadata(
            title = title,
            author = authors.joinToString(", ").ifBlank { "Unknown Author" },
            series = series,
            seriesNumber = seriesNumber,
            genre = subjects.firstOrNull().orEmpty(),
            publisher = publisher,
            year = year,
            tagsCsv = subjects.drop(1).joinToString(", "),
            description = description,
            coverPath = coverPath,
            totalChapters = spineCount.coerceAtLeast(1)
        )
    }

    private fun normalizeRelativePath(path: String): String {
        val out = ArrayDeque<String>()
        for (segment in path.replace('\\', '/').split('/')) {
            when (segment) {
                "", "." -> Unit
                ".." -> if (out.isNotEmpty()) out.removeLast()
                else -> out.addLast(segment)
            }
        }
        return out.joinToString("/")
    }

    private fun extractFb2Metadata(context: Context, uri: Uri, fallbackTitle: String): ExtractedLibraryMetadata {
        context.contentResolver.openInputStream(uri)?.use { stream ->
            val headBytes = BoundedStreams.readBoundedBytes(stream, 256 * 1024)
            val doc = Jsoup.parse(ByteArrayInputStream(headBytes), null, "", JsoupXmlParser.xmlParser())
            val titleInfo = doc.allElements.firstOrNull { it.localTagName() == "title-info" }
            val publishInfo = doc.allElements.firstOrNull { it.localTagName() == "publish-info" }

            val title = titleInfo?.allElements?.firstOrNull { it.localTagName() == "book-title" }
                ?.text()?.trim()?.ifBlank { null } ?: fallbackTitle
            val authors = titleInfo?.allElements
                ?.filter { it.localTagName() == "author" }
                ?.mapNotNull { authorEl ->
                    val first = authorEl.allElements.firstOrNull { it.localTagName() == "first-name" }?.text()?.trim().orEmpty()
                    val middle = authorEl.allElements.firstOrNull { it.localTagName() == "middle-name" }?.text()?.trim().orEmpty()
                    val last = authorEl.allElements.firstOrNull { it.localTagName() == "last-name" }?.text()?.trim().orEmpty()
                    listOf(first, middle, last).filter { it.isNotBlank() }.joinToString(" ").ifBlank { null }
                }.orEmpty()
            val genres = titleInfo?.allElements
                ?.filter { it.localTagName() == "genre" }
                ?.mapNotNull { it.text().trim().takeIf { g -> g.isNotBlank() } }
                .orEmpty()
            val sequenceEl = titleInfo?.allElements?.firstOrNull { it.localTagName() == "sequence" }
            val series = sequenceEl?.attr("name")?.trim().orEmpty()
            val seriesNumber = sequenceEl?.attr("number")?.trim().orEmpty()
            val dateText = titleInfo?.allElements?.firstOrNull { it.localTagName() == "date" }?.text()?.trim()
                ?: publishInfo?.allElements?.firstOrNull { it.localTagName() == "year" }?.text()?.trim().orEmpty()
            val year = if (dateText.isNotBlank()) Regex("\\d{4}").find(dateText)?.value ?: dateText.take(4) else ""
            val publisher = publishInfo?.allElements?.firstOrNull { it.localTagName() == "publisher" }
                ?.text()?.trim().orEmpty()
            val description = titleInfo?.allElements?.firstOrNull { it.localTagName() == "annotation" }
                ?.text()?.trim().orEmpty()

            return ExtractedLibraryMetadata(
                title = title,
                author = authors.joinToString(", ").ifBlank { "Unknown Author" },
                series = series,
                seriesNumber = seriesNumber,
                genre = genres.firstOrNull().orEmpty(),
                publisher = publisher,
                year = year,
                tagsCsv = genres.drop(1).joinToString(", "),
                description = description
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
            BookFormat.CBZ, BookFormat.CB7, BookFormat.CBR, BookFormat.CBT -> Unit
            else -> return ExtractedLibraryMetadata(fallbackTitle)
        }
        SevenZipArchives.open(context, uri, context.cacheDir, "meta_comic_").use { opened ->
            for (entry in opened.entries) {
                if (entry.isDirectory) continue
                if (entry.path.endsWith("ComicInfo.xml", ignoreCase = true)) {
                    comicInfoBytes = opened.read(entry, 512 * 1024)
                } else if (isImageFileName(entry.path)) {
                    imageCount++
                }
            }
        }

        val xmlBytes = comicInfoBytes ?: return ExtractedLibraryMetadata(
            title = fallbackTitle,
            totalPages = imageCount.coerceAtLeast(1)
        )
        return parseComicInfoXml(xmlBytes, fallbackTitle, imageCount)
    }

    private fun parseComicInfoXml(bytes: ByteArray, fallbackTitle: String, pageCount: Int): ExtractedLibraryMetadata {
        val doc = Jsoup.parse(ByteArrayInputStream(bytes), "UTF-8", "", JsoupXmlParser.xmlParser())
        var title = fallbackTitle
        var series = ""
        var seriesNumber = ""
        var writer = ""
        var publisher = ""
        var genre = ""
        var year = ""
        var tags = ""
        var description = ""

        for (el in doc.allElements) {
            val v = el.text().trim()
            if (v.isEmpty()) continue
            when (el.localTagName()) {
                "title" -> title = v
                "series" -> series = v
                "number" -> seriesNumber = v
                "writer" -> writer = v
                "penciller" -> if (writer.isBlank()) writer = v
                "publisher" -> publisher = v
                "genre" -> genre = v
                "year" -> year = v.take(4)
                "tags" -> tags = v
                "summary" -> if (description.isBlank()) description = v
            }
        }
        return ExtractedLibraryMetadata(
            title = title,
            author = writer.ifBlank { "Unknown Author" },
            series = series,
            seriesNumber = seriesNumber,
            genre = genre,
            publisher = publisher,
            year = year,
            tagsCsv = tags,
            description = description,
            totalPages = pageCount.coerceAtLeast(1)
        )
    }

    private fun extractMuPdfMetadata(context: Context, uri: Uri, fallbackTitle: String): ExtractedLibraryMetadata {
        var title = fallbackTitle
        var author = "Unknown Author"
        var genre = ""
        var publisher = ""
        var year = ""
        var tags = ""
        var pages = 1
        var ownedTemp: File? = null
        var doc: Document? = null

        try {
            val file = if (uri.scheme == "file" && !uri.path.isNullOrBlank()) {
                File(uri.path!!)
            } else {
                BoundedStreams.spoolToTempFileIfNeeded(context.contentResolver, uri, context.cacheDir, "meta_fitz_")
                    .also { ownedTemp = it }
            }
            doc = Document.openDocument(file.absolutePath)
            pages = doc.countPages().coerceAtLeast(1)
            doc.getMetaData(Document.META_INFO_TITLE)?.trim()?.takeIf { it.isNotBlank() }?.let { title = it }
            doc.getMetaData(Document.META_INFO_AUTHOR)?.trim()?.takeIf { it.isNotBlank() }?.let { author = it }
            doc.getMetaData(Document.META_INFO_SUBJECT)?.trim()?.takeIf { it.isNotBlank() }?.let { genre = it }
            doc.getMetaData(Document.META_INFO_PRODUCER)?.trim()?.takeIf { it.isNotBlank() }?.let { publisher = it }
            doc.getMetaData(Document.META_INFO_KEYWORDS)?.trim()?.takeIf { it.isNotBlank() }?.let { tags = it }
            doc.getMetaData(Document.META_INFO_CREATIONDATE)?.let { date ->
                year = Regex("\\d{4}").find(date)?.value.orEmpty()
            }
        } finally {
            runCatching { doc?.destroy() }
            runCatching { ownedTemp?.delete() }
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

    private fun extractDjvuMetadata(context: Context, uri: Uri, fallbackTitle: String): ExtractedLibraryMetadata {
        var pfd: ParcelFileDescriptor? = null
        var djvu: DjvuLibre? = null
        var ownedTemp: File? = null
        return try {
            pfd = if (uri.scheme == "file" && !uri.path.isNullOrBlank()) {
                ParcelFileDescriptor.open(File(uri.path!!), ParcelFileDescriptor.MODE_READ_ONLY)
            } else {
                context.contentResolver.openFileDescriptor(uri, "r") ?: run {
                    val temp = BoundedStreams.spoolToTempFileIfNeeded(context.contentResolver, uri, context.cacheDir, "meta_djvu_")
                    ownedTemp = temp
                    ParcelFileDescriptor.open(temp, ParcelFileDescriptor.MODE_READ_ONLY)
                }
            }
            val instance = DjvuLibre(pfd!!.fileDescriptor)
            djvu = instance
            val pages = runCatching { instance.pagesCount }.getOrDefault(1).coerceAtLeast(1)
            val title = runCatching { instance.getMeta(DjvuLibre.META_TITLE) }
                .getOrNull()?.trim()?.takeIf { it.isNotBlank() } ?: fallbackTitle
            val author = runCatching { instance.getMeta(DjvuLibre.META_AUTHOR) }
                .getOrNull()?.trim()?.takeIf { it.isNotBlank() } ?: "Unknown Author"
            ExtractedLibraryMetadata(title = title, author = author, totalPages = pages)
        } catch (_: Throwable) {
            ExtractedLibraryMetadata(title = fallbackTitle)
        } finally {
            runCatching { djvu?.close() }
            runCatching { pfd?.close() }
            runCatching { ownedTemp?.delete() }
        }
    }

    private fun extractDocxMetadata(context: Context, uri: Uri, fallbackTitle: String): ExtractedLibraryMetadata {
        SevenZipArchives.open(context, uri, context.cacheDir, "meta_docx_").use { zip ->
            val bytes = zip.read("docProps/core.xml", 256 * 1024)
                ?: return ExtractedLibraryMetadata(fallbackTitle)
            return parseDublinCoreXml(bytes, fallbackTitle)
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
        SevenZipArchives.open(context, uri, context.cacheDir, "meta_odt_").use { zip ->
            val bytes = zip.read("meta.xml", 256 * 1024) ?: return ExtractedLibraryMetadata(fallbackTitle)
            return parseDublinCoreXml(bytes, fallbackTitle)
        }
    }

    private fun parseDublinCoreXml(bytes: ByteArray, fallbackTitle: String): ExtractedLibraryMetadata {
        val doc = Jsoup.parse(ByteArrayInputStream(bytes), "UTF-8", "", JsoupXmlParser.xmlParser())
        var title = fallbackTitle
        var author = "Unknown Author"
        var genre = ""
        var year = ""
        var tags = ""

        for (el in doc.allElements) {
            val v = el.text().trim()
            if (v.isEmpty()) continue
            when (el.localTagName()) {
                "title" -> title = v
                "creator", "initial-creator" -> if (author == "Unknown Author") author = v
                "subject" -> genre = v
                "keywords" -> tags = v
                "date", "creation-date", "created" -> if (year.isBlank()) {
                    year = Regex("\\d{4}").find(v)?.value ?: v.take(4)
                }
            }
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
        val nameLower = (uri.lastPathSegment ?: "").lowercase(Locale.ROOT)
        if (nameLower.endsWith(".m3u") || nameLower.endsWith(".m3u8")) {
            return ExtractedLibraryMetadata(title = fallbackTitle, author = "Playlist")
        }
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
