package krazy.books.reader.data.scanner

import android.content.Context
import android.net.Uri
import android.util.Base64
import krazy.books.reader.engine.common.BoundedStreams
import krazy.books.reader.engine.common.NaturalOrderComparator
import krazy.books.reader.engine.common.SevenZipArchive
import krazy.books.reader.engine.common.SevenZipArchives
import krazy.books.reader.model.BookFormat
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.parser.Parser as JsoupXmlParser
import java.io.ByteArrayInputStream
import java.net.URLDecoder
import java.util.Locale

/**
 * One shared cover resolution pipeline used by both the library scanner and the Coil
 * [krazy.books.reader.data.coil.BookCoverFetcher]. The scanner stores only [entryPath] (a
 * deterministic reference/cache key); the fetcher reads the bytes lazily.
 */
data class ResolvedCover(
    val entryPath: String = "",
    val bytes: ByteArray? = null
)

object CoverResolver {

    private const val MAX_COVER_BYTES = 32 * 1024 * 1024
    private const val MAX_FB2_BYTES = 96 * 1024 * 1024

    fun resolve(context: Context, uri: Uri, format: BookFormat): ResolvedCover? = runCatching {
        when (format) {
            BookFormat.EPUB -> SevenZipArchives.open(context, uri, context.cacheDir, "cover_epub_").use { zip ->
                resolveEpub(zip, readBytes = true)
            }
            BookFormat.CBZ, BookFormat.CBR, BookFormat.CBT, BookFormat.CB7 ->
                SevenZipArchives.open(context, uri, context.cacheDir, "cover_comic_").use { zip ->
                    resolveComic(zip, format, readBytes = true)
                }
            BookFormat.FB2 -> resolveFb2(context, uri)
            else -> null
        }
    }.getOrNull()

    fun resolveReference(context: Context, uri: Uri, format: BookFormat): ResolvedCover? = runCatching {
        when (format) {
            BookFormat.EPUB -> SevenZipArchives.open(context, uri, context.cacheDir, "cover_epub_ref_").use { zip ->
                resolveEpub(zip, readBytes = false)
            }
            BookFormat.CBZ, BookFormat.CBR, BookFormat.CBT, BookFormat.CB7 ->
                SevenZipArchives.open(context, uri, context.cacheDir, "cover_comic_ref_").use { zip ->
                    resolveComic(zip, format, readBytes = false)
                }
            BookFormat.FB2 -> resolveFb2(context, uri)
            else -> null
        }
    }.getOrNull()

