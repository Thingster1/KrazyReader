package krazy.books.reader.engine.reflowable

import android.content.Context
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.palette.graphics.Palette
import krazy.books.reader.model.ReaderPageBackgroundSettings
import krazy.books.reader.model.ReaderThemeSettings
import krazy.books.reader.model.RflBackgroundType
import krazy.books.reader.model.RflWallpaperMode
import krazy.books.reader.model.ToolbarAppearanceMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class ReaderSurfacePalette(
    val surfaceHex: Long,
    val textHex: Long,
    val primaryHex: Long,
    val accentHex: Long
)

/**
 * Routes SYNC_VIEWER_BG through the exact same custom-palette pipeline used by
 * CUSTOM_PALETTE: the derived surface/ink/primary/accent palette becomes the
 * explicit custom palette for both Compose theming and reflow CSS.
 */
fun ReaderThemeSettings.effectiveThemeForRendering(
    palette: ReaderSurfacePalette?
): ReaderThemeSettings {
    if (appearanceMode == ToolbarAppearanceMode.SYNC_VIEWER_BG && palette != null) {
        return copy(
            appearanceMode = ToolbarAppearanceMode.CUSTOM_PALETTE,
            customSurfaceHex = palette.surfaceHex,
            customTextHex = palette.textHex,
            customPrimaryHex = palette.primaryHex,
            customAccentHex = palette.accentHex
        )
    }
    return this
}

object ReaderSurfaceResolver {
    private const val ADAPTIVE_OVERLAY_ALPHA = 0.22f

    suspend fun resolve(
        context: Context,
        pageBackground: ReaderPageBackgroundSettings,
        theme: ReaderThemeSettings
    ): ReaderSurfacePalette = withContext(Dispatchers.IO) {
        resolveBlocking(context, pageBackground, theme)
    }

    fun resolveBlocking(
        context: Context,
        pageBackground: ReaderPageBackgroundSettings,
        theme: ReaderThemeSettings
    ): ReaderSurfacePalette {
        // The custom palette defines every colour explicitly, exactly like the manual
        // palette controls. Keep this path first so all other modes can reuse it.
        if (theme.appearanceMode == ToolbarAppearanceMode.CUSTOM_PALETTE) {
            val surface = Color(theme.customSurfaceHex)
            val effectiveSurface = if (theme.eyeComfortMode) {
                ContrastAndTexture.softenSurfaceForEyeComfort(surface)
            } else surface
            val ratio = theme.contrastRatio
            val safeText = ContrastAndTexture.enforceContrastHsl(
                Color(theme.customTextHex),
                effectiveSurface,
                ratio,
                theme.eyeComfortMode
            )
            val safePrimary = ContrastAndTexture.enforceContrastHsl(
                Color(theme.customPrimaryHex),
                effectiveSurface,
                ratio,
                theme.eyeComfortMode
            )
            val safeAccent = ContrastAndTexture.enforceContrastHsl(
                Color(theme.customAccentHex),
                effectiveSurface,
                4.5f,
                theme.eyeComfortMode
            )
            return ReaderSurfacePalette(
                surfaceHex = opaqueHex(effectiveSurface),
                textHex = opaqueHex(safeText),
                primaryHex = opaqueHex(safePrimary),
                accentHex = opaqueHex(safeAccent)
            )
        }

        val base = Color(pageBackground.primaryBgColorHex() and 0xFFFFFFFFL)
        val activeBitmap = resolveActiveBackgroundBitmap(context, pageBackground)

        var bitmapAverage: Color? = null
        var imagePalette: Palette? = null
        if (activeBitmap != null) {
            try {
                bitmapAverage = ContrastAndTexture.sampleAverageSurfaceColor(activeBitmap)
                imagePalette = runCatching {
                    Palette.from(activeBitmap).maximumColorCount(16).generate()
                }.getOrNull()
            } finally {
                if (!activeBitmap.isRecycled) activeBitmap.recycle()
            }
        }

        val rawSurface = when {
            bitmapAverage == null -> base
            pageBackground.wallpaperMode == RflWallpaperMode.ADAPTIVE ->
                blend(base, bitmapAverage, ADAPTIVE_OVERLAY_ALPHA)
            else -> bitmapAverage
        }
        val effectiveSurface = if (theme.eyeComfortMode) {
            ContrastAndTexture.softenSurfaceForEyeComfort(rawSurface)
        } else rawSurface

        val isLightSurface = ContrastAndTexture.relativeLuminance(effectiveSurface) > 0.179
        val neutralInk = if (isLightSurface) Color(0xFF1A1A1A) else Color(0xFFE8E8E8)
        val paletteFallback = bitmapAverage ?: neutralInk

        val primaryCandidate = swatchColor(imagePalette?.darkVibrantSwatch)
            ?: swatchColor(imagePalette?.vibrantSwatch)
            ?: swatchColor(imagePalette?.darkMutedSwatch)
            ?: swatchColor(imagePalette?.mutedSwatch)
            ?: swatchColor(imagePalette?.lightVibrantSwatch)
            ?: swatchColor(imagePalette?.dominantSwatch)
            ?: paletteFallback
        val accentCandidate = swatchColor(imagePalette?.darkMutedSwatch)
            ?: swatchColor(imagePalette?.mutedSwatch)
            ?: swatchColor(imagePalette?.darkVibrantSwatch)
            ?: swatchColor(imagePalette?.vibrantSwatch)
            ?: swatchColor(imagePalette?.dominantSwatch)
            ?: paletteFallback

        val ratio = theme.contrastRatio
        val safePrimary = ContrastAndTexture.enforceContrastHsl(
            primaryCandidate,
            effectiveSurface,
            ratio,
            theme.eyeComfortMode
        )
        val safeText = ContrastAndTexture.enforceContrastHsl(
            safePrimary,
            effectiveSurface,
            ratio,
            theme.eyeComfortMode
        )
        val safeAccent = ContrastAndTexture.enforceContrastHsl(
            accentCandidate,
            effectiveSurface,
            4.5f,
            theme.eyeComfortMode
        )

        return ReaderSurfacePalette(
            surfaceHex = opaqueHex(effectiveSurface),
            textHex = opaqueHex(safeText),
            primaryHex = opaqueHex(safePrimary),
            accentHex = opaqueHex(safeAccent)
        )
    }

