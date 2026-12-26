package krazy.books.reader.ui.components

import android.Manifest
import android.net.Uri
import android.os.Build
import android.os.Environment
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.ArrowDropUp
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.SdStorage
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import krazy.books.reader.data.scanner.MountedStorageDevice
import krazy.books.reader.data.scanner.StorageVolumeEnumerator
import krazy.books.reader.engine.common.NaturalOrderComparator
import krazy.books.reader.model.BookFormat
import krazy.books.reader.services.permissions.AppPermissions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

private data class WalkerEntry(
    val file: File,
    val isDirectory: Boolean,
    val sizeBytes: Long = 0L
)

enum class StorageWalkerMode {
    PICK_BOOK,
    PICK_FOLDER,
    PICK_KMC_FOLDER,
    PICK_FONT_FOLDER,
    PICK_ANY_FILE,
    PICK_EXPORT_FOLDER
}

private fun StorageWalkerMode.isFolderSelection(): Boolean =
    this == StorageWalkerMode.PICK_FOLDER ||
        this == StorageWalkerMode.PICK_KMC_FOLDER ||
        this == StorageWalkerMode.PICK_FONT_FOLDER ||
        this == StorageWalkerMode.PICK_EXPORT_FOLDER

/**
 * Full-screen custom UI File & Folder Walker replacing the SAF system picker.
 * Binds mounted storage devices cleanly ("0" for primary device storage, then SD cards
 * when available) and excludes duplicate symlink aliases like /storage/self.
 */
