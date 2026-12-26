package krazy.books.reader.engine.reflowable

import android.util.Base64
import krazy.books.reader.model.BookFormat
import krazy.books.reader.model.BookMetadata
import krazy.books.reader.services.crash.CrashLogLevel
import krazy.books.reader.services.crash.CrashReporter
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.ByteArrayInputStream
import java.io.InputStreamReader
import java.io.Reader
import java.nio.charset.Charset
import java.util.Locale

internal object Fb2Parser {

    private const val TAG = "Fb2Parser"

    private const val SUBTITLE_CLASS = "subtitle"
    private const val POEM_CLASS = "poem"
    private const val STANZA_CLASS = "stanza"
    private const val VERSE_CLASS = "verse"
    private const val EPIGRAPH_CLASS = "epigraph"
    private const val CITE_CLASS = "cite"
    private const val TEXT_AUTHOR_CLASS = "text-author"
    private const val SUBSECTION_CLASS = "subsection"
    private const val EMPTY_LINE_CLASS = "empty-line"

    private val TITLE_RE = Regex(
        "<h[1-6][^>]*>(.*?)</h[1-6]>",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    )
    private val TAGS_RE = Regex("<[^>]+>")
    private val FONT_EXTENSIONS = setOf("ttf", "otf", "woff", "woff2", "eot")
    private val SPACE_RE = Regex("\\s+")

    private class FontState {
        val binaries = HashMap<String, ByteArray>(4)
        val mimes = HashMap<String, String>(4)
        val faceMap = HashMap<String, String>(4)
        val stylesheetCss = StringBuilder(256)
    }

    private data class CoverInfo(
        val id: String?,
        val bytes: ByteArray?,
        val dataUri: String
    )

    fun convert(bytes: ByteArray, fallbackTitle: String, byteThreshold: Int): ConvertedBook {
        val meta = HashMap<String, String>(16)
        val imageBinaries = HashMap<String, ByteArray>(8)
        val imageMimes = HashMap<String, String>(8)
        val fonts = FontState()
        val coverHrefHolder = arrayOfNulls<String>(1)

        parseMetadataAndBinaries(bytes, meta, imageBinaries, imageMimes, fonts, coverHrefHolder)

        CrashReporter.logReader(
            CrashLogLevel.DEBUG,
            TAG,
            "pass 1: images=${imageBinaries.size} fonts=${fonts.binaries.size} " +
                "faces=${fonts.faceMap.size} meta=${meta.keys}"
        )

        val cover = resolveCover(coverHrefHolder[0], imageBinaries, imageMimes)
        val fontCss = buildFontFaceCss(fonts)
        fonts.binaries.clear()
        fonts.mimes.clear()

        val parserChapters = ArrayList<Pair<String, String>>(64)
        parseBody(bytes, imageBinaries, imageMimes, fontCss, parserChapters)
        CrashReporter.logReader(CrashLogLevel.DEBUG, TAG, "pass 2: chapters=${parserChapters.size}")

        val title = meta["book-title"].orEmpty().trim().ifEmpty { fallbackTitle }
        val author = buildAuthor(meta).ifBlank { "Unknown Author" }
        val publisher = meta["publisher"].orEmpty().trim()
        val synopsis = meta["annotation"].orEmpty().trim()
        val genre = meta["genre"].orEmpty().trim()
        val rawYear = meta["year"].orEmpty().trim().ifEmpty { meta["date"].orEmpty().trim() }
        val year = Regex("\\d{4}").find(rawYear)?.value ?: rawYear.take(4).takeIf { it.length == 4 }.orEmpty()

        val finalChapters = ArrayList<Pair<String, String>>(parserChapters.size + 1)
        val resources = LinkedHashMap<String, ByteArray>()
        if (cover.dataUri.isNotEmpty()) {
            finalChapters.add(
                "Cover" to HtmlSplitter.wrapHtml(
                    "Cover",
                    "",
                    buildCoverHtml(cover.dataUri)
                )
            )
            if (cover.id != null && cover.bytes != null) {
                resources[cover.id] = cover.bytes
            }
        }
        finalChapters.addAll(parserChapters)
        if (finalChapters.isEmpty()) {
            finalChapters.add(
                title to HtmlSplitter.wrapHtml(title, "", "<p></p>")
            )
        }

        val metadata = BookMetadata(
            title = title,
            author = author,
            genre = genre,
            publisher = publisher,
            year = year,
            description = synopsis,
            format = BookFormat.FB2,
            totalChapters = finalChapters.size
        )
        return ConvertedBook(
            metadata = metadata,
            chapters = finalChapters,
            resources = resources,
            coverKey = cover.id
        )
    }

