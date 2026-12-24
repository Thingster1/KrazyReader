package krazy.books.reader.engine.reflowable

import android.content.Context
import android.net.Uri
import java.io.File
import java.util.Locale

/**
 * A resolved @font-face entry for the custom font folder / custom font path.
 *
 * @param fontKey deterministic registry key ("<hex>.ttf" / "<hex>.ttc").
 * @param sourceUriOrPath the backing file or content:// URI.
 * @param weight CSS font-weight (100..900; 400 = Regular, 700 = Bold, 600 = SemiBold).
 * @param italic true for Italic / Oblique faces.
 * @param fragment optional PostScript name or sub-font index/identifier.
 * @param isMonospaceOrDuospace true for monospace / duospace faces.
 */
data class CustomFontFaceSpec(
    val fontKey: String,
    val sourceUriOrPath: String,
    val weight: Int = 400,
    val italic: Boolean = false,
    val fragment: String? = null,
    val isMonospaceOrDuospace: Boolean = false
)

/**
 * A parsed sub-font inside a .ttc / .otc collection.
 *
 * @param index 0-based sub-font index in the ttcf.
 * @param postScriptName PostScript name (nameID 6) or null.
 * @param fullName Full name (nameID 4) or family name.
 * @param subfamily Subfamily name (nameID 2) or null.
 * @param weight e.g. 100..900 (400, 600, 700, etc.).
 * @param isItalic true for Italic / Oblique sub-fonts.
 * @param isMonospaceOrDuospace true for monospace / duospace sub-fonts.
 */
data class TtcSubFont(
    val index: Int,
    val postScriptName: String?,
    val fullName: String,
    val subfamily: String?,
    val weight: Int,
    val isItalic: Boolean,
    val isMonospaceOrDuospace: Boolean
)

/** Result of parsing a single .ttf / .otf file. */
data class SingleFontInfo(
    val family: String?,
    val weight: Int,
    val isItalic: Boolean,
    val isMonospaceOrDuospace: Boolean
)

// ---------------------------------------------------------------------------
// Small binary readers for sfnt / ttcf / name / OS/2 / post tables
// ---------------------------------------------------------------------------

private fun u16(b: ByteArray, off: Int): Int {
    if (off < 0 || off + 1 >= b.size) return 0
    return ((b[off].toInt() and 0xFF) shl 8) or (b[off + 1].toInt() and 0xFF)
}

private fun u32(b: ByteArray, off: Int): Int {
    if (off < 0 || off + 3 >= b.size) return 0
    return ((b[off].toInt() and 0xFF) shl 24) or
        ((b[off + 1].toInt() and 0xFF) shl 16) or
        ((b[off + 2].toInt() and 0xFF) shl 8) or
        (b[off + 3].toInt() and 0xFF)
}

private fun decodeNameString(raw: ByteArray, platformId: Int, encodingId: Int): String {
    if (platformId == 3 && encodingId == 1) {
        val sb = StringBuilder()
        var i = 0
        while (i + 1 < raw.size) {
            val code = ((raw[i].toInt() and 0xFF) shl 8) or (raw[i + 1].toInt() and 0xFF)
            sb.append(code.toChar())
            i += 2
        }
        return sb.toString()
    }
    return raw.toString(Charsets.ISO_8859_1)
}

private class SfntNameInfo(
    val family: String?,
    val subfamily: String?,
    val fullName: String?,
    val postScriptName: String?
)

private data class SfntFaceData(
    val family: String?,
    val subfamily: String?,
    val fullName: String?,
    val postScriptName: String?,
    val weight: Int,
    val isItalic: Boolean,
    val isMonospaceOrDuospace: Boolean
)

