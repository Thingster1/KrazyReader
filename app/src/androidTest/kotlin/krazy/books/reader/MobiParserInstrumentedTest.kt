package krazy.books.reader

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import krazy.books.reader.engine.reflowable.MobiParser
import krazy.books.reader.model.BookFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class MobiParserInstrumentedTest {

    @Test
    fun extractsMetadataAndCoverFromMobiFixture() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val testContext = InstrumentationRegistry.getInstrumentation().context
        val mobiFile = File(context.cacheDir, "sample-cp1252.mobi")
        testContext.assets.open("sample-cp1252.mobi").use { input ->
            mobiFile.outputStream().use { output -> input.copyTo(output) }
        }
        try {
            val result = MobiParser.extractMetadataOnly(
                resolver = context.contentResolver,
                uri = Uri.fromFile(mobiFile),
                fallbackName = "Fallback",
                cacheDir = context.cacheDir
            )
            assertTrue(result.metadata.title.isNotBlank())
            assertTrue(result.metadata.title != "Fallback")
            assertEquals(BookFormat.MOBI, result.metadata.format)
            assertTrue(result.metadata.author.contains("Bartek"))
            val cover = result.coverBytes
            assertNotNull(cover)
            assertTrue(cover!!.isNotEmpty())
            val isJpeg = cover.size >= 3 &&
                cover[0] == 0xFF.toByte() &&
                cover[1] == 0xD8.toByte() &&
                cover[2] == 0xFF.toByte()
            val isPng = cover.size >= 8 &&
                cover[0] == 0x89.toByte() &&
                cover[1] == 0x50.toByte()
            assertTrue(isJpeg || isPng)
        } finally {
            mobiFile.delete()
        }
    }
}
