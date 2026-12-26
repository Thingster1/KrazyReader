package krazy.books.reader.ui.reader

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FastForward
import androidx.compose.material.icons.filled.FastRewind
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.QueueMusic
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import krazy.books.reader.model.AudioSettings
import krazy.books.reader.services.audio.AudioPlayerController
import krazy.books.reader.services.audio.KmcMediaItem
import krazy.books.reader.services.audio.M3uParser
import krazy.books.reader.services.audio.M3uTrack
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Krazy Media Controller (KMC) fixed-height 60% bottom sheet overlay.
 * Displays active TTS/Audiobook/M3U controls, live TOC TTS queue synced with media notifications,
 * active M3U track queue, and mounted KMC media folders & .m3u/.m3u8 playlists.
 */
@Composable
fun KmcBottomSheet(
    kmcFolders: List<String>,
    audioSettings: AudioSettings,
    onAddKmcFolder: () -> Unit,
    onRemoveKmcFolder: (String) -> Unit,
    onDismiss: () -> Unit
) {
    BackHandler { onDismiss() }

    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val audioState by AudioPlayerController.state.collectAsState()
    var scannedItems by remember { mutableStateOf<List<KmcMediaItem>>(emptyList()) }
    var scanTick by remember { mutableIntStateOf(0) }
    var selectedSection by remember { mutableIntStateOf(0) } // 0 = Queue, 1 = Folders & M3U

    LaunchedEffect(kmcFolders, scanTick) {
        scannedItems = withContext(Dispatchers.IO) {
            M3uParser.scanKmcFolders(context, kmcFolders)
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.42f))
            .clickable { onDismiss() },
        contentAlignment = Alignment.BottomCenter
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.60f)
                .clickable(enabled = false) {}
                .testTag("kmc_bottom_sheet"),
            shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 12.dp)
            ) {
                // Header
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        if (audioState.isTtsActive) Icons.Default.RecordVoiceOver else Icons.Default.LibraryMusic,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Spacer(Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "KMC • ${if (audioState.isTtsActive) "Read Aloud Queue" else "Media & Playlists"}",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = buildString {
                                append(audioState.title)
                                if (audioState.author.isNotBlank()) append(" — ${audioState.author}")
                            },
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    IconButton(onClick = onDismiss, modifier = Modifier.testTag("kmc_close_button")) {
                        Icon(Icons.Default.Close, contentDescription = "Close KMC")
                    }
                }

                // Playback controls card
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = Color.Transparent,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 6.dp)
                ) {
                    Column(modifier = Modifier.padding(10.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceEvenly,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            IconButton(
                                onClick = {
                                    when {
                                        audioState.isTtsActive -> {
                                            AudioPlayerController.jumpToTtsQueuePosition(audioState.currentTtsChapterIndex - 1)
                                        }
                                        audioState.m3uQueue.isNotEmpty() -> {
                                            AudioPlayerController.jumpToM3uTrack(audioState.currentM3uIndex - 1)
                                        }
                                        else -> AudioPlayerController.skip(audioSettings.skipUnit, false, audioSettings)
                                    }
                                },
                                modifier = Modifier.testTag("kmc_prev_button")
                            ) {
                                Icon(Icons.Default.SkipPrevious, contentDescription = "Previous chapter or track")
                            }
                            IconButton(
                                onClick = {
                                    AudioPlayerController.skip(audioSettings.skipUnit, false, audioSettings)
                                }
                            ) {
                                Icon(Icons.Default.FastRewind, contentDescription = "Skip back")
                            }
                            OutlinedButton(
                                onClick = { AudioPlayerController.togglePlayPause() },
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary),
                                modifier = Modifier.testTag("kmc_play_pause_button")
                            ) {
                                Icon(
                                    if (audioState.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                                    contentDescription = if (audioState.isPlaying) "Pause" else "Play"
                                )
                                Spacer(Modifier.width(4.dp))
                                Text(if (audioState.isPlaying) "Pause" else "Play")
                            }
                            IconButton(
                                onClick = {
                                    AudioPlayerController.skip(audioSettings.skipUnit, true, audioSettings)
                                }
                            ) {
                                Icon(Icons.Default.FastForward, contentDescription = "Skip forward")
                            }
                            IconButton(
                                onClick = {
                                    when {
                                        audioState.isTtsActive -> {
                                            AudioPlayerController.jumpToTtsQueuePosition(audioState.currentTtsChapterIndex + 1)
                                        }
                                        audioState.m3uQueue.isNotEmpty() -> {
                                            AudioPlayerController.jumpToM3uTrack(audioState.currentM3uIndex + 1)
                                        }
                                        else -> AudioPlayerController.skip(audioSettings.skipUnit, true, audioSettings)
                                    }
                                },
                                modifier = Modifier.testTag("kmc_next_button")
                            ) {
                                Icon(Icons.Default.SkipNext, contentDescription = "Next chapter or track")
                            }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                "Speed ${String.format("%.2fx", audioState.speed)}",
                                style = MaterialTheme.typography.labelSmall,
                                modifier = Modifier.width(84.dp)
                            )
                            Slider(
                                value = audioState.speed,
                                onValueChange = { AudioPlayerController.setSpeed(it) },
                                valueRange = 0.5f..2.5f,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }

                // Section Switcher (Zero solid pill fills)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    val queueLabel = if (audioState.isTtsActive) {
                        "TTS Queue (${audioState.ttsQueue.size})"
                    } else if (audioState.m3uQueue.isNotEmpty()) {
                        "M3U Tracks (${audioState.m3uQueue.size})"
                    } else {
                        "Active Queue"
                    }
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = Color.Transparent,
                        border = BorderStroke(
                            if (selectedSection == 0) 2.dp else 1.dp,
                            if (selectedSection == 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .clickable { selectedSection = 0 }
                            .testTag("kmc_tab_queue")
                    ) {
                        Row(
                            modifier = Modifier.padding(vertical = 8.dp, horizontal = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center
                        ) {
                            Icon(Icons.Default.QueueMusic, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(queueLabel, style = MaterialTheme.typography.labelMedium, maxLines = 1)
                        }
                    }
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = Color.Transparent,
                        border = BorderStroke(
                            if (selectedSection == 1) 2.dp else 1.dp,
                            if (selectedSection == 1) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .clickable { selectedSection = 1 }
                            .testTag("kmc_tab_folders")
                    ) {
                        Row(
                            modifier = Modifier.padding(vertical = 8.dp, horizontal = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center
                        ) {
                            Icon(Icons.Default.FolderOpen, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Folders & M3U (${kmcFolders.size})", style = MaterialTheme.typography.labelMedium, maxLines = 1)
                        }
                    }
                }

                HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))

                // Scrollable Body inside fixed 60% sheet
                LazyColumn(
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(vertical = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (selectedSection == 0) {
                        when {
                            audioState.isTtsActive && audioState.ttsQueue.isNotEmpty() -> {
                                itemsIndexed(audioState.ttsQueue) { idx, ch ->
                                    val isCurrent = idx == audioState.currentTtsChapterIndex
                                    Surface(
                                        shape = RoundedCornerShape(10.dp),
                                        color = Color.Transparent,
                                        border = BorderStroke(
                                            if (isCurrent) 2.dp else 1.dp,
                                            if (isCurrent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
                                        ),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable { AudioPlayerController.jumpToTtsQueuePosition(idx) }
                                            .testTag("kmc_tts_item_$idx")
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Icon(
                                                if (isCurrent) Icons.Default.PlayArrow else Icons.Default.RecordVoiceOver,
                                                contentDescription = null,
                                                tint = if (isCurrent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                                modifier = Modifier.size(18.dp)
                                            )
                                            Spacer(Modifier.width(10.dp))
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    ch.title,
                                                    style = MaterialTheme.typography.bodyMedium,
                                                    fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Normal,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                                if (ch.author.isNotBlank()) {
                                                    Text(
                                                        ch.author,
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                        maxLines = 1
                                                    )
                                                }
                                            }
                                            Text(
                                                "Ch ${ch.chapterIndex + 1}",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.primary
                                            )
                                        }
                                    }
                                }
                            }
                            audioState.m3uQueue.isNotEmpty() -> {
                                itemsIndexed(audioState.m3uQueue) { idx, track ->
                                    val isCurrent = idx == audioState.currentM3uIndex
                                    Surface(
                                        shape = RoundedCornerShape(10.dp),
                                        color = Color.Transparent,
                                        border = BorderStroke(
                                            if (isCurrent) 2.dp else 1.dp,
                                            if (isCurrent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
                                        ),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable { AudioPlayerController.jumpToM3uTrack(idx) }
                                            .testTag("kmc_m3u_track_$idx")
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Icon(
                                                if (isCurrent) Icons.Default.PlayArrow else Icons.Default.MusicNote,
                                                contentDescription = null,
                                                tint = if (isCurrent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                                modifier = Modifier.size(18.dp)
                                            )
                                            Spacer(Modifier.width(10.dp))
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    track.title,
                                                    style = MaterialTheme.typography.bodyMedium,
                                                    fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Normal,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                                Text(
                                                    audioState.activePlaylistName.ifBlank { "M3U Track ${idx + 1}" },
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            }
                                            if (track.durationSeconds > 0) {
                                                Text(
                                                    "${track.durationSeconds / 60}:${(track.durationSeconds % 60).toString().padStart(2, '0')}",
                                                    style = MaterialTheme.typography.labelSmall
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                            else -> {
                                item {
                                    Text(
                                        "No active TTS or M3U queue. Start TTS on any book page or select a playlist in Folders & M3U.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(12.dp)
                                    )
                                }
                            }
                        }
                    } else {
                        item {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Button(
                                    onClick = onAddKmcFolder,
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("kmc_add_folder_button")
                                ) {
                                    Icon(Icons.Default.CreateNewFolder, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("Mount KMC Folder")
                                }
                                OutlinedButton(onClick = { scanTick++ }) {
                                    Text("Rescan")
                                }
                            }
                        }

                        if (kmcFolders.isEmpty()) {
                            item {
                                Text(
                                    "No KMC folders mounted yet. Mount an audio or playlist directory to load .m3u / .m3u8 playlists and audio tracks.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(vertical = 6.dp)
                                )
                            }
                        } else {
                            itemsIndexed(kmcFolders) { idx, folder ->
                                val folderName = File(folder.removePrefix("file://")).name.ifBlank { folder }
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = Color.Transparent,
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(Icons.Default.FolderOpen, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                        Spacer(Modifier.width(10.dp))
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(folderName, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                                            Text(
                                                folder.removePrefix("file://"),
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                        IconButton(
                                            onClick = { onRemoveKmcFolder(folder) },
                                            modifier = Modifier.testTag("kmc_remove_folder_$idx")
                                        ) {
                                            Icon(Icons.Default.Delete, contentDescription = "Remove KMC Folder", tint = MaterialTheme.colorScheme.error)
                                        }
                                    }
                                }
                            }
                        }

                        if (scannedItems.isNotEmpty()) {
                            item {
                                Text(
                                    "M3U Playlists & Audio (${scannedItems.size})",
                                    style = MaterialTheme.typography.titleSmall,
                                    modifier = Modifier.padding(top = 6.dp)
                                )
                            }
                            itemsIndexed(scannedItems) { idx, media ->
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = Color.Transparent,
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            val parsedUri = android.net.Uri.parse(media.uriString)
                                            if (media.isPlaylist) {
                                                scope.launch {
                                                    val tracks = withContext(Dispatchers.IO) {
                                                        M3uParser.parseFromUri(context, parsedUri)
                                                    }
                                                    if (tracks.isNotEmpty()) {
                                                        AudioPlayerController.queueM3uPlaylist(
                                                            context = context,
                                                            tracks = tracks,
                                                            playlistName = media.title
                                                        )
                                                        selectedSection = 0
                                                    }
                                                }
                                            } else {
                                                scope.launch {
                                                    val audioItems = scannedItems.filter { !it.isPlaylist }
                                                    val startIdx = audioItems.indexOfFirst {
                                                        it.uriString == media.uriString
                                                    }.coerceAtLeast(0)
                                                    val tracks = audioItems.map { item ->
                                                        M3uTrack(
                                                            title = item.title,
                                                            uriString = item.uriString
                                                        )
                                                    }
                                                    if (tracks.isNotEmpty()) {
                                                        AudioPlayerController.queueM3uPlaylist(
                                                            context = context,
                                                            tracks = tracks,
                                                            playlistName = File(
                                                                media.folderPath.removePrefix("file://")
                                                            ).name.ifBlank { "Mounted Folder" },
                                                            startIndex = startIdx
                                                        )
                                                        selectedSection = 0
                                                    }
                                                }
                                            }
                                        }
                                        .testTag("kmc_media_item_$idx")
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(
                                            if (media.isPlaylist) Icons.Default.QueueMusic else Icons.Default.AudioFile,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary
                                        )
                                        Spacer(Modifier.width(10.dp))
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(media.title, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            Text(
                                                if (media.isPlaylist) "M3U Playlist • Tap to play queue" else "Audio Track",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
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
    }
}