/** Parse the 'name' table of an sfnt font and return nameIDs 1, 2, 4 and 6. */
private fun parseSfntNameTable(data: ByteArray, tableOffset: Int): SfntNameInfo? {
    if (tableOffset + 6 > data.size) return null
    val count = u16(data, tableOffset + 2)
    val stringOffset = u16(data, tableOffset + 4)
    val map = HashMap<Int, String>()
    for (i in 0 until count) {
        val rec = tableOffset + 6 + i * 12
        if (rec + 12 > data.size) break
        val platformId = u16(data, rec)
        val encodingId = u16(data, rec + 2)
        val nameId = u16(data, rec + 6)
        val length = u16(data, rec + 8)
        val offset = u16(data, rec + 10)
        if (nameId < 1 || nameId > 6) continue
        val start = tableOffset + stringOffset + offset
        if (start < 0 || start + length > data.size) continue
        val raw = data.copyOfRange(start, start + length)
        val text = decodeNameString(raw, platformId, encodingId)
        if (!map.containsKey(nameId)) map[nameId] = text
    }
    return SfntNameInfo(
        map[1]?.takeIf { it.isNotBlank() },
        map[2]?.takeIf { it.isNotBlank() },
        map[4]?.takeIf { it.isNotBlank() },
        map[6]?.takeIf { it.isNotBlank() }
    )
}

/** Parse the sfnt table directory located at [offset] and return tag -> (offset, length). */
private fun parseSfntTableDirectory(data: ByteArray, offset: Int): Map<String, Pair<Int, Int>> {
    if (offset + 12 > data.size) return emptyMap()
    val numTables = u16(data, offset + 4)
    val map = HashMap<String, Pair<Int, Int>>()
    for (i in 0 until numTables) {
        val rec = offset + 12 + i * 16
        if (rec + 16 > data.size) break
        val tag = String(data, rec, 4, Charsets.US_ASCII)
        val toff = u32(data, rec + 8)
        val tlen = u32(data, rec + 12)
        map[tag] = Pair(toff, tlen)
    }
    return map
}

// ---------------------------------------------------------------------------
// Classification helpers
// ---------------------------------------------------------------------------

/** Classify weight from subfamily / full name / PostScript name tokens. */
private fun classifyWeightFromNames(vararg names: String?): Int? {
    val text = names.filterNotNull().joinToString(" ") { it.lowercase(Locale.ROOT) }
    return when {
        text.contains("thin") -> 100
        text.contains("extralight") || text.contains("ultralight") -> 200
        text.contains("light") -> 300
        text.contains("regular") || text.contains("normal") || text.contains("book") -> 400
        text.contains("medium") -> 500
        text.contains("semibold") || text.contains("demibold") -> 600
        text.contains("bold") -> 700
        text.contains("extrabold") || text.contains("ultrabold") -> 800
        text.contains("black") || text.contains("heavy") -> 900
        else -> null
    }
}

/** Parse one sfnt font (collection sub-font offset or standalone ttf/otf) into a [SfntFaceData]. */
private fun parseSfntFace(data: ByteArray, offset: Int): SfntFaceData? {
    if (offset + 12 > data.size) return null
    // Table directory offsets in a TTC are measured from the start of the
    // collection file (for a standalone sfnt the start is offset 0), so the
    // directory's table offsets are used as-is.
    val tableMap = parseSfntTableDirectory(data, offset)

    val nameInfo = tableMap["name"]?.let { parseSfntNameTable(data, it.first) }
    var os2Weight = 0
    var os2Italic = false
    val os2 = tableMap["OS/2"]
    if (os2 != null && os2.first + 16 <= data.size) {
        os2Weight = u16(data, os2.first + 4)
        val fsSelection = u16(data, os2.first + 14)
        os2Italic = (fsSelection and 0x01) != 0
    }
    var isFixedPitch = false
    val post = tableMap["post"]
    if (post != null && post.first + 20 <= data.size) {
        isFixedPitch = u32(data, post.first + 16) != 0
    }

    val family = nameInfo?.family
    val subfamily = nameInfo?.subfamily
    val fullName = nameInfo?.fullName ?: family
    val postScriptName = nameInfo?.postScriptName
    val text = listOfNotNull(subfamily, fullName, postScriptName).joinToString(" ") { it.lowercase(Locale.ROOT) }

    val nameWeight = classifyWeightFromNames(subfamily, fullName, postScriptName)
    val weight = nameWeight ?: (os2Weight.takeIf { it in 100..1000 } ?: 400)
    val isItalic = os2Italic || text.contains("italic") || text.contains("oblique")
    val isMonospace = isFixedPitch || text.contains("mono") || text.contains("monospace") ||
        text.contains("duospace") || text.contains("duo")

    return SfntFaceData(
        family = family,
        subfamily = subfamily,
        fullName = fullName,
        postScriptName = postScriptName,
        weight = weight,
        isItalic = isItalic,
        isMonospaceOrDuospace = isMonospace
    )
}

