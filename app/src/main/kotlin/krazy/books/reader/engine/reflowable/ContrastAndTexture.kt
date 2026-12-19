package krazy.books.reader.engine.reflowable

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.net.Uri
import android.os.Build
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.palette.graphics.Palette
import krazy.books.reader.model.LibraryBgMode
import krazy.books.reader.model.LibrarySettings
import krazy.books.reader.model.RflBackgroundType
import krazy.books.reader.model.ToolbarSettings
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.random.Random

data class ExtractedPaletteColors(
    val primaryHex: Long,
    val surfaceHex: Long,
    val accentHex: Long,
    val textHex: Long
)

data class AdaptivePaletteSource(
    val rawSurface: Color,
    val primaryCandidate: Color,
    val accentCandidate: Color
)

enum class WallpaperPreset(
    val id: String,
    val label: String,
    val topColor: Int,
    val midColor: Int,
    val bottomColor: Int,
    val grainColor: Int
) {
    WOODEN(
        id = "wooden",
        label = "Wooden",
        topColor = 0xFFD9C3A3.toInt(),
        midColor = 0xFFC5A880.toInt(),
        bottomColor = 0xFFB08D62.toInt(),
        grainColor = 0xFF6B4C2A.toInt()
    ),
    FOREST(
        id = "forest",
        label = "Forest",
        topColor = 0xFFD6E4D8.toInt(),
        midColor = 0xFFA3BFA8.toInt(),
        bottomColor = 0xFF6D9178.toInt(),
        grainColor = 0xFF284632.toInt()
    ),
    MORNING(
        id = "morning",
        label = "Morning",
        topColor = 0xFFF3F8FF.toInt(),
        midColor = 0xFFDDEBFD.toInt(),
        bottomColor = 0xFFC4DCF9.toInt(),
        grainColor = 0xFF0B57D0.toInt()
    ),
    SAND(
        id = "sand",
        label = "Sand",
        topColor = 0xFFF7F2E8.toInt(),
        midColor = 0xFFECE2CF.toInt(),
        bottomColor = 0xFFDDD0B8.toInt(),
        grainColor = 0xFF6F5E45.toInt()
    ),
    SUNNY(
        id = "sunny",
        label = "Sunny",
        topColor = 0xFFFAFCFF.toInt(),
        midColor = 0xFFEAF3FF.toInt(),
        bottomColor = 0xFFD5E6FB.toInt(),
        grainColor = 0xFF1565C0.toInt()
    ),
    MIDNIGHT(
        id = "midnight",
        label = "Midnight",
        topColor = 0xFF111827.toInt(),
        midColor = 0xFF0B1120.toInt(),
        bottomColor = 0xFF050811.toInt(),
        grainColor = 0xFF60A5FA.toInt()
    ),
    DUSK(
        id = "dusk",
        label = "Dusk",
        topColor = 0xFFE8EFFA.toInt(),
        midColor = 0xFFD0DFF5.toInt(),
        bottomColor = 0xFFB8CEEE.toInt(),
        grainColor = 0xFF0D47A1.toInt()
    );

    companion object {
        val DEFAULT = DUSK
        fun fromId(id: String): WallpaperPreset =
            entries.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: DEFAULT
    }
}

object ContrastAndTexture {

    fun contrastRatio(fg: Color, bg: Color): Double {
        val l1 = relativeLuminance(fg)
        val l2 = relativeLuminance(bg)
        val lighter = max(l1, l2)
        val darker = min(l1, l2)
        return (lighter + 0.05) / (darker + 0.05)
    }

    fun formatContrastRatio(fg: Color, bg: Color): String {
        val ratio = contrastRatio(fg, bg)
        return String.format(Locale.US, "%.2f:1", ratio)
    }

