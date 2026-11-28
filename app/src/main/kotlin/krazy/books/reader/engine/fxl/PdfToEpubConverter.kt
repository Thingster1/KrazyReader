package krazy.books.reader.engine.fxl

import android.content.Context
import android.net.Uri
import com.artifex.mupdf.fitz.Document
import com.artifex.mupdf.fitz.StructuredText
import krazy.books.reader.data.db.FolderWatcherDao
import krazy.books.reader.data.db.TempArtifactEntity
import krazy.books.reader.engine.common.BoundedStreams
import krazy.books.reader.engine.common.SevenZipArchives
import krazy.books.reader.engine.common.SevenZipOutputItem
import krazy.books.reader.engine.reflowable.HtmlSplitter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Converts a PDF into a temporary EPUB via MuPDF Fitz structured text + 7-Zip-JBinding,
 * breaking monolithic content cleanly on H1 and tracking temp artifacts for crash recovery.
 */
object PdfToEpubConverter {

    suspend fun convertToTempEpub(
        context: Context,
        pdfUri: Uri,
        title: String,
        author: String,
        folderWatcherDao: FolderWatcherDao?
    ): File = withContext(Dispatchers.IO) {
        val tempDir = File(context.cacheDir, "pdf_reflow").apply { mkdirs() }
        val outFile = File.createTempFile("reflow_", ".epub", tempDir)
        folderWatcherDao?.trackTempArtifact(TempArtifactEntity(outFile.absolutePath, pdfUri.toString()))

        var tempInputFile: File? = null
        val srcFile = if (pdfUri.scheme == "file" && !pdfUri.path.isNullOrBlank()) {
            File(pdfUri.path!!)
        } else {
            BoundedStreams.spoolToTempFileIfNeeded(context.contentResolver, pdfUri, context.cacheDir, "pdf_reflow_src_")
                .also { tempInputFile = it }
        }

        val chaptersHtml = mutableListOf<Pair<String, String>>()
        val fitzDoc = runCatching { Document.openDocument(srcFile.absolutePath) }.getOrNull()
        try {
            if (fitzDoc != null) {
                val total = fitzDoc.countPages()
                val bodyBuf = StringBuilder()
                for (p in 0 until total) {
                    val pageText = extractPageStructuredText(fitzDoc, p)
                    if (pageText.isNotEmpty()) {
                        val lines = pageText.lines().map { it.trim() }.filter { it.isNotEmpty() }
                        val maybeHeading = lines.firstOrNull()?.takeIf { it.length in 3..70 && !it.endsWith(".") }
                        if (maybeHeading != null) {
                            bodyBuf.append("<h1>${HtmlSplitter.escapeHtml(maybeHeading)}</h1>\n")
                            lines.drop(1).forEach { l ->
                                bodyBuf.append("<p>${HtmlSplitter.escapeHtml(l)}</p>\n")
                            }
                        } else {
                            lines.forEach { l ->
                                bodyBuf.append("<p>${HtmlSplitter.escapeHtml(l)}</p>\n")
                            }
                        }
                    }
                }
                val monolithic = HtmlSplitter.wrapHtml(title, "", bodyBuf.toString())
                chaptersHtml.addAll(HtmlSplitter.splitHtmlToChapters(monolithic, title))
            }
        } finally {
            runCatching { fitzDoc?.destroy() }
            runCatching { tempInputFile?.delete() }
        }

        if (chaptersHtml.isEmpty()) {
            chaptersHtml.add(
                title to HtmlSplitter.wrapHtml(
                    title,
                    "",
                    "<h1>${HtmlSplitter.escapeHtml(title)}</h1><p>No extractable text layer found in PDF.</p>"
                )
            )
        }

        writeEpubZip(outFile, title, author, chaptersHtml)
        outFile
    }

    private fun extractPageStructuredText(doc: Document, pageIndex: Int): String {
        val page = runCatching { doc.loadPage(pageIndex) }.getOrNull() ?: return ""
        var st: StructuredText? = null
        return try {
            st = page.toStructuredText()
            val sb = StringBuilder()
            val blocks = st?.blocks ?: return ""
            for (block in blocks) {
                val lines = block?.lines ?: continue
                for (line in lines) {
                    val chars = line?.chars ?: continue
                    for (ch in chars) sb.append(Character.toChars(ch.c))
                    sb.append('\n')
                }
                sb.append('\n')
            }
            sb.toString().trim()
        } catch (_: Throwable) {
            ""
        } finally {
            runCatching { st?.destroy() }
            runCatching { page.destroy() }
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
        return runCatching {
            context.contentResolver.openOutputStream(destinationUri)?.use { out ->
                tempEpub.inputStream().use { it.copyTo(out) }
            }
            true
        }.getOrDefault(false)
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

        java.io.FileOutputStream(outFile).use { fos ->
            java.util.zip.ZipOutputStream(fos).use { zos ->
                val mimeEntry = java.util.zip.ZipEntry("mimetype").apply {
                    method = java.util.zip.ZipEntry.STORED
                    size = mimeBytes.size.toLong()
                    compressedSize = mimeBytes.size.toLong()
                    val crc = java.util.zip.CRC32().apply { update(mimeBytes) }
                    setCrc(crc.value)
                }
                zos.putNextEntry(mimeEntry)
                zos.write(mimeBytes)
                zos.closeEntry()

                val containerEntry = java.util.zip.ZipEntry("META-INF/container.xml")
                zos.putNextEntry(containerEntry)
                zos.write(containerBytes)
                zos.closeEntry()

                for ((path, bytes, _) in chapterEntries) {
                    val entry = java.util.zip.ZipEntry(path)
                    zos.putNextEntry(entry)
                    zos.write(bytes)
                    zos.closeEntry()
                }

                val ncxEntry = java.util.zip.ZipEntry("OEBPS/toc.ncx")
                zos.putNextEntry(ncxEntry)
                zos.write(ncxBytes)
                zos.closeEntry()

                val opfEntry = java.util.zip.ZipEntry("OEBPS/content.opf")
                zos.putNextEntry(opfEntry)
                zos.write(opfBytes)
                zos.closeEntry()
            }
        }
    }
}