// ---------------------------------------------------------------------------
// Public parsers
// ---------------------------------------------------------------------------

/**
 * Parse a .ttc / .otc collection (ttcf header + per-sub-font sfnt directories).
 */
fun parseTtcSubFonts(bytes: ByteArray): List<TtcSubFont> {
    val out = mutableListOf<TtcSubFont>()
    if (bytes.size < 12) return out
    if (bytes.copyOfRange(0, 4).toString(Charsets.US_ASCII) != "ttcf") return out
    val numFonts = u32(bytes, 8)
    for (i in 0 until numFonts) {
        val off = u32(bytes, 12 + i * 4)
        if (off < 0 || off + 12 > bytes.size) continue
        val face = parseSfntFace(bytes, off) ?: continue
        out.add(
            TtcSubFont(
                index = i,
                postScriptName = face.postScriptName,
                fullName = face.fullName ?: face.family ?: "",
                subfamily = face.subfamily,
                weight = face.weight,
                isItalic = face.isItalic,
                isMonospaceOrDuospace = face.isMonospaceOrDuospace
            )
        )
    }
    return out
}

/** Parse a standalone .ttf / .otf file. */
fun parseSingleFontInfo(bytes: ByteArray): SingleFontInfo? {
    if (bytes.size < 12) return null
    val face = parseSfntFace(bytes, 0) ?: return null
    return SingleFontInfo(
        family = face.family,
        weight = face.weight,
        isItalic = face.isItalic,
        isMonospaceOrDuospace = face.isMonospaceOrDuospace
    )
}

// ---------------------------------------------------------------------------
// Compatible sub-font selection
// ---------------------------------------------------------------------------

/** Candidate weights for a requested weight, best first. */
private fun candidateWeights(requested: Int): List<Int> = when (requested) {
    // SemiBold missing: prefer Bold (700) or Medium (500) before Regular (400).
    600 -> listOf(600, 700, 500, 400)
    // Bold missing: prefer SemiBold (600) or ExtraBold/Black (800/900).
    700 -> listOf(700, 600, 800, 900)
    else -> listOf(requested)
}

/**
 * Select the best [TtcSubFont] in the collection for a target weight/slant.
 * Exact match first; then compatible weight within the same slant; then a
 * slant fallback (matching weight in the other slant).
 */
fun selectCompatibleSubFont(
    subs: List<TtcSubFont>,
    targetWeight: Int,
    targetItalic: Boolean
): TtcSubFont? {
    val exact = subs.filter { it.isItalic == targetItalic && it.weight == targetWeight }
    if (exact.isNotEmpty()) return exact.first()

    val sameSlant = subs.filter { it.isItalic == targetItalic }
    for (w in candidateWeights(targetWeight)) {
        sameSlant.firstOrNull { it.weight == w }?.let { return it }
    }

    val otherSlant = subs.filter { it.isItalic != targetItalic }
    otherSlant.firstOrNull { it.weight == targetWeight }?.let { return it }
    return otherSlant.minByOrNull { kotlin.math.abs(it.weight - targetWeight) }
}

/** Alias of [selectCompatibleSubFont]. */
fun selectSubFont(
    subs: List<TtcSubFont>,
    targetWeight: Int,
    targetItalic: Boolean
): TtcSubFont? = selectCompatibleSubFont(subs, targetWeight, targetItalic)

/** Target roles (weight, italic) that chapters may request for a collection. */
private val targetRoles = listOf(
    400 to false,
    700 to false,
    600 to false,
    400 to true,
    700 to true
)

// ---------------------------------------------------------------------------
// Font file / folder resolution
// ---------------------------------------------------------------------------

private val styleTokens = setOf(
    "Regular", "Bold", "Italic", "BoldItalic", "Light", "Semibold", "Medium", "Black",
    "Thin", "ExtraLight", "ExtraBold", "Oblique", "BoldOblique"
)

/** Strip style suffixes (-Regular, -Bold, _Light, ...) from a file name. */
fun baseFamilyName(fileName: String): String {
    val noExt = fileName.substringBeforeLast('.')
    val parts = noExt.split(Regex("[-_]"))
    val keep = parts.filter { it.isNotEmpty() && it !in styleTokens }
    return keep.joinToString("-") { it.lowercase(Locale.ROOT) }
}

