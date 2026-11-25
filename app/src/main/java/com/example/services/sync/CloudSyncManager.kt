package com.example.services.sync

import android.content.Context
import android.content.Intent
import android.net.Uri
import com.example.data.db.BookEntity
import com.example.data.db.BookmarkEntity
import com.example.model.Locator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit

enum class CloudProvider(val label: String) {
    CUSTOM_SERVER("Custom Server / WebDAV"),
    GOOGLE_DRIVE("Google Drive"),
    ONEDRIVE("Microsoft OneDrive")
}

data class KoReaderSyncPayload(
    val percentFinished: Float,
    val lastXpointer: String,
    val bookmarks: List<Pair<String, String>>
)

object BrowserBridge {
    /**
     * Validates external URLs and launches the system's default browser cleanly
     * without abruptly destroying reading state.
     */
    fun openExternalUrl(context: Context, rawUrl: String): Boolean {
        val uri = runCatching { Uri.parse(rawUrl.trim()) }.getOrNull() ?: return false
        val scheme = uri.scheme?.lowercase() ?: return false
        if (scheme != "http" && scheme != "https") return false
        return runCatching {
            val intent = Intent(Intent.ACTION_VIEW, uri).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            true
        }.getOrDefault(false)
    }
}

object CloudSyncManager {

    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .build()

    private val json = Json { prettyPrint = true; ignoreUnknownKeys = true }

    /**
     * Downloads or resumes a large remote file using HTTP Range requests with exponential backoff.
     */
    suspend fun downloadWithResume(
        url: String,
        destFile: File,
        bearerToken: String? = null,
        maxRetries: Int = 4,
        onProgress: (Long, Long) -> Unit = { _, _ -> }
    ): Result<File> = withContext(Dispatchers.IO) {
        val parsed = Uri.parse(url)
        val scheme = parsed.scheme?.lowercase()
        if (scheme != "https" && scheme != "http") {
            return@withContext Result.failure(IllegalArgumentException("Only HTTP/HTTPS URLs are allowed"))
        }

        var attempt = 0
        var lastError: Throwable? = null
        while (attempt <= maxRetries) {
            try {
                val existingBytes = if (destFile.exists()) destFile.length() else 0L
                val reqBuilder = Request.Builder().url(url)
                if (existingBytes > 0L) {
                    reqBuilder.header("Range", "bytes=$existingBytes-")
                }
                if (!bearerToken.isNullOrBlank()) {
                    reqBuilder.header("Authorization", "Bearer $bearerToken")
                }

                client.newCall(reqBuilder.build()).execute().use { resp ->
                    if (resp.code == 416) return@withContext Result.success(destFile)
                    if (!resp.isSuccessful) error("HTTP ${resp.code}")

                    val append = resp.code == 206 && existingBytes > 0L
                    val contentLen = resp.body?.contentLength() ?: -1L
                    val total = if (contentLen > 0) existingBytes + contentLen else -1L
                    val bodyStream = resp.body?.byteStream() ?: error("Empty response body")

                    FileOutputStream(destFile, append).use { fos ->
                        val buf = ByteArray(32 * 1024)
                        var downloaded = if (append) existingBytes else 0L
                        while (true) {
                            val read = bodyStream.read(buf)
                            if (read <= 0) break
                            fos.write(buf, 0, read)
                            downloaded += read
                            onProgress(downloaded, total)
                        }
                    }
                    return@withContext Result.success(destFile)
                }
            } catch (e: Throwable) {
                lastError = e
                attempt++
                if (attempt <= maxRetries) {
                    delay(800L * (1 shl attempt))
                }
            }
        }
        Result.failure(lastError ?: IllegalStateException("Download failed"))
    }

    /**
     * Uploads reading telemetry & KOReader-compatible progress snapshot to Custom Server,
     * Google Drive, or OneDrive.
     */
    suspend fun syncReadingData(
        provider: CloudProvider,
        endpointOrFolder: String,
        bearerToken: String,
        books: List<BookEntity>,
        bookmarks: List<BookmarkEntity>
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val payload = buildString {
                append("{ \"exportedAt\": ${System.currentTimeMillis()}, \"books\": [")
                books.forEachIndexed { idx, b ->
                    if (idx > 0) append(",")
                    append(
                        """{"title":${json.encodeToString(b.title)},"progress":${b.progressFraction},"locator":${json.encodeToString(b.nativeLocatorJson)}}"""
                    )
                }
                append("], \"bookmarks\": ${bookmarks.size} }")
            }

            val targetUrl = when (provider) {
                CloudProvider.CUSTOM_SERVER -> endpointOrFolder.trimEnd('/') + "/krazy_reader_sync.json"
                CloudProvider.GOOGLE_DRIVE -> "https://www.googleapis.com/upload/drive/v3/files?uploadType=media"
                CloudProvider.ONEDRIVE -> "https://graph.microsoft.com/v1.0/me/drive/root:/KrazyReader/krazy_reader_sync.json:/content"
            }

            val req = Request.Builder()
                .url(targetUrl)
                .put(payload.toRequestBody("application/json".toMediaType()))
                .apply {
                    if (bearerToken.isNotBlank()) header("Authorization", "Bearer $bearerToken")
                }
                .build()

            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("${provider.label} returned HTTP ${resp.code}")
                "Synced ${books.size} books and ${bookmarks.size} annotations to ${provider.label}"
            }
        }
    }

    /**
     * Exports a KOReader `.sdr` (`metadata.<ext>.lua`) sidecar string for seamless migration.
     */
    fun exportKoReaderLua(book: BookEntity, bookmarks: List<BookmarkEntity>): String {
        val loc = runCatching { Json.decodeFromString<Locator>(book.nativeLocatorJson) }.getOrNull() ?: Locator()
        val bmBlock = bookmarks.joinToString(",\n") { bm ->
            val safeExcerpt = bm.excerpt.replace("\"", "\\\"").replace("\n", " ")
            val safeNote = bm.note.replace("\"", "\\\"").replace("\n", " ")
            """        { ["chapter"] = "${bm.chapterTitle}", ["text"] = "$safeExcerpt", ["notes"] = "$safeNote" }"""
        }
        return """
            -- KOReader metadata sidecar exported by Krazy Reader
            return {
                ["percent_finished"] = ${book.progressFraction},
                ["last_xpointer"] = "${loc.cfi.ifBlank { "chapter:${loc.chapterIndex}:page:${loc.pageIndex}" }}",
                ["read_time"] = ${book.readingTimeMs / 1000},
                ["bookmarks"] = {
            $bmBlock
                },
            }
        """.trimIndent()
    }

    /**
     * Parses a KOReader `metadata.<ext>.lua` sidecar file to restore progress and bookmarks.
     */
    fun importKoReaderLua(luaText: String): KoReaderSyncPayload {
        val pct = Regex("""\["percent_finished"]\s*=\s*([0-9.]+)""")
            .find(luaText)?.groupValues?.get(1)?.toFloatOrNull()?.coerceIn(0f, 1f) ?: 0f
        val xpointer = Regex("""\["last_xpointer"]\s*=\s*"([^"]*)"""")
            .find(luaText)?.groupValues?.get(1).orEmpty()
        val bms = Regex("""\["chapter"]\s*=\s*"([^"]*)"[\s\S]*?\["text"]\s*=\s*"([^"]*)"""")
            .findAll(luaText)
            .map { it.groupValues[1] to it.groupValues[2] }
            .toList()
        return KoReaderSyncPayload(pct, xpointer, bms)
    }
}
