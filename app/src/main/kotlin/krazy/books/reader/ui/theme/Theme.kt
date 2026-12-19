package krazy.books.reader.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import krazy.books.reader.engine.reflowable.ContrastAndTexture
import krazy.books.reader.engine.reflowable.ExtractedPaletteColors
import krazy.books.reader.engine.reflowable.ReaderSurfacePalette
import krazy.books.reader.model.LibraryBgMode
import krazy.books.reader.model.LibrarySettings
import krazy.books.reader.model.ToolbarAppearanceMode
import krazy.books.reader.model.ToolbarSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val KrazyLightColorScheme = lightColorScheme(
    primary = KrazyBluePrimary,
    onPrimary = Color.White,
    primaryContainer = KrazyWhiteSurface,
    onPrimaryContainer = KrazyBluePrimary,
    secondary = KrazyBlackAccent,
    onSecondary = Color.White,
    secondaryContainer = KrazyElevatedSurface,
    onSecondaryContainer = KrazyBlackAccent,
    tertiary = KrazyBlueSecondary,
    onTertiary = Color.White,
    background = KrazyWhiteSurface,
    onBackground = KrazyBluePrimary,
    surface = KrazyWhiteSurface,
    onSurface = KrazyBluePrimary,
    surfaceVariant = KrazyElevatedSurface,
    onSurfaceVariant = KrazyMutedInk,
    outline = KrazySubtleBorder,
    error = KrazySemanticError,
    onError = Color.White
)

private val KrazyDarkColorScheme = darkColorScheme(
    primary = KrazyLightBlueInk,
    onPrimary = KrazyDarkSurface,
    primaryContainer = KrazyDarkElevated,
    onPrimaryContainer = KrazyLightBlueInk,
    secondary = KrazyDarkAccent,
    onSecondary = KrazyDarkSurface,
    secondaryContainer = KrazyDarkElevated,
    onSecondaryContainer = KrazyDarkAccent,
    tertiary = KrazyLightBlueInk,
    onTertiary = KrazyDarkSurface,
    background = KrazyDarkSurface,
    onBackground = KrazyLightBlueInk,
    surface = KrazyDarkSurface,
    onSurface = KrazyLightBlueInk,
    surfaceVariant = KrazyDarkElevated,
    onSurfaceVariant = KrazyDarkMutedInk,
    outline = KrazyDarkBorder,
    error = KrazyDarkSemanticError,
    onError = KrazyDarkSurface
)

/**
 * Global Krazy Reader theme applied consistently across Books, Reader, Folders,
 * Books Web Sync, Companion, KMC, and Settings screens.
 * Default: Blue text (#0B57D0), Black accents (#000000), White surfaces (#FFFFFF).
 * Automatically enforces target contrast ratio (4.5..14) and Eye Comfort caps via HSL shift.
 */
@Composable
fun KrazyTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    toolbarSettings: ToolbarSettings? = null,
    librarySettings: LibrarySettings? = null,
    extractedPalette: ExtractedPaletteColors? = null,
    syncedViewerBgHex: Long? = null,
    syncedViewerPalette: ReaderSurfacePalette? = null,
    content: @Composable () -> Unit
) {
    val context = LocalContext.current
    val effectiveToolbar = toolbarSettings ?: ToolbarSettings()
    val effectiveLib = librarySettings ?: LibrarySettings()

    var autoPalette by remember { mutableStateOf<ExtractedPaletteColors?>(extractedPalette) }
    LaunchedEffect(
        extractedPalette,
        effectiveLib.bgMode,
        effectiveLib.bgImageUri,
        effectiveLib.selectedWallpaperPreset,
        effectiveToolbar.contrastRatio,
        effectiveToolbar.eyeComfortMode
    ) {
        if (extractedPalette != null) {
            autoPalette = extractedPalette
        } else if (effectiveLib.bgMode == LibraryBgMode.IMAGE_ADAPTIVE ||
            effectiveLib.bgMode == LibraryBgMode.IMAGE_DIRECT
        ) {
            autoPalette = withContext(Dispatchers.IO) {
                ContrastAndTexture.resolveAdaptivePalette(context, effectiveLib, effectiveToolbar)
            }
        } else {
            autoPalette = null
        }
    }

    val activePalette = extractedPalette ?: autoPalette
    val targetRatio = effectiveToolbar.contrastRatio
    val eyeComfort = effectiveToolbar.eyeComfortMode

    val baseScheme: ColorScheme = when {
        effectiveToolbar.appearanceMode == ToolbarAppearanceMode.CUSTOM_PALETTE -> {
            buildAdaptiveScheme(
                surface = Color(effectiveToolbar.customSurfaceHex),
                preferredText = Color(effectiveToolbar.customTextHex),
                preferredPrimary = Color(effectiveToolbar.customPrimaryHex),
                accent = Color(effectiveToolbar.customAccentHex),
                targetRatio = targetRatio,
                eyeComfort = eyeComfort
            )
        }
        effectiveToolbar.appearanceMode == ToolbarAppearanceMode.SYNC_VIEWER_BG && syncedViewerBgHex != null -> {
            val palette = syncedViewerPalette
            if (palette != null) {
                buildAdaptiveScheme(
                    surface = Color(palette.surfaceHex),
                    preferredText = Color(palette.textHex),
                    preferredPrimary = Color(palette.primaryHex),
                    accent = Color(palette.accentHex),
                    targetRatio = targetRatio,
                    eyeComfort = eyeComfort
                )
            } else {
                val surface = Color(syncedViewerBgHex)
                val neutral = if (surface.luminance() < 0.45f) Color(0xFFE8E8E8) else Color(0xFF1A1A1A)
                buildAdaptiveScheme(
                    surface = surface,
                    preferredText = neutral,
                    preferredPrimary = neutral,
                    accent = neutral,
                    targetRatio = targetRatio,
                    eyeComfort = eyeComfort
                )
            }
        }
        (effectiveLib.bgMode == LibraryBgMode.IMAGE_ADAPTIVE ||
            effectiveLib.bgMode == LibraryBgMode.IMAGE_DIRECT) && activePalette != null -> {
            buildAdaptiveScheme(
                surface = Color(activePalette.surfaceHex),
                preferredText = Color(activePalette.textHex),
                preferredPrimary = Color(activePalette.primaryHex),
                accent = Color(activePalette.accentHex),
                targetRatio = targetRatio,
                eyeComfort = eyeComfort
            )
        }
        effectiveLib.bgMode == LibraryBgMode.CUSTOM_COLOR -> {
            val surface = Color(effectiveLib.bgColorHex)
            buildAdaptiveScheme(
                surface = surface,
                preferredText = if (surface.luminance() < 0.45f) KrazyLightBlueInk else KrazyBluePrimary,
                preferredPrimary = if (surface.luminance() < 0.45f) KrazyLightBlueInk else KrazyBluePrimary,
                accent = if (surface.luminance() < 0.45f) KrazyDarkAccent else KrazyBlackAccent,
                targetRatio = targetRatio,
                eyeComfort = eyeComfort
            )
        }
        else -> {
            val base = if (darkTheme) KrazyDarkColorScheme else KrazyLightColorScheme
            buildAdaptiveScheme(
                surface = base.surface,
                preferredText = base.onSurface,
                preferredPrimary = base.primary,
                accent = base.secondary,
                targetRatio = targetRatio,
                eyeComfort = eyeComfort
            )
        }
    }

    MaterialTheme(
        colorScheme = baseScheme,
        typography = KrazyTypography,
        content = content
    )
}