/** Weight implied by file name tokens (e.g. "Family-SemiBold.ttf" -> 600). */
private fun weightFromFileName(name: String): Int? {
    val lower = name.lowercase(Locale.ROOT)
    return when {
        lower.contains("thin") -> 100
        lower.contains("extralight") || lower.contains("ultralight") -> 200
        lower.contains("light") -> 300
        lower.contains("medium") -> 500
        lower.contains("semibold") || lower.contains("demibold") -> 600
        lower.contains("bold") -> 700
        lower.contains("extrabold") || lower.contains("ultrabold") -> 800
        lower.contains("black") || lower.contains("heavy") -> 900
        else -> null
    }
}

private fun fileNameHasItalic(name: String): Boolean =
    Regex("(?i)(italic|oblique)").containsMatchIn(name)

private fun fileNameIsMono(name: String): Boolean =
    Regex("(?i)(mono|monospace|duo|duospace)").containsMatchIn(name)

/** Read font bytes from a local file path or a content:// URI. */
fun readFontFileBytes(path: String, context: Context?): ByteArray? {
    return when {
        path.startsWith("content://") && context != null -> runCatching {
            context.contentResolver.openInputStream(Uri.parse(path))?.use { it.readBytes() }
        }.getOrNull()
        else -> runCatching { File(path.removePrefix("file://")).readBytes() }.getOrNull()
    }
}

private fun writeU16(b: ByteArray, off: Int, v: Int) {
    b[off] = ((v ushr 8) and 0xFF).toByte()
    b[off + 1] = (v and 0xFF).toByte()
}

private fun writeU32(b: ByteArray, off: Int, v: Int) {
    b[off] = ((v ushr 24) and 0xFF).toByte()
    b[off + 1] = ((v ushr 16) and 0xFF).toByte()
    b[off + 2] = ((v ushr 8) and 0xFF).toByte()
    b[off + 3] = (v and 0xFF).toByte()
}

/**
 * Extract one sub-font of a .ttc / .otc collection into a standalone sfnt
 * (.ttf / .otf) file. WebView/Chromium cannot select a face from a font
 * collection through @font-face, so each face has to be served as its own
 * single-font file. Table offsets in a TTC are absolute (from the start of the
 * collection file); the new directory gets compacted offsets.
 */
private fun buildStandaloneSfnt(src: ByteArray, faceOffset: Int): ByteArray? {
    if (faceOffset < 0 || faceOffset + 12 > src.size) return null
    val numTables = u16(src, faceOffset + 4)
    val dirSize = 12 + numTables * 16
    if (numTables <= 0 || faceOffset + dirSize > src.size) return null
    var cursor = dirSize
    val newOffsets = IntArray(numTables)
    val srcOffsets = IntArray(numTables)
    val srcLens = IntArray(numTables)
    for (i in 0 until numTables) {
        val rec = faceOffset + 12 + i * 16
        if (rec + 16 > src.size) return null
        val tOff = u32(src, rec + 8)
        val tLen = u32(src, rec + 12)
        if (tOff < 0 || tLen < 0 || tOff + tLen > src.size) return null
        srcOffsets[i] = tOff
        srcLens[i] = tLen
        newOffsets[i] = cursor
        cursor = (cursor + tLen + 3) / 4 * 4
    }
    val out = ByteArray(cursor)
    System.arraycopy(src, faceOffset, out, 0, 12)
    for (i in 0 until numTables) {
        val rec = faceOffset + 12 + i * 16
        val newRec = 12 + i * 16
        System.arraycopy(src, rec, out, newRec, 8)
        writeU32(out, newRec + 8, newOffsets[i])
        writeU32(out, newRec + 12, srcLens[i])
        System.arraycopy(src, srcOffsets[i], out, newOffsets[i], srcLens[i])
    }
    return out
}

private const val MAX_EXTRACTED_FONT_FILES = 128
private const val EXTRACTED_FONT_MAX_AGE_MS = 30L * 24L * 60L * 60L * 1000L

private fun extractedFontDir(context: Context?): File {
    val base = context?.filesDir ?: File(System.getProperty("java.io.tmpdir") ?: "/tmp")
    return File(base, "krazy_fonts")
}

