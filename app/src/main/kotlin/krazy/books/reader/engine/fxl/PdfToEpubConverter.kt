package krazy.books.reader.engine.fxl

import android.content.Context
import android.net.Uri
import com.artifex.mupdf.fitz.Document
import com.artifex.mupdf.fitz.Font
import com.artifex.mupdf.fitz.Image
import com.artifex.mupdf.fitz.Matrix
import com.artifex.mupdf.fitz.Point
import com.artifex.mupdf.fitz.Quad
import com.artifex.mupdf.fitz.Rect
import com.artifex.mupdf.fitz.StructuredTextWalker
import krazy.books.reader.data.db.FolderWatcherDao
import krazy.books.reader.data.db.TempArtifactEntity
import krazy.books.reader.engine.common.BoundedStreams
import krazy.books.reader.engine.common.SevenZipArchives
import krazy.books.reader.engine.common.SevenZipOutputItem
import krazy.books.reader.engine.reflowable.HtmlSplitter
import krazy.books.reader.model.ReaderException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import java.util.UUID
import kotlin.math.roundToInt

/**
 * Converts a PDF into a temporary EPUB via MuPDF Fitz structured text + 7-Zip-JBinding,
 * detecting headings from font metrics and tracking temp artifacts for crash recovery.
 */
object PdfToEpubConverter {

    internal data class PdfTextLine(
        val text: String,
        val fontSize: Float,
        val bold: Boolean
    )

    suspend fun convertToTempEpub(
        context: Context,
        pdfUri: Uri,
        title: String,
        author: String,
        folderWatcherDao: FolderWatcherDao?
    ): File = withContext(Dispatchers.IO) {
        val tempDir = File(context.cacheDir, "pdf_reflow").apply { mkdirs() }
        val dao = folderWatcherDao
        var tempInputFile: File? = null
        var stagingFile: File? = null
        var finalFile: File? = null
        var succeeded = false
        try {
            val srcFile = if (pdfUri.scheme == "file" && !pdfUri.path.isNullOrBlank()) {
                File(pdfUri.path!!)
            } else {
                BoundedStreams.spoolToTempFileIfNeeded(context.contentResolver, pdfUri, context.cacheDir, "pdf_reflow_src_")
                    .also { tempInputFile = it }
            }
            if (!srcFile.isFile || srcFile.length() <= 0L) {
                throw ReaderException.NativeParserFailure("PDF file is missing or empty: $pdfUri")
            }

            val chaptersHtml = extractChapters(srcFile, title)

            val stage = File.createTempFile("reflow_stage_", ".epub", tempDir)
            stagingFile = stage
            writeEpubZip(stage, title, author, chaptersHtml)
            validateEpub(stage)

            val target = File(tempDir, "reflow_${UUID.randomUUID()}.epub")
            if (!stage.renameTo(target)) {
                throw ReaderException.CorruptArchive("Could not finalize generated EPUB: rename failed")
            }
            stagingFile = null
            finalFile = target
            dao?.trackTempArtifact(TempArtifactEntity(target.absolutePath, pdfUri.toString()))
            succeeded = true
            target
        } catch (t: Throwable) {
            runCatching { stagingFile?.delete() }
            finalFile?.let { failed ->
                runCatching { failed.delete() }
                runCatching { dao?.deleteTempArtifact(failed.absolutePath) }
            }
            throw t
        } finally {
            if (!succeeded) {
                runCatching { stagingFile?.delete() }
                runCatching { finalFile?.delete() }
            }
            runCatching { tempInputFile?.delete() }
        }
    }