    private fun parseMetadataAndBinaries(
        bytes: ByteArray,
        meta: MutableMap<String, String>,
        imageBinaries: MutableMap<String, ByteArray>,
        imageMimes: MutableMap<String, String>,
        fonts: FontState,
        coverHrefOut: Array<String?>
    ) {
        openReader(bytes).use { reader ->
            val parser = newParser()
            parser.setInput(reader)

            var inTitleInfo = false
            var inPublishInfo = false
            var inCoverpage = false
            var inFirstAuthor = false
            var authorCaptured = false
            var titleCaptured = false
            var publisherCaptured = false
            var annotationCaptured = false
            var currentCapture: String? = null
            var inStylesheet = false

            while (true) {
                val event = parser.next()
                if (event == XmlPullParser.END_DOCUMENT) break

                when (event) {
                    XmlPullParser.START_TAG -> {
                        when (parser.name) {
                            "title-info" -> inTitleInfo = true
                            "publish-info" -> inPublishInfo = true
                            "coverpage" -> if (inTitleInfo) inCoverpage = true
                            "stylesheet" -> {
                                inStylesheet = true
                                val type = parser.getAttributeValue(null, "type") ?: ""
                                if (type.isNotEmpty() && !type.contains("css", true)) {
                                    inStylesheet = false
                                }
                            }

                            "author" -> if (inTitleInfo && !authorCaptured) {
                                inFirstAuthor = true
                                authorCaptured = true
                            }

                            "book-title" -> if (inTitleInfo && !titleCaptured) {
                                currentCapture = "book-title"
                                titleCaptured = true
                            }

                            "first-name" -> if (inFirstAuthor) currentCapture = "author-first"
                            "middle-name" -> if (inFirstAuthor) currentCapture = "author-middle"
                            "last-name" -> if (inFirstAuthor) currentCapture = "author-last"
                            "nickname" -> if (inFirstAuthor && !meta.containsKey("author-nick"))
                                currentCapture = "author-nick"

                            "genre" -> if (inTitleInfo && !meta.containsKey("genre")) {
                                currentCapture = "genre"
                            }

                            "date" -> if (inTitleInfo && !meta.containsKey("date")) {
                                currentCapture = "date"
                            }

                            "publisher" -> if (inPublishInfo && !publisherCaptured) {
                                currentCapture = "publisher"
                                publisherCaptured = true
                            }

                            "year" -> if (inPublishInfo && !meta.containsKey("year")) {
                                currentCapture = "year"
                            }

                            "annotation" -> if (inTitleInfo && !annotationCaptured) {
                                currentCapture = "annotation"
                                annotationCaptured = true
                            }

                            "image" -> if (inCoverpage && coverHrefOut[0] == null) {
                                coverHrefOut[0] = readHref(parser)
                            }

                            "binary" -> {
                                consumeBinary(parser, imageBinaries, imageMimes, fonts)
                            }
                        }
                    }

                    XmlPullParser.END_TAG -> {
                        when (parser.name) {
                            "title-info" -> inTitleInfo = false
                            "publish-info" -> inPublishInfo = false
                            "coverpage" -> inCoverpage = false
                            "author" -> inFirstAuthor = false
                            "stylesheet" -> inStylesheet = false
                            "book-title", "first-name", "middle-name",
                            "last-name", "nickname", "genre", "date",
                            "publisher", "year", "annotation" -> {
                                currentCapture = null
                            }
                        }
                    }

                    XmlPullParser.TEXT, XmlPullParser.CDSECT -> {
                        if (inStylesheet) {
                            fonts.stylesheetCss.append(parser.text)
                            continue
                        }
                        val key = currentCapture
                        if (key != null) {
                            val existing = meta[key]
                            val t = parser.text
                            meta[key] = if (existing.isNullOrEmpty()) t else "$existing $t"
                        }
                    }
                }
            }
        }
    }

