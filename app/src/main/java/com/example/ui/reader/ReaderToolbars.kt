package com.example.ui.reader

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.AutoStories
import androidx.compose.material.icons.filled.BatteryFull
import androidx.compose.material.icons.filled.Book
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.InvertColors
import androidx.compose.material.icons.filled.LibraryBooks
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.model.BookFormat
import com.example.model.BookMetadata
import com.example.model.ComicColorMode
import com.example.model.PageDirection
import com.example.model.QuickStat
import com.example.model.TocEntry
import com.example.model.TocViewMode
import com.example.model.ToolbarSettings
import com.example.model.ViewerCategory
import com.example.services.audio.AudioPlayerController
import com.example.ui.components.CoverImage
import com.example.ui.components.MetadataLinkText
import com.example.ui.components.MetadataShelfField
import com.example.ui.components.ShelfLinkQuery
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Top Toolbar (Metadata View):
 * Two parallel layers beside a large 2:3 FIT_XY cover image:
 *  1) Title & clickable Author link
 *  2) Row of the 6 most important quick stats + live device time and battery
 */
@Composable
fun ReaderTopToolbar(
    uriString: String,
    cacheKey: String,
    metadata: BookMetadata,
    quickStats: List<QuickStat>,
    onBack: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenShelf: (ShelfLinkQuery) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var timeText by remember { mutableStateOf("") }
    var batteryPct by remember { mutableIntStateOf(100) }

    LaunchedEffect(Unit) {
        val fmt = SimpleDateFormat("HH:mm", Locale.getDefault())
        while (true) {
            timeText = fmt.format(Date())
            batteryPct = readBatteryPercent(context)
            delay(15_000)
        }
    }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .testTag("reader_top_toolbar"),
        tonalElevation = 8.dp,
        shadowElevation = 6.dp,
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.96f)
    ) {
        Row(
            modifier = Modifier
                .statusBarsPadding()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack, modifier = Modifier.testTag("reader_back_button")) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
            }

            // Large 2:3 FIT_XY cover image
            CoverImage(
                uriString = uriString,
                format = metadata.format,
                cacheKey = cacheKey,
                contentDescription = metadata.title,
                modifier = Modifier.width(56.dp)
            )
            Spacer(Modifier.width(12.dp))

            // Two parallel layers beside the cover
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                // Layer 1: Title and clickable Author link
                Text(
                    text = metadata.title,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                MetadataLinkText(
                    label = "",
                    field = MetadataShelfField.AUTHOR,
                    value = metadata.author,
                    onOpenShelf = onOpenShelf
                )

                // Layer 2: 6 most important quick stats + device time & battery
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    quickStats.take(6).forEach { stat ->
                        Column {
                            Text(stat.value, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                            Text(stat.label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    Spacer(Modifier.weight(1f))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(timeText, style = MaterialTheme.typography.labelMedium)
                        Spacer(Modifier.width(4.dp))
                        Icon(Icons.Default.BatteryFull, contentDescription = "Battery", modifier = Modifier.size(14.dp))
                        Text("$batteryPct%", style = MaterialTheme.typography.labelSmall)
                    }
                }
            }

            IconButton(onClick = onOpenSettings, modifier = Modifier.testTag("reader_settings_button")) {
                Icon(Icons.Default.Settings, contentDescription = "Settings")
            }
        }
    }
}

/**
 * Floating shortcuts sitting directly above the bottom toolbar ONLY while visible:
 * - Zoom Lock (Comic & FXL, per-viewer status)
 * - Vertical / Horizontal direction toggle
 * - PDF Reflow toggle (PDF)
 * - Comic Color Mode cycle (Color / B&W / 80% Theme Tint)
 * - Night Invert toggle (all MuPDF/FXL formats)
 */
