package krazy.books.reader.engine.reflowable

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

private fun u16(b: ByteArray, off: Int, v: Int) {
    b[off] = (v shr 8).toByte()
    b[off + 1] = v.toByte()
}

private fun u32(b: ByteArray, off: Int, v: Int) {
    b[off] = (v shr 24).toByte()
    b[off + 1] = (v shr 16).toByte()
    b[off + 2] = (v shr 8).toByte()
    b[off + 3] = v.toByte()
}

private fun readU32(b: ByteArray, off: Int): Int =
    ((b[off].toInt() and 0xFF) shl 24) or
        ((b[off + 1].toInt() and 0xFF) shl 16) or
        ((b[off + 2].toInt() and 0xFF) shl 8) or
        (b[off + 3].toInt() and 0xFF)

private fun readU16(b: ByteArray, off: Int): Int =
    ((b[off].toInt() and 0xFF) shl 8) or (b[off + 1].toInt() and 0xFF)

private fun buildNameTable(entries: List<Pair<Int, String>>): ByteArray {
    val count = entries.size
    val recSize = 12
    val stringOff = 6 + count * recSize
    val recs = ByteArray(count * recSize)
    val strBytes = ArrayList<Byte>()
    var strOff = 0
    for ((i, (id, s)) in entries.withIndex()) {
        val b = s.toByteArray(Charsets.ISO_8859_1)
        recs[i * recSize] = 1 // platform 1
        recs[i * recSize + 1] = 0 // encoding 0
        recs[i * recSize + 2] = 0
        recs[i * recSize + 3] = 0
        recs[i * recSize + 4] = 0
        recs[i * recSize + 5] = 0
        recs[i * recSize + 6] = (id shr 8).toByte()
        recs[i * recSize + 7] = id.toByte()
        recs[i * recSize + 8] = (b.size shr 8).toByte()
        recs[i * recSize + 9] = b.size.toByte()
        recs[i * recSize + 10] = (strOff shr 8).toByte()
        recs[i * recSize + 11] = strOff.toByte()
        strBytes.addAll(b)
        strOff += b.size
    }
    val total = stringOff + strBytes.size
    val out = ByteArray(total)
    u16(out, 0, 0)
    u16(out, 2, count)
    u16(out, 4, stringOff)
    System.arraycopy(recs, 0, out, 6, recs.size)
    System.arraycopy(strBytes.toTypedArray(), 0, out, stringOff, strBytes.size)
    return out
}

private fun os2Table(weight: Int, italic: Boolean): ByteArray {
    val b = ByteArray(56)
    u16(b, 0, 4)
    u16(b, 4, weight)
    u16(b, 14, if (italic) 1 else 0)
    return b
}

private fun postTable(isFixedPitch: Boolean): ByteArray {
    val b = ByteArray(32)
    u32(b, 16, if (isFixedPitch) 1 else 0)
    return b
}

private fun sfntFor(tables: List<Pair<String, ByteArray>>): ByteArray {
    val numTables = tables.size
    val dirSize = 12 + numTables * 16
    val offsets = IntArray(numTables)
    var cursor = dirSize
    for (i in 0 until numTables) {
        offsets[i] = cursor
        cursor += tables[i].second.size
    }
    val b = ByteArray(cursor)
    u32(b, 0, 0x00010000)
    u16(b, 4, numTables)
    for ((i, t) in tables.withIndex()) {
        val rec = 12 + i * 16
        for (j in 0 until 4) b[rec + j] = t.first[j].toByte()
        u32(b, rec + 8, offsets[i])
        u32(b, rec + 12, t.second.size)
    }
    var pos = dirSize
    for (t in tables) {
        System.arraycopy(t.second, 0, b, pos, t.second.size)
        pos += t.second.size
    }
    return b
}

private fun buildSubFont(
    family: String,
    subfamily: String?,
    fullName: String?,
    postScriptName: String?,
    weight: Int,
    italic: Boolean,
    isFixedPitch: Boolean
): ByteArray {
    val nameEntries = mutableListOf<Pair<Int, String>>()
    nameEntries.add(1 to family)
    subfamily?.let { nameEntries.add(2 to it) }
    fullName?.let { nameEntries.add(4 to it) }
    postScriptName?.let { nameEntries.add(6 to it) }
    val nameTable = buildNameTable(nameEntries)
    val os2 = os2Table(weight, italic)
    val post = postTable(isFixedPitch)
    return sfntFor(
        listOf(
            "name" to nameTable,
            "OS/2" to os2,
            "post" to post
        )
    )
}