    private fun consumeBinary(
        parser: XmlPullParser,
        imageBinaries: MutableMap<String, ByteArray>,
        imageMimes: MutableMap<String, String>,
        fonts: FontState
    ) {
        val id = parser.getAttributeValue(null, "id") ?: return
        if (id.isEmpty()) return
        val declaredType = parser.getAttributeValue(null, "content-type")
        val text = try {
            parser.nextText()
        } catch (t: Throwable) {
            CrashReporter.logReader(CrashLogLevel.WARN, TAG, "binary '$id' nextText failed", t)
            return
        }
        val cleaned = text.replace(SPACE_RE, "")
        if (cleaned.isEmpty()) return
        val bytes = try {
            Base64.decode(cleaned, Base64.DEFAULT)
        } catch (t: Throwable) {
            CrashReporter.logReader(CrashLogLevel.WARN, TAG, "binary '$id' base64 decode failed", t)
            return
        }
        if (bytes.isEmpty()) return

        if (isFontBinary(id, declaredType)) {
            val mime = normalizeFontMime(declaredType, id)
            fonts.binaries[id] = bytes
            fonts.mimes[id] = mime
            val faceName = fontFaceName(id, declaredType)
            if (faceName.isNotEmpty()) {
                fonts.faceMap.putIfAbsent(faceName, id)
            }
        } else {
            imageBinaries[id] = bytes
            imageMimes[id] = if (!declaredType.isNullOrEmpty() &&
                declaredType.startsWith("image/", ignoreCase = true)
            ) {
                declaredType.lowercase(Locale.ROOT)
            } else {
                mimeForFb2Binary(id)
            }
        }
    }

