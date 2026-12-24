package krazy.books.reader

import android.Manifest
import androidx.compose.ui.graphics.Color
import krazy.books.reader.data.db.BookEntity
import krazy.books.reader.data.scanner.StorageVolumeEnumerator
import krazy.books.reader.engine.common.NaturalOrderComparator
import krazy.books.reader.engine.reflowable.ContrastAndTexture
import krazy.books.reader.engine.reflowable.HtmlSplitter
import krazy.books.reader.engine.reflowable.MarkdownBlock
import krazy.books.reader.engine.reflowable.MarkdownRenderer
import krazy.books.reader.model.AnimationSettings
import krazy.books.reader.model.BookFormat
import krazy.books.reader.model.FormatSniffer
import krazy.books.reader.model.LibrarySettings
import krazy.books.reader.model.PageTurnAnimation
import krazy.books.reader.model.RflFontFace
import krazy.books.reader.model.RflSettings
import krazy.books.reader.model.SettingValue
import krazy.books.reader.model.ToolbarSettings
import krazy.books.reader.services.audio.M3uParser
import krazy.books.reader.services.audio.TtsTextSanitizer
import krazy.books.reader.services.permissions.AppPermissions
import krazy.books.reader.services.security.SecurityManager
import krazy.books.reader.services.sync.CloudSyncManager
import krazy.books.reader.ui.reader.viewers.ConditionalCutPaste
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class KrazyCoreSpecTest {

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
    fun `txt extension and any text mimetype resolve to the text format`() {
        assertEquals(BookFormat.TXT, BookFormat.fromExtension("txt"))
        assertEquals(BookFormat.TXT, BookFormat.fromExtension(".TEXT"))
        assertEquals(BookFormat.TXT, BookFormat.fromMime("text/plain"))
        assertEquals(BookFormat.TXT, BookFormat.fromMime("text/x-log; charset=utf-8"))
        assertEquals(BookFormat.HTML, BookFormat.fromMime("text/html"))
        assertEquals(BookFormat.MD, BookFormat.fromMime("text/markdown"))
        assertTrue("txt" in BookFormat.allSupportedExtensions)
        assertTrue("text" in BookFormat.allSupportedExtensions)
        assertFalse("json" in BookFormat.allSupportedExtensions)
    }

    @Test
    fun `natural order comparator sorts comic pages naturally`() {
        val sorted = listOf("page10.jpg", "page2.jpg", "page1.jpg", "page20.jpg")
            .sortedWith(NaturalOrderComparator)
        assertEquals(listOf("page1.jpg", "page2.jpg", "page10.jpg", "page20.jpg"), sorted)
    }

    @Test
    fun `contrast solver guarantees at least 4_5 to 1 ratio on light dark and preferred text colors`() {
        val lightBg = Color(0xFFFFFFFF)
        val darkBg = Color(0xFF182230)
        val midBg = Color(0xFF64748B)
        assertTrue(ContrastAndTexture.contrastRatio(ContrastAndTexture.accessibleTextColor(lightBg), lightBg) >= 4.5)
        assertTrue(ContrastAndTexture.contrastRatio(ContrastAndTexture.accessibleTextColor(darkBg), darkBg) >= 4.5)
        assertTrue(ContrastAndTexture.contrastRatio(ContrastAndTexture.accessibleTextColor(midBg), midBg) >= 4.5)

        val adjusted = ContrastAndTexture.ensureAccessibleTextColor(Color(0xFF60A5FA), lightBg)
        assertTrue(ContrastAndTexture.contrastRatio(adjusted, lightBg) >= 4.5)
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

        val hiddenStep10 = hiddenStep0.copy(tocBumpStepIndex = 10)
        assertEquals(16f, hiddenStep10.effectiveChapterReadoutSp(), 0.01f)

        val hiddenStep20 = hiddenStep0.copy(tocBumpStepIndex = 20)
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
    fun `rfl defaults only fontFace and fontSizeEm to user and standalone animation defaults to curl`() {
        val defaults = RflSettings()
        assertFalse(defaults.fontFace.useBookValue)
        assertFalse(defaults.fontSizeEm.useBookValue)
        assertEquals(RflFontFace.LITERATA, defaults.fontFace.effective())
        assertEquals(1.1f, defaults.fontSizeEm.effective(), 0.001f)

        assertTrue(defaults.lineHeightEm.useBookValue)
        assertTrue(defaults.paragraphSpacingEm.useBookValue)
        assertTrue(defaults.paragraphIndentEm.useBookValue)
        assertTrue(defaults.marginTopRem.useBookValue)
        assertTrue(defaults.marginBottomRem.useBookValue)
        assertTrue(defaults.marginLeftRem.useBookValue)
        assertTrue(defaults.marginRightRem.useBookValue)

        val animDefaults = AnimationSettings()
        assertEquals(PageTurnAnimation.CURL, animDefaults.pageTurnAnimation)
        assertTrue(animDefaults.meshPoints in 128..256)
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
        val pass = "krazy-secret-2026".toCharArray()
        val hashed = SecurityManager.hashPasswordArgon2id(pass.copyOf())
        assertEquals(80000, hashed.memoryKiB)
        assertTrue(SecurityManager.verifyPasswordArgon2id(pass.copyOf(), hashed.hashBase64, hashed.saltBase64, hashed.memoryKiB))
        assertFalse(SecurityManager.verifyPasswordArgon2id("wrong".toCharArray(), hashed.hashBase64, hashed.saltBase64, hashed.memoryKiB))
    }

    @Test
    fun `storage volume enumerator excludes symlink aliases deduplicates and orders 0 before sd cards`() {
        assertTrue(StorageVolumeEnumerator.isExcludedAliasPath("/storage/self"))
        assertTrue(StorageVolumeEnumerator.isExcludedAliasPath("/storage/self/primary"))
        assertTrue(StorageVolumeEnumerator.isExcludedAliasPath("/storage/emulated"))
        assertTrue(StorageVolumeEnumerator.isExcludedAliasPath("/storage/emulated/legacy"))
        assertTrue(StorageVolumeEnumerator.isExcludedAliasPath("/sdcard"))
        assertFalse(StorageVolumeEnumerator.isExcludedAliasPath("/storage/emulated/0"))
        assertFalse(StorageVolumeEnumerator.isExcludedAliasPath("/storage/9C33-6BBD"))

        val sandbox = Files.createTempDirectory("krazy_vol_test").toFile()
        try {
            val primaryZero = File(sandbox, "emulated/0").apply { mkdirs() }
            val sdCard = File(sandbox, "9C33-6BBD").apply { mkdirs() }
            val selfAlias = File(sandbox, "self/primary").apply { mkdirs() }
            val duplicatePrimary = File(primaryZero, ".")

            val ordered = StorageVolumeEnumerator.filterAndOrderVolumes(
                listOf(
                    StorageVolumeEnumerator.CandidateVolume(sdCard, isPrimary = false, isRemovable = true, description = "SD"),
                    StorageVolumeEnumerator.CandidateVolume(selfAlias, isPrimary = false, isRemovable = false),
                    StorageVolumeEnumerator.CandidateVolume(File("/storage/self"), isPrimary = false, isRemovable = false),
                    StorageVolumeEnumerator.CandidateVolume(File("/sdcard"), isPrimary = false, isRemovable = false),
                    StorageVolumeEnumerator.CandidateVolume(duplicatePrimary, isPrimary = false, isRemovable = false),
                    StorageVolumeEnumerator.CandidateVolume(primaryZero, isPrimary = true, isRemovable = false)
                )
            )
            assertEquals(2, ordered.size)
            assertEquals("0", ordered[0].label)
            assertTrue(ordered[0].isPrimary)
            assertEquals("9C33-6BBD", ordered[1].label)
            assertTrue(ordered[1].isRemovable)
        } finally {
            sandbox.deleteRecursively()
        }
    }

    @Test
    fun `toolbar settings keep tap and swipe page turn toggles independent`() {
        val tapOnly = ToolbarSettings(tapToTurnPages = true, swipeToTurnPages = false)
        assertTrue(tapOnly.tapToTurnPages)
        assertFalse(tapOnly.swipeToTurnPages)

        val swipeOnly = ToolbarSettings(tapToTurnPages = false, swipeToTurnPages = true)
        assertFalse(swipeOnly.tapToTurnPages)
        assertTrue(swipeOnly.swipeToTurnPages)

        val neither = ToolbarSettings(tapToTurnPages = false, swipeToTurnPages = false)
        assertFalse(neither.tapToTurnPages)
        assertFalse(neither.swipeToTurnPages)
    }

    @Test
    fun `runtime permissions helper requests notifications on api 33 plus and legacy storage below api 30`() {
        val api34Needed = AppPermissions.requiredRuntimePermissionsForSdk(
            sdkInt = 34,
            postNotificationsGranted = false,
            readStorageGranted = false,
            writeStorageGranted = false
        )
        assertEquals(listOf(Manifest.permission.POST_NOTIFICATIONS), api34Needed)

        val api31Needed = AppPermissions.requiredRuntimePermissionsForSdk(
            sdkInt = 31,
            postNotificationsGranted = false,
            readStorageGranted = false,
            writeStorageGranted = false
        )
        assertTrue(api31Needed.isEmpty())

        val api29Needed = AppPermissions.requiredRuntimePermissionsForSdk(
            sdkInt = 29,
            postNotificationsGranted = false,
            readStorageGranted = false,
            writeStorageGranted = false
        )
        assertEquals(
            listOf(
                Manifest.permission.READ_EXTERNAL_STORAGE,
                Manifest.permission.WRITE_EXTERNAL_STORAGE
            ),
            api29Needed
        )
    }

    @Test
    fun `library list cover size maps 1 to 25 onto 15 to 40 percent screen width`() {
        assertEquals(0.15f, LibrarySettings(listCoverSizePoint = 1).listCoverWidthFraction(), 0.001f)
        assertEquals(0.40f, LibrarySettings(listCoverSizePoint = 25).listCoverWidthFraction(), 0.001f)
        assertEquals(0.275f, LibrarySettings(listCoverSizePoint = 13).listCoverWidthFraction(), 0.001f)
    }

    @Test
    fun `flexmark markdown renderer parses h1 h2 h3 blockquote and bullet blocks`() {
        val md = """
            # Main Title
            ## Subtitle
            ### Minor Heading
            > Quoted wisdom
            - First point
            - Second point
        """.trimIndent()
        val blocks = MarkdownRenderer.parseParagraphBlocks(md)
        assertTrue(blocks.any { it is MarkdownBlock.Heading && it.level == 1 && it.text == "Main Title" })
        assertTrue(blocks.any { it is MarkdownBlock.Heading && it.level == 2 && it.text == "Subtitle" })
        assertTrue(blocks.any { it is MarkdownBlock.Heading && it.level == 3 && it.text == "Minor Heading" })
        assertTrue(blocks.any { it is MarkdownBlock.BlockQuote && it.text.contains("Quoted wisdom") })
        assertEquals(2, blocks.count { it is MarkdownBlock.Bullet })
    }

    @Test
    fun `m3u parser parses stream and content playlist entries with durations`() {
        val m3u = """
            #EXTM3U
            #EXTINF:185,Chapter 1 - Dawn
            https://example.org/01_dawn.mp3
            #EXTINF:240,Chapter 2 - Noon
            content://media/external/audio/2
        """.trimIndent()
        val parsed = M3uParser.parse(m3u, null)
        assertEquals(2, parsed.size)
        assertEquals("Chapter 1 - Dawn", parsed[0].title)
        assertEquals(185, parsed[0].durationSeconds)
        assertEquals("https://example.org/01_dawn.mp3", parsed[0].uriString)
        assertEquals("Chapter 2 - Noon", parsed[1].title)
        assertEquals("content://media/external/audio/2", parsed[1].uriString)
    }

    @Test
    fun `tts text sanitizer strips xhtml css scripts code and entities`() {
        val raw = """
            <html><head><style>.p { color: #fff; }</style><script>var x=1;</script></head>
            <body><p>Hello &amp; welcome to Krazy Reader.</p>
            <code>val hidden = 42</code>
            <p>Second visible sentence.</p></body></html>
        """.trimIndent()
        val prose = TtsTextSanitizer.extractVisibleProse(raw)
        assertTrue(prose.contains("Hello & welcome"))
        assertTrue(prose.contains("Second visible sentence."))
        assertFalse(prose.contains("color:"))
        assertFalse(prose.contains("var x=1"))
        assertFalse(prose.contains("val hidden"))
        assertFalse(prose.contains("<p>"))
    }

    @Test
    fun `hsl contrast solver meets target ratio and eye comfort caps glare`() {
        val pureWhite = Color(0xFFFFFFFF)
        val pureBlack = Color(0xFF000000)
        assertEquals(Color(0xFFE8E8E8), ContrastAndTexture.softenSurfaceForEyeComfort(pureWhite))
        assertEquals(Color(0xFF1A1A1A), ContrastAndTexture.softenSurfaceForEyeComfort(pureBlack))

        val highTargetInk = ContrastAndTexture.enforceContrastHsl(
            preferred = Color(0xFF3B82F6),
            background = pureWhite,
            targetRatio = 8.5f,
            eyeComfort = false
        )
        assertTrue(ContrastAndTexture.contrastRatio(highTargetInk, pureWhite) >= 8.5)

        val comfortInk = ContrastAndTexture.enforceContrastHsl(
            preferred = pureBlack,
            background = pureWhite,
            targetRatio = 14.0f,
            eyeComfort = true
        )
        val softBg = ContrastAndTexture.softenSurfaceForEyeComfort(pureWhite)
        val ratio = ContrastAndTexture.contrastRatio(comfortInk, softBg)
        assertTrue(ratio in 4.5..11.25)
    }

    @Test
    fun `wallpaper presets default to dusk with seven entries and books web toolbar label`() {
        assertEquals(7, krazy.books.reader.engine.reflowable.WallpaperPreset.entries.size)
        assertEquals(
            krazy.books.reader.engine.reflowable.WallpaperPreset.DUSK,
            krazy.books.reader.engine.reflowable.WallpaperPreset.DEFAULT
        )
        assertEquals("dusk", LibrarySettings().selectedWallpaperPreset)
        assertEquals("Books Web", krazy.books.reader.model.LibraryToolbarAction.SYNC.label)
        assertTrue(ToolbarSettings().showSettingsButton)
    }

    @Test
    fun `security random password generator respects 16 to 256 char bounds`() {
        val minPass = SecurityManager.generateRandomPassword(4)
        val midPass = SecurityManager.generateRandomPassword(48)
        val maxPass = SecurityManager.generateRandomPassword(512)
        assertEquals(16, minPass.size)
        assertEquals(48, midPass.size)
        assertEquals(256, maxPass.size)
        assertFalse(midPass.concatToString() == SecurityManager.generateRandomPassword(48).concatToString())
    }

    @Test
    fun `rfl hyphenation resolves auto by default and honors book override`() {
        val rfl = RflSettings()
        assertEquals(krazy.books.reader.model.HyphenationMode.AUTO, rfl.effectiveHyphenationMode())
        val noneUser = rfl.copy(
            hyphenation = SettingValue(
                useBookValue = false,
                userValue = krazy.books.reader.model.HyphenationMode.NONE,
                bookValue = krazy.books.reader.model.HyphenationMode.AUTO
            )
        )
        assertEquals(krazy.books.reader.model.HyphenationMode.NONE, noneUser.effectiveHyphenationMode())
    }

    @Test
    fun `note style codec Notion markdown export import and OneNote html export round trip cleanly`() {
        val meta = CloudSyncManager.NoteStyleMeta(
            title = "Chapter 1 - Author - 20261126-0300",
            bgColorHex = 0xFFEFF6FFL,
            textColorHex = 0xFF0F172AL,
            highlightColorHex = 0xFFDBEAFEL
        )
        val encoded = CloudSyncManager.encodeNotePayload(meta, "# Heading\n> Quote\n- Bullet")
        val (decodedMeta, decodedBody) = CloudSyncManager.decodeNotePayload(encoded)
        assertEquals("Chapter 1 - Author - 20261126-0300", decodedMeta.title)
        assertEquals(0xFFEFF6FFL, decodedMeta.bgColorHex)
        assertEquals("# Heading\n> Quote\n- Bullet", decodedBody)

        val bookmark = krazy.books.reader.data.db.BookmarkEntity(
            id = 1L,
            bookId = 10L,
            locatorJson = "{}",
            chapterTitle = meta.title,
            excerpt = "Excerpt line",
            note = encoded,
            highlightColorHex = 0xFFDBEAFEL,
            isBookmark = false
        )
        val notionMd = CloudSyncManager.exportNotesAsNotionMarkdown("Test Book", "Test Author", listOf(bookmark))
        assertTrue(notionMd.contains("# Test Book"))
        assertTrue(notionMd.contains("## Chapter 1 - Author - 20261126-0300"))
        assertTrue(notionMd.contains("- Bullet"))

        val parsed = CloudSyncManager.importNotionMarkdownNotes(notionMd)
        assertTrue(parsed.any { it.first == "Chapter 1 - Author - 20261126-0300" && it.second.contains("- Bullet") })

        val oneNoteHtml = CloudSyncManager.exportNotesAsOneNoteHtml("Test Book", "Test Author", listOf(bookmark))
        assertTrue(oneNoteHtml.contains("<!DOCTYPE html>"))
        assertTrue(oneNoteHtml.contains("Chapter 1 - Author - 20261126-0300"))
        assertTrue(oneNoteHtml.contains("#EFF6FF"))
    }
}