    fun resolveEpub(zip: SevenZipArchive, readBytes: Boolean): ResolvedCover? {
        val containerBytes = zip.read("META-INF/container.xml", 256 * 1024) ?: return null
        val opfPath = parseContainerOpfPath(containerBytes) ?: return null
        val opfBytes = zip.read(opfPath, 2 * 1024 * 1024) ?: return null
        val doc = parseXml(opfBytes)
        val opfDir = opfPath.substringBeforeLast('/', "")

        val manifest = mutableListOf<ManifestItem>()
        var metaCoverId = ""
        var guideCoverHref = ""
        for (el in doc.allElements) {
            when (el.localTagName()) {
                "item" -> {
                    val id = el.attr("id").trim()
                    val href = el.attr("href").trim()
                    if (id.isNotBlank() && href.isNotBlank()) {
                        manifest.add(
                            ManifestItem(
                                id = id,
                                href = href,
                                mediaType = el.attr("media-type").trim(),
                                properties = el.attr("properties").trim()
                            )
                        )
                    }
                }
                "meta" -> {
                    if (el.attr("name").trim().equals("cover", ignoreCase = true)) {
                        metaCoverId = el.attr("content").trim()
                    }
                }
                "reference" -> {
                    if (el.attr("type").trim().equals("cover", ignoreCase = true)) {
                        guideCoverHref = el.attr("href").trim()
                    }
                }
            }
        }

        val candidates = mutableListOf<String>()

        manifest.firstOrNull { it.properties.split(' ').any { p -> p.equals("cover-image", true) } }
            ?.let { candidates.add(it.href) }

        if (metaCoverId.isNotBlank()) {
            manifest.firstOrNull { it.id == metaCoverId }?.let { candidates.add(it.href) }
        }

        if (guideCoverHref.isNotBlank()) candidates.add(guideCoverHref)

        manifest.filter { item ->
            isImageMediaType(item.mediaType) &&
                (item.id.contains("cover", true) || item.href.contains("cover", true))
        }.forEach { candidates.add(it.href) }

        // Cover-page hints: an XHTML page named cover that embeds the real image.
        manifest.filter { item ->
            isHtmlMediaType(item.mediaType) &&
                (item.id.contains("cover", true) || item.href.contains("cover", true))
        }.forEach { page ->
            val pagePath = resolveRelative(opfDir, page.href)
            val pageBytes = zip.read(pagePath, 2 * 1024 * 1024) ?: return@forEach
            val pageDir = pagePath.substringBeforeLast('/', "")
            extractImageHrefFromMarkup(pageBytes)?.let { imgHref ->
                candidates.add(resolveRelative(pageDir, imgHref))
            }
        }

        // NCX / navigation hints pointing at a cover document.
        manifest.firstOrNull {
            it.mediaType.contains("dtbncx", true) || it.href.endsWith(".ncx", true)
        }?.let { ncx ->
            val ncxPath = resolveRelative(opfDir, ncx.href)
            val ncxBytes = zip.read(ncxPath, 2 * 1024 * 1024)
            if (ncxBytes != null) {
                extractNcxCoverHref(ncxBytes)?.let { href ->
                    val ncxDir = ncxPath.substringBeforeLast('/', "")
                    val target = resolveRelative(ncxDir, href)
                    val targetBytes = zip.read(target, 2 * 1024 * 1024)
                    if (targetBytes != null) {
                        extractImageHrefFromMarkup(targetBytes)?.let { img ->
                            candidates.add(resolveRelative(target.substringBeforeLast('/', ""), img))
                        } ?: candidates.add(target)
                    }
                }
            }
        }

        for (candidate in candidates) {
            val path = if (candidate.startsWith("/")) {
                resolveRelative("", candidate.trimStart('/'))
            } else {
                resolveRelative(opfDir, candidate)
            }
            val entry = findEntry(zip, path) ?: continue
            if (!isImagePath(entry.path)) continue
            val bytes = if (readBytes) zip.read(entry, MAX_COVER_BYTES) else null
            return ResolvedCover(entryPath = entry.path, bytes = bytes)
        }

        // Explicit fallback files only — never an arbitrary first image.
        for (name in EPUB_FALLBACK_NAMES) {
            val entry = zip.entries.firstOrNull {
                !it.isDirectory && it.path.substringAfterLast('/').equals(name, ignoreCase = true)
            } ?: continue
            val bytes = if (readBytes) zip.read(entry, MAX_COVER_BYTES) else null
            return ResolvedCover(entryPath = entry.path, bytes = bytes)
        }
        return null
    }