    private fun parseBody(
        bytes: ByteArray,
        binaries: Map<String, ByteArray>,
        binaryMimes: Map<String, String>,
        fontCss: String,
        out: MutableList<Pair<String, String>>
    ) {
        openReader(bytes).use { reader ->
            val parser = newParser()
            parser.setInput(reader)

            var inMainBody = false
            var bodyDepth = 0
            var sectionDepth = 0
            var inTitle = false
            var titleDepth = 0

            val cur = StringBuilder(64 * 1024)
            val titleBuf = StringBuilder(64)
            var chapterTitle = ""
            val pendingFontSpans = ArrayList<Pair<String, String?>>(4)

            fun flushChapter() {
                if (cur.isEmpty()) return
                val t = chapterTitle
                    .ifEmpty { extractTitle(cur.toString()) }
                    .ifEmpty { "Chapter ${out.size + 1}" }
                val headExtras = if (fontCss.isEmpty()) "" else "<style>$fontCss</style>"
                out.add(t to HtmlSplitter.wrapHtml(t, headExtras, cur.toString()))
                cur.setLength(0)
                chapterTitle = ""
                pendingFontSpans.clear()
            }

            fun appendRaw(s: String) {
                cur.append(s)
            }

            fun appendText(s: String) {
                if (s.isNotEmpty()) cur.append(escapeHtml(s))
            }

            while (true) {
                val event = parser.next()
                if (event == XmlPullParser.END_DOCUMENT) break

                when (event) {
                    XmlPullParser.START_TAG -> {
                        val name = parser.name
                        when (name) {
                            "body" -> {
                                if (!inMainBody) {
                                    val bodyName = parser.getAttributeValue(null, "name") ?: ""
                                    if (bodyName.isEmpty() || bodyName == "main") {
                                        inMainBody = true
                                        bodyDepth = 0
                                    }
                                }
                            }

                            "section" -> if (inMainBody) {
                                bodyDepth++
                                if (bodyDepth == 1) {
                                    if (cur.isNotEmpty()) flushChapter()
                                    sectionDepth = 1
                                } else {
                                    sectionDepth++
                                    val id = parser.getAttributeValue(null, "id")
                                    val idAttr = if (!id.isNullOrEmpty())
                                        " id=\"${escapeHtml(id)}\"" else ""
                                    appendRaw("<div class=\"$SUBSECTION_CLASS\"$idAttr>")
                                }
                            }

                            "title" -> if (inMainBody && bodyDepth >= 1) {
                                inTitle = true
                                titleDepth = bodyDepth
                                titleBuf.setLength(0)
                                if (titleDepth == 1) appendRaw("<h2>")
                                else if (titleDepth == 2) appendRaw("<h3>")
                                else appendRaw("<h4>")
                            }

                            "subtitle" -> if (inMainBody && !inTitle) {
                                appendRaw("<p class=\"$SUBTITLE_CLASS\">")
                                val face = parser.getAttributeValue(null, "face")
                                if (!face.isNullOrEmpty()) {
                                    appendRaw("<span style=\"font-family:'")
                                    appendRaw(escapeCssString(face))
                                    appendRaw("',serif;\">")
                                    pendingFontSpans.add("subtitle-inner" to face)
                                }
                            }

                            "p" -> if (inMainBody && !inTitle) {
                                val id = parser.getAttributeValue(null, "id")
                                val style = parser.getAttributeValue(null, "style") ?: ""
                                val cls = when {
                                    style.contains("text-align:center") -> " class=\"centered\""
                                    style.contains("text-align:right") -> " class=\"right\""
                                    style.contains("margin-left:") -> " class=\"indented\""
                                    style.contains("font-style:italic") -> " class=\"italic\""
                                    !id.isNullOrEmpty() -> " id=\"${escapeHtml(id)}\""
                                    else -> ""
                                }
                                appendRaw("<p$cls>")
                                val face = parser.getAttributeValue(null, "face")
                                if (!face.isNullOrEmpty()) {
                                    appendRaw("<span style=\"font-family:'")
                                    appendRaw(escapeCssString(face))
                                    appendRaw("',serif;\">")
                                    pendingFontSpans.add("p-inner" to face)
                                }
                            }

                            "emphasis" -> if (inMainBody && !inTitle) {
                                val strong = parser.getAttributeValue(null, "strong")
                                if (strong == "true") appendRaw("<strong>")
                                else appendRaw("<em>")
                                val face = parser.getAttributeValue(null, "face")
                                if (!face.isNullOrEmpty()) {
                                    appendRaw("<span style=\"font-family:'")
                                    appendRaw(escapeCssString(face))
                                    appendRaw("',serif;\">")
                                    pendingFontSpans.add("emphasis-inner" to face)
                                }
                            }

                            "strong" -> if (inMainBody && !inTitle) {
                                appendRaw("<strong>")
                                val face = parser.getAttributeValue(null, "face")
                                if (!face.isNullOrEmpty()) {
                                    appendRaw("<span style=\"font-family:'")
                                    appendRaw(escapeCssString(face))
                                    appendRaw("',serif;\">")
                                    pendingFontSpans.add("strong-inner" to face)
                                }
                            }

                            "strikethrough" -> if (inMainBody && !inTitle) appendRaw("<s>")
                            "sub" -> if (inMainBody && !inTitle) appendRaw("<sub>")
                            "sup" -> if (inMainBody && !inTitle) appendRaw("<sup>")
                            "code" -> if (inMainBody && !inTitle) appendRaw("<code>")
                            "style" -> if (inMainBody && !inTitle) appendRaw("<span>")

                            "a" -> if (inMainBody && !inTitle) {
                                val href = readHref(parser)
                                if (!href.isNullOrEmpty()) {
                                    val safe = escapeHtml(href)
                                    if (href.startsWith("#")) {
                                        appendRaw("<a href=\"$safe\">")
                                    } else {
                                        appendRaw("<a href=\"$safe\" target=\"_blank\">")
                                    }
                                } else {
                                    appendRaw("<a>")
                                }
                            }

                            "poem" -> if (inMainBody && !inTitle) {
                                appendRaw("<div class=\"$POEM_CLASS\">")
                            }

                            "stanza" -> if (inMainBody && !inTitle) {
                                appendRaw("<div class=\"$STANZA_CLASS\">")
                            }

                            "v" -> if (inMainBody && !inTitle) {
                                appendRaw("<div class=\"$VERSE_CLASS\">")
                                val face = parser.getAttributeValue(null, "face")
                                if (!face.isNullOrEmpty()) {
                                    appendRaw("<span style=\"font-family:'")
                                    appendRaw(escapeCssString(face))
                                    appendRaw("',serif;\">")
                                    pendingFontSpans.add("v-inner" to face)
                                }
                            }

                            "epigraph" -> if (inMainBody && !inTitle) {
                                appendRaw("<div class=\"$EPIGRAPH_CLASS\">")
                            }

                            "cite" -> if (inMainBody && !inTitle) {
                                appendRaw("<div class=\"$CITE_CLASS\">")
                            }

                            "text-author" -> if (inMainBody && !inTitle) {
                                appendRaw("<div class=\"$TEXT_AUTHOR_CLASS\">")
                            }

                            "date" -> if (inMainBody && !inTitle) appendRaw("<span>")

                            "empty-line" -> if (inMainBody && !inTitle) {
                                appendRaw("<p class=\"$EMPTY_LINE_CLASS\"></p>")
                            }

                            "image" -> if (inMainBody && !inTitle) {
                                val href = readHref(parser)
                                if (!href.isNullOrEmpty()) {
                                    val id = href.removePrefix("#")
                                    val data = binaries[id]
                                    if (data != null && data.isNotEmpty()) {
                                        val mime = binaryMimes[id]
                                            ?: guessImageMime(data)
                                        val b64 = base64DataUri(mime, data)
                                        appendRaw("<img src=\"$b64\"/>")
                                    }
                                }
                            }

                            "table" -> if (inMainBody && !inTitle) appendRaw("<table>")
                            "tr" -> if (inMainBody && !inTitle) appendRaw("<tr>")
                            "td" -> if (inMainBody && !inTitle) appendRaw("<td>")
                            "th" -> if (inMainBody && !inTitle) appendRaw("<th>")
                        }
                    }

                    XmlPullParser.END_TAG -> {
                        val name = parser.name
                        when (name) {
                            "body" -> if (inMainBody) {
                                inMainBody = false
                                if (cur.isNotEmpty()) flushChapter()
                            }

                            "section" -> if (inMainBody && bodyDepth >= 1) {
                                if (bodyDepth == 1) {
                                    flushChapter()
                                } else {
                                    appendRaw("</div>")
                                }
                                bodyDepth--
                                sectionDepth = bodyDepth
                            }

                            "title" -> if (inMainBody && inTitle) {
                                if (titleDepth == 1) {
                                    chapterTitle = titleBuf.toString().trim()
                                    appendRaw("</h2>")
                                } else if (titleDepth == 2) {
                                    appendRaw("</h3>")
                                } else {
                                    appendRaw("</h4>")
                                }
                                inTitle = false
                                titleBuf.setLength(0)
                            }

                            "subtitle" -> if (inMainBody && !inTitle) {
                                closePendingSpan(pendingFontSpans, "subtitle-inner", cur)
                                appendRaw("</p>")
                            }

                            "p" -> if (inMainBody && !inTitle) {
                                closePendingSpan(pendingFontSpans, "p-inner", cur)
                                appendRaw("</p>")
                            }

                            "emphasis" -> if (inMainBody && !inTitle) {
                                closePendingSpan(pendingFontSpans, "emphasis-inner", cur)
                                val strong = parser.getAttributeValue(null, "strong")
                                if (strong == "true") appendRaw("</strong>")
                                else appendRaw("</em>")
                            }

                            "strong" -> if (inMainBody && !inTitle) {
                                closePendingSpan(pendingFontSpans, "strong-inner", cur)
                                appendRaw("</strong>")
                            }

                            "strikethrough" -> if (inMainBody && !inTitle) appendRaw("</s>")
                            "sub" -> if (inMainBody && !inTitle) appendRaw("</sub>")
                            "sup" -> if (inMainBody && !inTitle) appendRaw("</sup>")
                            "code" -> if (inMainBody && !inTitle) appendRaw("</code>")
                            "style" -> if (inMainBody && !inTitle) appendRaw("</span>")
                            "a" -> if (inMainBody && !inTitle) appendRaw("</a>")

                            "poem" -> if (inMainBody && !inTitle) appendRaw("</div>")
                            "stanza" -> if (inMainBody && !inTitle) appendRaw("</div>")
                            "v" -> if (inMainBody && !inTitle) {
                                closePendingSpan(pendingFontSpans, "v-inner", cur)
                                appendRaw("</div>")
                            }

                            "epigraph" -> if (inMainBody && !inTitle) appendRaw("</div>")
                            "cite" -> if (inMainBody && !inTitle) appendRaw("</div>")
                            "text-author" -> if (inMainBody && !inTitle) appendRaw("</div>")
                            "date" -> if (inMainBody && !inTitle) appendRaw("</span>")

                            "table" -> if (inMainBody && !inTitle) appendRaw("</table>")
                            "tr" -> if (inMainBody && !inTitle) appendRaw("</tr>")
                            "td" -> if (inMainBody && !inTitle) appendRaw("</td>")
                            "th" -> if (inMainBody && !inTitle) appendRaw("</th>")
                        }
                    }

                    XmlPullParser.TEXT, XmlPullParser.CDSECT -> {
                        if (!inMainBody) continue
                        val t = parser.text
                        if (t.isEmpty()) continue
                        if (inTitle) {
                            if (titleDepth == 1) titleBuf.append(t)
                            appendText(t)
                        } else {
                            appendText(t)
                        }
                    }
                }
            }

            if (cur.isNotEmpty()) flushChapter()
        }
    }

