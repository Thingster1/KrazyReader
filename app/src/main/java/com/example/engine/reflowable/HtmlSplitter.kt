package com.example.engine.reflowable

import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

object HtmlSplitter {

    fun extractXhtmlTitle(html: String): String? {
        return runCatching {
            val doc = Jsoup.parse(html)
            doc.title().takeIf { it.isNotBlank() }
                ?: doc.selectFirst("h1, h2, h3")?.text()?.takeIf { it.isNotBlank() }
        }.getOrNull()?.trim()?.take(120)
    }

    /**
     * Extracts H1-H3 outline headings from XHTML for TOC entries (never file names).
     */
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

    /**
     * Splits monolithic HTML/XHTML (e.g., Calibre EPUBs or single-file exports) on <h1> tags,
     * and further splits oversized chunks at [byteThreshold] bytes so huge chapters never bloat WebView.
     */
    fun splitHtmlToChapters(
        rawHtml: String,
        fallbackTitle: String,
        byteThreshold: Int = 256 * 1024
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
                    val h1Text = (if (child.tagName().equals("h1", true)) child else child.selectFirst("h1"))?.text()?.trim()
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

        // Enforce byte-count threshold per chapter
        val safeThreshold = byteThreshold.coerceAtLeast(32 * 1024)
        val finalChapters = mutableListOf<Pair<String, String>>()
        for ((title, html) in initialChunks) {
            if (html.toByteArray(Charsets.UTF_8).size <= safeThreshold) {
                finalChapters.add(title to html)
            } else {
                finalChapters.addAll(splitOversizedChunk(title, headHtml, html, safeThreshold))
            }
        }
        return finalChapters.ifEmpty { listOf(docTitle to rawHtml) }
    }

    private fun splitOversizedChunk(
        baseTitle: String,
        headHtml: String,
        html: String,
        thresholdBytes: Int
    ): List<Pair<String, String>> {
        val doc = Jsoup.parse(html)
        val elements: List<Element> = doc.body()?.children()?.toList().orEmpty()
        if (elements.size <= 1) {
            // Single massive text node: split by character chunks cleanly
            val text = doc.body()?.text().orEmpty()
            if (text.length < thresholdBytes) return listOf(baseTitle to html)
            val result = mutableListOf<Pair<String, String>>()
            var start = 0
            var part = 1
            while (start < text.length) {
                val end = minOf(start + thresholdBytes / 2, text.length)
                val slice = text.substring(start, end)
                val partTitle = if (part == 1) baseTitle else "$baseTitle (Part $part)"
                result.add(partTitle to wrapHtml(partTitle, headHtml, "<p>${escapeHtml(slice)}</p>"))
                start = end
                part++
            }
            return result
        }

        val out = mutableListOf<Pair<String, String>>()
        val buf = StringBuilder()
        var bufBytes = 0
        var part = 1
        for (el in elements) {
            val elHtml = el.outerHtml()
            val elBytes = elHtml.toByteArray(Charsets.UTF_8).size
            if (bufBytes > 0 && bufBytes + elBytes > thresholdBytes) {
                val partTitle = if (part == 1) baseTitle else "$baseTitle (Part $part)"
                out.add(partTitle to wrapHtml(partTitle, headHtml, buf.toString()))
                buf.clear()
                bufBytes = 0
                part++
            }
            buf.append(elHtml)
            bufBytes += elBytes
        }
        if (buf.isNotEmpty()) {
            val partTitle = if (part == 1) baseTitle else "$baseTitle (Part $part)"
            out.add(partTitle to wrapHtml(partTitle, headHtml, buf.toString()))
        }
        return out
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