private fun buildCollection(vararg subFonts: ByteArray): ByteArray {
    val num = subFonts.size
    val headerSize = 12 + num * 4
    val offsets = IntArray(num)
    var cursor = headerSize
    for (i in 0 until num) {
        offsets[i] = cursor
        cursor += subFonts[i].size
    }
    val b = ByteArray(cursor)
    b[0] = 't'.toByte(); b[1] = 't'.toByte(); b[2] = 'c'.toByte(); b[3] = 'f'.toByte()
    u32(b, 4, 0x00010000)
    u32(b, 8, num)
    for (i in 0 until num) u32(b, 12 + i * 4, offsets[i])
    for (i in 0 until num) {
        System.arraycopy(subFonts[i], 0, b, offsets[i], subFonts[i].size)
        // Per the OpenType TTC spec, table offsets are measured from the start
        // of the collection file, not from the start of each font directory.
        val faceOff = offsets[i]
        val numTables = readU16(b, faceOff + 4)
        for (t in 0 until numTables) {
            val rec = faceOff + 12 + t * 16
            val old = readU32(b, rec + 8)
            u32(b, rec + 8, old + faceOff)
        }
    }
    return b
}

private fun buildStandardCollection(): ByteArray {
    // Regular (400), SemiBold (600), Bold (700), Italic (400)
    return buildCollection(
        buildSubFont("Family", "Regular", "Family Regular", "Family-Regular", 400, false, false),
        buildSubFont("Family", "SemiBold", "Family SemiBold", "Family-SemiBold", 600, false, false),
        buildSubFont("Family", "Bold", "Family Bold", "Family-Bold", 700, false, false),
        buildSubFont("Family", "Italic", "Family Italic", "Family-Italic", 400, true, false)
    )
}

class CustomFontResolverTest {

    private val tempFiles = mutableListOf<File>()
    private val extractedFiles = mutableListOf<File>()

    private fun tempCollection(bytes: ByteArray): File =
        File.createTempFile("krazy", ".ttc").also {
            it.writeBytes(bytes)
            tempFiles.add(it)
        }

    private fun resolveExtracted(path: String): List<CustomFontFaceSpec> =
        resolveCustomFontFaces(path).also { faces ->
            faces.forEach { face ->
                val file = File(face.sourceUriOrPath)
                if (file.parentFile?.name == "krazy_fonts") extractedFiles.add(file)
            }
        }

    @After
    fun cleanupTempFonts() {
        extractedFiles.forEach { runCatching { it.delete() } }
        tempFiles.forEach { runCatching { it.delete() } }
        extractedFiles.clear()
        tempFiles.clear()
    }

    @Test
    fun parseTtcSubFontsReadsWeightsSlantAndNames() {
        val subs = parseTtcSubFonts(buildStandardCollection())
        assertEquals(4, subs.size)
        assertEquals(listOf(400, 600, 700, 400), subs.map { it.weight })
        assertEquals(listOf(false, false, false, true), subs.map { it.isItalic })
        assertEquals(listOf("Regular", "SemiBold", "Bold", "Italic"), subs.map { it.subfamily })
        assertEquals(listOf("Family-Regular", "Family-SemiBold", "Family-Bold", "Family-Italic"), subs.map { it.postScriptName })
        assertTrue(subs.none { it.isMonospaceOrDuospace })
    }

    @Test
    fun selectCompatibleSubFontExactMatch() {
        val subs = parseTtcSubFonts(buildStandardCollection())
        assertEquals(600, selectCompatibleSubFont(subs, 600, false)?.weight)
        assertEquals(700, selectCompatibleSubFont(subs, 700, false)?.weight)
        assertEquals(400, selectCompatibleSubFont(subs, 400, true)?.weight)
    }

    @Test
    fun selectCompatibleSubFontFallsBackForMissingWeights() {
        val reduced = parseTtcSubFonts(
            buildCollection(
                buildSubFont("Family", "Regular", "Family Regular", "Family-Regular", 400, false, false),
                buildSubFont("Family", "Bold", "Family Bold", "Family-Bold", 700, false, false)
            )
        )
        assertEquals(700, selectCompatibleSubFont(reduced, 600, false)?.weight)
        val reduced2 = parseTtcSubFonts(
            buildCollection(
                buildSubFont("Family", "Regular", "Family Regular", "Family-Regular", 400, false, false),
                buildSubFont("Family", "SemiBold", "Family SemiBold", "Family-SemiBold", 600, false, false)
            )
        )
        assertEquals(600, selectCompatibleSubFont(reduced2, 700, false)?.weight)
        val fallbackItalic = selectCompatibleSubFont(reduced, 400, true)
        assertEquals(400, fallbackItalic?.weight)
        assertFalse(fallbackItalic?.isItalic ?: true)
    }

