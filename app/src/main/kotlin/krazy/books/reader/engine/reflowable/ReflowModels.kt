package krazy.books.reader.engine.reflowable

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import java.io.File
import java.util.Locale

data class SpineChapter(
    val index: Int,
    val title: String,
    val assetPath: String,
    val inlineHtml: String? = null,
    val estimatedWords: Int = 0
)

data class CustomFontEntry(
    val displayName: String,
    val filePath: String,
    val formatCss: String
)

object CustomFontDiscovery {
    private val fontExtensions = setOf("ttf", "otf", "ttc", "woff", "woff2", "eot", "otc")

    private fun formatCssForExtension(ext: String): String = when (ext.lowercase(Locale.ROOT)) {
        "ttf" -> "truetype"
        "otf" -> "opentype"
        "ttc", "otc" -> "collection"
        "woff" -> "woff"
        "woff2" -> "woff2"
        "eot" -> "embedded-opentype"
        else -> "truetype"
    }

    fun discoverCustomFonts(fontsFolderPath: String): List<CustomFontEntry> =
        discoverCustomFonts(null, fontsFolderPath)

    fun discoverCustomFonts(context: Context?, fontsFolderPath: String): List<CustomFontEntry> {
        if (fontsFolderPath.isBlank()) return emptyList()
        val out = mutableListOf<CustomFontEntry>()

        if (fontsFolderPath.startsWith("content://") && context != null) {
            runCatching {
                val tree = DocumentFile.fromTreeUri(context, Uri.parse(fontsFolderPath))
                fun walkDoc(node: DocumentFile?, depth: Int) {
                    if (node == null || depth > 5) return
                    if (node.isDirectory) {
                        node.listFiles().forEach { walkDoc(it, depth + 1) }
                    } else if (node.isFile) {
                        val name = node.name.orEmpty()
                        val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
                        if (ext in fontExtensions) {
                            out.add(
                                CustomFontEntry(
                                    displayName = name.substringBeforeLast('.'),
                                    filePath = node.uri.toString(),
                                    formatCss = formatCssForExtension(ext)
                                )
                            )
                        }
                    }
                }
                walkDoc(tree, 0)
            }
            return out.sortedBy { it.displayName.lowercase(Locale.ROOT) }
        }

        val dir = File(fontsFolderPath.removePrefix("file://"))
        if (!dir.exists() || !dir.isDirectory) return emptyList()
        runCatching {
            dir.walkTopDown().maxDepth(5).forEach { file ->
                if (file.isFile) {
                    val ext = file.extension.lowercase(Locale.ROOT)
                    if (ext in fontExtensions) {
                        out.add(
                            CustomFontEntry(
                                displayName = file.nameWithoutExtension,
                                filePath = file.absolutePath,
                                formatCss = formatCssForExtension(ext)
                            )
                        )
                    }
                }
            }
        }
        return out.sortedBy { it.displayName.lowercase(Locale.ROOT) }
    }
}