    private fun closePendingSpan(
        pending: MutableList<Pair<String, String?>>,
        key: String,
        cur: StringBuilder
    ) {
        for (i in pending.indices.reversed()) {
            if (pending[i].first == key) {
                pending.removeAt(i)
                cur.append("</span>")
                return
            }
        }
    }

    private fun isFontBinary(id: String, contentType: String?): Boolean {
        if (!contentType.isNullOrEmpty()) {
            val ct = contentType.lowercase(Locale.ROOT)
            if (ct.startsWith("font/") || ct.startsWith("application/font")) return true
            if (ct.startsWith("application/x-font")) return true
            if (ct == "application/vnd.ms-opentype") return true
            if (ct == "application/vnd.ms-fontobject") return true
            if (ct == "application/octet-stream" && looksLikeFontId(id)) return true
        }
        return looksLikeFontId(id)
    }

    private fun looksLikeFontId(id: String): Boolean {
        val lower = id.lowercase(Locale.ROOT)
        if (lower.startsWith("font/")) return true
        val ext = lower.substringAfterLast('.', "")
        return ext in FONT_EXTENSIONS
    }

    private fun normalizeFontMime(declared: String?, id: String): String {
        if (!declared.isNullOrEmpty()) {
            val ct = declared.lowercase(Locale.ROOT)
            if (ct.startsWith("font/") || ct.startsWith("application/font") ||
                ct.startsWith("application/x-font") ||
                ct == "application/vnd.ms-opentype" ||
                ct == "application/vnd.ms-fontobject"
            ) {
                return ct
            }
        }
        val ext = id.substringAfterLast('.', "").lowercase(Locale.ROOT)
        return when (ext) {
            "woff" -> "font/woff"
            "woff2" -> "font/woff2"
            "ttf" -> "font/ttf"
            "otf" -> "font/otf"
            "eot" -> "application/vnd.ms-fontobject"
            "svg" -> "image/svg+xml"
            else -> "font/ttf"
        }
    }

