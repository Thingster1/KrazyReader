package krazy.books.reader.ui.components

import android.Manifest
import android.net.Uri
import android.os.Build
import android.os.Environment
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.SdStorage
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import java.io.File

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
    var multiSelect by remember { mutableStateOf(false) }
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
        val discovered = StorageVolumeEnumerator.discoverMountedDevices(context)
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

    LaunchedEffect(current) {
        selectedFiles.clear()
        selectedDirs.clear()
    }
    val entries = remember(current, refreshTick, showAllFiles, mode) {
        val raw = runCatching { current.listFiles()?.toList().orEmpty() }.getOrDefault(emptyList())
        val dirs = raw
            .filter { it.isDirectory && !it.name.startsWith(".") }
            .sortedWith { a, b -> NaturalOrderComparator.compare(a.name, b.name) }
        val files = if (mode.isFolderSelection()) {
            emptyList()
        } else {
            raw.filter { file ->
                if (!file.isFile || file.name.startsWith(".")) return@filter false
                if (showAllFiles || mode == StorageWalkerMode.PICK_ANY_FILE) true
                else file.extension.lowercase() in BookFormat.allSupportedExtensions
            }.sortedWith { a, b -> NaturalOrderComparator.compare(a.name, b.name) }
        }
        dirs to files
    }

    val canNavigateUp = remember(current, activeDevice) {
        val rootPath = activeDevice?.rootDir?.canonicalPath
        val curPath = runCatching { current.canonicalPath }.getOrDefault(current.path)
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
                            "Browse mounted storage and select a directory"
                        } else {
                            "Tap a supported file or navigate folders"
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
                KrazyOutlinedChip(
                    label = "Multi",
                    selected = multiSelect,
                    onClick = {
                        multiSelect = !multiSelect
                        if (!multiSelect) {
                            selectedFiles.clear()
                            selectedDirs.clear()
                        }
                    },
                    modifier = Modifier.testTag("walker_multi_toggle")
                )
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
                    val root = dev.rootDir.canonicalPath
                    val cur = runCatching { current.canonicalPath }.getOrDefault(current.path)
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

            val (dirs, files) = entries
            LazyColumn(
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (dirs.isEmpty() && files.isEmpty()) {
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

                items(dirs, key = { it.absolutePath }) { dir ->
                    val isSelected = selectedDirs.contains(dir)
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                if (mode.isFolderSelection() && multiSelect) {
                                    if (isSelected) selectedDirs.remove(dir) else selectedDirs.add(dir)
                                } else {
                                    currentDir = dir
                                }
                            }
                            .testTag("walker_dir_${dir.name}"),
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
                                if (isSelected) Icons.Default.Check else Icons.Default.Folder,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary
                            )
                            Spacer(Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(dir.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                val subCount = runCatching { dir.list()?.size ?: 0 }.getOrDefault(0)
                                Text("$subCount items", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            if (mode.isFolderSelection() && !multiSelect) {
                                OutlinedButton(
                                    onClick = { onFolderPicked(Uri.fromFile(dir)) },
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                                ) {
                                    Text(if (mode == StorageWalkerMode.PICK_EXPORT_FOLDER) "Save Here" else "Select")
                                }
                            }
                        }
                    }
                }

                items(files, key = { it.absolutePath }) { file ->
                    val fmt = BookFormat.fromExtension(file.extension)
                    val isSelected = selectedFiles.contains(file)
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                if (multiSelect) {
                                    if (isSelected) selectedFiles.remove(file) else selectedFiles.add(file)
                                } else {
                                    onFilePicked(Uri.fromFile(file))
                                }
                            }
                            .testTag("walker_file_${file.name}"),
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
                                if (isSelected) Icons.Default.Check
                                else Icons.AutoMirrored.Filled.InsertDriveFile,
                                contentDescription = null,
                                tint = if (isSelected) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.secondary
                            )
                            Spacer(Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(file.name, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(
                                    "${(file.length() / 1024L).coerceAtLeast(1L)} KB",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            if (fmt != null) {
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

            if (multiSelect) {
                val selectedCount = if (mode.isFolderSelection()) selectedDirs.size else selectedFiles.size
                if (selectedCount > 0) {
                    Surface(color = MaterialTheme.colorScheme.surface, modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                "$selectedCount selected",
                                style = MaterialTheme.typography.labelLarge,
                                modifier = Modifier.weight(1f)
                            )
                            OutlinedButton(onClick = {
                                selectedFiles.clear()
                                selectedDirs.clear()
                            }) {
                                Text("Clear")
                            }
                            Button(
                                onClick = {
                                    if (mode.isFolderSelection()) {
                                        onFoldersPicked(selectedDirs.map { Uri.fromFile(it) })
                                    } else {
                                        onFilesPicked(selectedFiles.map { Uri.fromFile(it) })
                                    }
                                },
                                modifier = Modifier.testTag("walker_add_selected_button")
                            ) {
                                Text(if (mode.isFolderSelection()) "Mount Selected" else "Add Selected")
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
