package krazy.books.reader.ui.components

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CrashSyntaxHighlighterTest {

    private val palette = CrashSyntaxPalette(
        exception = Color(0xFFDC2626),
        keyword = Color(0xFF2563EB),
        symbol = Color(0xFF111827),
        location = Color(0xFF7C3AED),
        number = Color(0xFF059669),
        muted = Color(0xFF6B7280),
        plain = Color(0xFF111827)
    )

    @Test
    fun `stack trace highlighting preserves text and colors exceptions frames and locations`() {
        val code = """
            java.lang.RuntimeException: boom
            ${'\t'}at com.example.Bar.baz(Bar.kt:42)
            Caused by: java.io.IOException: disk
            ${'\t'}... 3 more
        """.trimIndent()

        val highlighted = CrashSyntaxHighlighter.highlight(code, palette)

        assertEquals(code, highlighted.text)
        val exceptionSpans = highlighted.spanStyles.count { it.item.color == palette.exception }
        val keywordSpans = highlighted.spanStyles.count { it.item.color == palette.keyword }
        val locationSpans = highlighted.spanStyles.count { it.item.color == palette.location }
        val numberSpans = highlighted.spanStyles.count { it.item.color == palette.number }
        val mutedSpans = highlighted.spanStyles.count { it.item.color == palette.muted }

        assertTrue(exceptionSpans >= 2)
        assertTrue(keywordSpans >= 1)
        assertTrue(locationSpans >= 1)
        assertTrue(numberSpans >= 1)
        assertTrue(mutedSpans >= 1)
    }
}