private fun pruneExtractedFonts(dir: File) {
    val files = dir.listFiles()?.filter { it.isFile }?.sortedBy { it.lastModified() } ?: return
    val now = System.currentTimeMillis()
    var excess = files.size - MAX_EXTRACTED_FONT_FILES
    for (file in files) {
        val stale = now - file.lastModified() > EXTRACTED_FONT_MAX_AGE_MS
        if (excess > 0 || stale) {
            if (runCatching { file.delete() }.getOrDefault(false) && excess > 0) {
                excess--
            }
        }
    }
}

private fun extractCollectionFace(
    bytes: ByteArray,
    faceIndex: Int,
    sourceKey: String,
    dir: File
): File? = runCatching {
    if (bytes.size < 16) return@runCatching null
    val numFonts = u32(bytes, 8)
    if (faceIndex !in 0 until numFonts) return@runCatching null
    val faceOffset = u32(bytes, 12 + faceIndex * 4)
    if (faceOffset <= 0 || faceOffset + 12 > bytes.size) return@runCatching null
    val standalone = buildStandaloneSfnt(bytes, faceOffset) ?: return@runCatching null
    val ext = if (String(standalone, 0, 4, Charsets.US_ASCII) == "OTTO") "otf" else "ttf"
    if (!dir.isDirectory && !dir.mkdirs()) return@runCatching null
    val file = File(dir, "${sourceKey}_${faceIndex}.$ext")
    if (!(file.isFile && file.length() == standalone.size.toLong())) {
        file.writeBytes(standalone)
    }
    runCatching { file.setLastModified(System.currentTimeMillis()) }
    pruneExtractedFonts(dir)
    file
}.getOrNull()

/**
 * Resolve all custom font faces for a custom font path (a file or a folder).
 * Collections (.ttc/.otc) are expanded into target-role faces (Regular, Bold,
 * SemiBold, Italic, Bold-Italic) plus dedicated mono/duospace sub-font faces;
 * plain .ttf/.otf files (and sibling files sharing the base family name) map
 * to their weight/italic flags.
 */
fun resolveCustomFontFaces(customPath: String, context: Context? = null): List<CustomFontFaceSpec> {
    val raw = customPath.substringBefore('#').substringBefore('?')
    val pathIsDir = raw.endsWith("/") || (File(raw.removePrefix("file://")).let { it.exists() && it.isDirectory })
    val candidates: List<CustomFontEntry>
    if (pathIsDir) {
        candidates = CustomFontDiscovery.discoverCustomFonts(context, raw)
    } else {
        val folder = raw.substringBeforeLast('/')
        val base = baseFamilyName(raw.substringAfterLast('/'))
        val all = CustomFontDiscovery.discoverCustomFonts(context, folder)
        val siblings = all.filter { baseFamilyName(it.displayName) == base }
        val self = CustomFontEntry(displayName = base, filePath = raw, formatCss = "truetype")
        candidates = (listOf(self) + siblings.filter { it.filePath != raw }).distinctBy { it.filePath }
    }

    val faces = LinkedHashMap<String, CustomFontFaceSpec>()
    for (entry in candidates) {
        val bytes = readFontFileBytes(entry.filePath, context) ?: continue
        val ext = entry.filePath.substringAfterLast('.', "").lowercase(Locale.ROOT)
        if (ext == "ttc" || ext == "otc") {
            val subs = parseTtcSubFonts(bytes)
            val fontDir = extractedFontDir(context)
            val sourceKey = Integer.toHexString((entry.filePath + "|" + bytes.size).hashCode())
            val extracted = HashMap<Int, File>()
            fun faceFile(sub: TtcSubFont): File? {
                extracted[sub.index]?.let { return it }
                val f = extractCollectionFace(bytes, sub.index, sourceKey, fontDir) ?: return null
                extracted[sub.index] = f
                return f
            }
            for ((w, it) in targetRoles) {
                val sel = selectCompatibleSubFont(subs, w, it) ?: continue
                val file = faceFile(sel) ?: continue
                val faceExt = file.extension.lowercase(Locale.ROOT).ifBlank { "ttf" }
                addFaceSpec(faces, CustomFontFaceSpec(
                    fontKey = perFaceKey(file.absolutePath, w, it, faceExt),
                    sourceUriOrPath = file.absolutePath,
                    weight = w,
                    italic = it,
                    fragment = null,
                    isMonospaceOrDuospace = sel.isMonospaceOrDuospace
                ))
            }
            // Dedicated faces for mono/duospace sub-fonts not already selected.
            for (sub in subs) {
                val alreadySelected = targetRoles.any { (w, it) ->
                    selectCompatibleSubFont(subs, w, it)?.index == sub.index
                }
                if (sub.isMonospaceOrDuospace && !alreadySelected) {
                    val file = faceFile(sub) ?: continue
                    val faceExt = file.extension.lowercase(Locale.ROOT).ifBlank { "ttf" }
                    addFaceSpec(faces, CustomFontFaceSpec(
                        fontKey = perFaceKey(file.absolutePath, sub.weight, sub.isItalic, faceExt, index = sub.index),
                        sourceUriOrPath = file.absolutePath,
                        weight = sub.weight,
                        italic = sub.isItalic,
                        fragment = null,
                        isMonospaceOrDuospace = true
                    ))
                }
            }
        } else if (ext == "ttf" || ext == "otf") {
            val info = parseSingleFontInfo(bytes)
            val fromName = weightFromFileName(entry.displayName)
            val weight = info?.weight ?: fromName ?: 400
            val italic = info?.isItalic ?: fileNameHasItalic(entry.displayName)
            val isMono = info?.isMonospaceOrDuospace ?: fileNameIsMono(entry.displayName)
            addFaceSpec(faces, CustomFontFaceSpec(
                fontKey = perFaceKey(entry.filePath, weight, italic, ext),
                sourceUriOrPath = entry.filePath,
                weight = weight,
                italic = italic,
                isMonospaceOrDuospace = isMono
            ))
        }
    }
    return faces.values.toList()
}