    fun resolveComic(zip: SevenZipArchive, format: BookFormat, readBytes: Boolean): ResolvedCover? {
        val images = zip.entries.filter { !it.isDirectory && isImagePath(it.path) }
        if (images.isEmpty()) return null

        val comicInfo = zip.entries.firstOrNull {
            !it.isDirectory && it.path.substringAfterLast('/').equals("ComicInfo.xml", ignoreCase = true)
        }
        val comicInfoBytes = comicInfo?.let { zip.read(it, 512 * 1024) }
        val orderedPages = comicInfoBytes?.let { parseComicPageOrder(it) }.orEmpty()

        val comicDir = comicInfo?.path?.substringBeforeLast('/', "").orEmpty()
        val candidates = mutableListOf<String>()
        orderedPages.forEach { page ->
            candidates.add(resolveRelative(comicDir, page))
        }
        // ComicInfo page order can be relative to the archive root instead.
        orderedPages.forEach { page -> candidates.add(resolveRelative("", page)) }

        for (candidate in candidates) {
            val entry = findEntry(zip, candidate) ?: continue
            if (!isImagePath(entry.path)) continue
            val bytes = if (readBytes) zip.read(entry, MAX_COVER_BYTES) else null
            return ResolvedCover(entryPath = entry.path, bytes = bytes)
        }

        for (name in COMIC_FALLBACK_NAMES) {
            val entry = images.firstOrNull {
                it.path.substringAfterLast('/').equals(name, ignoreCase = true)
            } ?: continue
            val bytes = if (readBytes) zip.read(entry, MAX_COVER_BYTES) else null
            return ResolvedCover(entryPath = entry.path, bytes = bytes)
        }

        val firstPage = images.sortedWith(compareBy(NaturalOrderComparator) { it.path }).firstOrNull()
            ?: return null
        val bytes = if (readBytes) zip.read(firstPage, MAX_COVER_BYTES) else null
        return ResolvedCover(entryPath = firstPage.path, bytes = bytes)
    }

    fun resolveFb2(context: Context, uri: Uri): ResolvedCover? {
        val raw = context.contentResolver.openInputStream(uri)?.use { stream ->
            BoundedStreams.readBoundedBytes(stream, MAX_FB2_BYTES).toString(Charsets.UTF_8)
        } ?: return null
        val doc = Jsoup.parse(raw, "", JsoupXmlParser.xmlParser())

        val coverId = doc.allElements.firstOrNull { it.localTagName() == "coverpage" }
            ?.allElements
            ?.firstOrNull { it.localTagName() == "image" }
            ?.attributes()
            ?.firstOrNull { it.key.endsWith("href", ignoreCase = true) }
            ?.value?.trimStart('#')
            ?.trim()

        val binaries = doc.allElements.filter { it.localTagName() == "binary" }
        val chosen = binaries.firstOrNull { it.attr("id").trim() == coverId }
            ?: binaries.firstOrNull { coverId.isNullOrBlank() }
            ?: return null
        val b64 = chosen.text().trim()
        if (b64.isBlank()) return null
        val bytes = runCatching { Base64.decode(b64, Base64.DEFAULT) }.getOrNull() ?: return null
        return ResolvedCover(
            entryPath = "fb2:${chosen.attr("id").trim().ifBlank { "binary" }}",
            bytes = bytes
        )
    }

    private data class ManifestItem(
        val id: String,
        val href: String,
        val mediaType: String,
        val properties: String
    )

    private fun Element.localTagName(): String =
        tagName().substringAfter(':').lowercase(Locale.ROOT)

    private fun parseXml(bytes: ByteArray) =
        Jsoup.parse(ByteArrayInputStream(bytes), "UTF-8", "", JsoupXmlParser.xmlParser())

    private fun parseContainerOpfPath(bytes: ByteArray): String? =
        parseXml(bytes).allElements.firstOrNull { it.localTagName() == "rootfile" }
            ?.attr("full-path")?.takeIf { it.isNotBlank() }

    private fun extractImageHrefFromMarkup(bytes: ByteArray): String? {
        val doc = runCatching {
            Jsoup.parse(ByteArrayInputStream(bytes), "UTF-8", "", JsoupXmlParser.xmlParser())
        }.getOrNull() ?: return null
        val img = doc.allElements.firstOrNull { it.localTagName() == "img" }
            ?.attr("src")?.trim()?.takeIf { it.isNotBlank() }
        if (img != null) return img
        val svgImage = doc.allElements.firstOrNull { it.localTagName() == "image" }
        return svgImage?.attributes()?.asList()
            ?.firstOrNull { it.key.endsWith("href", ignoreCase = true) }
            ?.value?.trim()?.takeIf { it.isNotBlank() }
    }

