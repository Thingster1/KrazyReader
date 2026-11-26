package krazy.books.reader.services.audio

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import java.io.File
import java.util.Locale

data class M3uTrack(
    val title: String,
    val uriString: String,
    val durationSeconds: Int = -1
)

data class KmcMediaItem(
    val title: String,
    val uriString: String,
    val isPlaylist: Boolean,
    val folderPath: String
)

object M3uParser {

    private val audioExtensions = setOf("mp3", "m4b", "m4a", "ogg", "opus", "flac", "wav", "aac")

    /**
     * Parses an .m3u / .m3u8 playlist, resolving relative track paths relative to the playlist directory.
     */
    fun parse(content: String, playlistUri: Uri? = null): List<M3uTrack> {
        val tracks = mutableListOf<M3uTrack>()
        var pendingTitle: String? = null
        var pendingDuration = -1

        val baseDir: File? = playlistUri?.takeIf { it.scheme == "file" && !it.path.isNullOrBlank() }
            ?.let { File(it.path!!).parentFile }

        for (rawLine in content.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            if (line.startsWith("#EXTM3U", ignoreCase = true)) continue
            if (line.startsWith("#EXTINF:", ignoreCase = true)) {
                val payload = line.removePrefix("#EXTINF:").substringAfter('#').trim()
                val commaIdx = payload.indexOf(',')
                if (commaIdx >= 0) {
                    pendingDuration = payload.substring(0, commaIdx).trim().toIntOrNull() ?: -1
                    pendingTitle = payload.substring(commaIdx + 1).trim().takeIf { it.isNotEmpty() }
                }
                continue
            }
            if (line.startsWith("#")) continue

            val resolvedUri = resolveTrackUri(line, baseDir)
            val fallbackTitle = line.substringAfterLast('/').substringAfterLast('\\')
                .substringBeforeLast('.').ifBlank { "Track ${tracks.size + 1}" }
            tracks.add(
                M3uTrack(
                    title = pendingTitle ?: fallbackTitle,
                    uriString = resolvedUri,
                    durationSeconds = pendingDuration
                )
            )
            pendingTitle = null
            pendingDuration = -1
        }
        return tracks
    }

    fun parseFromUri(context: Context, uri: Uri): List<M3uTrack> {
        val text = runCatching {
            if (uri.scheme == "file" && !uri.path.isNullOrBlank()) {
                File(uri.path!!).readText(Charsets.UTF_8)
            } else {
                context.contentResolver.openInputStream(uri)?.use {
                    it.bufferedReader(Charsets.UTF_8).readText()
                }.orEmpty()
            }
        }.getOrDefault("")
        return parse(text, uri)
    }

    fun scanKmcFolders(context: Context, folders: List<String>): List<KmcMediaItem> {
        val out = mutableListOf<KmcMediaItem>()
        for (folder in folders) {
            val uri = runCatching { Uri.parse(folder) }.getOrNull()
            if (uri != null && uri.scheme == "content") {
                val tree = DocumentFile.fromTreeUri(context, uri) ?: continue
                walkDocFolder(tree, folder, out)
            } else {
                val dir = File(folder.removePrefix("file://"))
                if (!dir.exists() || !dir.isDirectory) continue
                runCatching {
                    dir.walkTopDown().maxDepth(4).forEach { file ->
                        if (file.isFile && !file.name.startsWith(".")) {
                            val ext = file.extension.lowercase(Locale.ROOT)
                            if (ext in audioExtensions || ext == "m3u" || ext == "m3u8") {
                                out.add(
                                    KmcMediaItem(
                                        title = file.nameWithoutExtension,
                                        uriString = Uri.fromFile(file).toString(),
                                        isPlaylist = ext == "m3u" || ext == "m3u8",
                                        folderPath = folder
                                    )
                                )
                            }
                        }
                    }
                }
            }
        }
        return out.distinctBy { it.uriString }
    }

    private fun walkDocFolder(dir: DocumentFile, rootFolder: String, out: MutableList<KmcMediaItem>) {
        val files = runCatching { dir.listFiles() }.getOrNull() ?: return
        for (f in files) {
            if (f.isDirectory) {
                walkDocFolder(f, rootFolder, out)
            } else if (f.isFile) {
                val name = f.name ?: continue
                val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
                if (ext in audioExtensions || ext == "m3u" || ext == "m3u8") {
                    out.add(
                        KmcMediaItem(
                            title = name.substringBeforeLast('.'),
                            uriString = f.uri.toString(),
                            isPlaylist = ext == "m3u" || ext == "m3u8",
                            folderPath = rootFolder
                        )
                    )
                }
            }
        }
    }

    private fun resolveTrackUri(rawLine: String, baseDir: File?): String {
        if (rawLine.startsWith("http://", ignoreCase = true) ||
            rawLine.startsWith("https://", ignoreCase = true) ||
            rawLine.startsWith("content://", ignoreCase = true) ||
            rawLine.startsWith("file://", ignoreCase = true)
        ) {
            return rawLine
        }
        val normalized = rawLine.replace('\\', '/')
        val file = if (normalized.startsWith("/")) {
            File(normalized)
        } else if (baseDir != null) {
            File(baseDir, normalized)
        } else {
            File(normalized)
        }
        return Uri.fromFile(file).toString()
    }
}
