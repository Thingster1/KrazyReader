package krazy.books.reader.ui.library

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.FontDownload
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import krazy.books.reader.data.db.BookEntity
import krazy.books.reader.data.db.FormatCountTuple
import krazy.books.reader.data.db.ShelfEntity
import krazy.books.reader.data.db.WatchedFolderEntity
import krazy.books.reader.engine.reflowable.ContrastAndTexture
import krazy.books.reader.engine.reflowable.CustomFontDiscovery
import krazy.books.reader.engine.reflowable.WallpaperPreset
import krazy.books.reader.model.LibraryBgMode
import krazy.books.reader.model.LibrarySettings
import krazy.books.reader.model.LibraryToolbarAction
import krazy.books.reader.model.LibraryToolbarMode
import krazy.books.reader.model.RflSettings
import krazy.books.reader.model.ToolbarSettings
import krazy.books.reader.model.ReaderThemeSettings
import krazy.books.reader.ui.components.ApplyScope
import krazy.books.reader.ui.components.ApplyScopeSelector
import krazy.books.reader.ui.components.KrazyOutlinedChip
import krazy.books.reader.ui.components.ThemePaletteControls
import krazy.books.reader.ui.components.ThemeScopeSelector
import krazy.books.reader.ui.components.WallpaperTileGridPicker
import krazy.books.reader.ui.components.wrapDescriptionParagraphs
import java.io.File
import java.util.Locale

@Composable
fun MissingFilesLibraryPanel(
    missingBooks: List<BookEntity>,
    onRescanParent: () -> Unit,
    onScanAllDirectories: () -> Unit,
    onIgnoreUnlisted: () -> Unit,
    onDismiss: () -> Unit
) {
    InAppModalShell(title = "Missing Files (${missingBooks.size})", onDismiss = onDismiss) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(Icons.Default.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.error)
            Text(
                "Some previously indexed files could not be opened on storage:",
                style = MaterialTheme.typography.bodySmall
            )
        }
        Spacer(Modifier.height(8.dp))
        LazyColumn(modifier = Modifier.heightIn(max = 180.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            items(missingBooks, key = { it.id }) { b ->
                Text("• ${b.title} (${b.fileName})", style = MaterialTheme.typography.bodySmall)
            }
        }
        Spacer(Modifier.height(12.dp))
        Button(
            onClick = onRescanParent,
            modifier = Modifier.fillMaxWidth().testTag("missing_rescan_parent")
        ) { Text("Rescan from Parent Folder") }
        Spacer(Modifier.height(6.dp))
        OutlinedButton(
            onClick = onScanAllDirectories,
            modifier = Modifier.fillMaxWidth().testTag("missing_scan_all")
        ) { Text("Scan All Listed Directories") }
        Spacer(Modifier.height(6.dp))
        TextButton(
            onClick = onIgnoreUnlisted,
            modifier = Modifier.fillMaxWidth().testTag("missing_ignore")
        ) { Text("Ignore Files Not in Books") }
    }
}

/**
 * Unified Full-Screen Folder Watcher & Mounts view:
 * Manages Book Folders, KMC Media Folders, and Custom Fonts Folder.
 */
