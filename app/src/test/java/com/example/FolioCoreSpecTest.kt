package com.example

import androidx.compose.ui.graphics.Color
import com.example.data.db.BookEntity
import com.example.engine.common.NaturalOrderComparator
import com.example.engine.reflowable.ContrastAndTexture
import com.example.engine.reflowable.HtmlSplitter
import com.example.model.BookFormat
import com.example.model.FormatSniffer
import com.example.model.RflSettings
import com.example.model.SettingValue
import com.example.model.ToolbarSettings
import com.example.services.security.SecurityManager
import com.example.services.sync.CloudSyncManager
import com.example.ui.reader.viewers.ConditionalCutPaste
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FolioCoreSpecTest {

    @Test
    fun `magic byte sniffing identifies PDF CHM DJVU CB7 CBR and MOBI`() {
        assertEquals(BookFormat.PDF, FormatSniffer.sniffMagicBytes("%PDF-1.7".toByteArray()))
        assertEquals(BookFormat.CHM, FormatSniffer.sniffMagicBytes("ITSF\u0003\u0000".toByteArray()))
        assertEquals(BookFormat.DJVU, FormatSniffer.sniffMagicBytes("AT&TFORM1234DJVU".toByteArray()))
        assertEquals(
            BookFormat.CB7,
            FormatSniffer.sniffMagicBytes(byteArrayOf(0x37, 0x7A, 0xBC.toByte(), 0xAF.toByte(), 0x27, 0x1C))
        )
        assertEquals(BookFormat.CBR, FormatSniffer.sniffMagicBytes("Rar!\u001A\u0007".toByteArray()))
        val mobiHeader = ByteArray(72)
        "BOOKMOBI".toByteArray(Charsets.US_ASCII).copyInto(mobiHeader, 60)
        assertEquals(BookFormat.MOBI, FormatSniffer.sniffMagicBytes(mobiHeader))
    }

    @Test
    fun `natural order comparator sorts comic pages naturally`() {
        val sorted = listOf("page10.jpg", "page2.jpg", "page1.jpg", "page20.jpg")
            .sortedWith(NaturalOrderComparator)
        assertEquals(listOf("page1.jpg", "page2.jpg", "page10.jpg", "page20.jpg"), sorted)
    }

    @Test
    fun `contrast solver guarantees at least 4_5 to 1 ratio on light and dark backgrounds`() {
        val lightBg = Color(0xFFF3EAD6)
        val darkBg = Color(0xFF182230)
        val midBg = Color(0xFF64748B)
        assertTrue(ContrastAndTexture.contrastRatio(ContrastAndTexture.accessibleTextColor(lightBg), lightBg) >= 4.5)
        assertTrue(ContrastAndTexture.contrastRatio(ContrastAndTexture.accessibleTextColor(darkBg), darkBg) >= 4.5)
        assertTrue(ContrastAndTexture.contrastRatio(ContrastAndTexture.accessibleTextColor(midBg), midBg) >= 4.5)
    }

    @Test
    fun `monolithic HTML splits on H1 and byte threshold`() {
        val html = """
            <html><head><title>Monolith</title></head><body>
            <h1>Chapter One</h1><p>First section text.</p>
            <h1>Chapter Two</h1><p>Second section text.</p>
            </body></html>
        """.trimIndent()
        val chapters = HtmlSplitter.splitHtmlToChapters(html, "Fallback", byteThreshold = 64 * 1024)
        assertEquals(2, chapters.size)
        assertEquals("Chapter One", chapters[0].first)
        assertEquals("Chapter Two", chapters[1].first)
    }

    @Test
    fun `toc font bump adds 8sp over 12sp base and scales down by 5 percent steps`() {
        val hiddenStep0 = ToolbarSettings(showTocButton = false, baseFontSizeSp = 12f, tocBumpStepIndex = 0)
        assertEquals(20f, hiddenStep0.effectiveChapterReadoutSp(), 0.01f)

        val hiddenStep10 = hiddenStep0.copy(tocBumpStepIndex = 10) // 50% of +8sp = +4sp
        assertEquals(16f, hiddenStep10.effectiveChapterReadoutSp(), 0.01f)

        val hiddenStep20 = hiddenStep0.copy(tocBumpStepIndex = 20) // 0% bump
        assertEquals(12f, hiddenStep20.effectiveChapterReadoutSp(), 0.01f)

        val shown = hiddenStep0.copy(showTocButton = true)
        assertEquals(12f, shown.effectiveChapterReadoutSp(), 0.01f)
    }

    @Test
    fun `rfl per-item setting chooses book value only when enabled`() {
        val setting = SettingValue(useBookValue = true, userValue = 1.4f, bookValue = 1.0f)
        assertEquals(1.0f, setting.effective(), 0.001f)
        assertEquals(1.4f, setting.copy(useBookValue = false).effective(), 0.001f)
    }

    @Test
    fun `conditional cut paste only appears when editable input focused`() {
        assertFalse(ConditionalCutPaste.shouldShowCutPaste(false))
        assertTrue(ConditionalCutPaste.shouldShowCutPaste(true))
    }

    @Test
    fun `koreader sdr lua exports and imports progress cleanly`() {
        val book = BookEntity(
            id = 1L,
            uriString = "content://test/book.epub",
            fileName = "book.epub",
            title = "Test Book",
            format = "EPUB",
            progressFraction = 0.65f,
            nativeLocatorJson = """{"cfi":"chapter:4"}""",
            readingTimeMs = 120_000L
        )
        val lua = CloudSyncManager.exportKoReaderLua(book, emptyList())
        val imported = CloudSyncManager.importKoReaderLua(lua)
        assertEquals(0.65f, imported.percentFinished, 0.001f)
        assertEquals("chapter:4", imported.lastXpointer)
    }

    @Test
    fun `argon2id hashes and verifies password with 80000 KiB memory cost`() {
        val pass = "folio-secret-2026".toCharArray()
        val hashed = SecurityManager.hashPasswordArgon2id(pass.copyOf())
        assertEquals(80000, hashed.memoryKiB)
        assertTrue(SecurityManager.verifyPasswordArgon2id(pass.copyOf(), hashed.hashBase64, hashed.saltBase64, hashed.memoryKiB))
        assertFalse(SecurityManager.verifyPasswordArgon2id("wrong".toCharArray(), hashed.hashBase64, hashed.saltBase64, hashed.memoryKiB))
    }
}