private fun addFaceSpec(
    faces: LinkedHashMap<String, CustomFontFaceSpec>,
    spec: CustomFontFaceSpec
) {
    val dedupeKey = "w${spec.weight}i${spec.italic}m${spec.isMonospaceOrDuospace}"
    if (faces.containsKey(dedupeKey)) return
    faces[dedupeKey] = spec
}

// ---------------------------------------------------------------------------
// Font keys
// ---------------------------------------------------------------------------

/** Base registry key: "<hex of source>.<ext>". */
fun baseFontKey(source: String, ext: String): String =
    Integer.toHexString(source.hashCode()) + "." + ext

/** Per-face registry key; index >= 0 marks a sub-font key ("#sub<index>"), otherwise "#w<weight>i<italic>". */
fun perFaceKey(source: String, weight: Int, italic: Boolean, ext: String, index: Int = -1): String {
    val tag = if (index >= 0) "#sub$index" else "#w${weight}i${italic}"
    return Integer.toHexString((source + tag).hashCode()) + "." + ext
}

// ---------------------------------------------------------------------------
// Multi-rule @font-face CSS
// ---------------------------------------------------------------------------

private const val FONT_SRC_ORIGIN = "https://appassets.androidplatform.net/book/krazy-user-font/"

/**
 * Build one @font-face rule per face. Collection faces are extracted to
 * standalone .ttf/.otf files, so every rule carries an explicit format hint
 * matching the file type. Monospace / duospace faces are emitted under the
 * dedicated 'KrazyCustomMono' family.
 */
fun buildMultiFaceCss(faces: List<CustomFontFaceSpec>): String {
    val sb = StringBuilder()
    for (f in faces) {
        val family = if (f.isMonospaceOrDuospace) "KrazyCustomMono" else "KrazyCustomFont"
        val fmt = when (f.fontKey.substringAfterLast('.', "").lowercase(Locale.ROOT)) {
            "otf" -> "opentype"
            "woff" -> "woff"
            "woff2" -> "woff2"
            "eot" -> "embedded-opentype"
            else -> "truetype"
        }
        sb.append("@font-face {\n")
        sb.append("    font-family: '$family';\n")
        val frag = f.fragment?.let { "#$it" } ?: ""
        sb.append("    src: url('$FONT_SRC_ORIGIN${f.fontKey}$frag') format('$fmt');\n")
        sb.append("    font-weight: ${f.weight};\n")
        sb.append("    font-style: ${if (f.italic) "italic" else "normal"};\n")
        sb.append("    font-display: swap;\n}")
        sb.append("\n")
    }
    return sb.toString().trim()
}
