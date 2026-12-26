package krazy.books.reader.ui.reader.viewers

import android.graphics.Bitmap
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Canvas as AndroidCanvas
import kotlin.math.min

internal fun effectiveTurnDurationMs(durationMs: Int): Int = durationMs.coerceIn(320, 1000)

internal fun effectiveTurnMeshPoints(meshPoints: Int): Int = meshPoints.coerceIn(128, 256)

/**
 * Builds a snapshot of exactly what a bitmap-based viewer (comic / PDF / DJVU / XPS / SVG)
 * has on screen: surface background + the page(s) fitted the same way the Row lays them out.
 */
internal fun composeFitSnapshot(
    width: Int,
    height: Int,
    background: Int,
    left: Bitmap?,
    right: Bitmap?,
    filter: ColorFilter?
): Bitmap? {
    val l = left?.takeIf { !it.isRecycled } ?: return null
    if (width <= 0 || height <= 0) return null
    return runCatching {
        val out = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = AndroidCanvas(out)
        canvas.drawColor(background)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG).apply { colorFilter = filter }
        val rt = right?.takeIf { !it.isRecycled }
        if (rt == null) {
            drawFit(canvas, l, 0f, width.toFloat(), height.toFloat(), paint)
        } else {
            val half = width / 2f
            drawFit(canvas, l, 0f, half, height.toFloat(), paint)
            drawFit(canvas, rt, half, half, height.toFloat(), paint)
        }
        out
    }.getOrNull()
}

private fun drawFit(canvas: AndroidCanvas, bmp: Bitmap, x: Float, w: Float, h: Float, paint: Paint) {
    val s = min(w / bmp.width, h / bmp.height)
    val dw = bmp.width * s
    val dh = bmp.height * s
    val dx = x + (w - dw) / 2f
    val dy = (h - dh) / 2f
    canvas.drawBitmap(bmp, null, RectF(dx, dy, dx + dw, dy + dh), paint)
}
