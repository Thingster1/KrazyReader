package krazy.books.reader.ui.components

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AddPhotoAlternate
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import krazy.books.reader.engine.reflowable.ContrastAndTexture
import krazy.books.reader.engine.reflowable.WallpaperPreset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

enum class WallpaperApplyAction {
    PAGE_BACKGROUND,
    APP_THEME,
    BOTH,
    REMOVE
}

/**
 * Borderless underlined tab with a 2dp bottom indicator when selected and zero filled pill background.
 */
@Composable
fun KrazyUnderlinedTab(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    leadingIcon: (@Composable () -> Unit)? = null
) {
    val contentColor = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
    Column(
        modifier = modifier
            .minimumInteractiveComponentSize()
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            leadingIcon?.invoke()
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                color = contentColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Spacer(Modifier.height(4.dp))
        Box(
            modifier = Modifier
                .width(if (selected) 28.dp else 0.dp)
                .height(2.dp)
                .background(if (selected) MaterialTheme.colorScheme.primary else Color.Transparent)
        )
    }
}

/**
 * Zero-pill-fill outlined selector replacing filled pill chips across the entire app.
 */
@Composable
fun KrazyOutlinedChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    leadingIcon: (@Composable () -> Unit)? = null
) {
    val borderStroke = BorderStroke(
        width = if (selected) 2.dp else 1.dp,
        color = when {
            !enabled -> MaterialTheme.colorScheme.outline.copy(alpha = 0.45f)
            selected -> MaterialTheme.colorScheme.primary
            else -> MaterialTheme.colorScheme.outline
        }
    )
    val contentColor = when {
        !enabled -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
        selected -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.onSurface
    }
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = Color.Transparent,
        border = borderStroke,
        modifier = modifier
            .minimumInteractiveComponentSize()
            .clip(RoundedCornerShape(8.dp))
            .clickable(enabled = enabled, onClick = onClick)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            if (leadingIcon != null) {
                leadingIcon()
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                color = contentColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/**
 * Icon button displaying a concise descriptive hint popup on long press (only used on controls
 * without an existing long-press action).
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun KrazyTooltipIconButton(
    tooltip: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    content: @Composable () -> Unit
) {
    var showHint by remember { mutableStateOf(false) }
    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        Box(
            modifier = Modifier
                .minimumInteractiveComponentSize()
                .clip(RoundedCornerShape(10.dp))
                .combinedClickable(
                    enabled = enabled,
                    onClick = onClick,
                    onLongClick = { showHint = true }
                )
                .padding(8.dp),
            contentAlignment = Alignment.Center
        ) {
            content()
        }
        DropdownMenu(
            expanded = showHint,
            onDismissRequest = { showHint = false }
        ) {
            DropdownMenuItem(
                text = {
                    Text(
                        text = tooltip,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                },
                onClick = { showHint = false }
            )
        }
    }
}

/**
 * 2:3 wallpaper tile picker displaying the 7 cached built-in wallpapers (dusk default + 6 presets)
 * and any user-imported custom URIs, with corner hamburger menu (bottom-right or bottom-left).
 */
@Composable
fun WallpaperTileGridPicker(
    selectedPresetId: String,
    activeCustomUri: String,
    customWallpaperUris: List<String>,
    menuOnLeft: Boolean,
    onApplyPreset: (WallpaperPreset, WallpaperApplyAction) -> Unit,
    onApplyCustomUri: (String, WallpaperApplyAction) -> Unit,
    onImportWallpaper: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var presetFiles by remember { mutableStateOf<Map<WallpaperPreset, File>>(emptyMap()) }
    LaunchedEffect(Unit) {
        presetFiles = withContext(Dispatchers.IO) {
            ContrastAndTexture.ensurePresetWallpapers(context)
        }
    }

    val orderedPresets = remember {
        listOf(WallpaperPreset.DUSK) + WallpaperPreset.entries.filter { it != WallpaperPreset.DUSK }
    }

    LazyRow(
        modifier = modifier
            .fillMaxWidth()
            .testTag("wallpaper_tile_grid"),
        contentPadding = PaddingValues(horizontal = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        items(orderedPresets, key = { it.id }) { preset ->
            val isSelected = activeCustomUri.isBlank() &&
                selectedPresetId.equals(preset.id, ignoreCase = true)
            WallpaperPresetTile(
                preset = preset,
                cachedFile = presetFiles[preset],
                isSelected = isSelected,
                menuOnLeft = menuOnLeft,
                onSelectBoth = { onApplyPreset(preset, WallpaperApplyAction.BOTH) },
                onMenuAction = { action -> onApplyPreset(preset, action) }
            )
        }

        items(customWallpaperUris, key = { it }) { uriStr ->
            val isSelected = activeCustomUri == uriStr
            CustomWallpaperTile(
                uriString = uriStr,
                isSelected = isSelected,
                menuOnLeft = menuOnLeft,
                onSelectBoth = { onApplyCustomUri(uriStr, WallpaperApplyAction.BOTH) },
                onMenuAction = { action -> onApplyCustomUri(uriStr, action) }
            )
        }

        item(key = "add_custom_wallpaper") {
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = Color.Transparent,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                modifier = Modifier
                    .width(76.dp)
                    .aspectRatio(2f / 3f)
                    .clip(RoundedCornerShape(10.dp))
                    .clickable(onClick = onImportWallpaper)
                    .testTag("import_wallpaper_tile")
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(6.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Icon(
                        Icons.Default.AddPhotoAlternate,
                        contentDescription = "Import Custom Wallpaper",
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "Import",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }
        }
    }
}

@Composable
private fun WallpaperPresetTile(
    preset: WallpaperPreset,
    cachedFile: File?,
    isSelected: Boolean,
    menuOnLeft: Boolean,
    onSelectBoth: () -> Unit,
    onMenuAction: (WallpaperApplyAction) -> Unit
) {
    var menuExpanded by remember { mutableStateOf(false) }
    var tileBmp by remember(cachedFile?.absolutePath) { mutableStateOf<Bitmap?>(null) }

    LaunchedEffect(cachedFile?.absolutePath) {
        tileBmp = withContext(Dispatchers.IO) {
            val path = cachedFile?.takeIf { it.exists() }?.absolutePath
            if (path != null) {
                BitmapFactory.decodeFile(path)
            } else {
                ContrastAndTexture.renderPresetWallpaperBitmap(preset, width = 180, height = 270)
            }
        }
    }

    Surface(
        shape = RoundedCornerShape(10.dp),
        color = Color.Transparent,
        border = BorderStroke(
            if (isSelected) 2.5.dp else 1.dp,
            if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
        ),
        modifier = Modifier
            .width(76.dp)
            .aspectRatio(2f / 3f)
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onSelectBoth)
            .testTag("wallpaper_tile_${preset.id}")
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            val bmp = tileBmp
            if (bmp != null && !bmp.isRecycled) {
                Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = "${preset.label} wallpaper",
                    contentScale = ContentScale.FillBounds,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color(preset.midColor))
                )
            }

            if (isSelected) {
                Icon(
                    Icons.Default.Check,
                    contentDescription = "Active",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(4.dp)
                        .size(16.dp)
                )
            }

            Surface(
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.85f),
                shape = RoundedCornerShape(4.dp),
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(4.dp)
            ) {
                Text(
                    preset.label,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp)
                )
            }

            Box(
                modifier = Modifier
                    .align(if (menuOnLeft) Alignment.BottomStart else Alignment.BottomEnd)
                    .padding(2.dp)
            ) {
                IconButton(
                    onClick = { menuExpanded = true },
                    modifier = Modifier.size(30.dp)
                ) {
                    Icon(
                        Icons.Default.Menu,
                        contentDescription = "Wallpaper options for ${preset.label}",
                        tint = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.size(16.dp)
                    )
                }
                DropdownMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { menuExpanded = false }
                ) {
                    DropdownMenuItem(
                        text = { Text("Page background") },
                        onClick = { menuExpanded = false; onMenuAction(WallpaperApplyAction.PAGE_BACKGROUND) }
                    )
                    DropdownMenuItem(
                        text = { Text("App theme from this") },
                        onClick = { menuExpanded = false; onMenuAction(WallpaperApplyAction.APP_THEME) }
                    )
                    DropdownMenuItem(
                        text = { Text("Both") },
                        onClick = { menuExpanded = false; onMenuAction(WallpaperApplyAction.BOTH) }
                    )
                }
            }
        }
    }
}