    /**
     * Converts sRGB [Color] to HSL [hue(0..360), saturation(0..1), lightness(0..1)].
     */
    fun rgbToHsl(c: Color): FloatArray {
        val r = c.red.coerceIn(0f, 1f)
        val g = c.green.coerceIn(0f, 1f)
        val b = c.blue.coerceIn(0f, 1f)
        val maxC = max(r, max(g, b))
        val minC = min(r, min(g, b))
        val l = (maxC + minC) / 2f
        if (maxC == minC) return floatArrayOf(0f, 0f, l)
        val d = maxC - minC
        val s = if (l > 0.5f) d / (2f - maxC - minC) else d / (maxC + minC)
        val h = when (maxC) {
            r -> ((g - b) / d + (if (g < b) 6f else 0f))
            g -> ((b - r) / d + 2f)
            else -> ((r - g) / d + 4f)
        } * 60f
        return floatArrayOf((h + 360f) % 360f, s.coerceIn(0f, 1f), l.coerceIn(0f, 1f))
    }

    fun hslToColor(h: Float, s: Float, l: Float): Color {
        val sat = s.coerceIn(0f, 1f)
        val light = l.coerceIn(0f, 1f)
        if (sat == 0f) return Color(light, light, light, 1f)
        fun hue2rgb(p: Float, q: Float, tIn: Float): Float {
            var t = tIn
            if (t < 0f) t += 1f
            if (t > 1f) t -= 1f
            return when {
                t < 1f / 6f -> p + (q - p) * 6f * t
                t < 1f / 2f -> q
                t < 2f / 3f -> p + (q - p) * (2f / 3f - t) * 6f
                else -> p
            }
        }
        val q = if (light < 0.5f) light * (1f + sat) else light + sat - light * sat
        val p = 2f * light - q
        val hNorm = ((h % 360f) + 360f) % 360f / 360f
        val r = hue2rgb(p, q, hNorm + 1f / 3f)
        val g = hue2rgb(p, q, hNorm)
        val b = hue2rgb(p, q, hNorm - 1f / 3f)
        return Color(r.coerceIn(0f, 1f), g.coerceIn(0f, 1f), b.coerceIn(0f, 1f), 1f)
    }

    /**
     * HSL-based contrast enforcement preserving hue while shifting lightness to satisfy [targetRatio].
     * When [eyeComfort] is enabled, contrast is capped around ~11:1 and harsh #FFF/#000 extremes
     * are softened to #E8E8E8 / #1A1A1A.
     */
    fun enforceContrastHsl(
        preferred: Color?,
        background: Color,
        targetRatio: Float = 4.5f,
        eyeComfort: Boolean = false
    ): Color {
        val effectiveSurface = if (eyeComfort) softenSurfaceForEyeComfort(background) else background
        val minTarget = targetRatio.coerceIn(4.5f, if (eyeComfort) 11.0f else 14.0f).toDouble()
        val maxCap = if (eyeComfort) 11.2 else 21.0
        val baseFg = preferred ?: if (relativeLuminance(effectiveSurface) > 0.179) Color(0xFF1A1A1A) else Color(0xFFE8E8E8)

        val currentRatio = contrastRatio(baseFg, effectiveSurface)
        if (currentRatio >= minTarget && currentRatio <= maxCap) {
            return if (eyeComfort) softenExtremeInk(baseFg, effectiveSurface) else baseFg
        }

        val hsl = rgbToHsl(baseFg)
        val bgIsLight = relativeLuminance(effectiveSurface) > 0.179

        // Binary/linear search along lightness away from background luminance (or slightly toward it if above maxCap).
        var best = baseFg
        if (currentRatio < minTarget) {
            val lRange = if (bgIsLight) {
                // Darken toward 0.04
                (0..40).map { step -> hsl[2] * (1f - step / 40f) }
            } else {
                // Lighten toward 0.96
                (0..40).map { step -> hsl[2] + (1f - hsl[2]) * (step / 40f) }
            }
            for (candL in lRange) {
                val cand = hslToColor(hsl[0], hsl[1], candL)
                val r = contrastRatio(cand, effectiveSurface)
                if (r >= minTarget) {
                    best = cand
                    break
                }
            }
            if (contrastRatio(best, effectiveSurface) < minTarget) {
                best = if (bgIsLight) Color(0xFF1A1A1A) else Color(0xFFE8E8E8)
            }
        } else if (eyeComfort && currentRatio > maxCap) {
            val targetL = hsl[2]
            val towardBg = if (bgIsLight) 0.25f else 0.78f
            for (step in 1..30) {
                val t = step / 30f
                val cand = hslToColor(hsl[0], hsl[1] * 0.85f, targetL + (towardBg - targetL) * t)
                val r = contrastRatio(cand, effectiveSurface)
                if (r in minTarget..maxCap) {
                    best = cand
                    break
                }
            }
        }

        return if (eyeComfort) softenExtremeInk(best, effectiveSurface) else best
    }