    private fun extractChapters(srcFile: File, title: String): List<Pair<String, String>> {
        val fitzDoc: Document? = try {
            Document.openDocument(srcFile.absolutePath)
        } catch (t: Throwable) {
            throw ReaderException.NativeParserFailure(
                "Could not open PDF: ${t.message ?: t.javaClass.simpleName}",
                t
            )
        }
        if (fitzDoc == null) {
            throw ReaderException.NativeParserFailure("Could not open PDF: unsupported or damaged document")
        }
        try {
            val needsPassword = try {
                fitzDoc.needsPassword()
            } catch (t: Throwable) {
                throw ReaderException.NativeParserFailure(
                    "Could not inspect PDF encryption: ${t.message ?: t.javaClass.simpleName}",
                    t
                )
            }
            if (needsPassword) {
                throw ReaderException.NativeParserFailure("PDF is encrypted and requires a password")
            }

            val total = try {
                fitzDoc.countPages()
            } catch (t: Throwable) {
                throw ReaderException.NativeParserFailure(
                    "Could not count PDF pages: ${t.message ?: t.javaClass.simpleName}",
                    t
                )
            }
            if (total <= 0) {
                throw ReaderException.NativeParserFailure("PDF contains no pages")
            }

            val pages = ArrayList<List<List<PdfTextLine>>>(total)
            for (p in 0 until total) {
                pages.add(extractPageLines(fitzDoc, p))
            }
            val allLines = pages.flatten().flatten()
            if (allLines.isEmpty()) {
                throw ReaderException.UnsupportedFormat(
                    "PDF appears to be scanned; no extractable text layer detected"
                )
            }
            val chapters = buildEpubChapters(title, pages)
            if (chapters.isEmpty()) {
                throw ReaderException.NativeParserFailure("PDF produced no reflowable chapters")
            }
            return chapters
        } finally {
            runCatching { fitzDoc.destroy() }
        }
    }

    private fun extractPageLines(doc: Document, pageIndex: Int): List<List<PdfTextLine>> {
        val page = try {
            doc.loadPage(pageIndex)
        } catch (t: Throwable) {
            throw ReaderException.NativeParserFailure(
                "Failed to load PDF page ${pageIndex + 1}: ${t.message ?: t.javaClass.simpleName}",
                t
            )
        } ?: throw ReaderException.NativeParserFailure("Failed to load PDF page ${pageIndex + 1}")

        val collector = PageTextCollector()
        try {
            val structured = try {
                page.toStructuredText()
            } catch (t: Throwable) {
                throw ReaderException.NativeParserFailure(
                    "Failed to read text on PDF page ${pageIndex + 1}: ${t.message ?: t.javaClass.simpleName}",
                    t
                )
            }
            if (structured == null) {
                throw ReaderException.NativeParserFailure("PDF page ${pageIndex + 1} produced no text structure")
            }
            try {
                structured.walk(collector)
            } catch (t: Throwable) {
                throw ReaderException.NativeParserFailure(
                    "Failed to render PDF page ${pageIndex + 1}: ${t.message ?: t.javaClass.simpleName}",
                    t
                )
            } finally {
                runCatching { structured.destroy() }
            }
        } finally {
            runCatching { page.destroy() }
        }
        return collector.blocks
    }

    private fun buildEpubChapters(
        title: String,
        pages: List<List<List<PdfTextLine>>>
    ): List<Pair<String, String>> {
        val bodySize = determineBodyFontSize(pages.flatten().flatten())
        val body = StringBuilder()
        for (page in pages) {
            for (block in page) {
                val paragraph = StringBuilder()
                fun flushParagraph() {
                    if (paragraph.isNotEmpty()) {
                        body.append("<p>").append(HtmlSplitter.escapeHtml(paragraph.toString())).append("</p>\n")
                        paragraph.setLength(0)
                    }
                }
                for (line in block) {
                    val level = headingLevelFor(line, bodySize)
                    if (level != null) {
                        flushParagraph()
                        body.append("<h").append(level).append('>')
                            .append(HtmlSplitter.escapeHtml(line.text))
                            .append("</h").append(level).append(">\n")
                    } else {
                        if (paragraph.isNotEmpty()) paragraph.append(' ')
                        paragraph.append(line.text)
                    }
                }
                flushParagraph()
            }
        }
        val monolithic = HtmlSplitter.wrapHtml(title, "", body.toString())
        return HtmlSplitter.splitHtmlToChapters(monolithic, title)
    }

    private fun determineBodyFontSize(lines: List<PdfTextLine>): Float {
        if (lines.isEmpty()) return 0f
        val weightBySize = HashMap<Int, Int>()
        for (line in lines) {
            if (line.fontSize <= 0f) continue
            val key = (line.fontSize * 2f).roundToInt()
            weightBySize[key] = (weightBySize[key] ?: 0) + line.text.length
        }
        val best = weightBySize.maxByOrNull { it.value } ?: return 0f
        return best.key / 2f
    }