@Composable
@OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class)
fun StorageWalkerFullScreen(
    mode: StorageWalkerMode,
    title: String,
    onFilePicked: (Uri) -> Unit = {},
    onFolderPicked: (Uri) -> Unit = {},
    onFilesPicked: (List<Uri>) -> Unit = {},
    onFoldersPicked: (List<Uri>) -> Unit = {},
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    var refreshTick by remember { mutableIntStateOf(0) }
    var hasAccess by remember { mutableStateOf(StorageVolumeEnumerator.hasAllFilesAccess(context)) }
    var mountedDevices by remember { mutableStateOf<List<MountedStorageDevice>>(emptyList()) }
    var activeDevice by remember { mutableStateOf<MountedStorageDevice?>(null) }
    var currentDir by remember { mutableStateOf<File?>(null) }
    var showAllFiles by remember { mutableStateOf(mode == StorageWalkerMode.PICK_ANY_FILE) }
    var isLoading by remember { mutableStateOf(false) }
    var showSelectionSheet by remember { mutableStateOf(false) }
    var expandedFolder by remember { mutableStateOf<File?>(null) }
    var expandedFolderEntries by remember { mutableStateOf<List<WalkerEntry>>(emptyList()) }
    var entries by remember { mutableStateOf<List<WalkerEntry>>(emptyList()) }
    val selectedFiles = remember { mutableStateListOf<File>() }
    val selectedDirs = remember { mutableStateListOf<File>() }

    val legacyPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        hasAccess = AppPermissions.hasAllFilesAccess(context)
        refreshTick++
    }

    val manageFilesLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        hasAccess = AppPermissions.hasAllFilesAccess(context)
        refreshTick++
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                hasAccess = StorageVolumeEnumerator.hasAllFilesAccess(context)
                refreshTick++
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(refreshTick) {
        val discovered = withContext(Dispatchers.IO.limitedParallelism(4)) {
            StorageVolumeEnumerator.discoverMountedDevices(context)
        }
        mountedDevices = discovered
        if (activeDevice == null || discovered.none { it.id == activeDevice?.id }) {
            val first = discovered.firstOrNull()
            activeDevice = first
            if (currentDir == null && first != null) {
                currentDir = first.rootDir
            }
        }
    }

    val current = currentDir ?: activeDevice?.rootDir ?: Environment.getExternalStorageDirectory()

    LaunchedEffect(current, refreshTick, showAllFiles, mode) {
        isLoading = true
        entries = emptyList()
        entries = withContext(Dispatchers.IO.limitedParallelism(4)) {
            runCatching {
                current.listFiles().orEmpty()
                    .asSequence()
                    .filterNot { it.name.startsWith(".") }
                    .mapNotNull { file ->
                        when {
                            file.isDirectory -> WalkerEntry(file, isDirectory = true)
                            file.isFile && (showAllFiles || mode == StorageWalkerMode.PICK_ANY_FILE ||
                                file.extension.lowercase() in BookFormat.allSupportedExtensions) ->
                                WalkerEntry(file, isDirectory = false, sizeBytes = file.length())
                            else -> null
                        }
                    }
                    .sortedWith { a, b ->
                        val byType = b.isDirectory.compareTo(a.isDirectory)
                        if (byType != 0) byType else NaturalOrderComparator.compare(a.file.name, b.file.name)
                    }
                    .toList()
            }.getOrDefault(emptyList())
        }
        isLoading = false
    }

    LaunchedEffect(expandedFolder, showAllFiles, mode) {
        val folder = expandedFolder ?: return@LaunchedEffect
        expandedFolderEntries = emptyList()
        expandedFolderEntries = withContext(Dispatchers.IO.limitedParallelism(4)) {
            runCatching {
                folder.listFiles().orEmpty()
                    .asSequence()
                    .filter { it.isFile && !it.name.startsWith(".") }
                    .filter {
                        showAllFiles || mode == StorageWalkerMode.PICK_ANY_FILE ||
                            it.extension.lowercase() in BookFormat.allSupportedExtensions
                    }
                    .sortedWith { a, b -> NaturalOrderComparator.compare(a.name, b.name) }
                    .map { WalkerEntry(it, isDirectory = false, sizeBytes = it.length()) }
                    .toList()
            }.getOrDefault(emptyList())
        }
    }

    val canNavigateUp = remember(current, activeDevice) {
        val rootPath = activeDevice?.rootDir?.absolutePath
        val curPath = current.absolutePath
        rootPath != null && curPath != rootPath && curPath.startsWith(rootPath)
    }

    BackHandler {
        if (canNavigateUp) {
            current.parentFile?.let { currentDir = it }
        } else {
            onDismiss()
        }
    }

    Surface(
        modifier = Modifier
            .fillMaxSize()
            .testTag("storage_walker_screen"),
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
                IconButton(onClick = onDismiss, modifier = Modifier.testTag("walker_close_button")) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Close storage browser")
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                    Text(
                        text = if (mode.isFolderSelection()) {
                            "Tap folders to browse; long-press to select"
                        } else {
                            "Tap a file to open; long-press to select several"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (mode == StorageWalkerMode.PICK_BOOK) {
                    KrazyOutlinedChip(
                        label = if (showAllFiles) "All" else "Books",
                        selected = showAllFiles,
                        onClick = { showAllFiles = !showAllFiles }
                    )
                }
                IconButton(onClick = { refreshTick++ }) {
                    Icon(Icons.Default.Refresh, contentDescription = "Refresh directory")
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 4.dp)
                    .testTag("mounted_devices_row"),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                mountedDevices.forEach { dev ->
                    KrazyOutlinedChip(
                        label = if (dev.isPrimary) "0 • Device" else dev.label,
                        selected = activeDevice?.id == dev.id,
                        onClick = {
                            activeDevice = dev
                            currentDir = dev.rootDir
                        },
                        leadingIcon = {
                            Icon(
                                if (dev.isPrimary) Icons.Default.Storage else Icons.Default.SdStorage,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                        },
                        modifier = Modifier.testTag("storage_device_chip_${dev.label.lowercase()}")
                    )
                }
            }

            if (!hasAccess) {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.error)
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(Icons.Default.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.error)
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                "Storage permission needed to browse all folders on 0 & SD cards",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                        TextButton(onClick = {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                                runCatching {
                                    manageFilesLauncher.launch(AppPermissions.buildAllFilesAccessIntent(context))
                                }.onFailure {
                                    manageFilesLauncher.launch(AppPermissions.buildAllFilesFallbackIntent())
                                }
                            } else {
                                val legacyPerms = if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.Q) {
                                    arrayOf(
                                        Manifest.permission.READ_EXTERNAL_STORAGE,
                                        Manifest.permission.WRITE_EXTERNAL_STORAGE
                                    )
                                } else {
                                    arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
                                }
                                legacyPermissionLauncher.launch(legacyPerms)
                            }
                        }) {
                            Text("Grant")
                        }
                    }
                }
            }

            val displayPath = remember(current, activeDevice) {
                val dev = activeDevice
                if (dev == null) current.path
                else {
                    val root = dev.rootDir.absolutePath
                    val cur = current.absolutePath
                    val rel = cur.removePrefix(root).trimStart('/')
                    if (rel.isEmpty()) dev.label else "${dev.label}/$rel"
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    enabled = canNavigateUp,
                    onClick = { current.parentFile?.let { currentDir = it } },
                    modifier = Modifier.testTag("walker_up_button")
                ) {
                    Icon(Icons.Default.ArrowUpward, contentDescription = "Parent folder")
                }
                Text(
                    text = displayPath,
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
            }
            HorizontalDivider()

            LazyColumn(
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (entries.isEmpty() && !isLoading) {
                    item {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(32.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                if (hasAccess) "Empty folder or no matching files" else "Grant storage permission above to view contents",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                if (isLoading) {
                    item { Text("Loading…", modifier = Modifier.padding(20.dp)) }
                }

                items(entries, key = { it.file.absolutePath }) { entry ->
                    val item = entry.file
                    val isSelected = if (entry.isDirectory) selectedDirs.contains(item) else selectedFiles.contains(item)
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .combinedClickable(
                                onClick = {
                                    if (entry.isDirectory) {
                                        currentDir = item
                                    } else if (selectedFiles.isNotEmpty() || selectedDirs.isNotEmpty()) {
                                        if (isSelected) selectedFiles.remove(item) else selectedFiles.add(item)
                                    } else if (mode.isFolderSelection()) {
                                        selectedFiles.add(item)
                                    } else {
                                        onFilePicked(Uri.fromFile(item))
                                    }
                                },
                                onLongClick = {
                                    if (entry.isDirectory) {
                                        if (isSelected) selectedDirs.remove(item) else selectedDirs.add(item)
                                    } else {
                                        if (isSelected) selectedFiles.remove(item) else selectedFiles.add(item)
                                    }
                                }
                            )
                            .testTag(if (entry.isDirectory) "walker_dir_${item.name}" else "walker_file_${item.name}"),
                        shape = RoundedCornerShape(12.dp),
                        color = if (isSelected) MaterialTheme.colorScheme.primaryContainer
                        else MaterialTheme.colorScheme.surface,
                        border = BorderStroke(
                            if (isSelected) 2.dp else 1.dp,
                            if (isSelected) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.outline
                        )
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                when {
                                    isSelected -> Icons.Default.Check
                                    entry.isDirectory -> Icons.Default.Folder
                                    else -> Icons.AutoMirrored.Filled.InsertDriveFile
                                },
                                contentDescription = null,
                                tint = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.secondary
                            )
                            Spacer(Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(item.name, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                if (!entry.isDirectory) {
                                    Text(
                                        "${(entry.sizeBytes / 1024L).coerceAtLeast(1L)} KB",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                            if (!entry.isDirectory) {
                                BookFormat.fromExtension(item.extension)?.let { fmt ->
                                    Text(
                                        fmt.displayLabel,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.primary,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                        }
                    }
                }
            }

            val selectedCount = selectedDirs.size + selectedFiles.size
            if (selectedCount > 0) {
                Surface(color = MaterialTheme.colorScheme.surface, modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(
                            onClick = { showSelectionSheet = true },
                            modifier = Modifier.testTag("walker_selection_drawer_button")
                        ) {
                            Icon(Icons.Default.ArrowDropUp, contentDescription = "Show selected items")
                        }
                        Text(
                            "$selectedCount items selected",
                            style = MaterialTheme.typography.labelLarge,
                            modifier = Modifier
                                .weight(1f)
                                .clickable { showSelectionSheet = true }
                        )
                        Button(
                            onClick = {
                                if (mode.isFolderSelection() && selectedDirs.isNotEmpty()) {
                                    onFoldersPicked(selectedDirs.map(Uri::fromFile))
                                }
                                if (selectedFiles.isNotEmpty()) onFilesPicked(selectedFiles.map(Uri::fromFile))
                            },
                            modifier = Modifier.testTag("walker_add_selected_button")
                        ) {
                            Text("Add Selected Items")
                        }
                    }
                }
            }

            if (showSelectionSheet) {
                ModalBottomSheet(
                    onDismissRequest = { showSelectionSheet = false },
                    sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxHeight(0.6f)
                            .fillMaxWidth()
                    ) {
                        Text(
                            "$selectedCount items selected",
                            style = MaterialTheme.typography.titleMedium,
                            modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp)
                        )
                        TextButton(
                            onClick = {
                                selectedDirs.clear()
                                selectedFiles.clear()
                                showSelectionSheet = false
                            },
                            modifier = Modifier.align(Alignment.End).padding(horizontal = 12.dp)
                        ) { Text("Clear selection") }
                        LazyColumn(contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)) {
                            items(selectedDirs, key = { "folder:${it.absolutePath}" }) { folder ->
                                val expanded = expandedFolder == folder
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            expandedFolder = if (expanded) null else folder
                                        }
                                        .padding(12.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(Icons.Default.Folder, contentDescription = null)
                                    Spacer(Modifier.width(10.dp))
                                    Text(folder.name, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Icon(
                                        if (expanded) Icons.Default.ArrowDropUp else Icons.Default.ArrowDropDown,
                                        contentDescription = if (expanded) "Collapse folder" else "Expand folder"
                                    )
                                }
                                if (expanded) {
                                    expandedFolderEntries.forEach { child ->
                                        val childSelected = selectedFiles.contains(child.file)
                                        Text(
                                            child.file.name,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clickable {
                                                    if (childSelected) selectedFiles.remove(child.file)
                                                    else selectedFiles.add(child.file)
                                                }
                                                .padding(start = 48.dp, end = 16.dp, top = 10.dp, bottom = 10.dp),
                                            color = if (childSelected) MaterialTheme.colorScheme.primary
                                            else MaterialTheme.colorScheme.onSurface
                                        )
                                    }
                                }
                            }
                            items(selectedFiles, key = { "file:${it.absolutePath}" }) { file ->
                                Text(
                                    file.name,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { selectedFiles.remove(file) }
                                        .padding(horizontal = 12.dp, vertical = 10.dp)
                                )
                            }
                        }
                    }
                }
            }

            if (mode.isFolderSelection()) {
                Surface(color = MaterialTheme.colorScheme.surface, modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        OutlinedButton(onClick = onDismiss, modifier = Modifier.weight(0.4f)) {
                            Text("Cancel")
                        }
                        Button(
                            onClick = { onFolderPicked(Uri.fromFile(current)) },
                            modifier = Modifier
                                .weight(0.6f)
                                .testTag("walker_mount_current_button")
                        ) {
                            Icon(Icons.Default.CreateNewFolder, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(
                                when (mode) {
                                    StorageWalkerMode.PICK_EXPORT_FOLDER -> "Save in This Folder"
                                    StorageWalkerMode.PICK_FONT_FOLDER -> "Use Fonts Folder"
                                    StorageWalkerMode.PICK_KMC_FOLDER -> "Mount KMC Folder"
                                    else -> "Mount Current Folder"
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}