    fun softenSurfaceForEyeComfort(surface: Color): Color {
        val l = relativeLuminance(surface)
        return when {
            l > 0.92 -> Color(0xFFE8E8E8)
            l < 0.02 -> Color(0xFF1A1A1A)
            else -> surface
        }
    }

    private fun softenExtremeInk(ink: Color, bg: Color): Color {
        val rgb = ink.toArgb() and 0xFFFFFF
        val softened = when (rgb) {
            0xFFFFFF -> Color(0xFFE8E8E8)
            0x000000 -> Color(0xFF1A1A1A)
            else -> ink
        }
        return if (contrastRatio(softened, bg) >= 4.5) softened else ink
    }

    /**
     * Guarantees >= 4.5:1 contrast ratio between returned text color and background color,
     * preserving the preferred color if it already satisfies >= 4.5:1.
     */
    fun ensureAccessibleTextColor(preferred: Color?, background: Color): Color {
        if (preferred != null && contrastRatio(preferred, background) >= 4.5) {
            return preferred
        }
        return enforceContrastHsl(preferred, background, 4.5f, eyeComfort = false)
    }

    fun accessibleTextColor(backgroundPrimary: Color): Color {
        return ensureAccessibleTextColor(null, backgroundPrimary)
    }

    fun accessibleHexCss(
        bgHex: Long,
        preferredTextHex: Long? = null,
        targetRatio: Float = 4.5f,
        eyeComfort: Boolean = false
    ): String {
        val bg = Color(bgHex)
        val fg = enforceContrastHsl(preferredTextHex?.let { Color(it) }, bg, targetRatio, eyeComfort)
        val rgb = fg.toArgb() and 0xFFFFFF
        return String.format(Locale.US, "#%06X", rgb)
    }

    fun toCssHex(argb: Long): String {
        val rgb = argb and 0xFFFFFF
        return String.format(Locale.US, "#%06X", rgb)
    }