    internal fun headingLevelFor(line: PdfTextLine, bodySize: Float): Int? {
        val text = line.text.trim()
        if (text.length !in 2..120) return null
        val last = text.last()
        if (last == '.' || last == ',' || last == ';') return null
        val ratio = if (bodySize > 0f && line.fontSize > 0f) line.fontSize / bodySize else 1f
        val isHeading = ratio >= 1.18f || (line.bold && ratio >= 0.9f && text.length <= 90)
        if (!isHeading) return null
        return when {
            ratio >= 1.5f -> 1
            ratio >= 1.25f -> 2
            else -> 3
        }
    }

    private class PageTextCollector : StructuredTextWalker {
        val blocks = mutableListOf<MutableList<PdfTextLine>>()
        private var currentBlock: MutableList<PdfTextLine>? = null
        private val currentLine = StringBuilder()
        private var currentLineSize = 0f
        private var currentLineBold = false
        private var lastFont: Font? = null
        private var lastFontBold = false

        override fun onImageBlock(bbox: Rect?, transform: Matrix?, image: Image?) = Unit

        override fun beginTextBlock(bbox: Rect?) {
            val block = mutableListOf<PdfTextLine>()
            blocks.add(block)
            currentBlock = block
        }

        override fun endTextBlock() {
            finishLine()
            currentBlock = null
        }

        override fun beginLine(bbox: Rect?, wmode: Int, dir: Point?) {
            finishLine()
            currentLine.setLength(0)
            currentLineSize = 0f
            currentLineBold = false
        }

        override fun endLine() {
            finishLine()
        }

        override fun onChar(unicode: Int, origin: Point?, font: Font?, size: Float, quad: Quad?) {
            if (unicode <= 0) return
            val ch = runCatching { String(Character.toChars(unicode)) }.getOrNull() ?: return
            currentLine.append(ch)
            if (size > currentLineSize) currentLineSize = size
            if (font !== lastFont) {
                lastFont = font
                val name = runCatching { font?.name }.getOrNull()?.lowercase(Locale.ROOT).orEmpty()
                lastFontBold = name.contains("bold") ||
                    name.contains("black") ||
                    name.contains("heavy") ||
                    name.contains("semibold") ||
                    name.contains("demi")
            }
            if (lastFontBold) currentLineBold = true
        }

        private fun finishLine() {
            if (currentLine.isEmpty()) return
            val text = currentLine.toString().replace(Regex("\\s+"), " ").trim()
            currentLine.setLength(0)
            if (text.isNotEmpty()) {
                currentBlock?.add(PdfTextLine(text, currentLineSize, currentLineBold))
            }
            currentLineSize = 0f
            currentLineBold = false
        }
    }

    suspend fun cleanupCrashOrphans(folderWatcherDao: FolderWatcherDao) = withContext(Dispatchers.IO) {
        val orphans = folderWatcherDao.getAllTempArtifacts()
        for (art in orphans) {
            runCatching { File(art.filePath).delete() }
            folderWatcherDao.deleteTempArtifact(art.filePath)
        }
    }

    suspend fun deleteTempEpub(file: File, folderWatcherDao: FolderWatcherDao?) = withContext(Dispatchers.IO) {
        runCatching { file.delete() }
        folderWatcherDao?.deleteTempArtifact(file.absolutePath)
    }

    fun copyEpubToUri(context: Context, tempEpub: File, destinationUri: Uri): Boolean {
        if (!tempEpub.isFile || tempEpub.length() <= 0L) return false
        return try {
            val output = context.contentResolver.openOutputStream(destinationUri) ?: return false
            var copied = 0L
            output.use { out ->
                tempEpub.inputStream().use { input ->
                    copied = input.copyTo(out)
                }
                out.flush()
            }
            copied > 0L
        } catch (_: Throwable) {
            false
        }
    }

