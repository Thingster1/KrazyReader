package com.example.engine.reflowable

import android.util.Base64
import android.util.Xml
import com.example.engine.common.BoundedStreams
import com.example.model.BookFormat
import com.example.model.BookMetadata
import org.apache.commons.compress.archivers.zip.ZipArchiveInputStream
import org.xmlpull.v1.XmlPullParser
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.util.Locale

data class ConvertedBook(
    val metadata: BookMetadata,
    val chapters: List<Pair<String, String>>,
    val resources: Map<String, ByteArray> = emptyMap(),
    val coverKey: String? = null
)

object FormatConverters {

    fun convertFb2(input: InputStream, fallbackTitle: String, byteThreshold: Int): ConvertedBook {
        val bytes = BoundedStreams.readBoundedBytes(input, 24 * 1024 * 1024)
        val parser = Xml.newPullParser()
        parser.setInput(ByteArrayInputStream(bytes), null)

        var title = fallbackTitle
        var authorFirst = ""
        var authorLast = ""
        var genre = ""
        var year = ""
        var publisher = ""
        var coverId: String? = null
        val binaries = LinkedHashMap<String, ByteArray>()
        val chapters = mutableListOf<Pair<String, String>>()

        val sectionStack = ArrayDeque<StringBuilder>()
        val titleStack = ArrayDeque<StringBuilder>()
        var inDescription = false
        var inTitleInfo = false
        var inPublishInfo = false
        var inAuthor = false
        var inCoverPage = false
        var inSectionTitle = false
        var currentBinaryId: String? = null
        val binaryBuf = StringBuilder()
        var currentTag = ""

        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> {
                    val name = parser.name.lowercase(Locale.ROOT)
                    currentTag = name
                    when (name) {
                        "description" -> inDescription = true
                        "title-info" -> inTitleInfo = true
                        "publish-info" -> inPublishInfo = true
                        "author" -> if (inTitleInfo) inAuthor = true
                        "coverpage" -> if (inTitleInfo) inCoverPage = true
                        "image" -> {
                            val href = (0 until parser.attributeCount).firstOrNull {
                                parser.getAttributeName(it).endsWith("href", ignoreCase = true)
                            }?.let { parser.getAttributeValue(it) }?.trimStart('#')
                            if (!href.isNullOrBlank()) {
                                if (inCoverPage && coverId == null) coverId = href
                                sectionStack.lastOrNull()?.append("<img src=\"$href\" />")
                            }
                        }
                        "section" -> {
                            sectionStack.addLast(StringBuilder())
                            titleStack.addLast(StringBuilder())
                        }
                        "title" -> if (sectionStack.isNotEmpty()) inSectionTitle = true
                        "p" -> sectionStack.lastOrNull()?.append("<p>")
                        "emphasis" -> sectionStack.lastOrNull()?.append("<em>")
                        "strong" -> sectionStack.lastOrNull()?.append("<strong>")
                        "empty-line" -> sectionStack.lastOrNull()?.append("<br/>")
                        "binary" -> {
                            currentBinaryId = parser.getAttributeValue(null, "id")
                            binaryBuf.clear()
                        }
                    }
                }
                XmlPullParser.TEXT -> {
                    val t = parser.text.orEmpty()
                    when {
                        currentBinaryId != null -> binaryBuf.append(t)
                        inSectionTitle -> titleStack.lastOrNull()?.append(t)
                        inDescription -> {
                            val trimmed = t.trim()
                            if (trimmed.isNotEmpty()) {
                                when {
                                    inTitleInfo && currentTag == "book-title" -> title = trimmed
                                    inTitleInfo && currentTag == "genre" && genre.isEmpty() -> genre = trimmed
                                    inTitleInfo && currentTag == "date" && year.isEmpty() -> year = trimmed.take(4)
                                    inAuthor && currentTag == "first-name" -> authorFirst = trimmed
                                    inAuthor && currentTag == "last-name" -> authorLast = trimmed
                                    inPublishInfo && currentTag == "publisher" -> publisher = trimmed
                                    inPublishInfo && currentTag == "year" && year.isEmpty() -> year = trimmed.take(4)
                                }
                            }
                        }
                        sectionStack.isNotEmpty() -> {
                            sectionStack.lastOrNull()?.append(HtmlSplitter.escapeHtml(t))
                        }
                    }
                }
                XmlPullParser.END_TAG -> {
                    when (parser.name.lowercase(Locale.ROOT)) {
                        "description" -> inDescription = false
                        "title-info" -> inTitleInfo = false
                        "publish-info" -> inPublishInfo = false
                        "author" -> inAuthor = false
                        "coverpage" -> inCoverPage = false
                        "title" -> inSectionTitle = false
                        "p" -> sectionStack.lastOrNull()?.append("</p>")
                        "emphasis" -> sectionStack.lastOrNull()?.append("</em>")
                        "strong" -> sectionStack.lastOrNull()?.append("</strong>")
                        "binary" -> {
                            val id = currentBinaryId
                            if (!id.isNullOrBlank()) {
                                runCatching {
                                    binaries[id] = Base64.decode(binaryBuf.toString(), Base64.DEFAULT)
                                }
                            }
                            currentBinaryId = null
                            binaryBuf.clear()
                        }
                        "section" -> {
                            val secHtml = sectionStack.removeLastOrNull()?.toString().orEmpty()
                            val secTitle = titleStack.removeLastOrNull()?.toString()?.trim()
                                ?.takeIf { it.isNotBlank() } ?: "Chapter ${chapters.size + 1}"
                            if (secHtml.isNotBlank()) {
                                val wrapped = HtmlSplitter.wrapHtml(secTitle, "", "<h1>${HtmlSplitter.escapeHtml(secTitle)}</h1>$secHtml")
                                chapters.addAll(HtmlSplitter.splitHtmlToChapters(wrapped, secTitle, byteThreshold))
                            }
                        }
                    }
                    currentTag = ""
                }
            }
            event = parser.next()
        }

        val author = "$authorFirst $authorLast".trim().ifBlank { "Unknown Author" }
        val meta = BookMetadata(
            title = title,
            author = author,
            genre = genre,
            publisher = publisher,
            year = year,
            format = BookFormat.FB2,
            totalChapters = chapters.size.coerceAtLeast(1)
        )
        return ConvertedBook(
            metadata = meta,
            chapters = chapters.ifEmpty { listOf(title to HtmlSplitter.wrapHtml(title, "", "<p>Empty FB2 document.</p>")) },
            resources = binaries,
            coverKey = coverId
        )
    }

    fun convertDocx(input: InputStream, fallbackTitle: String, byteThreshold: Int): ConvertedBook {
        val resources = LinkedHashMap<String, ByteArray>()
        var docXml: ByteArray? = null
        ZipArchiveInputStream(input).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                if (!entry.isDirectory) {
                    val name = entry.name
                    if (name == "word/document.xml") {
                        docXml = BoundedStreams.readBoundedBytes(zis, 16 * 1024 * 1024)
                    } else if (name.startsWith("word/media/")) {
                        resources[name] = BoundedStreams.readBoundedBytes(zis, 8 * 1024 * 1024)
                    }
                }
                entry = zis.nextEntry
            }
        }
        val bodyHtml = StringBuilder()
        docXml?.let { xmlBytes ->
            val parser = Xml.newPullParser()
            parser.setInput(ByteArrayInputStream(xmlBytes), "UTF-8")
            var inP = false
            var isHeading = false
            val pText = StringBuilder()
            var event = parser.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                when (event) {
                    XmlPullParser.START_TAG -> {
                        val name = parser.name
                        if (name.endsWith(":p") || name == "p") {
                            inP = true
                            isHeading = false
                            pText.clear()
                        } else if ((name.endsWith(":pStyle") || name == "pStyle") && inP) {
                            val styleVal = parser.getAttributeValue(null, "val")
                                ?: parser.getAttributeValue(0)
                            if (styleVal?.contains("Heading", ignoreCase = true) == true) {
                                isHeading = true
                            }
                        }
                    }
                    XmlPullParser.TEXT -> if (inP) pText.append(parser.text.orEmpty())
                    XmlPullParser.END_TAG -> {
                        val name = parser.name
                        if ((name.endsWith(":p") || name == "p") && inP) {
                            val txt = pText.toString().trim()
                            if (txt.isNotEmpty()) {
                                if (isHeading) bodyHtml.append("<h1>${HtmlSplitter.escapeHtml(txt)}</h1>")
                                else bodyHtml.append("<p>${HtmlSplitter.escapeHtml(txt)}</p>")
                            }
                            inP = false
                        }
                    }
                }
                event = parser.next()
            }
        }
        val wrapped = HtmlSplitter.wrapHtml(fallbackTitle, "", bodyHtml.toString())
        val chapters = HtmlSplitter.splitHtmlToChapters(wrapped, fallbackTitle, byteThreshold)
        val meta = BookMetadata(title = fallbackTitle, format = BookFormat.DOCX, totalChapters = chapters.size)
        return ConvertedBook(meta, chapters, resources, resources.keys.firstOrNull())
    }

    fun convertOdtOrFodt(
        input: InputStream,
        isFodt: Boolean,
        fallbackTitle: String,
        byteThreshold: Int
    ): ConvertedBook {
        val resources = LinkedHashMap<String, ByteArray>()
        var contentXml: ByteArray? = null
        if (isFodt) {
            contentXml = BoundedStreams.readBoundedBytes(input, 16 * 1024 * 1024)
        } else {
            ZipArchiveInputStream(input).use { zis ->
                var entry = zis.nextEntry
                while (entry != null) {
                    if (!entry.isDirectory) {
                        if (entry.name == "content.xml") {
                            contentXml = BoundedStreams.readBoundedBytes(zis, 16 * 1024 * 1024)
                        } else if (entry.name.startsWith("Pictures/")) {
                            resources[entry.name] = BoundedStreams.readBoundedBytes(zis, 8 * 1024 * 1024)
                        }
                    }
                    entry = zis.nextEntry
                }
            }
        }
        val bodyHtml = StringBuilder()
        contentXml?.let { xmlBytes ->
            val parser = Xml.newPullParser()
            parser.setInput(ByteArrayInputStream(xmlBytes), "UTF-8")
            var tag = ""
            val buf = StringBuilder()
            var event = parser.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                when (event) {
                    XmlPullParser.START_TAG -> {
                        val n = parser.name.substringAfter(':')
                        if (n == "h" || n == "p") {
                            tag = n
                            buf.clear()
                        }
                    }
                    XmlPullParser.TEXT -> if (tag.isNotEmpty()) buf.append(parser.text.orEmpty())
                    XmlPullParser.END_TAG -> {
                        val n = parser.name.substringAfter(':')
                        if (n == tag && tag.isNotEmpty()) {
                            val txt = buf.toString().trim()
                            if (txt.isNotEmpty()) {
                                if (tag == "h") bodyHtml.append("<h1>${HtmlSplitter.escapeHtml(txt)}</h1>")
                                else bodyHtml.append("<p>${HtmlSplitter.escapeHtml(txt)}</p>")
                            }
                            tag = ""
                        }
                    }
                }
                event = parser.next()
            }
        }
        val wrapped = HtmlSplitter.wrapHtml(fallbackTitle, "", bodyHtml.toString())
        val chapters = HtmlSplitter.splitHtmlToChapters(wrapped, fallbackTitle, byteThreshold)
        val fmt = if (isFodt) BookFormat.FODT else BookFormat.ODT
        return ConvertedBook(
            metadata = BookMetadata(title = fallbackTitle, format = fmt, totalChapters = chapters.size),
            chapters = chapters,
            resources = resources
        )
    }

    fun convertMhtml(input: InputStream, fallbackTitle: String, byteThreshold: Int): ConvertedBook {
        val raw = String(BoundedStreams.readBoundedBytes(input, 16 * 1024 * 1024), Charsets.UTF_8)
        val boundaryMatch = Regex("boundary=\"?([^\"\\r\\n;]+)\"?", RegexOption.IGNORE_CASE).find(raw)
        val resources = LinkedHashMap<String, ByteArray>()
        var mainHtml: String? = null

        if (boundaryMatch != null) {
            val boundary = "--" + boundaryMatch.groupValues[1]
            val parts = raw.split(boundary)
            for (part in parts) {
                val sepIdx = part.indexOf("\r\n\r\n").takeIf { it >= 0 } ?: part.indexOf("\n\n")
                if (sepIdx < 0) continue
                val headers = part.substring(0, sepIdx)
                val body = part.substring(sepIdx).trim()
                val contentType = Regex("Content-Type:\\s*([^;\\r\\n]+)", RegexOption.IGNORE_CASE)
                    .find(headers)?.groupValues?.get(1)?.trim()?.lowercase(Locale.ROOT).orEmpty()
                val location = Regex("Content-Location:\\s*([^\\r\\n]+)", RegexOption.IGNORE_CASE)
                    .find(headers)?.groupValues?.get(1)?.trim().orEmpty()
                val encoding = Regex("Content-Transfer-Encoding:\\s*([^\\r\\n]+)", RegexOption.IGNORE_CASE)
                    .find(headers)?.groupValues?.get(1)?.trim()?.lowercase(Locale.ROOT).orEmpty()

                if (contentType.contains("html") && mainHtml == null) {
                    mainHtml = if (encoding == "quoted-printable") decodeQuotedPrintable(body) else body
                } else if (location.isNotEmpty() && encoding == "base64") {
                    runCatching {
                        val decoded = Base64.decode(body.replace("\\s".toRegex(), ""), Base64.DEFAULT)
                        resources[location.substringAfterLast('/')] = decoded
                    }
                }
            }
        }
        val html = mainHtml ?: raw
        val chapters = HtmlSplitter.splitHtmlToChapters(html, fallbackTitle, byteThreshold)
        val title = HtmlSplitter.extractXhtmlTitle(html) ?: fallbackTitle
        return ConvertedBook(
            metadata = BookMetadata(title = title, format = BookFormat.MHTML, totalChapters = chapters.size),
            chapters = chapters,
            resources = resources
        )
    }

    fun convertRtf(input: InputStream, fallbackTitle: String, byteThreshold: Int): ConvertedBook {
        val raw = String(BoundedStreams.readBoundedBytes(input, 8 * 1024 * 1024), Charsets.ISO_8859_1)
        val textOut = StringBuilder()
        var depth = 0
        var skipGroupDepth = Int.MAX_VALUE
        var i = 0
        while (i < raw.length) {
            val c = raw[i]
            when (c) {
                '{' -> {
                    depth++
                    i++
                }
                '}' -> {
                    if (depth <= skipGroupDepth) skipGroupDepth = Int.MAX_VALUE
                    depth--
                    i++
                }
                '\\' -> {
                    i++
                    if (i >= raw.length) break
                    val next = raw[i]
                    if (next == '\\' || next == '{' || next == '}') {
                        if (depth < skipGroupDepth) textOut.append(next)
                        i++
                    } else if (next == '\'') {
                        if (i + 2 < raw.length) {
                            val hex = raw.substring(i + 1, i + 3).toIntOrNull(16)
                            if (hex != null && depth < skipGroupDepth) textOut.append(hex.toChar())
                            i += 3
                        } else i++
                    } else if (next == '*') {
                        if (skipGroupDepth == Int.MAX_VALUE) skipGroupDepth = depth
                        i++
                    } else {
                        val start = i
                        while (i < raw.length && raw[i].isLetter()) i++
                        val word = raw.substring(start, i)
                        while (i < raw.length && (raw[i].isDigit() || raw[i] == '-')) i++
                        if (i < raw.length && raw[i] == ' ') i++
                        if (word in setOf("fonttbl", "colortbl", "stylesheet", "info", "pict", "header", "footer")) {
                            if (skipGroupDepth == Int.MAX_VALUE) skipGroupDepth = depth
                        } else if (depth < skipGroupDepth && (word == "par" || word == "line")) {
                            textOut.append('\n')
                        }
                    }
                }
                '\r', '\n' -> i++
                else -> {
                    if (depth < skipGroupDepth) textOut.append(c)
                    i++
                }
            }
        }
        val paragraphs = textOut.toString()
            .split('\n')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .joinToString("\n") { "<p>${HtmlSplitter.escapeHtml(it)}</p>" }
        val wrapped = HtmlSplitter.wrapHtml(fallbackTitle, "", "<h1>${HtmlSplitter.escapeHtml(fallbackTitle)}</h1>$paragraphs")
        val chapters = HtmlSplitter.splitHtmlToChapters(wrapped, fallbackTitle, byteThreshold)
        return ConvertedBook(BookMetadata(title = fallbackTitle, format = BookFormat.RTF, totalChapters = chapters.size), chapters)
    }

    fun convertMarkdown(input: InputStream, fallbackTitle: String, byteThreshold: Int): ConvertedBook {
        val lines = BoundedStreams.readBoundedBytes(input, 8 * 1024 * 1024).toString(Charsets.UTF_8).lines()
        val html = StringBuilder()
        var inCode = false
        for (line in lines) {
            val trimmed = line.trimEnd()
            if (trimmed.startsWith("```")) {
                html.append(if (!inCode) "<pre><code>" else "</code></pre>")
                inCode = !inCode
                continue
            }
            if (inCode) {
                html.append(HtmlSplitter.escapeHtml(line)).append('\n')
                continue
            }
            when {
                trimmed.startsWith("### ") -> html.append("<h3>${formatInlineMd(trimmed.drop(4))}</h3>")
                trimmed.startsWith("## ") -> html.append("<h2>${formatInlineMd(trimmed.drop(3))}</h2>")
                trimmed.startsWith("# ") -> html.append("<h1>${formatInlineMd(trimmed.drop(2))}</h1>")
                trimmed.startsWith("> ") -> html.append("<blockquote>${formatInlineMd(trimmed.drop(2))}</blockquote>")
                trimmed.startsWith("- ") || trimmed.startsWith("* ") ->
                    html.append("<p>&bull; ${formatInlineMd(trimmed.drop(2))}</p>")
                trimmed.isNotBlank() -> html.append("<p>${formatInlineMd(trimmed)}</p>")
            }
        }
        val wrapped = HtmlSplitter.wrapHtml(fallbackTitle, "", html.toString())
        val chapters = HtmlSplitter.splitHtmlToChapters(wrapped, fallbackTitle, byteThreshold)
        val firstH1 = chapters.firstOrNull()?.first ?: fallbackTitle
        return ConvertedBook(BookMetadata(title = firstH1, format = BookFormat.MD, totalChapters = chapters.size), chapters)
    }

    fun convertCsv(input: InputStream, fallbackTitle: String, byteThreshold: Int): ConvertedBook {
        val text = BoundedStreams.readBoundedBytes(input, 8 * 1024 * 1024).toString(Charsets.UTF_8)
        val rows = parseCsvRows(text)
        val sb = StringBuilder("<h1>${HtmlSplitter.escapeHtml(fallbackTitle)}</h1><table style='width:100%;border-collapse:collapse;'>")
        rows.forEachIndexed { rIdx, cols ->
            sb.append("<tr>")
            val cellTag = if (rIdx == 0) "th" else "td"
            for (c in cols) {
                sb.append("<$cellTag style='border:1px solid currentColor;padding:6px;text-align:left;'>")
                    .append(HtmlSplitter.escapeHtml(c))
                    .append("</$cellTag>")
            }
            sb.append("</tr>")
        }
        sb.append("</table>")
        val wrapped = HtmlSplitter.wrapHtml(fallbackTitle, "", sb.toString())
        val chapters = HtmlSplitter.splitHtmlToChapters(wrapped, fallbackTitle, byteThreshold)
        return ConvertedBook(BookMetadata(title = fallbackTitle, format = BookFormat.CSV, totalChapters = chapters.size), chapters)
    }

    private fun formatInlineMd(text: String): String {
        var s = HtmlSplitter.escapeHtml(text)
        s = s.replace(Regex("\\*\\*(.+?)\\*\\*"), "<strong>$1</strong>")
        s = s.replace(Regex("\\*(.+?)\\*"), "<em>$1</em>")
        s = s.replace(Regex("`(.+?)`"), "<code>$1</code>")
        s = s.replace(Regex("\\[(.+?)]\\((https?://[^)]+)\\)"), "<a href=\"$2\">$1</a>")
        return s
    }

    private fun parseCsvRows(csv: String): List<List<String>> {
        val rows = mutableListOf<List<String>>()
        var currentRow = mutableListOf<String>()
        val cell = StringBuilder()
        var inQuotes = false
        var i = 0
        while (i < csv.length) {
            val c = csv[i]
            when {
                c == '"' -> {
                    if (inQuotes && i + 1 < csv.length && csv[i + 1] == '"') {
                        cell.append('"')
                        i++
                    } else inQuotes = !inQuotes
                }
                c == ',' && !inQuotes -> {
                    currentRow.add(cell.toString())
                    cell.clear()
                }
                (c == '\n' || c == '\r') && !inQuotes -> {
                    if (c == '\r' && i + 1 < csv.length && csv[i + 1] == '\n') i++
                    currentRow.add(cell.toString())
                    cell.clear()
                    if (currentRow.any { it.isNotEmpty() }) rows.add(currentRow)
                    currentRow = mutableListOf()
                }
                else -> cell.append(c)
            }
            i++
        }
        if (cell.isNotEmpty() || currentRow.isNotEmpty()) {
            currentRow.add(cell.toString())
            rows.add(currentRow)
        }
        return rows
    }

    private fun decodeQuotedPrintable(input: String): String {
        val cleaned = input.replace("=\r\n", "").replace("=\n", "")
        val out = StringBuilder(cleaned.length)
        var i = 0
        while (i < cleaned.length) {
            val c = cleaned[i]
            if (c == '=' && i + 2 < cleaned.length) {
                val hex = cleaned.substring(i + 1, i + 3).toIntOrNull(16)
                if (hex != null) {
                    out.append(hex.toChar())
                    i += 3
                    continue
                }
            }
            out.append(c)
            i++
        }
        return out.toString()
    }
}
