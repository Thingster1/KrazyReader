package krazy.books.reader.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import krazy.books.reader.engine.reflowable.MarkdownRenderer
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode

private sealed interface DescriptionBlock {
    data class Heading(val level: Int, val text: AnnotatedString) : DescriptionBlock
    data class Paragraph(val text: AnnotatedString) : DescriptionBlock
    data class Bullet(val prefix: String, val text: AnnotatedString) : DescriptionBlock
    data class Quote(val text: AnnotatedString) : DescriptionBlock
    data class Code(val text: String) : DescriptionBlock
}

private val WHITESPACE_REGEX = Regex("\\s+")
private val BLOCK_TAG_START_REGEX = Regex(
    """^\s*<(?:h[1-6]|p|div|ul|ol|blockquote|pre|table|section|article)\b""",
    RegexOption.IGNORE_CASE
)

fun wrapDescriptionParagraphs(input: String): String {
    if (input.isBlank()) return ""
    val normalized = input.replace("\r\n", "\n").replace('\r', '\n')
    val chunks = normalized.split(Regex("\\n\\s*\\n+"))
        .map { it.trim() }
        .filter { it.isNotEmpty() }
    return chunks.joinToString("\n") { chunk ->
        if (BLOCK_TAG_START_REGEX.containsMatchIn(chunk)) chunk else "<p>$chunk</p>"
    }
}

private fun htmlFromDescription(description: String): String {
    if (description.isBlank()) return ""
    return MarkdownRenderer.toHtml(description)
}

fun stripMarkdownForSnippet(description: String): String {
    if (description.isBlank()) return ""
    val html = htmlFromDescription(description)
    return runCatching { Jsoup.parse(html).text() }
        .getOrDefault("")
        .replace(WHITESPACE_REGEX, " ")
        .trim()
}

private fun trimAnnotatedString(value: AnnotatedString): AnnotatedString {
    if (value.isEmpty()) return value
    val start = value.indexOfFirst { !it.isWhitespace() }
    if (start < 0) return AnnotatedString("")
    val end = value.indexOfLast { !it.isWhitespace() } + 1
    if (start == 0 && end == value.length) return value
    return value.subSequence(start, end)
}

private fun trimPlainText(text: String): AnnotatedString {
    val normalized = text.replace(WHITESPACE_REGEX, " ").trim()
    return AnnotatedString(normalized)
}

private fun inlineAnnotated(node: Node): AnnotatedString {
    val builder = AnnotatedString.Builder()

    fun visit(
        current: Node,
        bold: Boolean,
        italic: Boolean,
        underline: Boolean,
        strike: Boolean,
        code: Boolean
    ) {
        when (current) {
            is TextNode -> {
                val text = current.text().replace(WHITESPACE_REGEX, " ")
                if (text.isNotEmpty()) {
                    val decoration = when {
                        underline && strike -> TextDecoration.combine(
                            listOf(TextDecoration.Underline, TextDecoration.LineThrough)
                        )
                        underline -> TextDecoration.Underline
                        strike -> TextDecoration.LineThrough
                        else -> null
                    }
                    builder.pushStyle(
                        SpanStyle(
                            fontWeight = if (bold) FontWeight.Bold else null,
                            fontStyle = if (italic) FontStyle.Italic else null,
                            textDecoration = decoration,
                            fontFamily = if (code) FontFamily.Monospace else null
                        )
                    )
                    builder.append(text)
                    builder.pop()
                }
            }
            is Element -> {
                when (current.tagName().lowercase()) {
                    "br" -> builder.append("\n")
                    "b", "strong" -> current.childNodes().forEach {
                        visit(it, true, italic, underline, strike, code)
                    }
                    "i", "em" -> current.childNodes().forEach {
                        visit(it, bold, true, underline, strike, code)
                    }
                    "u" -> current.childNodes().forEach {
                        visit(it, bold, italic, true, strike, code)
                    }
                    "s", "strike", "del" -> current.childNodes().forEach {
                        visit(it, bold, italic, underline, true, code)
                    }
                    "code" -> current.childNodes().forEach {
                        visit(it, bold, italic, underline, strike, true)
                    }
                    else -> current.childNodes().forEach {
                        visit(it, bold, italic, underline, strike, code)
                    }
                }
            }
            else -> Unit
        }
    }

    visit(node, false, false, false, false, false)
    return trimAnnotatedString(builder.toAnnotatedString())
}

private fun isBlockElement(element: Element): Boolean = when (element.tagName().lowercase()) {
    "p", "div", "h1", "h2", "h3", "h4", "h5", "h6",
    "ul", "ol", "blockquote", "pre", "section", "article", "header", "footer", "table" -> true
    else -> false
}

