package com.example.ui.library

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.data.db.BookEntity
import com.example.data.db.FormatCountTuple
import com.example.data.db.ShelfEntity
import com.example.data.db.WatchedFolderEntity
import com.example.model.LibraryBgMode
import com.example.model.LibrarySettings
import com.example.services.sync.CloudProvider

/**
 * Library-only pop-up panel shown after a scan completes when missing files are detected.
 * Offers: Rescan from parent folder, Scan all listed directories, or Ignore files not in library.
 */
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
        ) { Text("Ignore Files Not in Library") }
    }
}

/**
 * Full-screen Folder Watcher & Storage Manager view (not a pop-up):
 * - Full list of mounted/watched folders with bin icon to remove
 * - Horizontal `format: count` row of supported formats and book counts
 */
@Composable
fun FolderWatcherFullScreenView(
    watchedFolders: List<WatchedFolderEntity>,
    formatCounts: List<FormatCountTuple>,
    isScanning: Boolean,
    onAddFolder: () -> Unit,
    onRemoveFolder: (WatchedFolderEntity) -> Unit,
    onScanAll: () -> Unit,
    onDismiss: () -> Unit
) {
    BackHandler { onDismiss() }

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
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back to Library")
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        "Mounted Folders & Storage",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        "${watchedFolders.size} mounted directories",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            HorizontalDivider()

            Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                Text("Formats in Library (format: count)", style = MaterialTheme.typography.titleSmall)
                Spacer(Modifier.height(8.dp))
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
                                shape = RoundedCornerShape(50),
                                color = MaterialTheme.colorScheme.secondaryContainer
                            ) {
                                Text(
                                    "${tuple.format}: ${tuple.count}",
                                    style = MaterialTheme.typography.labelMedium,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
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
                if (watchedFolders.isEmpty()) {
                    item {
                        Card(
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text("No Mounted Folders Yet", style = MaterialTheme.typography.titleMedium)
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
                        Card(
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                            shape = RoundedCornerShape(14.dp)
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.Default.FolderOpen, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(folder.displayName, style = MaterialTheme.typography.titleSmall)
                                    Text(
                                        "${folder.bookCount} books • ${folder.uriString.removePrefix("file://")}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                IconButton(
                                    onClick = { onRemoveFolder(folder) },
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
            }

            Surface(tonalElevation = 6.dp, modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Button(
                        onClick = onAddFolder,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("add_watch_folder_button")
                    ) {
                        Icon(Icons.Default.CreateNewFolder, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Mount Folder")
                    }
                    OutlinedButton(
                        enabled = !isScanning && watchedFolders.isNotEmpty(),
                        onClick = onScanAll,
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(if (isScanning) "Scanning..." else "Rescan All")
                    }
                }
            }
        }
    }
}

@Composable
fun CloudAndSyncPanel(
    onSync: (CloudProvider, String, String) -> Unit,
    onStreamUrl: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var provider by remember { mutableStateOf(CloudProvider.CUSTOM_SERVER) }
    var endpoint by remember { mutableStateOf("https://") }
    var token by remember { mutableStateOf("") }
    var streamUrl by remember { mutableStateOf("https://") }

    InAppModalShell(title = "Cloud Sync & Range Streaming", onDismiss = onDismiss) {
        Column(modifier = Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Sync Reading Data (Progress, Bookmarks, KOReader .sdr)", style = MaterialTheme.typography.titleSmall)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                CloudProvider.entries.forEach { p ->
                    FilterChip(
                        selected = provider == p,
                        onClick = { provider = p },
                        label = { Text(p.name.replace('_', ' ')) }
                    )
                }
            }
            if (provider == CloudProvider.CUSTOM_SERVER) {
                OutlinedTextField(
                    value = endpoint,
                    onValueChange = { endpoint = it },
                    label = { Text("Custom Server / WebDAV URL") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
            OutlinedTextField(
                value = token,
                onValueChange = { token = it },
                label = { Text("OAuth / Bearer Token") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            Button(
                onClick = { onSync(provider, endpoint, token) },
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Default.CloudUpload, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("Sync Reading Data to ${provider.label}")
            }

            HorizontalDivider()
            Text("Stream / Download Book (HTTP Range Resume + Retry)", style = MaterialTheme.typography.titleSmall)
            OutlinedTextField(
                value = streamUrl,
                onValueChange = { streamUrl = it },
                label = { Text("Direct EPUB / PDF / CBZ / Audio URL") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedButton(
                onClick = { onStreamUrl(streamUrl) },
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("Stream & Add to Library")
            }
        }
    }
}

@Composable
fun LibraryThemePanel(
    settings: LibrarySettings,
    onUpdateTheme: (LibraryBgMode, Long?) -> Unit,
    onPickBackgroundImage: () -> Unit,
    onDismiss: () -> Unit
) {
    InAppModalShell(title = "Library Theme & Background", onDismiss = onDismiss) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(
                LibraryBgMode.THEME to "Theme",
                LibraryBgMode.CUSTOM_COLOR to "Color",
                LibraryBgMode.IMAGE_ADAPTIVE to "Adaptive Img",
                LibraryBgMode.IMAGE_DIRECT to "Direct Img"
            ).forEach { (m, lbl) ->
                FilterChip(
                    selected = settings.bgMode == m,
                    onClick = { onUpdateTheme(m, null) },
                    label = { Text(lbl) }
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        val swatches = listOf(0xFFFBF8F1L, 0xFFF3EAD6L, 0xFF0F172AL, 0xFF134E4AL, 0xFFE2E8F0L)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            swatches.forEach { hex ->
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(Color(hex))
                        .clickable { onUpdateTheme(LibraryBgMode.CUSTOM_COLOR, hex) }
                )
            }
        }
        Spacer(Modifier.height(12.dp))
        OutlinedButton(onClick = onPickBackgroundImage, modifier = Modifier.fillMaxWidth()) {
            Text("Choose Background Image (Zero-Permission Picker)")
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
    var genre by remember(book) { mutableStateOf(book.genre) }
    var publisher by remember(book) { mutableStateOf(book.publisher) }
    var year by remember(book) { mutableStateOf(book.year) }
    var tags by remember(book) { mutableStateOf(book.tagsCsv) }

    InAppModalShell(title = "Edit Metadata & KOReader .sdr", onDismiss = onDismiss) {
        Column(modifier = Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(value = title, onValueChange = { title = it }, label = { Text("Title") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(value = author, onValueChange = { author = it }, label = { Text("Author") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(value = series, onValueChange = { series = it }, label = { Text("Series") }, singleLine = true, modifier = Modifier.weight(1f))
                OutlinedTextField(value = year, onValueChange = { year = it }, label = { Text("Year") }, singleLine = true, modifier = Modifier.weight(0.6f))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(value = genre, onValueChange = { genre = it }, label = { Text("Genre") }, singleLine = true, modifier = Modifier.weight(1f))
                OutlinedTextField(value = publisher, onValueChange = { publisher = it }, label = { Text("Publisher") }, singleLine = true, modifier = Modifier.weight(1f))
            }
            OutlinedTextField(value = tags, onValueChange = { tags = it }, label = { Text("Tags (comma-separated)") }, singleLine = true, modifier = Modifier.fillMaxWidth())

            if (shelves.isNotEmpty()) {
                Text("Add to Shelf", style = MaterialTheme.typography.labelMedium)
                Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    shelves.forEach { sh ->
                        FilterChip(selected = false, onClick = { onAssignShelf(book.id, sh.id) }, label = { Text(sh.name) })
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
                            genre = genre,
                            publisher = publisher,
                            year = year,
                            tagsCsv = tags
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

@Composable
fun InAppModalShell(
    title: String,
    onDismiss: () -> Unit,
    content: @Composable () -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .background(Color.Black.copy(alpha = 0.55f))
            .clickable { onDismiss() }
            .padding(20.dp),
        contentAlignment = Alignment.Center
    ) {
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(enabled = false) {},
            shape = RoundedCornerShape(20.dp)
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