    fun relativeLuminance(c: Color): Double {
        fun channel(v: Float): Double {
            val d = v.toDouble()
            return if (d <= 0.03928) d / 12.92 else ((d + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * channel(c.red) + 0.7152 * channel(c.green) + 0.0722 * channel(c.blue)
    }

    fun sampleAverageSurfaceColor(bitmap: Bitmap): Color {
        val scaled = Bitmap.createScaledBitmap(bitmap, 12, 12, true)
        var rSum = 0L
        var gSum = 0L
        var bSum = 0L
        val count = scaled.width * scaled.height
        for (y in 0 until scaled.height) {
            for (x in 0 until scaled.width) {
                val px = scaled.getPixel(x, y)
                rSum += android.graphics.Color.red(px)
                gSum += android.graphics.Color.green(px)
                bSum += android.graphics.Color.blue(px)
            }
        }
        if (scaled != bitmap) scaled.recycle()
        return Color(
            red = (rSum / count).toInt(),
            green = (gSum / count).toInt(),
            blue = (bSum / count).toInt(),
            alpha = 255
        )
    }

    fun extractAdaptivePalette(
        bitmap: Bitmap,
        targetRatio: Float = 7.0f,
        eyeComfort: Boolean = false
    ): ExtractedPaletteColors =
        deriveAdaptivePalette(extractAdaptivePaletteSource(bitmap), targetRatio, eyeComfort)

    /**
     * Expensive, contrast-independent part of adaptive extraction: bitmap decode and
     * palette quantization. Cache this per image and re-derive only the contrast-dependent
     * colours when the contrast slider or Eye Comfort changes.
     */
    fun extractAdaptivePaletteSource(bitmap: Bitmap): AdaptivePaletteSource {
        val palette = Palette.from(bitmap).maximumColorCount(16).generate()
        val avgSurface = sampleAverageSurfaceColor(bitmap)
        val surfaceInt = palette.lightMutedSwatch?.rgb
            ?: palette.darkMutedSwatch?.rgb
            ?: palette.dominantSwatch?.rgb
            ?: avgSurface.toArgb()
        val rawSurface = Color(surfaceInt or 0xFF000000.toInt())

        val primaryCandidateInt = palette.darkVibrantSwatch?.rgb
            ?: palette.vibrantSwatch?.rgb
            ?: palette.darkMutedSwatch?.rgb
            ?: palette.mutedSwatch?.rgb
            ?: palette.lightVibrantSwatch?.rgb
            ?: palette.dominantSwatch?.rgb
        val primaryCandidate = primaryCandidateInt
            ?.let { Color(it or 0xFF000000.toInt()) }
            ?: avgSurface

        val accentCandidateInt = palette.darkMutedSwatch?.rgb
            ?: palette.mutedSwatch?.rgb
            ?: palette.darkVibrantSwatch?.rgb
            ?: palette.vibrantSwatch?.rgb
            ?: palette.dominantSwatch?.rgb
        val accentCandidate = accentCandidateInt
            ?.let { Color(it or 0xFF000000.toInt()) }
            ?: avgSurface

        return AdaptivePaletteSource(
            rawSurface = rawSurface,
            primaryCandidate = primaryCandidate,
            accentCandidate = accentCandidate
        )
    }

    fun deriveAdaptivePalette(
        source: AdaptivePaletteSource,
        targetRatio: Float = 7.0f,
        eyeComfort: Boolean = false
    ): ExtractedPaletteColors {
        val surfaceColor = if (eyeComfort) softenSurfaceForEyeComfort(source.rawSurface) else source.rawSurface
        val safePrimary = enforceContrastHsl(
            source.primaryCandidate,
            surfaceColor,
            targetRatio = targetRatio.coerceAtLeast(4.5f),
            eyeComfort = eyeComfort
        )
        val safeAccent = enforceContrastHsl(
            source.accentCandidate,
            surfaceColor,
            targetRatio = 4.5f,
            eyeComfort = eyeComfort
        )
        val safeText = enforceContrastHsl(
            safePrimary,
            surfaceColor,
            targetRatio = targetRatio.coerceAtLeast(4.5f),
            eyeComfort = eyeComfort
        )

        return ExtractedPaletteColors(
            primaryHex = (safePrimary.toArgb().toLong() and 0xFFFFFFFFL) or 0xFF000000L,
            surfaceHex = (surfaceColor.toArgb().toLong() and 0xFFFFFFFFL) or 0xFF000000L,
            accentHex = (safeAccent.toArgb().toLong() and 0xFFFFFFFFL) or 0xFF000000L,
            textHex = (safeText.toArgb().toLong() and 0xFFFFFFFFL) or 0xFF000000L
        )
    }

    fun resolveAdaptivePaletteSource(
        context: Context,
        librarySettings: LibrarySettings
    ): AdaptivePaletteSource? {
        if (librarySettings.bgMode != LibraryBgMode.IMAGE_ADAPTIVE &&
            librarySettings.bgMode != LibraryBgMode.IMAGE_DIRECT
        ) return null
        val bmp = resolveWallpaperBitmap(context, librarySettings, maxDimension = 256) ?: return null
        return try {
            extractAdaptivePaletteSource(bmp)
        } finally {
            bmp.recycle()
        }
    }

    fun extractPrimaryColorHex(bitmap: Bitmap): Long = extractAdaptivePalette(bitmap).primaryHex

    fun wallpaperDir(context: Context): File = File(context.filesDir, "krazy_wallpapers").apply { mkdirs() }

    /**
     * Generates and caches the 7 built-in 2:3 wallpapers (wooden, forest, morning, sand, sunny, midnight, dusk)
     * as lossy WebP assets in app filesDir so tiles and full-screen readers render crisp textures fast.
     */
    fun ensurePresetWallpapers(context: Context): Map<WallpaperPreset, File> {
        val dir = wallpaperDir(context)
        val result = LinkedHashMap<WallpaperPreset, File>()
        for (preset in WallpaperPreset.entries) {
            val file = File(dir, "${preset.id}.webp")
            if (!file.exists() || file.length() == 0L) {
                val bmp = renderPresetWallpaperBitmap(preset, width = 360, height = 540)
                runCatching {
                    FileOutputStream(file).use { out ->
                        val fmt = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                            Bitmap.CompressFormat.WEBP_LOSSY
                        } else {
                            @Suppress("DEPRECATION")
                            Bitmap.CompressFormat.WEBP
                        }
                        bmp.compress(fmt, 86, out)
                    }
                }
                bmp.recycle()
            }
            result[preset] = file
        }
        return result
    }

    fun renderPresetWallpaperBitmap(
        preset: WallpaperPreset,
        width: Int = 360,
        height: Int = 540
    ): Bitmap {
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val gradPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, 0f, width.toFloat(), height.toFloat(),
                intArrayOf(preset.topColor, preset.midColor, preset.bottomColor),
                floatArrayOf(0f, 0.52f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), gradPaint)

        val grainPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = preset.grainColor
        }
        val rng = Random(preset.id.hashCode())
        when (preset) {
            WallpaperPreset.WOODEN -> {
                grainPaint.strokeWidth = 1.6f
                for (i in 0 until 180) {
                    grainPaint.alpha = rng.nextInt(10, 26)
                    val x = rng.nextFloat() * width
                    canvas.drawLine(x, 0f, x + rng.nextFloat() * 14f - 7f, height.toFloat(), grainPaint)
                }
            }
            WallpaperPreset.FOREST -> {
                for (i in 0 until 24) {
                    grainPaint.alpha = rng.nextInt(10, 24)
                    canvas.drawCircle(
                        rng.nextFloat() * width,
                        rng.nextFloat() * height,
                        rng.nextFloat() * 70f + 24f,
                        grainPaint
                    )
                }
            }
            WallpaperPreset.MORNING, WallpaperPreset.SUNNY, WallpaperPreset.DUSK -> {
                for (i in 0 until 14) {
                    grainPaint.alpha = rng.nextInt(6, 16)
                    canvas.drawCircle(
                        rng.nextFloat() * width,
                        rng.nextFloat() * height * 0.7f,
                        rng.nextFloat() * 90f + 40f,
                        grainPaint
                    )
                }
            }
            WallpaperPreset.SAND -> {
                grainPaint.strokeWidth = 1.1f
                repeat(2200) {
                    grainPaint.alpha = rng.nextInt(8, 20)
                    canvas.drawPoint(rng.nextFloat() * width, rng.nextFloat() * height, grainPaint)
                }
            }
            WallpaperPreset.MIDNIGHT -> {
                repeat(120) {
                    grainPaint.alpha = rng.nextInt(25, 95)
                    canvas.drawCircle(
                        rng.nextFloat() * width,
                        rng.nextFloat() * height,
                        rng.nextFloat() * 1.4f + 0.5f,
                        grainPaint
                    )
                }
            }
        }
        return bmp
    }