@Composable
fun FolderWatcherFullScreenView(
    watchedFolders: List<WatchedFolderEntity>,
    kmcFolders: List<String>,
    rflSettings: RflSettings,
    formatCounts: List<FormatCountTuple>,
    isScanning: Boolean,
    onAddBookFolder: () -> Unit,
    onRemoveBookFolder: (WatchedFolderEntity) -> Unit,
    onAddKmcFolder: () -> Unit,
    onRemoveKmcFolder: (String) -> Unit,
    onPickFontsFolder: () -> Unit,
    onClearFontsFolder: () -> Unit,
    onScanAll: () -> Unit,
    onDismiss: () -> Unit
) {
    BackHandler { onDismiss() }

    val discoveredFonts = remember(rflSettings.fontsFolderPath) {
        CustomFontDiscovery.discoverCustomFonts(rflSettings.fontsFolderPath)
    }

    Surface(
        modifier = Modifier
            .fillMaxSize()
            .testTag("folders_fullscreen_view"),
        color = MaterialTheme.colorScheme.background
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onDismiss, modifier = Modifier.testTag("folders_back_button")) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back to Books")
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        "Mounted Folders & Storage",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        "${watchedFolders.size} Book • ${kmcFolders.size} KMC • ${discoveredFonts.size} Custom Fonts",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            HorizontalDivider()

            Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                Text("Formats in Books (format: count)", style = MaterialTheme.typography.titleSmall)
                Spacer(Modifier.height(6.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .testTag("format_counts_row"),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (formatCounts.isEmpty()) {
                        Text("No books indexed yet", style = MaterialTheme.typography.bodySmall)
                    } else {
                        formatCounts.forEach { tuple ->
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = Color.Transparent,
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                            ) {
                                Text(
                                    "${tuple.format}: ${tuple.count}",
                                    style = MaterialTheme.typography.labelMedium,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                                )
                            }
                        }
                    }
                }
            }

            HorizontalDivider()

            LazyColumn(
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                // Book Folders Header
                item {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Text("Book Folders", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                        OutlinedButton(onClick = onAddBookFolder, modifier = Modifier.testTag("add_watch_folder_button")) {
                            Icon(Icons.Default.CreateNewFolder, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Mount Books")
                        }
                    }
                }

                if (watchedFolders.isEmpty()) {
                    item {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = Color.Transparent,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(14.dp)) {
                                Text("No Book Folders Mounted Yet", style = MaterialTheme.typography.titleSmall)
                                Text(
                                    "Mount a directory from device storage (0) or SD card to watch and index books automatically.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                } else {
                    items(watchedFolders, key = { it.uriString }) { folder ->
                        Surface(
                            color = Color.Transparent,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.Default.FolderOpen, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(folder.displayName, style = MaterialTheme.typography.titleSmall)
                                    Text(
                                        "${folder.bookCount} books • ${folder.uriString.removePrefix("file://")}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                IconButton(
                                    onClick = { onRemoveBookFolder(folder) },
                                    modifier = Modifier.testTag("folder_screen_remove_${folder.uriString.hashCode()}")
                                ) {
                                    Icon(
                                        Icons.Default.Delete,
                                        contentDescription = "Remove ${folder.displayName}",
                                        tint = MaterialTheme.colorScheme.error
                                    )
                                }
                            }
                        }
                    }
                }

                // KMC Media Folders Section
                item {
                    HorizontalDivider(modifier = Modifier.padding(vertical = 6.dp))
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Text("KMC Audio & M3U Folders", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                        OutlinedButton(onClick = onAddKmcFolder, modifier = Modifier.testTag("folders_mount_kmc_button")) {
                            Icon(Icons.Default.LibraryMusic, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Mount KMC")
                        }
                    }
                }

                if (kmcFolders.isEmpty()) {
                    item {
                        Text(
                            "No KMC media folders mounted. Mount a folder containing audiobooks, music, or .m3u/.m3u8 playlists.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                } else {
                    itemsIndexed(kmcFolders) { idx, path ->
                        val name = File(path.removePrefix("file://")).name.ifBlank { path }
                        Surface(
                            color = Color.Transparent,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.Default.LibraryMusic, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(name, style = MaterialTheme.typography.titleSmall)
                                    Text(
                                        path.removePrefix("file://"),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                IconButton(
                                    onClick = { onRemoveKmcFolder(path) },
                                    modifier = Modifier.testTag("folders_remove_kmc_$idx")
                                ) {
                                    Icon(Icons.Default.Delete, contentDescription = "Unmount KMC folder", tint = MaterialTheme.colorScheme.error)
                                }
                            }
                        }
                    }
                }

                // Custom Fonts Folder Section
                item {
                    HorizontalDivider(modifier = Modifier.padding(vertical = 6.dp))
                    Text("Custom Reflowable Fonts Folder", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(6.dp))
                    Surface(
                        color = Color.Transparent,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Default.FontDownload, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    if (rflSettings.fontsFolderPath.isBlank()) "Not Mounted" else rflSettings.fontsFolderPath,
                                    style = MaterialTheme.typography.bodyMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    "${discoveredFonts.size} custom font files discovered (.ttf/.otf/.woff2)",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            if (rflSettings.fontsFolderPath.isNotBlank()) {
                                IconButton(onClick = onClearFontsFolder) {
                                    Icon(Icons.Default.Delete, contentDescription = "Clear Fonts Folder", tint = MaterialTheme.colorScheme.error)
                                }
                            }
                            OutlinedButton(
                                onClick = onPickFontsFolder,
                                modifier = Modifier.testTag("folders_pick_fonts_button")
                            ) {
                                Text("Select")
                            }
                        }
                    }
                }
            }

            Surface(
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Button(
                        enabled = !isScanning && watchedFolders.isNotEmpty(),
                        onClick = onScanAll,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(if (isScanning) "Scanning Mounted Directories..." else "Rescan All Book Folders")
                    }
                }
            }
        }
    }
}

