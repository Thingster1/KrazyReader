package krazy.books.reader.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import krazy.books.reader.engine.reflowable.ContrastAndTexture
import krazy.books.reader.model.ReaderThemeSettings
import krazy.books.reader.model.ToolbarAppearanceMode
import java.util.Locale

@Composable
fun ThemeScopeSelector(
    selected: ApplyScope,
    onSelect: (ApplyScope) -> Unit,
    modifier: Modifier = Modifier
) {
    ApplyScopeSelector(
        title = "Theme",
        selected = selected,
        onSelect = onSelect,
        modifier = modifier
    )
}

@Composable
fun ThemePaletteControls(
    theme: ReaderThemeSettings,
    onUpdateTheme: ((ReaderThemeSettings) -> ReaderThemeSettings) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        val maxContrast = if (theme.eyeComfortMode) 11.0f else 14.0f
        Text(
            "Target Contrast: ${String.format(Locale.US, "%.1f", theme.contrastRatio.coerceIn(4.5f, maxContrast))}:1",
            style = MaterialTheme.typography.bodyMedium
        )
        Slider(
            value = theme.contrastRatio.coerceIn(4.5f, maxContrast),
            onValueChange = { v -> onUpdateTheme { it.copy(contrastRatio = v) } },
            valueRange = 4.5f..14.0f,
            modifier = Modifier.testTag("page_contrast_slider")
        )
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Text(
                "Eye Comfort Mode (Soften #FFF/#000 & Cap ~11:1)",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f)
            )
            Switch(
                checked = theme.eyeComfortMode,
                onCheckedChange = { v -> onUpdateTheme { it.copy(eyeComfortMode = v) } },
                modifier = Modifier.testTag("eye_comfort_switch")
            )
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            listOf(
                ToolbarAppearanceMode.DEVICE to "Default",
                ToolbarAppearanceMode.CUSTOM_PALETTE to "Custom Palette",
                ToolbarAppearanceMode.SYNC_VIEWER_BG to "Sync Viewer BG"
            ).forEach { (mode, lbl) ->
                KrazyOutlinedChip(
                    label = lbl,
                    selected = theme.appearanceMode == mode,
                    onClick = { onUpdateTheme { it.copy(appearanceMode = mode) } }
                )
            }
        }

        if (theme.appearanceMode == ToolbarAppearanceMode.CUSTOM_PALETTE) {
            val rawSurface = Color(theme.customSurfaceHex)
            val surfaceColor = if (theme.eyeComfortMode) {
                ContrastAndTexture.softenSurfaceForEyeComfort(rawSurface)
            } else rawSurface
            val safeTextColor = ContrastAndTexture.enforceContrastHsl(
                Color(theme.customTextHex),
                surfaceColor,
                theme.contrastRatio,
                theme.eyeComfortMode
            )
            val ratioLabel = ContrastAndTexture.formatContrastRatio(safeTextColor, surfaceColor)

            Surface(
                shape = RoundedCornerShape(10.dp),
                color = surfaceColor,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("theme_contrast_badge")
            ) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        "Live Ink Sample",
                        color = safeTextColor,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        "Contrast $ratioLabel",
                        color = safeTextColor,
                        style = MaterialTheme.typography.labelMedium
                    )
                }
            }

            Text("Surface", style = MaterialTheme.typography.labelMedium)
            val surfaceSwatches = listOf(0xFFFFFFFFL, 0xFFF8FAFL, 0xFFEFF6FFL, 0xFF0F172AL, 0xFF0B0F17L)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                surfaceSwatches.forEach { hex ->
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .background(Color(hex))
                            .border(1.dp, MaterialTheme.colorScheme.outline, CircleShape)
                            .clickable { onUpdateTheme { it.copy(customSurfaceHex = hex) } }
                    )
                }
            }

            Text("Ink & Primary", style = MaterialTheme.typography.labelMedium)
            val textSwatches = listOf(0xFF0B57D0L, 0xFF1E3A8AL, 0xFF111827L, 0xFF0F766EL, 0xFF90CAF9L, 0xFFFFFFFFL)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                textSwatches.forEach { hex ->
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .background(Color(hex))
                            .border(1.dp, MaterialTheme.colorScheme.outline, CircleShape)
                            .clickable {
                                onUpdateTheme { it.copy(customTextHex = hex, customPrimaryHex = hex) }
                            }
                    )
                }
            }

            Text("Accent", style = MaterialTheme.typography.labelMedium)
            val accentSwatches = listOf(0xFF000000L, 0xFF0B57D0L, 0xFF1E293BL, 0xFF0F766EL, 0xFF475569L)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                accentSwatches.forEach { hex ->
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .background(Color(hex))
                            .border(1.dp, MaterialTheme.colorScheme.outline, CircleShape)
                            .clickable { onUpdateTheme { it.copy(customAccentHex = hex) } }
                    )
                }
            }
        }
    }
}