private fun collectDescriptionBlocks(html: String): List<DescriptionBlock> {
    val blocks = mutableListOf<DescriptionBlock>()
    val body = Jsoup.parse(html).body()

    fun addTextNode(text: String) {
        val trimmed = trimPlainText(text)
        if (trimmed.isNotEmpty()) blocks.add(DescriptionBlock.Paragraph(trimmed))
    }

    fun visitElement(element: Element) {
        when (element.tagName().lowercase()) {
            "h1" -> {
                val t = inlineAnnotated(element)
                if (t.isNotEmpty()) blocks.add(DescriptionBlock.Heading(1, t))
            }
            "h2" -> {
                val t = inlineAnnotated(element)
                if (t.isNotEmpty()) blocks.add(DescriptionBlock.Heading(2, t))
            }
            "h3", "h4", "h5", "h6" -> {
                val t = inlineAnnotated(element)
                if (t.isNotEmpty()) blocks.add(DescriptionBlock.Heading(3, t))
            }
            "p" -> {
                val t = inlineAnnotated(element)
                if (t.isNotEmpty()) blocks.add(DescriptionBlock.Paragraph(t))
            }
            "ul", "ol" -> {
                val ordered = element.tagName().equals("ol", ignoreCase = true)
                var index = 1
                element.children().forEach { child ->
                    if (child.tagName().equals("li", ignoreCase = true)) {
                        val t = inlineAnnotated(child)
                        if (t.isNotEmpty()) {
                            blocks.add(
                                DescriptionBlock.Bullet(
                                    prefix = if (ordered) "$index. " else "• ",
                                    text = t
                                )
                            )
                        }
                        index++
                    }
                }
            }
            "blockquote" -> {
                val t = inlineAnnotated(element)
                if (t.isNotEmpty()) blocks.add(DescriptionBlock.Quote(t))
            }
            "pre" -> {
                val code = element.wholeText().trimEnd()
                if (code.isNotBlank()) blocks.add(DescriptionBlock.Code(code))
            }
            "div", "section", "article", "header", "footer", "body" -> {
                val hasBlockChildren = element.children().any { isBlockElement(it) }
                if (hasBlockChildren) {
                    element.childNodes().forEach { child ->
                        when (child) {
                            is Element -> visitElement(child)
                            is TextNode -> addTextNode(child.text())
                        }
                    }
                } else {
                    val t = inlineAnnotated(element)
                    if (t.isNotEmpty()) blocks.add(DescriptionBlock.Paragraph(t))
                }
            }
            "br", "hr" -> Unit
            else -> {
                val t = inlineAnnotated(element)
                if (t.isNotEmpty()) blocks.add(DescriptionBlock.Paragraph(t))
            }
        }
    }

    body.childNodes().forEach { child ->
        when (child) {
            is Element -> visitElement(child)
            is TextNode -> addTextNode(child.text())
        }
    }
    return blocks
}

@Composable
fun BookDescriptionText(
    markdown: String,
    modifier: Modifier = Modifier,
    maxBlocks: Int = Int.MAX_VALUE,
    maxLinesPerBlock: Int = Int.MAX_VALUE
) {
    if (markdown.isBlank()) return
    val blocks = remember(markdown, maxBlocks) {
        val html = htmlFromDescription(markdown)
        runCatching { collectDescriptionBlocks(html) }.getOrElse { emptyList() }
            .take(maxBlocks)
    }
    if (blocks.isEmpty()) {
        val fallback = remember(markdown) { stripMarkdownForSnippet(markdown) }
        if (fallback.isNotBlank()) {
            Text(
                text = fallback,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = maxLinesPerBlock,
                overflow = TextOverflow.Ellipsis,
                modifier = modifier.fillMaxWidth()
            )
        }
        return
    }
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        blocks.forEach { block ->
            when (block) {
                is DescriptionBlock.Heading -> Text(
                    text = block.text,
                    style = when (block.level) {
                        1 -> MaterialTheme.typography.headlineSmall
                        2 -> MaterialTheme.typography.titleLarge
                        else -> MaterialTheme.typography.titleMedium
                    },
                    fontWeight = FontWeight.Bold,
                    maxLines = maxLinesPerBlock,
                    overflow = TextOverflow.Ellipsis
                )
                is DescriptionBlock.Quote -> Text(
                    text = block.text,
                    style = MaterialTheme.typography.bodyMedium.copy(fontStyle = FontStyle.Italic),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = maxLinesPerBlock,
                    overflow = TextOverflow.Ellipsis
                )
                is DescriptionBlock.Bullet -> Text(
                    text = buildAnnotatedString {
                        append(block.prefix)
                        append(block.text)
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = maxLinesPerBlock,
                    overflow = TextOverflow.Ellipsis
                )
                is DescriptionBlock.Code -> Text(
                    text = block.text,
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    maxLines = maxLinesPerBlock,
                    overflow = TextOverflow.Ellipsis
                )
                is DescriptionBlock.Paragraph -> Text(
                    text = block.text,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = maxLinesPerBlock,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}