@Composable
fun ReaderFloatingShortcuts(
    category: ViewerCategory,
    format: BookFormat,
    zoomLock: Boolean,
    direction: PageDirection,
    nightInvert: Boolean,
    comicColorMode: ComicColorMode,
    onToggleZoomLock: () -> Unit,
    onToggleDirection: () -> Unit,
    onTogglePdfReflow: () -> Unit,
    onToggleNightInvert: () -> Unit,
    onCycleComicColorMode: () -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .padding(horizontal = 14.dp, vertical = 8.dp)
            .testTag("reader_floating_shortcuts"),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (category == ViewerCategory.COMIC || category == ViewerCategory.FXL) {
            SmallFloatingActionButton(
                onClick = onToggleZoomLock,
                containerColor = if (zoomLock) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
                modifier = Modifier.testTag("shortcut_zoom_lock")
            ) {
                Icon(
                    if (zoomLock) Icons.Default.Lock else Icons.Default.LockOpen,
                    contentDescription = "Zoom Lock"
                )
            }
        }
        SmallFloatingActionButton(
            onClick = onToggleDirection,
            modifier = Modifier.testTag("shortcut_direction")
        ) {
            Icon(
                if (direction == PageDirection.HORIZONTAL) Icons.Default.SwapHoriz else Icons.Default.SwapVert,
                contentDescription = "Page Direction"
            )
        }
        if (category == ViewerCategory.COMIC) {
            AssistChip(
                onClick = onCycleComicColorMode,
                label = { Text(comicColorMode.name.replace("_", " ")) },
                leadingIcon = { Icon(Icons.Default.Palette, contentDescription = null, modifier = Modifier.size(16.dp)) }
            )
        }
        if (category == ViewerCategory.FXL) {
            SmallFloatingActionButton(
                onClick = onToggleNightInvert,
                containerColor = if (nightInvert) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
                modifier = Modifier.testTag("shortcut_night_invert")
            ) {
                Icon(Icons.Default.InvertColors, contentDescription = "Invert Raster in Night Mode")
            }
            if (format == BookFormat.PDF) {
                AssistChip(
                    onClick = onTogglePdfReflow,
                    label = { Text("Reflow") },
                    leadingIcon = { Icon(Icons.Default.AutoStories, contentDescription = null, modifier = Modifier.size(16.dp)) },
                    modifier = Modifier.testTag("shortcut_pdf_reflow")
                )
            }
        }
    }
}

/**
 * Bottom Toolbar:
 * - Chapter-title readout above buttons (acts as TOC toggle and gains +8sp stepping down by 5% when TOC button hidden)
 * - Buttons: KMC, switch to TTS, TOC toggle, Library toggle, Companion
 */
@Composable
fun ReaderBottomToolbar(
    chapterTitle: String,
    progressFraction: Float,
    toolbarSettings: ToolbarSettings,
    showKmcExpanded: Boolean,
    onToggleKmc: () -> Unit,
    onToggleTts: () -> Unit,
    onToggleToc: () -> Unit,
    onOpenLibrary: () -> Unit,
    onOpenCompanion: () -> Unit,
    modifier: Modifier = Modifier
) {
    val audioState by AudioPlayerController.state.collectAsState()
    val iconDp = toolbarSettings.iconSizeDp.dp
    val readoutSp = toolbarSettings.effectiveChapterReadoutSp().sp

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .testTag("reader_bottom_toolbar"),
        tonalElevation = 8.dp,
        shadowElevation = 6.dp,
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.96f)
    ) {
        Column(
            modifier = Modifier
                .navigationBarsPadding()
                .padding(horizontal = 12.dp, vertical = 8.dp)
        ) {
            // Expandable KMC (music/media controller component)
            AnimatedVisibility(visible = showKmcExpanded) {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 8.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Default.MusicNote, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text(
                            audioState.title,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        IconButton(onClick = { AudioPlayerController.togglePlayPause() }) {
                            Icon(
                                if (audioState.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                                contentDescription = "KMC Play/Pause"
                            )
                        }
                    }
                }
            }

            // Chapter-title readout (acts as TOC toggle too)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onToggleToc() }
                    .padding(horizontal = 6.dp, vertical = 4.dp)
                    .testTag("chapter_title_readout"),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = chapterTitle.ifBlank { "Reading" },
                    fontSize = readoutSp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "${(progressFraction * 100).toInt()}%",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary
                )
            }

            // Buttons row: KMC, TTS, TOC, Library, Companion
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (toolbarSettings.showKmcButton) {
                    IconButton(onClick = onToggleKmc, modifier = Modifier.testTag("btn_kmc")) {
                        Icon(Icons.Default.MusicNote, contentDescription = "KMC", modifier = Modifier.size(iconDp))
                    }
                }
                if (toolbarSettings.showTtsButton) {
                    IconButton(onClick = onToggleTts, modifier = Modifier.testTag("btn_tts")) {
                        Icon(
                            Icons.Default.RecordVoiceOver,
                            contentDescription = "Switch to TTS",
                            tint = if (audioState.isTtsActive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.size(iconDp)
                        )
                    }
                }
                if (toolbarSettings.showTocButton) {
                    IconButton(onClick = onToggleToc, modifier = Modifier.testTag("btn_toc")) {
                        Icon(Icons.AutoMirrored.Filled.List, contentDescription = "TOC", modifier = Modifier.size(iconDp))
                    }
                }
                if (toolbarSettings.showLibraryButton) {
                    IconButton(onClick = onOpenLibrary, modifier = Modifier.testTag("btn_library")) {
                        Icon(Icons.Default.LibraryBooks, contentDescription = "Library", modifier = Modifier.size(iconDp))
                    }
                }
                if (toolbarSettings.showCompanionButton) {
                    IconButton(onClick = onOpenCompanion, modifier = Modifier.testTag("btn_companion")) {
                        Icon(Icons.Default.Book, contentDescription = "Companion", modifier = Modifier.size(iconDp))
                    }
                }
            }
        }
    }
}