private fun buildAdaptiveScheme(
    surface: Color,
    preferredText: Color,
    preferredPrimary: Color,
    accent: Color,
    targetRatio: Float,
    eyeComfort: Boolean
): ColorScheme {
    val effectiveSurface = if (eyeComfort) ContrastAndTexture.softenSurfaceForEyeComfort(surface) else surface
    val isDark = effectiveSurface.luminance() < 0.45f
    val safeText = ContrastAndTexture.enforceContrastHsl(preferredText, effectiveSurface, targetRatio, eyeComfort)
    val safePrimary = ContrastAndTexture.enforceContrastHsl(preferredPrimary, effectiveSurface, targetRatio, eyeComfort)
    val safeMuted = ContrastAndTexture.enforceContrastHsl(
        if (isDark) KrazyDarkMutedInk else KrazyMutedInk,
        effectiveSurface,
        targetRatio = 4.5f,
        eyeComfort = eyeComfort
    )
    val onPrimary = ContrastAndTexture.enforceContrastHsl(
        if (safePrimary.luminance() < 0.45f) Color.White else Color.Black,
        safePrimary,
        targetRatio = 4.5f,
        eyeComfort = eyeComfort
    )
    val safeAccent = ContrastAndTexture.enforceContrastHsl(accent, effectiveSurface, 4.5f, eyeComfort)
    val elevatedSurface = if (isDark) {
        Color(
            red = (effectiveSurface.red + 0.05f).coerceAtMost(1f),
            green = (effectiveSurface.green + 0.06f).coerceAtMost(1f),
            blue = (effectiveSurface.blue + 0.08f).coerceAtMost(1f),
            alpha = 1f
        )
    } else {
        Color(
            red = (effectiveSurface.red * 0.96f).coerceIn(0f, 1f),
            green = (effectiveSurface.green * 0.97f).coerceIn(0f, 1f),
            blue = (effectiveSurface.blue * 0.99f).coerceIn(0f, 1f),
            alpha = 1f
        )
    }
    return if (isDark) {
        KrazyDarkColorScheme.copy(
            primary = safePrimary,
            onPrimary = onPrimary,
            primaryContainer = elevatedSurface,
            onPrimaryContainer = safePrimary,
            secondary = safeAccent,
            onSecondary = ContrastAndTexture.accessibleTextColor(safeAccent),
            secondaryContainer = elevatedSurface,
            onSecondaryContainer = safeText,
            background = effectiveSurface,
            surface = effectiveSurface,
            surfaceVariant = elevatedSurface,
            onBackground = safeText,
            onSurface = safeText,
            onSurfaceVariant = safeMuted,
            outline = safeMuted.copy(alpha = 0.45f)
        )
    } else {
        KrazyLightColorScheme.copy(
            primary = safePrimary,
            onPrimary = onPrimary,
            primaryContainer = effectiveSurface,
            onPrimaryContainer = safePrimary,
            secondary = safeAccent,
            onSecondary = ContrastAndTexture.accessibleTextColor(safeAccent),
            secondaryContainer = elevatedSurface,
            onSecondaryContainer = safeText,
            background = effectiveSurface,
            surface = effectiveSurface,
            surfaceVariant = elevatedSurface,
            onBackground = safeText,
            onSurface = safeText,
            onSurfaceVariant = safeMuted,
            outline = safeMuted.copy(alpha = 0.45f)
        )
    }
}
