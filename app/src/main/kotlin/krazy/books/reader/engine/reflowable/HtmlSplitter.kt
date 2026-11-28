package krazy.books.reader.engine.reflowable

import org.jsoup.Jsoup
import org.jsoup.nodes.Document

object HtmlSplitter {

    fun extractXhtmlTitle(html: String): String? {
        return runCatching {
            val doc = Jsoup.parse(html)
            doc.title().takeIf { it.isNotBlank() }
                ?: doc.selectFirst("h1, h2, h3")?.text()?.takeIf { it.isNotBlank() }
        }.getOrNull()?.trim()?.take(120)
    }

    fun extractHeadings(html: String): List<Pair<Int, String>> {
        return runCatching {
            val doc = Jsoup.parse(html)
            doc.select("h1, h2, h3").mapNotNull { el ->
                val text = el.text().trim()
                if (text.isBlank()) null
                else {
                    val level = when (el.tagName().lowercase()) {
                        "h1" -> 0
                        "h2" -> 1
                        else -> 2
                    }
                    level to text.take(120)
                }
            }
        }.getOrDefault(emptyList())
    }

    fun splitHtmlToChapters(
        rawHtml: String,
        fallbackTitle: String,
        byteThreshold: Int = Int.MAX_VALUE
    ): List<Pair<String, String>> {
        val doc: Document = Jsoup.parse(rawHtml)
        val docTitle = doc.title().takeIf { it.isNotBlank() } ?: fallbackTitle
        val headHtml = doc.head()?.html().orEmpty()
        val body = doc.body() ?: return listOf(docTitle to rawHtml)

        val h1s = body.select("h1")
        val initialChunks = mutableListOf<Pair<String, String>>()

        if (h1s.size > 1) {
            val children = body.children()
            val currentBuf = StringBuilder()
            var currentTitle = docTitle
            for (child in children) {
                val containsH1 = child.tagName().equals("h1", ignoreCase = true) || child.selectFirst("h1") != null
                if (containsH1 && currentBuf.isNotEmpty()) {
                    initialChunks.add(currentTitle to wrapHtml(currentTitle, headHtml, currentBuf.toString()))
                    currentBuf.clear()
                }
                if (containsH1) {
                    val h1Text = (if (child.tagName().equals("h1", true)) child else child.selectFirst("h1"))
                        ?.text()?.trim()
                    if (!h1Text.isNullOrBlank()) currentTitle = h1Text.take(100)
                }
                currentBuf.append(child.outerHtml())
            }
            if (currentBuf.isNotEmpty()) {
                initialChunks.add(currentTitle to wrapHtml(currentTitle, headHtml, currentBuf.toString()))
            }
        } else {
            val firstTitle = body.selectFirst("h1, h2, h3")?.text()?.trim()?.takeIf { it.isNotBlank() } ?: docTitle
            initialChunks.add(firstTitle to rawHtml)
        }

        // No byte-size splitting threshold: preserve full chunks without splitting by byte count
        return initialChunks.ifEmpty { listOf(docTitle to rawHtml) }
    }

    fun wrapHtml(title: String, headExtras: String, bodyContent: String): String {
        return """
            <!DOCTYPE html>
            <html xmlns="http://www.w3.org/1999/xhtml">
            <head>
            <meta charset="utf-8" />
            <title>${escapeHtml(title)}</title>
            $headExtras
            </head>
            <body>
            $bodyContent
            </body>
            </html>
        """.trimIndent()
    }

    fun escapeHtml(text: String): String {
        return text
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")
    }
}
