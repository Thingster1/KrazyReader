package krazy.books.reader.ui.reader

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.AutoStories
import androidx.compose.material.icons.filled.BatteryFull
import androidx.compose.material.icons.filled.Book
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.InvertColors
import androidx.compose.material.icons.filled.LibraryBooks
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import krazy.books.reader.engine.reflowable.MeasuredTocEntry
import krazy.books.reader.model.BookFormat
import krazy.books.reader.model.BookMetadata
import krazy.books.reader.model.ComicColorMode
import krazy.books.reader.model.PageDirection
import krazy.books.reader.model.QuickStat
import krazy.books.reader.model.TocEntry
import krazy.books.reader.model.TocViewMode
import krazy.books.reader.model.ToolbarSettings
import krazy.books.reader.model.ViewerCategory
import krazy.books.reader.services.audio.AudioPlayerController
import krazy.books.reader.ui.components.CoverImage
import krazy.books.reader.ui.components.KrazyTooltipIconButton
import krazy.books.reader.ui.components.MetadataLinkText
import krazy.books.reader.ui.components.MetadataShelfField
import krazy.books.reader.ui.components.ShelfLinkQuery
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Top Toolbar (Metadata View):
 * Two parallel layers beside a large 2:3 FIT_XY cover image:
 *  1) Title & clickable Author link
 *  2) Row of quick stats (without format redundancy) + live device time and battery
 */