@Composable
private fun CustomWallpaperTile(
    uriString: String,
    isSelected: Boolean,
    menuOnLeft: Boolean,
    onSelectBoth: () -> Unit,
    onMenuAction: (WallpaperApplyAction) -> Unit
) {
    var menuExpanded by remember { mutableStateOf(false) }

    Surface(
        shape = RoundedCornerShape(10.dp),
        color = Color.Transparent,
        border = BorderStroke(
            if (isSelected) 2.5.dp else 1.dp,
            if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
        ),
        modifier = Modifier
            .width(76.dp)
            .aspectRatio(2f / 3f)
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onSelectBoth)
            .testTag("wallpaper_tile_custom_${uriString.hashCode()}")
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            AsyncImage(
                model = Uri.parse(uriString),
                contentDescription = "Custom wallpaper",
                contentScale = ContentScale.FillBounds,
                modifier = Modifier.fillMaxSize()
            )
            if (isSelected) {
                Icon(
                    Icons.Default.Check,
                    contentDescription = "Active",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(4.dp)
                        .size(16.dp)
                )
            }
            Box(
                modifier = Modifier
                    .align(if (menuOnLeft) Alignment.BottomStart else Alignment.BottomEnd)
                    .padding(2.dp)
            ) {
                IconButton(
                    onClick = { menuExpanded = true },
                    modifier = Modifier.size(30.dp)
                ) {
                    Icon(
                        Icons.Default.Menu,
                        contentDescription = "Custom wallpaper options",
                        tint = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.size(16.dp)
                    )
                }
                DropdownMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { menuExpanded = false }
                ) {
                    DropdownMenuItem(
                        text = { Text("Page background") },
                        onClick = { menuExpanded = false; onMenuAction(WallpaperApplyAction.PAGE_BACKGROUND) }
                    )
                    DropdownMenuItem(
                        text = { Text("App theme from this") },
                        onClick = { menuExpanded = false; onMenuAction(WallpaperApplyAction.APP_THEME) }
                    )
                    DropdownMenuItem(
                        text = { Text("Both") },
                        onClick = { menuExpanded = false; onMenuAction(WallpaperApplyAction.BOTH) }
                    )
                    DropdownMenuItem(
                        text = { Text("Remove", color = MaterialTheme.colorScheme.error) },
                        onClick = { menuExpanded = false; onMenuAction(WallpaperApplyAction.REMOVE) }
                    )
                }
            }
        }
    }
}
