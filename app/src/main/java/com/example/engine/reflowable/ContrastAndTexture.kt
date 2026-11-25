package com.example.engine.reflowable

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import com.example.model.RflBackgroundType
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.random.Random

object ContrastAndTexture {

    /**
     * Computes WCAG 2.1 contrast ratio between two sRGB colors.
     */
    fun contrastRatio(fg: Color, bg: Color): Double {
        val l1 = relativeLuminance(fg)
        val l2 = relativeLuminance(bg)
        val lighter = max(l1, l2)
        val darker = min(l1, l2)
        return (lighter + 0.05) / (darker + 0.05)
    }

    /**
     * Guarantees >= 4.5:1 contrast ratio between returned text color and background primary color.
     */
    fun accessibleTextColor(backgroundPrimary: Color): Color {
        val darkInk = Color(0xFF14181F)
        val lightInk = Color(0xFFF8FAFC)
        val darkRatio = contrastRatio(darkInk, backgroundPrimary)
        val lightRatio = contrastRatio(lightInk, backgroundPrimary)
        return if (darkRatio >= 4.5 && darkRatio >= lightRatio) darkInk
        else if (lightRatio >= 4.5) lightInk
        else if (relativeLuminance(backgroundPrimary) > 0.179) Color.Black else Color.White
    }

    fun accessibleHexCss(bgHex: Long): String {
        val bg = Color(bgHex)
        val fg = accessibleTextColor(bg)
        val rgb = fg.toArgb() and 0xFFFFFF
        return String.format("#%06X", rgb)
    }

    fun toCssHex(argb: Long): String {
        val rgb = argb and 0xFFFFFF
        return String.format("#%06X", rgb)
    }

    private fun relativeLuminance(c: Color): Double {
        fun channel(v: Float): Double {
            val d = v.toDouble()
            return if (d <= 0.03928) d / 12.92 else ((d + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * channel(c.red) + 0.7152 * channel(c.green) + 0.0722 * channel(c.blue)
    }

    /**
     * Generates a seamless procedural background texture bitmap for the view behind the transparent WebView.
     */
    fun generateProceduralTexture(
        type: RflBackgroundType,
        baseColorHex: Long,
        width: Int = 512,
        height: Int = 512
    ): Bitmap {
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val base = when (type) {
            RflBackgroundType.TEXTURE_PAPER -> 0xFFFBF8F1.toInt()
            RflBackgroundType.TEXTURE_PARCHMENT -> 0xFFF3EAD6.toInt()
            RflBackgroundType.TEXTURE_LINEN -> 0xFFEFECE6.toInt()
            RflBackgroundType.TEXTURE_SLATE -> 0xFF182230.toInt()
            else -> (baseColorHex or 0xFF000000L).toInt()
        }
        canvas.drawColor(base)

        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val rng = Random(42)

        when (type) {
            RflBackgroundType.TEXTURE_PAPER -> {
                paint.strokeWidth = 1f
                repeat(2800) {
                    val alpha = rng.nextInt(5, 16)
                    paint.color = android.graphics.Color.argb(alpha, 120, 100, 75)
                    val x = rng.nextFloat() * width
                    val y = rng.nextFloat() * height
                    canvas.drawPoint(x, y, paint)
                }
            }
            RflBackgroundType.TEXTURE_PARCHMENT -> {
                paint.strokeWidth = 1.4f
                repeat(1800) {
                    val alpha = rng.nextInt(8, 22)
                    paint.color = android.graphics.Color.argb(alpha, 145, 110, 62)
                    val x = rng.nextFloat() * width
                    val y = rng.nextFloat() * height
                    canvas.drawLine(x, y, x + rng.nextFloat() * 10f - 5f, y + rng.nextFloat() * 6f - 3f, paint)
                }
            }
            RflBackgroundType.TEXTURE_LINEN -> {
                paint.strokeWidth = 1f
                for (y in 0 until height step 4) {
                    paint.color = android.graphics.Color.argb(12, 95, 88, 76)
                    canvas.drawLine(0f, y.toFloat(), width.toFloat(), y.toFloat(), paint)
                }
                for (x in 0 until width step 4) {
                    paint.color = android.graphics.Color.argb(10, 95, 88, 76)
                    canvas.drawLine(x.toFloat(), 0f, x.toFloat(), height.toFloat(), paint)
                }
            }
            RflBackgroundType.TEXTURE_SLATE -> {
                repeat(2400) {
                    val alpha = rng.nextInt(8, 20)
                    paint.color = android.graphics.Color.argb(alpha, 148, 163, 184)
                    val x = rng.nextFloat() * width
                    val y = rng.nextFloat() * height
                    canvas.drawPoint(x, y, paint)
                }
            }
            else -> Unit
        }
        return bmp
    }

    fun extractPrimaryColorHex(bitmap: Bitmap): Long {
        val scaled = Bitmap.createScaledBitmap(bitmap, 16, 16, true)
        var rSum = 0L
        var gSum = 0L
        var bSum = 0L
        var count = 0L
        for (y in 0 until 16) {
            for (x in 0 until 16) {
                val p = scaled.getPixel(x, y)
                rSum += android.graphics.Color.red(p)
                gSum += android.graphics.Color.green(p)
                bSum += android.graphics.Color.blue(p)
                count++
            }
        }
        if (scaled !== bitmap) scaled.recycle()
        val r = (rSum / count).toInt() and 0xFF
        val g = (gSum / count).toInt() and 0xFF
        val b = (bSum / count).toInt() and 0xFF
        return (0xFFL shl 24) or (r.toLong() shl 16) or (g.toLong() shl 8) or b.toLong()
    }
}
