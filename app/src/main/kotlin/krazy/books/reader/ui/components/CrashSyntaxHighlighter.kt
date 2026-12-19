package krazy.books.reader.ui.components

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle

data class CrashSyntaxPalette(
    val exception: Color,
    val keyword: Color,
    val symbol: Color,
    val location: Color,
    val number: Color,
    val muted: Color,
    val plain: Color
)

object CrashSyntaxHighlighter {

    fun highlight(code: String, palette: CrashSyntaxPalette): AnnotatedString {
        return buildAnnotatedString {
            val lines = code.split('\n')
            lines.forEachIndexed { index, line ->
                appendHighlightedLine(line, palette)
                if (index != lines.lastIndex) append('\n')
            }
        }
    }

    private fun AnnotatedString.Builder.appendHighlightedLine(
        line: String,
        palette: CrashSyntaxPalette
    ) {
        val trimmed = line.trimStart()
        when {
            trimmed.startsWith("Caused by:") -> {
                val prefix = line.take(line.length - trimmed.length)
                if (prefix.isNotEmpty()) append(prefix)
                withStyle(SpanStyle(color = palette.exception, fontWeight = FontWeight.Bold)) {
                    append(trimmed)
                }
            }
            isExceptionHeader(trimmed) -> {
                withStyle(SpanStyle(color = palette.exception, fontWeight = FontWeight.Bold)) {
                    append(line)
                }
            }
            trimmed.startsWith("Suppressed:") -> {
                val prefix = line.take(line.length - trimmed.length)
                if (prefix.isNotEmpty()) append(prefix)
                withStyle(SpanStyle(color = palette.keyword, fontWeight = FontWeight.SemiBold)) {
                    append("Suppressed:")
                }
                append(trimmed.removePrefix("Suppressed:"))
            }
            trimmed.startsWith("at ") -> appendStackFrame(line, palette)
            trimmed.startsWith("...") && trimmed.endsWith("more") -> {
                withStyle(SpanStyle(color = palette.muted)) { append(line) }
            }
            else -> withStyle(SpanStyle(color = palette.plain)) { append(line) }
        }
    }

    private fun AnnotatedString.Builder.appendStackFrame(
        line: String,
        palette: CrashSyntaxPalette
    ) {
        val indent = line.takeWhile { it == ' ' || it == '\t' }
        if (indent.isNotEmpty()) append(indent)
        val rest = line.drop(indent.length)
        val afterAt = rest.removePrefix("at")

        withStyle(SpanStyle(color = palette.keyword, fontWeight = FontWeight.SemiBold)) {
            append("at")
        }

        val parenStart = afterAt.indexOf('(')
        if (parenStart >= 0 && afterAt.endsWith(")")) {
            val symbol = afterAt.substring(0, parenStart)
            val location = afterAt.substring(parenStart + 1, afterAt.length - 1)
            withStyle(SpanStyle(color = palette.symbol)) { append(symbol) }
            append("(")
            val colon = location.lastIndexOf(':')
            if (colon >= 0) {
                withStyle(SpanStyle(color = palette.location)) {
                    append(location.substring(0, colon))
                }
                append(":")
                withStyle(SpanStyle(color = palette.number)) {
                    append(location.substring(colon + 1))
                }
            } else {
                withStyle(SpanStyle(color = palette.location)) { append(location) }
            }
            append(")")
        } else {
            withStyle(SpanStyle(color = palette.symbol)) { append(afterAt) }
        }
    }

    private fun isExceptionHeader(trimmedLine: String): Boolean {
        if (trimmedLine.isBlank() || trimmedLine.startsWith("at ")) return false
        val typePart = trimmedLine.substringBefore(':').trim()
        if (typePart.contains(' ')) return false
        val simpleName = typePart.substringAfterLast('.')
        return simpleName.endsWith("Exception") ||
            simpleName.endsWith("Error") ||
            simpleName.endsWith("Throwable") ||
            simpleName.endsWith("Failure")
    }
}
