package krazy.books.crengine

import kotlin.math.roundToInt

object CrengineReadingMath {
    fun restorePage(previousPage: Int, previousTotal: Int, newTotal: Int): Int {
        val total = newTotal.coerceAtLeast(1)
        val oldTotal = previousTotal.coerceAtLeast(1)
        if (oldTotal == total) return previousPage.coerceIn(0, total - 1)
        if (oldTotal <= 1) return 0
        val ratio = previousPage.coerceIn(0, oldTotal - 1).toFloat() / (oldTotal - 1).toFloat()
        return (ratio * (total - 1)).roundToInt().coerceIn(0, total - 1)
    }
}

data class CrengineLayoutKey(
    val width: Int,
    val height: Int,
    val fontSizePx: Int,
    val lineHeightPct: Int,
    val marginLeft: Int,
    val marginRight: Int,
    val marginTop: Int,
    val marginBottom: Int,
    val fontFace: String,
    val customFontPath: String,
    val textColor: Int,
    val backgroundColor: Int,
    val css: String,
    val paginationCss: String = css,
    val viewMode: Int,
    val visiblePageCount: Int,
    val hyphenation: Boolean
) {
    fun hasSamePaginationAs(other: CrengineLayoutKey): Boolean =
        width == other.width &&
            height == other.height &&
            fontSizePx == other.fontSizePx &&
            lineHeightPct == other.lineHeightPct &&
            marginLeft == other.marginLeft &&
            marginRight == other.marginRight &&
            marginTop == other.marginTop &&
            marginBottom == other.marginBottom &&
            fontFace == other.fontFace &&
            customFontPath == other.customFontPath &&
            paginationCss == other.paginationCss &&
            viewMode == other.viewMode &&
            visiblePageCount == other.visiblePageCount &&
            hyphenation == other.hyphenation
}

enum class CrengineCacheResult {
    DONE,
    TIMEOUT,
    ERROR
}

/**
 * Mirrors LxReader's updateCache task: CREngine continues long document caching
 * across timed slices, doubling the next timeout whenever a slice times out.
 */
object CrengineCachePolicy {
    const val INITIAL_TIMEOUT_MS = 2_000L
    const val MAX_TIMEOUT_MS = 30_000L
    const val RESULT_DONE = 0
    const val RESULT_TIMEOUT = 1
    const val RESULT_ERROR = 2

    fun nextTimeout(currentTimeoutMs: Long, maxTimeoutMs: Long = MAX_TIMEOUT_MS): Long =
        (currentTimeoutMs.coerceAtLeast(1L) * 2L).coerceAtMost(maxTimeoutMs.coerceAtLeast(1L))

    fun run(
        updateCache: (Long) -> Int,
        initialTimeoutMs: Long = INITIAL_TIMEOUT_MS,
        maxTimeoutMs: Long = MAX_TIMEOUT_MS,
        maxAttempts: Int = Int.MAX_VALUE
    ): CrengineCacheResult {
        var timeout = initialTimeoutMs.coerceAtLeast(1L)
        var attempts = 0
        val limit = maxAttempts.coerceAtLeast(1)
        while (attempts < limit) {
            attempts += 1
            when (updateCache(timeout)) {
                RESULT_DONE -> return CrengineCacheResult.DONE
                RESULT_TIMEOUT -> timeout = nextTimeout(timeout, maxTimeoutMs)
                else -> return CrengineCacheResult.ERROR
            }
        }
        return CrengineCacheResult.TIMEOUT
    }
}