@Composable
fun LibraryThemePanel(
    settings: LibrarySettings,
    toolbarSettings: ToolbarSettings,
    readerTheme: ReaderThemeSettings,
    onUpdateTheme: (LibraryBgMode, Long?) -> Unit,
    onApplyWallpaperPreset: (WallpaperPreset, ApplyScope) -> Unit,
    onApplyCustomWallpaper: (String, ApplyScope) -> Unit,
    onRemoveCustomWallpaper: (String) -> Unit,
    onApplyTheme: (ReaderThemeSettings, ApplyScope) -> Unit,
    onWallpaperMenuLeftChange: (Boolean) -> Unit,
    onListCoverSizeChange: (Int) -> Unit,
    onGridColumnsChange: (Int) -> Unit,
    onToolbarModeChange: (LibraryToolbarMode) -> Unit,
    onMoveToolbarAction: (Int, Int) -> Unit,
    onPickBackgroundImage: () -> Unit,
    onDismiss: () -> Unit
) {
    val pctWidth = (settings.listCoverWidthFraction() * 100f).toInt()
    val effectiveOrder = settings.toolbarOrder.ifEmpty { LibraryToolbarAction.entries }
    var backgroundScope by remember { mutableStateOf(ApplyScope.LIBRARY) }
    var themeScope by remember { mutableStateOf(ApplyScope.LIBRARY) }

    InAppModalShell(title = "Books Appearance & Layout", onDismiss = onDismiss) {
        Column(
            modifier = Modifier
                .heightIn(max = 520.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            ApplyScopeSelector(
                title = "Background",
                selected = backgroundScope,
                onSelect = { backgroundScope = it }
            )
            WallpaperTileGridPicker(
                selectedPresetId = settings.selectedWallpaperPreset,
                activeCustomUri = settings.bgImageUri,
                customWallpaperUris = settings.customWallpaperUris,
                onApplyPreset = { preset -> onApplyWallpaperPreset(preset, backgroundScope) },
                onApplyCustomUri = { uri -> onApplyCustomWallpaper(uri, backgroundScope) },
                onRemoveCustomUri = onRemoveCustomWallpaper,
                onImportWallpaper = onPickBackgroundImage
            )

            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                listOf(
                    LibraryBgMode.THEME to "Blue/Black/White",
                    LibraryBgMode.CUSTOM_COLOR to "Color",
                    LibraryBgMode.IMAGE_ADAPTIVE to "Adaptive",
                    LibraryBgMode.IMAGE_DIRECT to "Direct"
                ).forEach { (m, lbl) ->
                    KrazyOutlinedChip(
                        label = lbl,
                        selected = settings.bgMode == m,
                        onClick = { onUpdateTheme(m, null) }
                    )
                }
            }

            // Blue/Black/White & Slate swatches (zero orange)
            val swatches = listOf(0xFFFFFFFFL, 0xFFF8FAFC, 0xFFEFF6FFL, 0xFF0F172AL, 0xFF0B0F17L)
            val currentSurface = Color(settings.bgColorHex)
            val safeInk = ContrastAndTexture.enforceContrastHsl(
                null,
                currentSurface,
                toolbarSettings.contrastRatio,
                toolbarSettings.eyeComfortMode
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                swatches.forEach { hex ->
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .background(Color(hex))
                            .border(1.dp, MaterialTheme.colorScheme.outline, CircleShape)
                            .clickable { onUpdateTheme(LibraryBgMode.CUSTOM_COLOR, hex) }
                    )
                }
                Spacer(Modifier.weight(1f))
                Text(
                    "Contrast ${ContrastAndTexture.formatContrastRatio(safeInk, currentSurface)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }

            HorizontalDivider()
            ThemeScopeSelector(
                selected = themeScope,
                onSelect = { themeScope = it }
            )
            val displayedTheme = when (themeScope) {
                ApplyScope.READER -> readerTheme
                ApplyScope.LIBRARY, ApplyScope.BOTH -> ReaderThemeSettings.fromLegacy(toolbarSettings)
            }
            ThemePaletteControls(
                theme = displayedTheme,
                onUpdateTheme = { transform -> onApplyTheme(transform(displayedTheme), themeScope) }
            )
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text("Wallpaper Menu on Left", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                Switch(checked = toolbarSettings.wallpaperMenuOnLeft, onCheckedChange = onWallpaperMenuLeftChange)
            }

            HorizontalDivider()

            // List Cover Size scroller (1..25 points -> 15%..40% screen width)
            Text(
                "List Cover Size: Point ${settings.listCoverSizePoint}/25 ($pctWidth% width)",
                style = MaterialTheme.typography.titleSmall
            )
            Slider(
                value = settings.listCoverSizePoint.toFloat(),
                onValueChange = { onListCoverSizeChange(it.toInt().coerceIn(1, 25)) },
                valueRange = 1f..25f,
                steps = 23,
                modifier = Modifier.testTag("list_cover_size_slider")
            )

            // Grid Column Count scroller (2..10 columns) placed directly beneath List Cover Size scroller
            Text(
                "Grid Columns: ${settings.gridColumns} (2–10)",
                style = MaterialTheme.typography.titleSmall
            )
            Slider(
                value = settings.gridColumns.toFloat(),
                onValueChange = { onGridColumnsChange(it.toInt().coerceIn(2, 10)) },
                valueRange = 2f..10f,
                steps = 7,
                modifier = Modifier.testTag("grid_columns_slider")
            )

            HorizontalDivider()

            // Library Bottom Toolbar Display & Button Arrangement
            Text("Toolbar Style & Button Order", style = MaterialTheme.typography.titleSmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                LibraryToolbarMode.entries.forEach { mode ->
                    KrazyOutlinedChip(
                        label = mode.label,
                        selected = settings.toolbarMode == mode,
                        onClick = { onToolbarModeChange(mode) },
                        modifier = Modifier.testTag("toolbar_mode_${mode.name.lowercase()}")
                    )
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                effectiveOrder.forEachIndexed { idx, action ->
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = Color.Transparent,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                "${idx + 1}. ${action.label}",
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.weight(1f)
                            )
                            IconButton(
                                enabled = idx > 0,
                                onClick = { onMoveToolbarAction(idx, -1) }
                            ) {
                                Icon(Icons.Default.ArrowUpward, contentDescription = "Move Up", modifier = Modifier.size(16.dp))
                            }
                            IconButton(
                                enabled = idx < effectiveOrder.lastIndex,
                                onClick = { onMoveToolbarAction(idx, 1) }
                            ) {
                                Icon(Icons.Default.ArrowDownward, contentDescription = "Move Down", modifier = Modifier.size(16.dp))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun MetadataEditorPanel(
    book: BookEntity,
    shelves: List<ShelfEntity>,
    onSaveBook: (BookEntity) -> Unit,
    onAssignShelf: (Long, Long) -> Unit,
    onExportKoReaderSdr: (BookEntity) -> Unit,
    onImportKoReaderSdr: (BookEntity) -> Unit,
    onDismiss: () -> Unit
) {
    var title by remember(book) { mutableStateOf(book.title) }
    var author by remember(book) { mutableStateOf(book.author) }
    var series by remember(book) { mutableStateOf(book.series) }
    var seriesNumber by remember(book) { mutableStateOf(book.seriesNumber) }
    var genre by remember(book) { mutableStateOf(book.genre) }
    var publisher by remember(book) { mutableStateOf(book.publisher) }
    var year by remember(book) { mutableStateOf(book.year) }
    var tags by remember(book) { mutableStateOf(book.tagsCsv) }
    var description by remember(book) { mutableStateOf(TextFieldValue(book.description)) }

    InAppModalShell(title = "Edit Metadata & KOReader .sdr", onDismiss = onDismiss) {
        Column(modifier = Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(value = title, onValueChange = { title = it }, label = { Text("Title") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(value = author, onValueChange = { author = it }, label = { Text("Author") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(value = series, onValueChange = { series = it }, label = { Text("Series") }, singleLine = true, modifier = Modifier.weight(1f))
                OutlinedTextField(value = seriesNumber, onValueChange = { seriesNumber = it }, label = { Text("Series #") }, singleLine = true, modifier = Modifier.weight(0.45f))
                OutlinedTextField(value = year, onValueChange = { year = it }, label = { Text("Year") }, singleLine = true, modifier = Modifier.weight(0.6f))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(value = genre, onValueChange = { genre = it }, label = { Text("Genre") }, singleLine = true, modifier = Modifier.weight(1f))
                OutlinedTextField(value = publisher, onValueChange = { publisher = it }, label = { Text("Publisher") }, singleLine = true, modifier = Modifier.weight(1f))
            }
            OutlinedTextField(value = tags, onValueChange = { tags = it }, label = { Text("Tags (comma-separated)") }, singleLine = true, modifier = Modifier.fillMaxWidth())

            Text("Description", style = MaterialTheme.typography.labelMedium)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                OutlinedButton(
                    onClick = { description = applyDescriptionStyle(description, DescriptionStyle.H1) },
                    modifier = Modifier.testTag("desc_style_h1")
                ) { Text("H1") }
                OutlinedButton(
                    onClick = { description = applyDescriptionStyle(description, DescriptionStyle.H2) },
                    modifier = Modifier.testTag("desc_style_h2")
                ) { Text("H2") }
                OutlinedButton(
                    onClick = { description = applyDescriptionStyle(description, DescriptionStyle.H3) },
                    modifier = Modifier.testTag("desc_style_h3")
                ) { Text("H3") }
                OutlinedButton(
                    onClick = { description = applyDescriptionStyle(description, DescriptionStyle.BOLD) },
                    modifier = Modifier.testTag("desc_style_bold")
                ) { Text("Bold") }
                OutlinedButton(
                    onClick = { description = applyDescriptionStyle(description, DescriptionStyle.NORMAL) },
                    modifier = Modifier.testTag("desc_style_normal")
                ) { Text("Normal") }
                OutlinedButton(
                    onClick = { description = applyDescriptionStyle(description, DescriptionStyle.ITALIC) },
                    modifier = Modifier.testTag("desc_style_italic")
                ) { Text("Italic") }
            }
            OutlinedTextField(
                value = description,
                onValueChange = { description = it },
                label = { Text("Description (HTML)") },
                minLines = 3,
                maxLines = 8,
                modifier = Modifier.fillMaxWidth().testTag("desc_editor_input")
            )

            if (shelves.isNotEmpty()) {
                Text("Add to Books Collection", style = MaterialTheme.typography.labelMedium)
                Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    shelves.forEach { sh ->
                        KrazyOutlinedChip(label = sh.name, selected = false, onClick = { onAssignShelf(book.id, sh.id) })
                    }
                }
            }

            Button(
                onClick = {
                    onSaveBook(
                        book.copy(
                            title = title.ifBlank { book.title },
                            author = author.ifBlank { "Unknown Author" },
                            series = series,
                            seriesNumber = seriesNumber,
                            genre = genre,
                            publisher = publisher,
                            year = year,
                            tagsCsv = tags,
                            description = wrapDescriptionParagraphs(description.text)
                        )
                    )
                    onDismiss()
                },
                modifier = Modifier.fillMaxWidth()
            ) { Text("Save Metadata") }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { onExportKoReaderSdr(book) }, modifier = Modifier.weight(1f)) {
                    Text("Export .sdr")
                }
                OutlinedButton(onClick = { onImportKoReaderSdr(book) }, modifier = Modifier.weight(1f)) {
                    Text("Import .sdr")
                }
            }
        }
    }
}

private enum class DescriptionStyle { H1, H2, H3, BOLD, ITALIC, NORMAL }

private fun applyDescriptionStyle(value: TextFieldValue, style: DescriptionStyle): TextFieldValue {
    val text = value.text
    val selStart = value.selection.min.coerceIn(0, text.length)
    val selEnd = value.selection.max.coerceIn(0, text.length)

    if (style == DescriptionStyle.BOLD || style == DescriptionStyle.ITALIC) {
        val open = if (style == DescriptionStyle.BOLD) "<b>" else "<i>"
        val close = if (style == DescriptionStyle.BOLD) "</b>" else "</i>"
        return if (selStart != selEnd) {
            val selected = text.substring(selStart, selEnd)
            val newText = text.substring(0, selStart) + open + selected + close + text.substring(selEnd)
            TextFieldValue(
                newText,
                TextRange(selStart + open.length, selEnd + open.length)
            )
        } else {
            val newText = text.substring(0, selStart) + open + close + text.substring(selStart)
            TextFieldValue(newText, TextRange(selStart + open.length))
        }
    }

    val lineStart = if (selStart == 0) 0 else text.lastIndexOf('\n', selStart - 1).let { if (it < 0) 0 else it + 1 }
    val lineEnd = text.indexOf('\n', selEnd).let { if (it < 0) text.length else it }
    val line = text.substring(lineStart, lineEnd)
    val trimmed = line.trim()
    val newLine = when (style) {
        DescriptionStyle.H1, DescriptionStyle.H2, DescriptionStyle.H3 -> {
            val level = when (style) {
                DescriptionStyle.H1 -> 1
                DescriptionStyle.H2 -> 2
                else -> 3
            }
            val inner = trimmed
                .replace(Regex("^<(?:h[1-6]|p|div)[^>]*>\\s*", RegexOption.IGNORE_CASE), "")
                .replace(Regex("\\s*</(?:h[1-6]|p|div)>$", RegexOption.IGNORE_CASE), "")
            "<h$level>$inner</h$level>"
        }
        DescriptionStyle.NORMAL -> trimmed.replace(
            Regex("<\\s*/?\\s*(?:h[1-6]|p|div|b|strong|i|em|u|s|strike|del)\\b[^>]*>", RegexOption.IGNORE_CASE),
            ""
        )
        else -> line
    }
    val newText = text.substring(0, lineStart) + newLine + text.substring(lineEnd)
    val delta = newLine.length - line.length
    val upper = lineStart + newLine.length
    val newStart = (selStart + delta).coerceIn(lineStart.coerceAtMost(upper), upper)
    val newEnd = (selEnd + delta).coerceIn(newStart, upper)
    return TextFieldValue(newText, TextRange(newStart, newEnd))
}

@Composable
fun InAppModalShell(
    title: String,
    onDismiss: () -> Unit,
    content: @Composable () -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.55f))
            .clickable { onDismiss() }
            .padding(20.dp),
        contentAlignment = Alignment.Center
    ) {
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(enabled = false) {},
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Column(modifier = Modifier.padding(20.dp)) {
                Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(12.dp))
                content()
                Spacer(Modifier.height(6.dp))
                TextButton(onClick = onDismiss, modifier = Modifier.align(Alignment.End)) {
                    Text("Close")
                }
            }
        }
    }
}