    @Test
    fun resolveCustomFontFacesExpandsTargetRolesForCollection() {
        val ttc = buildStandardCollection()
        val tmp = tempCollection(ttc)
        val faces = resolveExtracted(tmp.absolutePath)
        assertEquals(5, faces.size)
        assertTrue(faces.any { it.weight == 400 && !it.italic })
        assertTrue(faces.any { it.weight == 700 && !it.italic })
        assertTrue(faces.any { it.weight == 600 && !it.italic })
        assertTrue(faces.any { it.weight == 400 && it.italic })
        assertTrue(faces.any { it.weight == 700 && it.italic })
        assertEquals(faces.map { it.fontKey }.distinct().size, faces.size)
    }

    @Test
    fun resolveCustomFontFacesExtractsCollectionFacesToStandaloneFiles() {
        val ttc = buildStandardCollection()
        val tmp = tempCollection(ttc)
        val faces = resolveExtracted(tmp.absolutePath)
        assertTrue(faces.isNotEmpty())
        for (face in faces) {
            val f = File(face.sourceUriOrPath)
            assertTrue(f.isFile)
            assertFalse(face.sourceUriOrPath.endsWith(".ttc"))
            assertNull(face.fragment)
            val bytes = f.readBytes()
            assertFalse(String(bytes, 0, 4, Charsets.US_ASCII) == "ttcf")
            val info = parseSingleFontInfo(bytes)
            assertNotNull(info)
        }
        val regular = faces.first { it.weight == 400 && !it.italic }
        assertEquals(400, parseSingleFontInfo(File(regular.sourceUriOrPath).readBytes())!!.weight)
        val bold = faces.first { it.weight == 700 && !it.italic }
        assertEquals(700, parseSingleFontInfo(File(bold.sourceUriOrPath).readBytes())!!.weight)
        val italic = faces.first { it.weight == 400 && it.italic }
        assertTrue(parseSingleFontInfo(File(italic.sourceUriOrPath).readBytes())!!.isItalic)
    }

    @Test
    fun buildMultiFaceCssEmitsPerFaceRulesWithFormatHint() {
        val ttc = buildStandardCollection()
        val tmp = tempCollection(ttc)
        val faces = resolveExtracted(tmp.absolutePath)
        val css = buildMultiFaceCss(faces)
        assertTrue(css.contains("@font-face {"))
        assertTrue(css.contains("font-family: 'KrazyCustomFont';"))
        assertTrue(css.contains("font-weight: 600;"))
        assertTrue(css.contains("font-style: italic;"))
        assertTrue(css.contains("font-display: swap;"))
        assertTrue(css.contains("format('truetype')"))
        assertFalse(css.contains(".ttc"))
        assertFalse(css.contains("#Family-"))
    }

    @Test
    fun resolveCustomFontFacesRegistersMonoSubFontUnderDedicatedFamily() {
        val ttc = buildCollection(
            buildSubFont("Family", "Regular", "Family Regular", "Family-Regular", 400, false, false),
            buildSubFont("FamilyMono", null, null, null, 400, false, true)
        )
        val tmp = tempCollection(ttc)
        val faces = resolveExtracted(tmp.absolutePath)
        assertEquals(1, faces.count { it.isMonospaceOrDuospace })
        val css = buildMultiFaceCss(faces)
        assertTrue(css.contains("font-family: 'KrazyCustomMono';"))
    }

    @Test
    fun selectSubFontAliasMatches() {
        val subs = parseTtcSubFonts(buildStandardCollection())
        assertEquals(selectCompatibleSubFont(subs, 600, false), selectSubFont(subs, 600, false))
    }

    @Test
    fun parseSingleFontInfoOnBundledFont() {
        val bytes = java.io.File("/storage/internal_new/project/KrazyReader/app/src/main/res/font/literata.ttf").readBytes()
        val info = parseSingleFontInfo(bytes)
        assertNotNull(info)
        assertEquals(400, info!!.weight)
        assertFalse(info.isItalic)
    }

    @Test
    fun baseFamilyNameStripsStyleSuffixes() {
        assertEquals("family", baseFamilyName("family-Bold.ttf"))
        assertEquals("family", baseFamilyName("family_BoldItalic.ttf"))
        assertEquals("family", baseFamilyName("family.ttf"))
    }
}