    private fun validateEpub(file: File) {
        if (!file.isFile || file.length() <= 0L) {
            throw ReaderException.CorruptArchive("Generated EPUB is empty")
        }
        SevenZipArchives.openFile(file).use { archive ->
            val entries = archive.entries
            if (entries.isEmpty()) {
                throw ReaderException.CorruptArchive("Generated EPUB has no entries")
            }
            if (entries.first().path != "mimetype") {
                throw ReaderException.CorruptArchive("Generated EPUB must start with the mimetype entry")
            }
            val mimeEntry = archive.find("mimetype")
                ?: throw ReaderException.CorruptArchive("Generated EPUB missing mimetype")
            val mimeText = String(archive.read(mimeEntry), Charsets.US_ASCII).trim()
            if (mimeText != "application/epub+zip") {
                throw ReaderException.CorruptArchive("Generated EPUB has invalid mimetype: $mimeText")
            }
            if (archive.find("META-INF/container.xml") == null) {
                throw ReaderException.CorruptArchive("Generated EPUB missing container.xml")
            }
            if (archive.find("OEBPS/content.opf") == null) {
                throw ReaderException.CorruptArchive("Generated EPUB missing content.opf")
            }
            if (archive.find("OEBPS/toc.ncx") == null) {
                throw ReaderException.CorruptArchive("Generated EPUB missing toc.ncx")
            }
        }
    }

    private fun writeEpubZip(
        outFile: File,
        title: String,
        author: String,
        chapters: List<Pair<String, String>>
    ) {
        val mimeBytes = "application/epub+zip".toByteArray(Charsets.US_ASCII)
        val containerBytes = """
            <?xml version="1.0" encoding="UTF-8"?>
            <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
              <rootfiles>
                <rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/>
              </rootfiles>
            </container>
        """.trimIndent().toByteArray(Charsets.UTF_8)

        val manifestItems = StringBuilder()
        val spineItems = StringBuilder()
        val navPoints = StringBuilder()

        val chapterEntries = mutableListOf<Triple<String, ByteArray, String>>()
        chapters.forEachIndexed { idx, (chTitle, chHtml) ->
            val fileName = "chapter_$idx.xhtml"
            val htmlBytes = chHtml.toByteArray(Charsets.UTF_8)
            chapterEntries.add(Triple("OEBPS/$fileName", htmlBytes, chTitle))

            manifestItems.append("""<item id="ch_$idx" href="$fileName" media-type="application/xhtml+xml"/>""").append('\n')
            spineItems.append("""<itemref idref="ch_$idx"/>""").append('\n')
            navPoints.append(
                """
                <navPoint id="nav_$idx" playOrder="${idx + 1}">
                  <navLabel><text>${HtmlSplitter.escapeHtml(chTitle)}</text></navLabel>
                  <content src="$fileName"/>
                </navPoint>
                """.trimIndent()
            ).append('\n')
        }

        val ncxBytes = """
            <?xml version="1.0" encoding="UTF-8"?>
            <ncx xmlns="http://www.daisy.org/z3986/2005/ncx/" version="2005-1">
              <head><meta name="dtb:uid" content="krazy-reflow"/></head>
              <docTitle><text>${HtmlSplitter.escapeHtml(title)}</text></docTitle>
              <navMap>$navPoints</navMap>
            </ncx>
        """.trimIndent().toByteArray(Charsets.UTF_8)

        val opfBytes = """
            <?xml version="1.0" encoding="UTF-8"?>
            <package xmlns="http://www.idpf.org/2007/opf" unique-identifier="uid" version="2.0">
              <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
                <dc:title>${HtmlSplitter.escapeHtml(title)}</dc:title>
                <dc:creator>${HtmlSplitter.escapeHtml(author)}</dc:creator>
                <dc:identifier id="uid">krazy-reflow</dc:identifier>
              </metadata>
              <manifest>
                <item id="ncx" href="toc.ncx" media-type="application/x-dtbncx+xml"/>
                $manifestItems
              </manifest>
              <spine toc="ncx">
                $spineItems
              </spine>
            </package>
        """.trimIndent().toByteArray(Charsets.UTF_8)

        val entries = mutableListOf<SevenZipOutputItem>()
        entries.add(SevenZipOutputItem("mimetype", mimeBytes))
        entries.add(SevenZipOutputItem("META-INF/container.xml", containerBytes))
        for ((path, bytes, _) in chapterEntries) {
            entries.add(SevenZipOutputItem(path, bytes))
        }
        entries.add(SevenZipOutputItem("OEBPS/toc.ncx", ncxBytes))
        entries.add(SevenZipOutputItem("OEBPS/content.opf", opfBytes))
        SevenZipArchives.writeZip(outFile, entries)
    }
}