    private fun fontFaceName(id: String, contentType: String?): String {
        if (!contentType.isNullOrEmpty()) {
            val m = Regex(
                """[;\s]name\s*=\s*["']?([^"';\s]+)""",
                RegexOption.IGNORE_CASE
            ).find(contentType)
            if (m != null) return m.groupValues[1]
        }
        var base = id.substringAfterLast('/', id)
        base = base.substringBeforeLast('.', base)
        if (base.equals("font", true)) {
            base = id.substringAfter("font/").substringAfter("font.", "")
            base = base.substringBeforeLast('.', base)
        }
        return base.trim()
    }

    private fun buildFontFaceCss(fonts: FontState): String {
        if (fonts.binaries.isEmpty()) return ""
        val sb = StringBuilder(256 + fonts.binaries.size * 4 * 1024)
        if (fonts.stylesheetCss.isNotEmpty()) {
            val css = fonts.stylesheetCss.toString()
            if (css.contains("@font-face")) {
                sb.append(css.trim())
                if (!css.trimEnd().endsWith("}")) sb.append('\n')
            }
        }
        for ((id, bytes) in fonts.binaries) {
            val mime = fonts.mimes[id] ?: normalizeFontMime(null, id)
            val face = fontFaceName(id, null).ifEmpty { id.substringAfterLast('/') }
            val dataUri = base64DataUri(mime, bytes)
            sb.append("@font-face{font-family:'")
            sb.append(escapeCssString(face))
            sb.append("';src:url(\"")
            sb.append(dataUri)
            sb.append("\") format('")
            sb.append(fontFormat(mime, id))
            sb.append("');font-display:swap;}\n")
        }
        return sb.toString()
    }