@Composable
fun TocOverlayPanel(
    tocEntries: List<TocEntry>,
    currentChapterIndex: Int,
    currentPageIndex: Int,
    isComic: Boolean,
    toolbarSettings: ToolbarSettings,
    onToggleViewMode: (TocViewMode) -> Unit,
    onSelectEntry: (TocEntry) -> Unit,
    onDismiss: () -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .testTag("toc_overlay"),
        color = MaterialTheme.colorScheme.background
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Table of Contents", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                IconButton(onClick = {
                    val next = if (toolbarSettings.tocViewMode == TocViewMode.LIST) TocViewMode.GRID else TocViewMode.LIST
                    onToggleViewMode(next)
                }) {
                    Icon(
                        if (toolbarSettings.tocViewMode == TocViewMode.LIST) Icons.Default.GridView else Icons.AutoMirrored.Filled.List,
                        contentDescription = "Toggle TOC List/Grid"
                    )
                }
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Default.Close, contentDescription = "Close TOC")
                }
            }

            if (toolbarSettings.tocViewMode == TocViewMode.LIST) {
                LazyColumn(
                    contentPadding = PaddingValues(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    itemsIndexed(tocEntries) { idx, entry ->
                        val isCurrent = if (isComic) entry.locator.pageIndex == currentPageIndex
                        else entry.locator.chapterIndex == currentChapterIndex || idx == currentChapterIndex
                        Card(
                            colors = CardDefaults.cardColors(
                                containerColor = if (isCurrent) MaterialTheme.colorScheme.primaryContainer
                                else MaterialTheme.colorScheme.surfaceVariant
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(toolbarSettings.tocListItemSizeDp.dp)
                                .clickable { onSelectEntry(entry); onDismiss() }
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(horizontal = 12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = if (isCurrent) "▶ ${entry.title}" else entry.title,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Normal,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier
                                        .padding(start = (entry.level * 12).dp)
                                        .weight(1f)
                                )
                                Text(
                                    "${entry.estimatedPages}p",
                                    style = MaterialTheme.typography.labelSmall
                                )
                            }
                        }
                    }
                }
            } else {
                val cellSize = toolbarSettings.tocGridItemSizeDp.dp
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(cellSize),
                    contentPadding = PaddingValues(12.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    itemsIndexed(tocEntries) { idx, entry ->
                        val isCurrent = if (isComic) entry.locator.pageIndex == currentPageIndex
                        else entry.locator.chapterIndex == currentChapterIndex || idx == currentChapterIndex
                        Card(
                            colors = CardDefaults.cardColors(
                                containerColor = if (isCurrent) MaterialTheme.colorScheme.primaryContainer
                                else MaterialTheme.colorScheme.surfaceVariant
                            ),
                            modifier = Modifier
                                .height(cellSize)
                                .clickable { onSelectEntry(entry); onDismiss() }
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(10.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    entry.title,
                                    style = MaterialTheme.typography.bodySmall,
                                    fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Normal,
                                    maxLines = 3,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun readBatteryPercent(context: Context): Int {
    val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return 100
    val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
    val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
    return if (level >= 0 && scale > 0) ((level * 100f) / scale).toInt() else 100
}
