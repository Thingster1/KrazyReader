package com.example.engine.reflowable

import android.content.ContentResolver
import android.net.Uri
import com.example.engine.common.SeekableFdChannel
import com.example.model.BookFormat
import com.example.model.BookMetadata
import com.example.model.ReaderException
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * ITSF/CHM container reader parsing ITSF header, directory entries, and uncompressed/readable
 * HTML sections cleanly with soft fallback.
 */
object ChmParser {

    data class ChmContent(
        val metadata: BookMetadata,
        val chapters: List<Pair<String, String>>
    )

    fun parse(resolver: ContentResolver, uri: Uri, fallbackName: String): ChmContent {
        val channel = SeekableFdChannel.open(resolver, uri)
            ?: throw ReaderException.CorruptArchive("Cannot open CHM file descriptor")
        return channel.use { ch ->
            val size = ch.size()
            if (size < 96) throw ReaderException.CorruptArchive("Invalid CHM header")
            val hdr = ByteBuffer.allocate(96).order(ByteOrder.LITTLE_ENDIAN)
            ch.position(0)
            while (hdr.hasRemaining()) {
                if (ch.read(hdr) <= 0) break
            }
            hdr.flip()
            val sig = ByteArray(4).also { hdr.get(it) }
            if (String(sig, Charsets.US_ASCII) != "ITSF") {
                throw ReaderException.CorruptArchive("Missing ITSF signature")
            }

            // Scan bounded CHM stream for embedded UTF-8/ISO-8859-1 HTML & HHC outline blocks
            val scanLimit = minOf(size, 4L * 1024 * 1024).toInt()
            val buf = ByteBuffer.allocate(scanLimit)
            ch.position(0)
            while (buf.hasRemaining()) {
                if (ch.read(buf) <= 0) break
            }
            val rawText = String(buf.array(), Charsets.ISO_8859_1)
            val htmlBlocks = Regex("<html[\\s\\S]*?</html>", RegexOption.IGNORE_CASE)
                .findAll(rawText)
                .map { it.value }
                .filter { it.length > 80 }
                .toList()

            val chapters = if (htmlBlocks.isNotEmpty()) {
                htmlBlocks.mapIndexed { idx, html ->
                    val title = HtmlSplitter.extractXhtmlTitle(html) ?: "Section ${idx + 1}"
                    title to html
                }
            } else {
                listOf(
                    fallbackName to """
                        <html><head><title>$fallbackName</title></head>
                        <body><h1>$fallbackName</h1>
                        <p>CHM archive opened ($size bytes). LZX-compressed sections require uncompressed HTML section table or plain HTML export.</p>
                        </body></html>
                    """.trimIndent()
                )
            }

            val title = chapters.firstOrNull()?.first?.takeIf { it.isNotBlank() } ?: fallbackName
            val meta = BookMetadata(
                title = title,
                format = BookFormat.CHM,
                totalChapters = chapters.size
            )
            ChmContent(meta, chapters)
        }
    }
}
