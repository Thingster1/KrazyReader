package com.example.engine.fxl

import android.content.Context
import android.net.Uri
import com.example.data.db.FolderWatcherDao
import com.example.data.db.TempArtifactEntity
import com.example.engine.reflowable.HtmlSplitter
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Converts a PDF into a temporary EPUB for ReflowableViewer (PDF Reflow),
 * preserving headings/paragraphs (breaking monolithic content on H1),
 * tracking temp files for crash recovery, and allowing optional user save on exit.
 */
object PdfToEpubConverter {

    suspend fun convertToTempEpub(
        context: Context,
        pdfUri: Uri,
        title: String,
        author: String,
        folderWatcherDao: FolderWatcherDao?
    ): File = withContext(Dispatchers.IO) {
        PDFBoxResourceLoader.init(context.applicationContext)
        val tempDir = File(context.cacheDir, "pdf_reflow").apply { mkdirs() }
        val outFile = File.createTempFile("reflow_", ".epub", tempDir)
        folderWatcherDao?.trackTempArtifact(TempArtifactEntity(outFile.absolutePath, pdfUri.toString()))

        val chaptersHtml = mutableListOf<Pair<String, String>>()
        context.contentResolver.openInputStream(pdfUri)?.use { stream ->
            PDDocument.load(stream).use { doc ->
                val stripper = PDFTextStripper()
                val total = doc.numberOfPages
                val bodyBuf = StringBuilder()
                for (p in 1..total) {
                    stripper.startPage = p
                    stripper.endPage = p
                    val pageText = stripper.getText(doc).trim()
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
        }

        if (chaptersHtml.isEmpty()) {
            chaptersHtml.add(title to HtmlSplitter.wrapHtml(title, "", "<h1>${HtmlSplitter.escapeHtml(title)}</h1><p>No extractable text layer found in PDF.</p>"))
        }

        writeEpubZip(outFile, title, author, chaptersHtml)
        outFile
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
        ZipOutputStream(FileOutputStream(outFile)).use { zos ->
            // mimetype uncompressed first entry per EPUB spec
            val mimeBytes = "application/epub+zip".toByteArray(Charsets.US_ASCII)
            val mimeEntry = ZipEntry("mimetype").apply {
                method = ZipEntry.STORED
                size = mimeBytes.size.toLong()
                compressedSize = mimeBytes.size.toLong()
                crc = java.util.zip.CRC32().apply { update(mimeBytes) }.value
            }
            zos.putNextEntry(mimeEntry)
            zos.write(mimeBytes)
            zos.closeEntry()

            // META-INF/container.xml
            zos.putNextEntry(ZipEntry("META-INF/container.xml"))
            zos.write(
                """
                <?xml version="1.0" encoding="UTF-8"?>
                <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
                  <rootfiles>
                    <rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/>
                  </rootfiles>
                </container>
                """.trimIndent().toByteArray(Charsets.UTF_8)
            )
            zos.closeEntry()

            // Chapters
            val manifestItems = StringBuilder()
            val spineItems = StringBuilder()
            val navPoints = StringBuilder()

            chapters.forEachIndexed { idx, (chTitle, chHtml) ->
                val fileName = "chapter_$idx.xhtml"
                zos.putNextEntry(ZipEntry("OEBPS/$fileName"))
                zos.write(chHtml.toByteArray(Charsets.UTF_8))
                zos.closeEntry()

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

            // OEBPS/toc.ncx
            zos.putNextEntry(ZipEntry("OEBPS/toc.ncx"))
            zos.write(
                """
                <?xml version="1.0" encoding="UTF-8"?>
                <ncx xmlns="http://www.daisy.org/z3986/2005/ncx/" version="2005-1">
                  <head><meta name="dtb:uid" content="folio-reflow"/></head>
                  <docTitle><text>${HtmlSplitter.escapeHtml(title)}</text></docTitle>
                  <navMap>$navPoints</navMap>
                </ncx>
                """.trimIndent().toByteArray(Charsets.UTF_8)
            )
            zos.closeEntry()

            // OEBPS/content.opf
            zos.putNextEntry(ZipEntry("OEBPS/content.opf"))
            zos.write(
                """
                <?xml version="1.0" encoding="UTF-8"?>
                <package xmlns="http://www.idpf.org/2007/opf" unique-identifier="uid" version="2.0">
                  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
                    <dc:title>${HtmlSplitter.escapeHtml(title)}</dc:title>
                    <dc:creator>${HtmlSplitter.escapeHtml(author)}</dc:creator>
                    <dc:identifier id="uid">folio-reflow</dc:identifier>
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
            )
            zos.closeEntry()
        }
    }
}
