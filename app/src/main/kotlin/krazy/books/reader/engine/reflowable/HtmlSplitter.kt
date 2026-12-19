package krazy.books.reader.engine.reflowable

import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

object HtmlSplitter {

    private val headingSelector = "h1, h2, h3, h4, h5, h6"

    private fun normalizeTitle(raw: String?): String? {
        val cleaned = raw?.replace(Regex("\\s+"), " ")?.trim().orEmpty()
        return cleaned.takeIf { it.isNotBlank() }?.take(120)
    }

    private fun firstMeaningfulHeading(root: Element): String? {
        val headings = root.select(headingSelector)
        for (heading in headings) {
            normalizeTitle(heading.text())?.let { return it }
        }
        return null
    }

    fun extractXhtmlTitle(html: String, bookTitle: String? = null): String? {
        return runCatching {
            val doc = Jsoup.parse(html)
            val heading = firstMeaningfulHeading(doc)
            if (heading != null) return@runCatching heading
            val docTitle = normalizeTitle(doc.title())
            val normalizedBook = normalizeTitle(bookTitle)
            docTitle?.takeIf { normalizedBook == null || !it.equals(normalizedBook, ignoreCase = true) }
        }.getOrNull()?.trim()?.take(120)
    }

    fun extractHeadings(html: String): List<Pair<Int, String>> {
        return runCatching {
            val doc = Jsoup.parse(html)
            doc.select(headingSelector).mapNotNull { el ->
                val text = el.text().trim()
                if (text.isBlank()) null
                else {
                    val tag = el.tagName().substringAfter(':').lowercase()
                    val level = when (tag) {
                        "h1" -> 0
                        "h2" -> 1
                        "h3" -> 2
                        "h4" -> 3
                        "h5" -> 4
                        else -> 5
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
        val docTitle = normalizeTitle(doc.title())
        val normalizedFallback = normalizeTitle(fallbackTitle)
        val meaningfulDocTitle = docTitle?.takeIf {
            normalizedFallback == null || !it.equals(normalizedFallback, ignoreCase = true)
        }
        val headHtml = doc.head()?.html().orEmpty()
        val body = doc.body() ?: return listOf((meaningfulDocTitle ?: fallbackTitle) to rawHtml)

        val firstHeading = firstMeaningfulHeading(body)
        val h1s = body.select("h1")
        val initialChunks = mutableListOf<Pair<String, String>>()

        if (h1s.size > 1) {
            val children = body.children()
            val currentBuf = StringBuilder()
            var currentTitle = firstHeading ?: meaningfulDocTitle ?: fallbackTitle
            for (child in children) {
                val directH1 = child.tagName().equals("h1", ignoreCase = true)
                val containsH1 = directH1 || child.selectFirst("h1") != null
                if (containsH1 && currentBuf.isNotEmpty()) {
                    initialChunks.add(currentTitle to wrapHtml(currentTitle, headHtml, currentBuf.toString()))
                    currentBuf.clear()
                }
                if (containsH1) {
                    val h1Text = normalizeTitle(
                        (if (directH1) child else child.selectFirst("h1"))?.text()
                    )
                    if (!h1Text.isNullOrBlank()) currentTitle = h1Text
                }
                currentBuf.append(child.outerHtml())
            }
            if (currentBuf.isNotEmpty()) {
                initialChunks.add(currentTitle to wrapHtml(currentTitle, headHtml, currentBuf.toString()))
            }
        } else {
            val firstTitle = firstHeading ?: meaningfulDocTitle ?: fallbackTitle
            initialChunks.add(firstTitle to rawHtml)
        }

        return initialChunks.ifEmpty { listOf((meaningfulDocTitle ?: fallbackTitle) to rawHtml) }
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