    private fun extractNcxCoverHref(bytes: ByteArray): String? {
        val doc = parseXml(bytes)
        val navPoints = doc.allElements.filter { it.localTagName() == "navpoint" }
        val coverPoint = navPoints.firstOrNull { point ->
            val label = point.allElements.firstOrNull { it.localTagName() == "text" }?.text().orEmpty()
            label.contains("cover", ignoreCase = true)
        } ?: return null
        return coverPoint.allElements.firstOrNull { it.localTagName() == "content" }
            ?.attr("src")?.trim()?.takeIf { it.isNotBlank() }
    }

    private fun parseComicPageOrder(bytes: ByteArray): List<String> {
        val doc = parseXml(bytes)
        val pages = doc.allElements.filter { it.localTagName() == "page" }
        if (pages.isEmpty()) return emptyList()
        val ordered = pages.sortedBy { it.attr("Image").toIntOrNull() ?: Int.MAX_VALUE }
        val front = ordered.firstOrNull {
            it.attr("Type").equals("FrontCover", true) || it.attr("Type").equals("Cover", true)
        }
        val chosen = front ?: ordered.firstOrNull()
        val result = mutableListOf<String>()
        chosen?.attr("Image")?.trim()?.takeIf { it.isNotBlank() }?.let { result.add(it) }
        ordered.forEach { page ->
            page.attr("Image").trim().takeIf { it.isNotBlank() && it !in result }?.let { result.add(it) }
        }
        return result
    }

    private fun findEntry(zip: SevenZipArchive, path: String) =
        zip.entries.firstOrNull { !it.isDirectory && it.path.equals(path, ignoreCase = true) }
            ?: zip.entries.firstOrNull {
                !it.isDirectory && it.path.trimStart('/').equals(path.trimStart('/'), ignoreCase = true)
            }

    private fun resolveRelative(baseDir: String, href: String): String {
        val cleanHref = href.substringBefore('#').substringBefore('?')
        val decoded = runCatching { URLDecoder.decode(cleanHref, "UTF-8") }.getOrDefault(cleanHref)
            .replace('\\', '/')
        if (decoded.startsWith("/")) {
            return normalizeSegments(decoded.trimStart('/'))
        }
        val combined = if (baseDir.isBlank()) decoded else "$baseDir/$decoded"
        return normalizeSegments(combined)
    }

    private fun normalizeSegments(path: String): String {
        val out = ArrayDeque<String>()
        for (segment in path.split('/')) {
            when (segment) {
                "", "." -> Unit
                ".." -> if (out.isNotEmpty()) out.removeLast()
                else -> out.addLast(segment)
            }
        }
        return out.joinToString("/")
    }

    private fun isImagePath(path: String): Boolean {
        val l = path.lowercase(Locale.ROOT)
        return l.endsWith(".jpg") || l.endsWith(".jpeg") || l.endsWith(".png") ||
            l.endsWith(".webp") || l.endsWith(".gif") || l.endsWith(".bmp")
    }

    private fun isImageMediaType(mediaType: String): Boolean =
        mediaType.startsWith("image/", ignoreCase = true)

    private fun isHtmlMediaType(mediaType: String): Boolean =
        mediaType.contains("html", ignoreCase = true) || mediaType.contains("xml", ignoreCase = true)

    private val EPUB_FALLBACK_NAMES = listOf(
        "cover.png", "cover.jpg", "cover.jpeg",
        "index-1.png", "index-1.jpg", "index-1.jpeg",
        "titlepage.png", "titlepage.jpg", "titlepage.jpeg"
    )

    private val COMIC_FALLBACK_NAMES = listOf(
        "cover.png", "cover.jpg", "cover.jpeg", "cover.webp",
        "index-1.png", "index-1.jpg", "index-1.jpeg", "index-1.webp"
    )
}