@Composable
fun ReaderTopToolbar(
    uriString: String,
    cacheKey: String,
    metadata: BookMetadata,
    quickStats: List<QuickStat>,
    onBack: () -> Unit,
    onOpenShelf: (ShelfLinkQuery) -> Unit,
    modifier: Modifier = Modifier,
    coverPath: String = ""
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
        color = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
    ) {
        Row(
            modifier = Modifier
                .statusBarsPadding()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            KrazyTooltipIconButton(
                tooltip = "Back to previous screen",
                onClick = onBack,
                modifier = Modifier.testTag("reader_back_button")
            ) {
                Icon(
                    Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "Back",
                    tint = MaterialTheme.colorScheme.onSurface
                )
            }

            // Large 2:3 FIT_XY cover image
            CoverImage(
                uriString = uriString,
                format = metadata.format,
                cacheKey = cacheKey,
                coverPath = coverPath,
                contentDescription = metadata.title,
                modifier = Modifier.width(56.dp)
            )
            Spacer(Modifier.width(12.dp))

            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = metadata.title,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                MetadataLinkText(
                    label = "",
                    field = MetadataShelfField.AUTHOR,
                    value = metadata.author,
                    onOpenShelf = onOpenShelf
                )
                if (metadata.series.isNotBlank()) {
                    MetadataLinkText(
                        label = "Series",
                        field = MetadataShelfField.SERIES,
                        value = metadata.series,
                        onOpenShelf = onOpenShelf
                    )
                }

                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    quickStats.take(5).forEach { stat ->
                        Column {
                            Text(
                                stat.value,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurface,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                stat.label,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    Spacer(Modifier.weight(1f))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            timeText,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Spacer(Modifier.width(4.dp))
                        Icon(
                            Icons.Default.BatteryFull,
                            contentDescription = "Battery",
                            tint = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.size(14.dp)
                        )
                        Text(
                            "$batteryPct%",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            }
        }
    }
}

/**
 * Floating shortcuts sitting directly above the bottom toolbar ONLY while visible.
 * Outlined surface styling with zero solid pill fills.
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
            OutlinedButton(
                onClick = onToggleZoomLock,
                colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.primary),
                border = BorderStroke(
                    if (zoomLock) 2.dp else 1.dp,
                    if (zoomLock) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
                ),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                modifier = Modifier.testTag("shortcut_zoom_lock")
            ) {
                Icon(
                    if (zoomLock) Icons.Default.Lock else Icons.Default.LockOpen,
                    contentDescription = "Zoom Lock",
                    modifier = Modifier.size(18.dp)
                )
            }
        }
        OutlinedButton(
            onClick = onToggleDirection,
            colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.primary),
            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
            modifier = Modifier.testTag("shortcut_direction")
        ) {
            Icon(
                if (direction == PageDirection.HORIZONTAL) Icons.Default.SwapHoriz else Icons.Default.SwapVert,
                contentDescription = "Page Direction",
                modifier = Modifier.size(18.dp)
            )
        }
        if (category == ViewerCategory.COMIC) {
            OutlinedButton(
                onClick = onCycleComicColorMode,
                colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.primary),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
            ) {
                Icon(Icons.Default.Palette, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text(comicColorMode.name.replace("_", " "), style = MaterialTheme.typography.labelSmall)
            }
        }
        if (category == ViewerCategory.FXL) {
            OutlinedButton(
                onClick = onToggleNightInvert,
                colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.primary),
                border = BorderStroke(
                    if (nightInvert) 2.dp else 1.dp,
                    if (nightInvert) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
                ),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                modifier = Modifier.testTag("shortcut_night_invert")
            ) {
                Icon(Icons.Default.InvertColors, contentDescription = "Invert Raster in Night Mode", modifier = Modifier.size(18.dp))
            }
            if (format == BookFormat.PDF) {
                OutlinedButton(
                    onClick = onTogglePdfReflow,
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.primary),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                    modifier = Modifier.testTag("shortcut_pdf_reflow")
                ) {
                    Icon(Icons.Default.AutoStories, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Reflow", style = MaterialTheme.typography.labelSmall)
                }
            }
        }
    }
}

/**
 * Bottom Toolbar:
 * - Chapter-title readout above buttons (acts as TOC toggle and gains +8sp stepping down by 5% when TOC button hidden)
 * - Buttons: KMC, TTS, TOC, Books, Companion
 */
@Composable
fun ReaderBottomToolbar(
    chapterTitle: String,
    progressFraction: Float,
    toolbarSettings: ToolbarSettings,
    onToggleKmc: () -> Unit,
    onToggleTts: () -> Unit,
    onToggleToc: () -> Unit,
    onOpenLibrary: () -> Unit,
    onOpenCompanion: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier
) {
    val audioState by AudioPlayerController.state.collectAsState()
    val iconDp = toolbarSettings.iconSizeDp.dp
    val readoutSp = toolbarSettings.effectiveChapterReadoutSp().sp

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .testTag("reader_bottom_toolbar"),
        color = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
    ) {
        Column(
            modifier = Modifier
                .navigationBarsPadding()
                .padding(horizontal = 12.dp, vertical = 8.dp)
        ) {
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
                    color = MaterialTheme.colorScheme.onSurface,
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

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (toolbarSettings.showKmcButton) {
                    KrazyTooltipIconButton(
                        tooltip = "Open KMC Audio & Playlists",
                        onClick = onToggleKmc,
                        modifier = Modifier.testTag("btn_kmc")
                    ) {
                        Icon(
                            Icons.Default.MusicNote,
                            contentDescription = "KMC",
                            tint = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.size(iconDp)
                        )
                    }
                }
                if (toolbarSettings.showTtsButton) {
                    KrazyTooltipIconButton(
                        tooltip = if (audioState.isTtsActive) "Stop Read Aloud TTS" else "Read Aloud (TTS)",
                        onClick = onToggleTts,
                        modifier = Modifier.testTag("btn_tts")
                    ) {
                        Icon(
                            Icons.Default.RecordVoiceOver,
                            contentDescription = "Switch to TTS",
                            tint = if (audioState.isTtsActive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.size(iconDp)
                        )
                    }
                }
                if (toolbarSettings.showTocButton) {
                    KrazyTooltipIconButton(
                        tooltip = "Table of Contents",
                        onClick = onToggleToc,
                        modifier = Modifier.testTag("btn_toc")
                    ) {
                        Icon(
                            Icons.AutoMirrored.Filled.List,
                            contentDescription = "TOC",
                            tint = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.size(iconDp)
                        )
                    }
                }
                if (toolbarSettings.showLibraryButton) {
                    KrazyTooltipIconButton(
                        tooltip = "Return to Books",
                        onClick = onOpenLibrary,
                        modifier = Modifier.testTag("btn_library")
                    ) {
                        Icon(
                            Icons.Default.LibraryBooks,
                            contentDescription = "Books",
                            tint = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.size(iconDp)
                        )
                    }
                }
                if (toolbarSettings.showCompanionButton) {
                    KrazyTooltipIconButton(
                        tooltip = "Companion Notes & Dictionary",
                        onClick = onOpenCompanion,
                        modifier = Modifier.testTag("btn_companion")
                    ) {
                        Icon(
                            Icons.Default.Book,
                            contentDescription = "Companion",
                            tint = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.size(iconDp)
                        )
                    }
                }
                if (toolbarSettings.showSettingsButton) {
                    KrazyTooltipIconButton(
                        tooltip = "Reader & Page Appearance Settings",
                        onClick = onOpenSettings,
                        modifier = Modifier.testTag("reader_settings_button")
                    ) {
                        Icon(
                            Icons.Default.Settings,
                            contentDescription = "Settings",
                            tint = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.size(iconDp)
                        )
                    }
                }
            }
        }
    }
}

private data class TocNode(
    val entry: TocEntry,
    val depth: Int,
    val children: List<TocNode>
)

private data class VisibleTocEntry(
    val node: TocNode,
    val depth: Int,
    val hasChildren: Boolean
)

private fun buildTocTree(entries: List<TocEntry>): List<TocNode> {
    if (entries.isEmpty()) return emptyList()
    class MutableTocNode(val entry: TocEntry) {
        val children = mutableListOf<MutableTocNode>()
    }
    val roots = mutableListOf<MutableTocNode>()
    val stack = mutableListOf<Pair<Int, MutableTocNode>>()
    for (entry in entries) {
        val level = entry.level.coerceAtLeast(0)
        val node = MutableTocNode(entry)
        while (stack.isNotEmpty() && stack.last().first >= level) stack.removeAt(stack.lastIndex)
        if (stack.isEmpty()) roots.add(node) else stack.last().second.children.add(node)
        stack.add(level to node)
    }
    fun freeze(node: MutableTocNode, depth: Int): TocNode = TocNode(
        entry = node.entry,
        depth = depth,
        children = node.children.map { freeze(it, depth + 1) }
    )
    return roots.map { freeze(it, 0) }
}

private fun ancestorsOfTocEntry(nodes: List<TocNode>, targetId: String?): Set<String> {
    if (targetId.isNullOrBlank()) return emptySet()
    val ancestors = HashSet<String>()
    fun visit(node: TocNode, path: List<String>): Boolean {
        if (node.entry.id == targetId) {
            ancestors.addAll(path)
            return true
        }
        val nextPath = path + node.entry.id
        for (child in node.children) {
            if (visit(child, nextPath)) return true
        }
        return false
    }
    for (node in nodes) {
        if (visit(node, emptyList())) break
    }
    return ancestors
}

private fun visibleTocEntries(nodes: List<TocNode>, expandedIds: Set<String>): List<VisibleTocEntry> {
    val out = mutableListOf<VisibleTocEntry>()
    fun visit(node: TocNode, depth: Int) {
        out.add(VisibleTocEntry(node, depth, node.children.isNotEmpty()))
        if (node.children.isNotEmpty() && node.entry.id in expandedIds) {
            node.children.forEach { visit(it, depth + 1) }
        }
    }
    nodes.forEach { visit(it, 0) }
    return out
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
    onDismiss: () -> Unit,
    measuredTocEntries: List<MeasuredTocEntry> = emptyList()
) {
    val treeNodes = remember(tocEntries) { buildTocTree(tocEntries) }
    val currentEntryId = remember(tocEntries, currentChapterIndex, currentPageIndex, isComic) {
        tocEntries.firstOrNull { entry ->
            if (isComic) entry.locator.pageIndex == currentPageIndex
            else entry.locator.chapterIndex == currentChapterIndex
        }?.id
    }
    var expandedIds by remember(tocEntries, currentEntryId) {
        mutableStateOf(ancestorsOfTocEntry(treeNodes, currentEntryId))
    }
    val visibleItems = remember(treeNodes, expandedIds) {
        visibleTocEntries(treeNodes, expandedIds)
    }
    val measuredById = remember(measuredTocEntries) {
        measuredTocEntries.associateBy { it.entry.id }
    }
    fun startPageFor(entry: TocEntry): Int {
        measuredById[entry.id]?.let { return it.startPage }
        measuredTocEntries.firstOrNull { it.chapterIndex == entry.locator.chapterIndex }
            ?.let { return it.startPage }
        return (entry.locator.pageIndex + 1).coerceAtLeast(1)
    }
    fun isCurrentEntry(entry: TocEntry): Boolean = if (isComic) {
        entry.locator.pageIndex == currentPageIndex
    } else {
        entry.locator.chapterIndex == currentChapterIndex
    }

    val listState = rememberLazyListState()
    val gridState = rememberLazyGridState()
    LaunchedEffect(currentEntryId, toolbarSettings.tocViewMode, tocEntries) {
        val targetIndex = visibleItems.indexOfFirst { it.node.entry.id == currentEntryId }
        if (targetIndex >= 0) {
            if (toolbarSettings.tocViewMode == TocViewMode.LIST) {
                listState.scrollToItem(targetIndex)
            } else {
                gridState.scrollToItem(targetIndex)
            }
        }
    }

    Surface(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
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
                    state = listState,
                    contentPadding = PaddingValues(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    itemsIndexed(visibleItems, key = { _, item -> item.node.entry.id }) { _, item ->
                        val entry = item.node.entry
                        val isCurrent = isCurrentEntry(entry)
                        val expanded = entry.id in expandedIds
                        val containerColor = if (isCurrent) {
                            MaterialTheme.colorScheme.primaryContainer
                        } else {
                            MaterialTheme.colorScheme.surface
                        }
                        val contentColor = if (isCurrent) {
                            MaterialTheme.colorScheme.onPrimaryContainer
                        } else {
                            MaterialTheme.colorScheme.onSurface
                        }
                        Surface(
                            color = containerColor,
                            contentColor = contentColor,
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(
                                if (isCurrent) 2.dp else 1.dp,
                                if (isCurrent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(toolbarSettings.tocListItemSizeDp.dp)
                                .clickable { onSelectEntry(entry); onDismiss() }
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(horizontal = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                if (item.hasChildren) {
                                    IconButton(
                                        onClick = {
                                            expandedIds = if (expanded) {
                                                expandedIds - entry.id
                                            } else {
                                                expandedIds + entry.id
                                            }
                                        },
                                        modifier = Modifier.size(34.dp)
                                    ) {
                                        Icon(
                                            if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                            contentDescription = if (expanded) "Collapse section" else "Expand section",
                                            modifier = Modifier.size(20.dp)
                                        )
                                    }
                                } else {
                                    Spacer(Modifier.size(34.dp))
                                }
                                Column(
                                    modifier = Modifier
                                        .weight(1f)
                                        .padding(start = (item.depth * 8).dp),
                                    verticalArrangement = Arrangement.Center
                                ) {
                                    Text(
                                        text = entry.title,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Normal,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = "page ${startPageFor(entry)}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = contentColor.copy(alpha = 0.78f)
                                    )
                                }
                            }
                        }
                    }
                }
            } else {
                val cellSize = toolbarSettings.tocGridItemSizeDp.dp
                LazyVerticalGrid(
                    state = gridState,
                    columns = GridCells.Adaptive(cellSize),
                    contentPadding = PaddingValues(12.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    itemsIndexed(visibleItems, key = { _, item -> item.node.entry.id }) { _, item ->
                        val entry = item.node.entry
                        val isCurrent = isCurrentEntry(entry)
                        val expanded = entry.id in expandedIds
                        val containerColor = if (isCurrent) {
                            MaterialTheme.colorScheme.primaryContainer
                        } else {
                            MaterialTheme.colorScheme.surface
                        }
                        val contentColor = if (isCurrent) {
                            MaterialTheme.colorScheme.onPrimaryContainer
                        } else {
                            MaterialTheme.colorScheme.onSurface
                        }
                        Surface(
                            color = containerColor,
                            contentColor = contentColor,
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(
                                if (isCurrent) 2.dp else 1.dp,
                                if (isCurrent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
                            ),
                            modifier = Modifier
                                .height(cellSize)
                                .clickable { onSelectEntry(entry); onDismiss() }
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                if (item.hasChildren) {
                                    IconButton(
                                        onClick = {
                                            expandedIds = if (expanded) {
                                                expandedIds - entry.id
                                            } else {
                                                expandedIds + entry.id
                                            }
                                        },
                                        modifier = Modifier.size(30.dp)
                                    ) {
                                        Icon(
                                            if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                            contentDescription = if (expanded) "Collapse section" else "Expand section",
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                } else {
                                    Spacer(Modifier.size(30.dp))
                                }
                                Column(
                                    modifier = Modifier
                                        .weight(1f)
                                        .padding(start = (item.depth * 4).dp),
                                    verticalArrangement = Arrangement.Center
                                ) {
                                    Text(
                                        text = entry.title,
                                        style = MaterialTheme.typography.bodySmall,
                                        fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Normal,
                                        maxLines = 3,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Spacer(Modifier.height(4.dp))
                                    Text(
                                        text = "page ${startPageFor(entry)}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = contentColor.copy(alpha = 0.78f),
                                        maxLines = 1,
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
}

private fun readBatteryPercent(context: Context): Int {
    val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return 100
    val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
    val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
    return if (level >= 0 && scale > 0) ((level * 100f) / scale).toInt() else 100
}
