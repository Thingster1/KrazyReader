package com.example.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import com.example.model.ToolbarAppearanceMode
import com.example.model.ToolbarSettings

private val FolioLightColorScheme = lightColorScheme(
    primary = TealCloth,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFCCFBF1),
    onPrimaryContainer = Color(0xFF042F2E),
    secondary = AmberGold,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFFEF3C7),
    onSecondaryContainer = Color(0xFF451A03),
    tertiary = SlateInk,
    onTertiary = Color.White,
    background = WarmParchment,
    onBackground = LightTextPrimary,
    surface = WarmParchment,
    onSurface = LightTextPrimary,
    surfaceVariant = WarmPaper,
    onSurfaceVariant = MutedSlate,
    outline = SoftBorderLight
)

private val FolioDarkColorScheme = darkColorScheme(
    primary = AmberBright,
    onPrimary = SlateDeep,
    primaryContainer = Color(0xFF78350F),
    onPrimaryContainer = Color(0xFFFEF3C7),
    secondary = Color(0xFF5EEAD4),
    onSecondary = Color(0xFF042F2E),
    secondaryContainer = TealCloth,
    onSecondaryContainer = Color(0xFFCCFBF1),
    tertiary = Color(0xFF94A3B8),
    onTertiary = SlateDeep,
    background = SlateDeep,
    onBackground = DarkTextPrimary,
    surface = DarkSurfaceElevated,
    onSurface = DarkTextPrimary,
    surfaceVariant = Color(0xFF283548),
    onSurfaceVariant = Color(0xFF94A3B8),
    outline = SoftBorderDark
)

@Composable
fun FolioTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    toolbarSettings: ToolbarSettings? = null,
    syncedViewerBgHex: Long? = null,
    content: @Composable () -> Unit
) {
    val context = LocalContext.current
    val baseScheme: ColorScheme = when (toolbarSettings?.appearanceMode) {
        ToolbarAppearanceMode.CUSTOM_PALETTE -> {
            val primary = Color(toolbarSettings.customPrimaryHex)
            val surface = Color(toolbarSettings.customSurfaceHex)
            val isDarkSurface = surface.luminance() < 0.45f
            val onSurface = if (isDarkSurface) DarkTextPrimary else LightTextPrimary
            val onPrimary = if (primary.luminance() < 0.45f) Color.White else SlateDeep
            if (isDarkSurface) {
                FolioDarkColorScheme.copy(
                    primary = primary,
                    onPrimary = onPrimary,
                    background = surface,
                    surface = surface,
                    onBackground = onSurface,
                    onSurface = onSurface
                )
            } else {
                FolioLightColorScheme.copy(
                    primary = primary,
                    onPrimary = onPrimary,
                    background = surface,
                    surface = surface,
                    onBackground = onSurface,
                    onSurface = onSurface
                )
            }
        }
        ToolbarAppearanceMode.SYNC_VIEWER_BG -> {
            val bgColor = syncedViewerBgHex?.let { Color(it) }
                ?: if (darkTheme) SlateDeep else WarmParchment
            val isDark = bgColor.luminance() < 0.45f
            val onBg = if (isDark) DarkTextPrimary else LightTextPrimary
            if (isDark) {
                FolioDarkColorScheme.copy(
                    background = bgColor,
                    surface = bgColor,
                    onBackground = onBg,
                    onSurface = onBg
                )
            } else {
                FolioLightColorScheme.copy(
                    background = bgColor,
                    surface = bgColor,
                    onBackground = onBg,
                    onSurface = onBg
                )
            }
        }
        ToolbarAppearanceMode.DEVICE, null -> {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
            } else {
                if (darkTheme) FolioDarkColorScheme else FolioLightColorScheme
            }
        }
    }

    MaterialTheme(
        colorScheme = baseScheme,
        typography = FolioTypography,
        content = content
    )
}