    fun resolveWallpaperBitmap(
        context: Context,
        librarySettings: LibrarySettings,
        maxDimension: Int = 720
    ): Bitmap? {
        if (librarySettings.bgMode != LibraryBgMode.IMAGE_ADAPTIVE &&
            librarySettings.bgMode != LibraryBgMode.IMAGE_DIRECT
        ) return null
        return resolveWallpaperBitmap(
            context = context,
            presetId = librarySettings.selectedWallpaperPreset,
            customUri = librarySettings.bgImageUri,
            maxDimension = maxDimension
        )
    }

    fun resolveWallpaperBitmap(
        context: Context,
        presetId: String,
        customUri: String,
        maxDimension: Int = 720
    ): Bitmap? {
        if (customUri.isNotBlank()) {
            val loaded = runCatching {
                val uri = Uri.parse(customUri)
                val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                context.contentResolver.openInputStream(uri)?.use {
                    BitmapFactory.decodeStream(it, null, opts)
                }
                val sample = max(1, max(opts.outWidth, opts.outHeight) / maxDimension)
                val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sample }
                context.contentResolver.openInputStream(uri)?.use {
                    BitmapFactory.decodeStream(it, null, decodeOpts)
                }
            }.getOrNull()
            if (loaded != null) return loaded
        }

