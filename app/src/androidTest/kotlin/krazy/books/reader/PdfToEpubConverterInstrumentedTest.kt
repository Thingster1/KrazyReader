package krazy.books.reader

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import krazy.books.reader.engine.common.SevenZipArchives
import krazy.books.reader.engine.fxl.PdfToEpubConverter
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.Locale

@RunWith(AndroidJUnit4::class)
class PdfToEpubConverterInstrumentedTest {

    @Test
    fun convertsGeneratedPdfToReadableEpubWithToc() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val pdfFile = File(context.cacheDir, "krazy_pdf_fixture.pdf")
        pdfFile.writeBytes(buildMinimalPdf())
        val epubFile = try {
            PdfToEpubConverter.convertToTempEpub(
                context = context,
                pdfUri = Uri.fromFile(pdfFile),
                title = "Fixture Book",
                author = "Fixture Author",
                folderWatcherDao = null
            )
        } finally {
            pdfFile.delete()
        }
        try {
            assertTrue(epubFile.isFile)
            assertTrue(epubFile.length() > 0L)
            SevenZipArchives.openFile(epubFile).use { archive ->
                assertEquals("mimetype", archive.entries.firstOrNull()?.path)
                val mimeEntry = archive.find("mimetype")
                assertNotNull(mimeEntry)
                assertEquals(
                    "application/epub+zip",
                    String(archive.read(mimeEntry!!), Charsets.US_ASCII).trim()
                )
                assertNotNull(archive.find("META-INF/container.xml"))
                val opfEntry = archive.find("OEBPS/content.opf")
                assertNotNull(opfEntry)
                val opf = String(archive.read(opfEntry!!), Charsets.UTF_8)
                assertTrue(opf.contains("chapter_0.xhtml"))
                assertTrue(opf.contains("chapter_1.xhtml"))
                val ncxEntry = archive.find("OEBPS/toc.ncx")
                assertNotNull(ncxEntry)
                val ncx = String(archive.read(ncxEntry!!), Charsets.UTF_8)
                assertTrue(ncx.contains("Chapter One"))
                assertTrue(ncx.contains("Chapter Two"))
            }
        } finally {
            epubFile.delete()
        }
    }

    private fun buildMinimalPdf(): ByteArray {
        val pageOne = """
            BT
            /F1 24 Tf
            72 750 Td
            (Chapter One) Tj
            /F1 11 Tf
            0 -40 Td
            (Body text for chapter one.) Tj
            ET
        """.trimIndent() + "\n"
        val pageTwo = """
            BT
            /F1 24 Tf
            72 750 Td
            (Chapter Two) Tj
            /F1 11 Tf
            0 -40 Td
            (Body text for chapter two.) Tj
            ET
        """.trimIndent() + "\n"

        val objects = listOf(
            "<< /Type /Catalog /Pages 2 0 R >>",
            "<< /Type /Pages /Kids [3 0 R 4 0 R] /Count 2 >>",
            "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] " +
                "/Resources << /Font << /F1 5 0 R >> >> /Contents 6 0 R >>",
            "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] " +
                "/Resources << /Font << /F1 5 0 R >> >> /Contents 7 0 R >>",
            "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>",
            streamObject(pageOne),
            streamObject(pageTwo)
        )

        val out = StringBuilder()
        out.append("%PDF-1.4\n")
        val offsets = IntArray(objects.size + 1)
        objects.forEachIndexed { idx, body ->
            offsets[idx + 1] = out.length
            out.append(idx + 1).append(" 0 obj\n").append(body).append("\nendobj\n")
        }
        val xrefOffset = out.length
        out.append("xref\n")
        out.append("0 ").append(objects.size + 1).append('\n')
        out.append("0000000000 65535 f \n")
        for (i in 1..objects.size) {
            out.append(String.format(Locale.US, "%010d 00000 n \n", offsets[i]))
        }
        out.append("trailer\n")
        out.append("<< /Size ").append(objects.size + 1).append(" /Root 1 0 R >>\n")
        out.append("startxref\n").append(xrefOffset).append("\n%%EOF\n")
        return out.toString().toByteArray(Charsets.US_ASCII)
    }

    private fun streamObject(content: String): String {
        val length = content.toByteArray(Charsets.US_ASCII).size
        return "<< /Length $length >>\nstream\n${content}endstream"
    }
}
