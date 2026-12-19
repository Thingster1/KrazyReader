package krazy.books.reader.ui.reader.viewers


import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Canvas as AndroidCanvas
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.nativeCanvas
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin


internal fun effectiveTurnDurationMs(durationMs: Int): Int = durationMs.coerceIn(180, 900)


internal fun effectiveTurnMeshPoints(meshPoints: Int): Int = meshPoints.coerceIn(128, 256)


private val TurnEasing = CubicBezierEasing(0.40f, 0f, 0.20f, 1f)
private const val CURL_RADIUS = 0.11f          // fraction of page width
private val PI_F = PI.toFloat()
private val HALF_PI = (PI / 2.0).toFloat()


private class Prepared(val bitmap: Bitmap, val mirrored: Boolean)


/**
 * Cylinder page curl drawn with Canvas.drawBitmapMesh. Always computed as a "next" turn
 * (curl from the right edge). A "prev" turn draws a horizontally mirrored copy of the
 * snapshot under a mirrored canvas, so the curled flap is always drawn last (on top).
 *
 * Kept under the old name so no call site changes.
 */
@Composable
fun PageTurnWrinkleGLView(
    bitmap: Bitmap?,
    turnDirection: Int,
    enableWrinkleMesh: Boolean,
    meshPoints: Int,
    durationMs: Int,
    tintColor: Color = Color.White,
    onAnimationFinished: (Bitmap) -> Unit,
    turnEpoch: Int = 0,
    startAnimation: Boolean = true,
    modifier: Modifier = Modifier
) {
    val page = bitmap?.takeIf { !it.isRecycled } ?: return
    PageCurl(
        page = page,
        direction = turnDirection,
        wrinkle = enableWrinkleMesh,
        meshPoints = meshPoints,
        durationMs = durationMs,
        tint = tintColor,
        epoch = turnEpoch,
        start = startAnimation,
        onFinished = onAnimationFinished,
        modifier = modifier
    )
}


@Composable
private fun PageCurl(
    page: Bitmap,
    direction: Int,
    wrinkle: Boolean,
    meshPoints: Int,
    durationMs: Int,
    tint: Color,
    epoch: Int,
    start: Boolean,
    onFinished: (Bitmap) -> Unit,
    modifier: Modifier
) {
    val dir = if (direction < 0) -1 else 1
    val duration = effectiveTurnDurationMs(durationMs)
    val cols = effectiveTurnMeshPoints(meshPoints) / 2
    val finish by rememberUpdatedState(onFinished)
    val finished = remember(page, epoch, dir) { BooleanArray(1) }


    var prepared by remember(page, dir) {
        mutableStateOf<Prepared?>(if (dir > 0) Prepared(page, false) else null)
    }
    val progress = remember(page, epoch, dir) { Animatable(0f) }


    // Backward turn: build the mirrored copy off the main thread. The static snapshot is
    // already on screen meanwhile, so nothing flashes.
    LaunchedEffect(page, dir) {
        if (dir > 0) return@LaunchedEffect
        val mirrored = withContext(Dispatchers.Default) { mirrorHorizontally(page) }
        if (mirrored != null) {
            prepared = Prepared(mirrored, true)
        } else if (!finished[0]) {
            finished[0] = true
            finish(page)
        }
    }


    val ready = prepared != null && start
    LaunchedEffect(page, epoch, dir, ready) {
        progress.snapTo(0f)
        if (!ready) return@LaunchedEffect
        // Let the live page underneath paint before the flap starts revealing it.
        repeat(3) { androidx.compose.runtime.withFrameNanos { } }
        progress.animateTo(1f, tween(duration, easing = TurnEasing))
        if (!finished[0]) {
            finished[0] = true
            finish(page)
        }
    }


    // Never leave the snapshot covering the reader.
    LaunchedEffect(page, epoch, dir) {
        delay(duration + 1500L)
        if (!finished[0]) {
            finished[0] = true
            finish(page)
        }
    }


    val geo = remember(cols) { CurlGeometry(cols) }
    val paint = remember {
        Paint().apply {
            isFilterBitmap = true
            isAntiAlias = true
        }
    }
    val backR = ((tint.red + 0.96f) / 2f) * 0.97f
    val backG = ((tint.green + 0.94f) / 2f) * 0.97f
    val backB = ((tint.blue + 0.90f) / 2f) * 0.97f


    Canvas(modifier = modifier.fillMaxSize()) {
        val w = size.width
        val h = size.height
        val p = progress.value
        val prep = prepared
        val bmp = prep?.bitmap ?: page
        val flip = prep?.mirrored == true
        if (bmp.isRecycled) return@Canvas


        geo.update(w, h, p, wrinkle, backR, backG, backB)


        withTransform({ if (flip) scale(-1f, 1f, Offset(w / 2f, h / 2f)) }) {
            drawIntoCanvas { c ->
                c.nativeCanvas.drawBitmapMesh(bmp, cols, 1, geo.verts, 0, geo.colors, 0, paint)
            }


            val k = (p / 0.10f).coerceIn(0f, 1f) * (1f - (p - 0.80f) / 0.20f).coerceIn(0f, 1f)
            if (k > 0f) {
                // Shadow cast onto the page being revealed.
                val rx = geo.flapRight * w
                if (rx < w) {
                    val sw = w * 0.16f
                    drawRect(
                        brush = Brush.horizontalGradient(
                            colors = listOf(
                                Color.Black.copy(alpha = 0.34f * k),
                                Color.Black.copy(alpha = 0.10f * k),
                                Color.Transparent
                            ),
                            startX = rx,
                            endX = rx + sw
                        ),
                        topLeft = Offset(rx, 0f),
                        size = Size(w - rx, h)
                    )
                }
                // Shadow of the flap on the flat page it lies over.
                val lx = geo.flapLeft * w
                if (lx > 0f) {
                    val sw = w * 0.07f
                    drawRect(
                        brush = Brush.horizontalGradient(
                            colors = listOf(
                                Color.Black.copy(alpha = 0.22f * k),
                                Color.Transparent
                            ),
                            startX = lx,
                            endX = lx - sw
                        ),
                        topLeft = Offset(0f, 0f),
                        size = Size(lx, h)
                    )
                }
            }
        }
    }
}


