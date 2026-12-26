package krazy.books.reader.services.sync

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Base64
import krazy.books.reader.data.db.BookEntity
import krazy.books.reader.data.db.BookmarkEntity
import krazy.books.reader.model.Locator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Headers
import okhttp3.MultipartBody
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
    ONEDRIVE("Microsoft OneDrive"),
    ONENOTE("Microsoft OneNote"),
    SUPABASE("Supabase")
}

data class KoReaderSyncPayload(
    val percentFinished: Float,
    val lastXpointer: String,
    val bookmarks: List<Pair<String, String>>
)

object BrowserBridge {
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

    suspend fun syncReadingData(
        provider: CloudProvider,
        endpointOrFolder: String,
        bearerToken: String,
        books: List<BookEntity>,
        bookmarks: List<BookmarkEntity>,
        supabaseApiKey: String = ""
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val notionNotesMd = buildString {
                val byBook = bookmarks.groupBy { it.bookId }
                byBook.forEach { (bId, bms) ->
                    val book = books.firstOrNull { it.id == bId }
                    append(
                        exportNotesAsNotionMarkdown(
                            bookTitle = book?.title ?: "Notes",
                            author = book?.author ?: "Reader",
                            bookmarks = bms
                        )
                    )
                    append("\n\n")
                }
            }
            val oneNoteHtml = exportNotesAsOneNoteHtml(
                bookTitle = if (books.size == 1) books.first().title else "Krazy Reader Notebook",
                author = if (books.size == 1) books.first().author else "Krazy Reader",
                bookmarks = bookmarks
            )
            val payload = buildString {
                append("{ \"exportedAt\": ${System.currentTimeMillis()}, \"books\": [")
                books.forEachIndexed { idx, b ->
                    if (idx > 0) append(",")
                    append(
                        """{"title":${json.encodeToString(b.title)},"author":${json.encodeToString(b.author)},"progress":${b.progressFraction},"locator":${json.encodeToString(b.nativeLocatorJson)}}"""
                    )
                }
                append("], \"bookmarkCount\": ${bookmarks.size}")
                append(", \"notionMarkdown\": ${json.encodeToString(notionNotesMd)}")
                if (provider == CloudProvider.ONEDRIVE) {
                    append(", \"oneNoteHtml\": ${json.encodeToString(oneNoteHtml)}")
                    append(", \"koreaderSidecars\": [")
                    books.forEachIndexed { idx, b ->
                        if (idx > 0) append(",")
                        val bms = bookmarks.filter { it.bookId == b.id }
                        append("""{"title":${json.encodeToString(b.title)},"lua":${json.encodeToString(exportKoReaderLua(b, bms))}}""")
                    }
                    append("]")
                }
                append(" }")
            }

            val targetUrl: String
            val method: String
            val body: okhttp3.RequestBody
            val reqHeaders = Headers.Builder()
            when (provider) {
                CloudProvider.CUSTOM_SERVER -> {
                    targetUrl = endpointOrFolder.trimEnd('/') + "/krazy_reader_sync.json"
                    method = "PUT"
                    body = payload.toRequestBody("application/json".toMediaType())
                }
                CloudProvider.GOOGLE_DRIVE -> {
                    targetUrl = "https://www.googleapis.com/upload/drive/v3/files?uploadType=multipart"
                    method = "POST"
                    body = MultipartBody.Builder("krazyReaderSyncBoundary")
                        .setType("multipart/related".toMediaType())
                        .addPart(
                            Headers.Builder().add("Content-Type", "application/json; charset=UTF-8").build(),
                            """{"name":"krazy_reader_sync.json","mimeType":"application/json"}"""
                                .toRequestBody("application/json; charset=UTF-8".toMediaType())
                        )
                        .addPart(
                            Headers.Builder().add("Content-Type", "application/json; charset=UTF-8").build(),
                            payload.toRequestBody("application/json; charset=UTF-8".toMediaType())
                        )
                        .build()
                }
                CloudProvider.ONEDRIVE -> {
                    targetUrl = "https://graph.microsoft.com/v1.0/me/drive/root:/KrazyReader/krazy_reader_sync.json:/content"
                    method = "PUT"
                    body = payload.toRequestBody("application/json".toMediaType())
                }
                CloudProvider.ONENOTE -> {
                    targetUrl = "https://graph.microsoft.com/v1.0/me/onenote/pages"
                    method = "POST"
                    body = oneNoteHtml.toRequestBody("text/html".toMediaType())
                }
                CloudProvider.SUPABASE -> {
                    val baseUrl = endpointOrFolder.trimEnd('/')
                    val tableUrl = if (baseUrl.endsWith("/rest/v1/reader_sync")) {
                        baseUrl
                    } else {
                        "$baseUrl/rest/v1/reader_sync"
                    }
                    val userId = supabaseUserId(bearerToken)
                    require(supabaseApiKey.isNotBlank()) { "Enter the Supabase anon key." }
                    targetUrl = "$tableUrl?on_conflict=user_id"
                    method = "POST"
                    body = """{"user_id":${json.encodeToString(userId)},"exported_at":${System.currentTimeMillis()},"payload":$payload}"""
                        .toRequestBody("application/json".toMediaType())
                    reqHeaders.add("apikey", supabaseApiKey)
                    reqHeaders.add("Prefer", "resolution=merge-duplicates,return=minimal")
                }
            }
            if (bearerToken.isNotBlank()) reqHeaders.add("Authorization", "Bearer $bearerToken")
            val req = Request.Builder()
                .url(targetUrl)
                .headers(reqHeaders.build())
                .method(method, body)
                .build()

            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("${provider.label} returned HTTP ${resp.code}")
                val extra = when (provider) {
                    CloudProvider.ONEDRIVE -> " (Notion, OneNote & KOReader bundle)"
                    CloudProvider.ONENOTE -> " (notes page)"
                    else -> ""
                }
                "Synced ${books.size} books and ${bookmarks.size} notes to ${provider.label}$extra"
            }
        }
    }

    private fun supabaseUserId(accessToken: String): String {
        val payload = accessToken.split('.').getOrNull(1)
            ?: error("Enter a Supabase user access token.")
        val decoded = runCatching {
            Base64.decode(
                payload,
                Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING
            ).toString(Charsets.UTF_8)
        }.getOrElse { throw IllegalArgumentException("Supabase access token is not a valid JWT.", it) }
        return runCatching {
            Json.parseToJsonElement(decoded).jsonObject["sub"]?.jsonPrimitive?.content
                ?.takeIf { it.isNotBlank() }
        }.getOrNull() ?: error("Supabase access token is missing its user ID.")
    }

    data class NoteStyleMeta(
        val title: String = "",
        val bgColorHex: Long? = null,
        val textColorHex: Long? = null,
        val highlightColorHex: Long? = null
    )

    fun encodeNotePayload(meta: NoteStyleMeta, bodyMarkdown: String): String {
        val cleanBody = bodyMarkdown.trimEnd()
        val hasMeta = meta.title.isNotBlank() ||
            meta.bgColorHex != null ||
            meta.textColorHex != null ||
            meta.highlightColorHex != null
        if (!hasMeta) return cleanBody
        return buildString {
            append("---krazy-note---\n")
            if (meta.title.isNotBlank()) append("title=${meta.title.replace("\n", " ")}\n")
            meta.bgColorHex?.let { append("bg=${String.format("0x%08X", it)}\n") }
            meta.textColorHex?.let { append("text=${String.format("0x%08X", it)}\n") }
            meta.highlightColorHex?.let { append("hl=${String.format("0x%08X", it)}\n") }
            append("---end-note---\n")
            append(cleanBody)
        }
    }

    fun decodeNotePayload(rawNote: String): Pair<NoteStyleMeta, String> {
        if (!rawNote.startsWith("---krazy-note---\n")) {
            return NoteStyleMeta() to rawNote
        }
        val endIdx = rawNote.indexOf("\n---end-note---\n")
        if (endIdx < 0) return NoteStyleMeta() to rawNote
        val headerBlock = rawNote.substring("---krazy-note---\n".length, endIdx)
        val body = rawNote.substring(endIdx + "\n---end-note---\n".length)
        var title = ""
        var bg: Long? = null
        var text: Long? = null
        var hl: Long? = null
        headerBlock.lineSequence().forEach { line ->
            val eq = line.indexOf('=')
            if (eq > 0) {
                val k = line.substring(0, eq).trim()
                val v = line.substring(eq + 1).trim()
                when (k) {
                    "title" -> title = v
                    "bg" -> bg = v.removePrefix("0x").toLongOrNull(16)
                    "text" -> text = v.removePrefix("0x").toLongOrNull(16)
                    "hl" -> hl = v.removePrefix("0x").toLongOrNull(16)
                }
            }
        }
        return NoteStyleMeta(title, bg, text, hl) to body
    }

    fun exportNotesAsNotionMarkdown(
        bookTitle: String,
        author: String,
        bookmarks: List<BookmarkEntity>
    ): String = buildString {
        append("# ${bookTitle.ifBlank { "Krazy Reader Notes" }}\n")
        if (author.isNotBlank()) append("_By ${author}_\n\n")
        bookmarks.forEach { bm ->
            val (meta, body) = decodeNotePayload(bm.note)
            val heading = meta.title.ifBlank { bm.chapterTitle }.ifBlank { "Note" }
            append("## $heading\n")
            if (bm.excerpt.isNotBlank() && bm.excerpt != body.take(bm.excerpt.length)) {
                append("> ${bm.excerpt.replace("\n", "\n> ")}\n\n")
            }
            if (body.isNotBlank()) {
                append(body.trim())
                append("\n\n")
            }
        }
    }.trimEnd()

    fun importNotionMarkdownNotes(mdText: String): List<Pair<String, String>> {
        val trimmed = mdText.trim()
        if (trimmed.isBlank()) return emptyList()
        val sections = mutableListOf<Pair<String, StringBuilder>>()
        var currentTitle = "Imported Note"
        var currentBody = StringBuilder()

        trimmed.lineSequence().forEach { line ->
            val hMatch = Regex("^(#{1,2})\\s+(.+)$").matchEntire(line.trim())
            if (hMatch != null) {
                if (currentBody.isNotBlank()) {
                    sections.add(currentTitle to currentBody)
                    currentBody = StringBuilder()
                }
                currentTitle = hMatch.groupValues[2].trim()
            } else {
                if (currentBody.isNotEmpty()) currentBody.append('\n')
                currentBody.append(line)
            }
        }
        if (currentBody.isNotBlank() || sections.isEmpty()) {
            sections.add(currentTitle to currentBody)
        }
        return sections
            .map { (t, b) -> t to b.toString().trim() }
            .filter { it.first.isNotBlank() || it.second.isNotBlank() }
    }

    fun exportNotesAsOneNoteHtml(
        bookTitle: String,
        author: String,
        bookmarks: List<BookmarkEntity>
    ): String {
        fun esc(s: String) = s
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")
        val bodyHtml = buildString {
            append("<h1>${esc(bookTitle)}</h1>")
            if (author.isNotBlank()) append("<p><em>${esc(author)}</em></p>")
            bookmarks.forEach { bm ->
                val (meta, body) = decodeNotePayload(bm.note)
                val title = meta.title.ifBlank { bm.chapterTitle }
                val bgCss = meta.bgColorHex?.let { String.format("#%06X", it and 0xFFFFFF) } ?: "#FFFFFF"
                val fgCss = meta.textColorHex?.let { String.format("#%06X", it and 0xFFFFFF) } ?: "#0F172A"
                append("""<div style="background:$bgCss;color:$fgCss;padding:10px;margin:8px 0;border:1px solid #CBD5E1;">""")
                append("<h2>${esc(title)}</h2>")
                if (bm.excerpt.isNotBlank()) append("<blockquote>${esc(bm.excerpt)}</blockquote>")
                body.lineSequence().forEach { p ->
                    if (p.isNotBlank()) append("<p>${esc(p)}</p>")
                }
                append("</div>")
            }
        }
        return "<!DOCTYPE html><html><head><meta charset=\"utf-8\"/><title>${esc(bookTitle)}</title></head><body>$bodyHtml</body></html>"
    }

    fun exportKoReaderLua(book: BookEntity, bookmarks: List<BookmarkEntity>): String {
        val loc = runCatching { Json.decodeFromString<Locator>(book.nativeLocatorJson) }.getOrNull() ?: Locator()
        val bmBlock = bookmarks.joinToString(",\n") { bm ->
            val (_, decodedBody) = decodeNotePayload(bm.note)
            val safeExcerpt = bm.excerpt.replace("\"", "\\\"").replace("\n", " ")
            val safeNote = decodedBody.replace("\"", "\\\"").replace("\n", " ")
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