    /**
     * Resolves the bitmap for whichever background is active in the reader:
     * a preset/custom wallpaper, a legacy background image URI, or a prebuilt texture.
     */
    private fun resolveActiveBackgroundBitmap(
        context: Context,
        pageBackground: ReaderPageBackgroundSettings
    ): android.graphics.Bitmap? {
        val hasWallpaper = pageBackground.wallpaperMode != RflWallpaperMode.NONE &&
            (pageBackground.wallpaperPresetId.isNotBlank() ||
                pageBackground.wallpaperCustomUri.isNotBlank())
        if (hasWallpaper) {
            return runCatching {
                ContrastAndTexture.resolveWallpaperBitmap(
                    context = context,
                    presetId = pageBackground.wallpaperPresetId,
                    customUri = pageBackground.wallpaperCustomUri,
                    maxDimension = 128
                )
            }.getOrNull()
        }

        if (pageBackground.backgroundType == RflBackgroundType.IMAGE &&
            pageBackground.backgroundImageUri.isNotBlank()
        ) {
            return runCatching {
                ContrastAndTexture.resolveWallpaperBitmap(
                    context = context,
                    presetId = "",
                    customUri = pageBackground.backgroundImageUri,
                    maxDimension = 128
                )
            }.getOrNull()
        }

        val isTexture = when (pageBackground.backgroundType) {
            RflBackgroundType.TEXTURE_PAPER,
            RflBackgroundType.TEXTURE_PARCHMENT,
            RflBackgroundType.TEXTURE_LINEN,
            RflBackgroundType.TEXTURE_SLATE -> true
            else -> false
        }
        if (isTexture) {
            return runCatching {
                ContrastAndTexture.generateProceduralTexture(
                    type = pageBackground.backgroundType,
                    baseColorHex = pageBackground.backgroundColorHex,
                    width = 128,
                    height = 128
                )
            }.getOrNull()
        }

        return null
    }

    private fun swatchColor(swatch: Palette.Swatch?): Color? =
        swatch?.let { Color(it.rgb or 0xFF000000.toInt()) }

    private fun blend(base: Color, overlay: Color, alpha: Float): Color {
        val inv = 1f - alpha
        return Color(
            red = base.red * inv + overlay.red * alpha,
            green = base.green * inv + overlay.green * alpha,
            blue = base.blue * inv + overlay.blue * alpha,
            alpha = 1f
        )
    }

    private fun opaqueHex(color: Color): Long =
        (color.toArgb().toLong() and 0xFFFFFFFFL) or 0xFF000000L
}