private class CurlGeometry(private val cols: Int) {
    val verts = FloatArray((cols + 1) * 4)
    val colors = IntArray((cols + 1) * 2)
    var flapRight = 1f   // rightmost x of the lifted flap, fraction of width
    var flapLeft = 1f    // leftmost x of the lifted flap, fraction of width


    fun update(
        w: Float,
        h: Float,
        p: Float,
        wrinkle: Boolean,
        backR: Float,
        backG: Float,
        backB: Float
    ) {
        val r = CURL_RADIUS
        val foldU = 1f - p * 1.25f
        val halfH = h / 2f
        var right = foldU
        var left = foldU
        val bottomRow = cols + 1
        val wrinkleAmp = if (wrinkle) 0.035f * sin(p * PI_F) else 0f


        for (i in 0..cols) {
            val u = i.toFloat() / cols
            val dist = u - foldU
            var x = u
            var z = 0f
            var th = 0f
            if (dist > 0f) {
                val arc = dist / r
                if (arc <= PI_F) {
                    th = arc
                    x = foldU + r * sin(th)
                    z = r * (1f - cos(th))
                } else {
                    th = PI_F
                    x = foldU - (dist - PI_F * r)
                    z = 2f * r
                }
                if (x > right) right = x
                if (x < left) left = x
            }


            var shade = 1f
            var back = false
            if (th > 0f) {
                back = th > HALF_PI
                val facing = if (back) -1f else 1f
                val dot = facing * (-sin(th) * -0.4f + cos(th) * 0.9f)
                shade = 0.68f + 0.32f * (dot / 0.9f).coerceIn(0f, 1f)
                shade += wrinkleAmp * sin(i * 1.3f + p * 9f)
            }
            val cr = (shade * (if (back) backR else 1f)).coerceIn(0f, 1f)
            val cg = (shade * (if (back) backG else 1f)).coerceIn(0f, 1f)
            val cb = (shade * (if (back) backB else 1f)).coerceIn(0f, 1f)
            val argb = (0xFF shl 24) or
                ((cr * 255f).toInt() shl 16) or
                ((cg * 255f).toInt() shl 8) or
                (cb * 255f).toInt()
            colors[i] = argb
            colors[bottomRow + i] = argb


            val s = 1f + z * 0.35f           // lifted paper looks closer
            val px = x * w
            verts[i * 2] = px
            verts[i * 2 + 1] = halfH * (1f - s)
            verts[(bottomRow + i) * 2] = px
            verts[(bottomRow + i) * 2 + 1] = halfH * (1f + s)
        }
        flapRight = right
        flapLeft = left
    }
}


private fun mirrorHorizontally(src: Bitmap): Bitmap? = runCatching {
    if (src.isRecycled) return@runCatching null
    val m = Matrix().apply { preScale(-1f, 1f) }
    Bitmap.createBitmap(src, 0, 0, src.width, src.height, m, false)
}.getOrNull()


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
    filter: android.graphics.ColorFilter?
): Bitmap? {
    val l = left?.takeIf { !it.isRecycled } ?: return null
    if (width <= 0 || height <= 0) return null
    return runCatching {
        val out = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = AndroidCanvas(out)
        canvas.drawColor(background)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG).apply { colorFilter = filter }
        val r = right?.takeIf { !it.isRecycled }
        if (r == null) {
            drawFit(canvas, l, 0f, width.toFloat(), height.toFloat(), paint)
        } else {
            val half = width / 2f
            drawFit(canvas, l, 0f, half, height.toFloat(), paint)
            drawFit(canvas, r, half, half, height.toFloat(), paint)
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