        val preset = WallpaperPreset.fromId(presetId)
        val cachedFile = ensurePresetWallpapers(context)[preset]
        if (cachedFile != null && cachedFile.exists()) {
            val decoded = BitmapFactory.decodeFile(cachedFile.absolutePath)
            if (decoded != null) return decoded
        }
        return renderPresetWallpaperBitmap(preset)
    }

    fun resolveAdaptivePalette(
        context: Context,
        librarySettings: LibrarySettings,
        toolbarSettings: ToolbarSettings
    ): ExtractedPaletteColors? {
        if (librarySettings.bgMode != LibraryBgMode.IMAGE_ADAPTIVE &&
            librarySettings.bgMode != LibraryBgMode.IMAGE_DIRECT
        ) return null
        val bmp = resolveWallpaperBitmap(context, librarySettings, maxDimension = 256) ?: return null
        return try {
            extractAdaptivePalette(
                bmp,
                targetRatio = toolbarSettings.contrastRatio,
                eyeComfort = toolbarSettings.eyeComfortMode
            )
        } finally {
            bmp.recycle()
        }
    }

    fun generateProceduralTexture(
        type: RflBackgroundType,
        baseColorHex: Long,
        width: Int = 512,
        height: Int = 512
    ): Bitmap {
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val base = when (type) {
            RflBackgroundType.TEXTURE_PAPER -> 0xFFFBFBFD.toInt()
            RflBackgroundType.TEXTURE_PARCHMENT -> 0xFFF3F6FC.toInt()
            RflBackgroundType.TEXTURE_LINEN -> 0xFFF1F5F9.toInt()
            RflBackgroundType.TEXTURE_SLATE -> 0xFF0F172A.toInt()
            else -> (baseColorHex or 0xFF000000L).toInt()
        }
        canvas.drawColor(base)

        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val rng = Random(42)

        when (type) {
            RflBackgroundType.TEXTURE_PAPER -> {
                paint.strokeWidth = 1f
                repeat(2800) {
                    val alpha = rng.nextInt(4, 14)
                    paint.color = android.graphics.Color.argb(alpha, 15, 23, 42)
                    val x = rng.nextFloat() * width
                    val y = rng.nextFloat() * height
                    canvas.drawPoint(x, y, paint)
                }
            }
            RflBackgroundType.TEXTURE_PARCHMENT -> {
                paint.strokeWidth = 1.2f
                repeat(1800) {
                    val alpha = rng.nextInt(5, 16)
                    paint.color = android.graphics.Color.argb(alpha, 13, 71, 161)
                    val x = rng.nextFloat() * width
                    val y = rng.nextFloat() * height
                    canvas.drawLine(x, y, x + rng.nextFloat() * 10f - 5f, y + rng.nextFloat() * 6f - 3f, paint)
                }
            }
            RflBackgroundType.TEXTURE_LINEN -> {
                paint.strokeWidth = 1f
                for (y in 0 until height step 4) {
                    paint.color = android.graphics.Color.argb(10, 30, 41, 59)
                    canvas.drawLine(0f, y.toFloat(), width.toFloat(), y.toFloat(), paint)
                }
                for (x in 0 until width step 4) {
                    paint.color = android.graphics.Color.argb(8, 30, 41, 59)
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
}