    private fun fontFormat(mime: String, id: String): String = when {
        mime.contains("woff2") -> "woff2"
        mime.contains("woff") -> "woff"
        mime.contains("opentype") || mime == "font/otf" ||
            id.endsWith(".otf", true) -> "opentype"
        mime == "application/vnd.ms-fontobject" ||
            id.endsWith(".eot", true) -> "embedded-opentype"
        else -> "truetype"
    }

    private fun escapeCssString(s: String): String =
        s.replace("\\", "\\\\").replace("'", "\\'").replace("\n", " ")

    private fun newParser(): XmlPullParser {
        val factory = XmlPullParserFactory.newInstance()
        factory.isNamespaceAware = false
        return factory.newPullParser()
    }

    private fun openReader(bytes: ByteArray): Reader {
        val charset: Charset = when {
            bytes.size >= 3 &&
                bytes[0] == 0xEF.toByte() &&
                bytes[1] == 0xBB.toByte() &&
                bytes[2] == 0xBF.toByte() -> Charsets.UTF_8

            bytes.size >= 2 &&
                bytes[0] == 0xFE.toByte() &&
                bytes[1] == 0xFF.toByte() -> Charsets.UTF_16BE

            bytes.size >= 2 &&
                bytes[0] == 0xFF.toByte() &&
                bytes[1] == 0xFE.toByte() -> Charsets.UTF_16LE

            else -> {
                val n = minOf(512, bytes.size)
                val ascii = String(bytes, 0, n, Charsets.US_ASCII)
                val m = Regex("""encoding\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
                    .find(ascii)
                val name = m?.groupValues?.get(1) ?: "UTF-8"
                try {
                    Charset.forName(name)
                } catch (_: Exception) {
                    Charsets.UTF_8
                }
            }
        }
        return InputStreamReader(ByteArrayInputStream(bytes), charset)
    }

    private fun readHref(parser: XmlPullParser): String? {
        parser.getAttributeValue(null, "href")?.let { if (it.isNotEmpty()) return it }
        parser.getAttributeValue(null, "l:href")?.let { if (it.isNotEmpty()) return it }
        parser.getAttributeValue(null, "xlink:href")?.let { if (it.isNotEmpty()) return it }
        for (i in 0 until parser.attributeCount) {
            val name = parser.getAttributeName(i)
            if (name.endsWith("href", ignoreCase = true)) {
                val v = parser.getAttributeValue(i)
                if (!v.isNullOrEmpty()) return v
            }
        }
        return null
    }

    private fun buildAuthor(meta: Map<String, String>): String {
        val first = meta["author-first"].orEmpty().trim()
        val middle = meta["author-middle"].orEmpty().trim()
        val last = meta["author-last"].orEmpty().trim()
        val nick = meta["author-nick"].orEmpty().trim()
        val parts = listOf(first, middle, last).filter { it.isNotEmpty() }
        if (parts.isNotEmpty()) return parts.joinToString(" ")
        return nick
    }

    private fun resolveCover(
        coverHref: String?,
        binaries: Map<String, ByteArray>,
        binaryMimes: Map<String, String>
    ): CoverInfo {
        if (binaries.isEmpty()) return CoverInfo(null, null, "")

        fun info(id: String?): CoverInfo? {
            if (id.isNullOrEmpty()) return null
            val data = binaries[id] ?: return null
            if (data.isEmpty()) return null
            val mime = binaryMimes[id] ?: mimeForFb2Binary(id)
            return CoverInfo(id, data, base64DataUri(mime, data))
        }

        if (!coverHref.isNullOrEmpty()) {
            info(coverHref.removePrefix("#"))?.let { return it }
        }
        for ((id, data) in binaries) {
            if (data.isEmpty()) continue
            val lower = id.lowercase(Locale.ROOT)
            if (lower.contains("cover") || lower.contains("front")) {
                info(id)?.let { return it }
            }
        }
        for ((id, data) in binaries) {
            val mime = binaryMimes[id] ?: ""
            if (data.isNotEmpty() && mime.startsWith("image/")) {
                info(id)?.let { return it }
            }
        }
        return CoverInfo(null, null, "")
    }

    private fun mimeForFb2Binary(id: String): String =
        when (id.substringAfterLast('.', "").lowercase(Locale.ROOT)) {
            "jpg", "jpeg" -> "image/jpeg"
            "png" -> "image/png"
            "gif" -> "image/gif"
            "svg" -> "image/svg+xml"
            "webp" -> "image/webp"
            "bmp" -> "image/bmp"
            else -> "image/jpeg"
        }

    private fun guessImageMime(data: ByteArray): String = when {
        data.size > 8 && data[0] == 0x89.toByte() && data[1] == 0x50.toByte() &&
            data[2] == 0x4E.toByte() && data[3] == 0x47.toByte() -> "image/png"
        data.size > 3 && data[0] == 0xFF.toByte() && data[1] == 0xD8.toByte() -> "image/jpeg"
        data.size > 3 && data[0] == 0x47.toByte() && data[1] == 0x49.toByte() &&
            data[2] == 0x46.toByte() -> "image/gif"
        data.size > 12 && data[0] == 0x52.toByte() && data[1] == 0x49.toByte() &&
            data[2] == 0x46.toByte() && data[3] == 0x46.toByte() &&
            data[8] == 0x57.toByte() && data[9] == 0x45.toByte() &&
            data[10] == 0x42.toByte() && data[11] == 0x50.toByte() -> "image/webp"
        data.size > 2 && data[0] == 0x42.toByte() && data[1] == 0x4D.toByte() -> "image/bmp"
        data.size > 4 && data[0] == 0x3C.toByte() -> "image/svg+xml"
        else -> "image/jpeg"
    }

    private fun base64DataUri(mime: String, bytes: ByteArray): String =
        "data:$mime;base64," + Base64.encodeToString(bytes, Base64.NO_WRAP)

    private fun buildCoverHtml(coverB64: String): String = """
        <div class="cover-page">
            <img src="$coverB64" alt="Book Cover"/>
        </div>
    """.trimIndent()

    private fun extractTitle(html: String): String {
        val m = TITLE_RE.find(html) ?: return ""
        return TAGS_RE.replace(m.groupValues[1], "").trim()
    }

    private fun escapeHtml(text: String): String =
        text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
            .replace("\"", "&quot;").replace("'", "&#039;")
}
