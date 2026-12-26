package krazy.books.crengine

import android.graphics.Bitmap

object CrengineNative {
    init {
        System.loadLibrary("krazycrengine")
    }

    external fun nativeEngineInfo(): String
    external fun nativeSetLogFile(path: String?)
    external fun nativeInit()
    external fun nativeCreate(): Long
    external fun nativeDestroy(handle: Long)
    external fun nativeOpen(handle: Long, path: String, cacheDir: String): Boolean
    external fun nativeRegisterFont(path: String): Boolean
    external fun nativeRegisterFonts(paths: Array<String>): Int
    external fun nativeApplySettings(
        handle: Long,
        fontSizePx: Int,
        lineHeightPct: Int,
        marginLeft: Int,
        marginRight: Int,
        marginTop: Int,
        marginBottom: Int,
        fontFace: String,
        textColor: Int,
        backgroundColor: Int,
        viewMode: Int,
        hyphenation: Boolean,
        visiblePageCount: Int
    ): Boolean
    external fun nativeSetColors(handle: Long, textColor: Int, backgroundColor: Int)
    external fun nativeSetStyleSheet(handle: Long, css: String)
    external fun nativeResize(handle: Long, width: Int, height: Int)
    external fun nativeUpdateCache(handle: Long, timeoutMs: Long): Int
    external fun nativePageCount(handle: Long): Int
    external fun nativeCurrentPage(handle: Long): Int
    external fun nativeGoToPage(handle: Long, page: Int): Boolean
    external fun nativeRender(handle: Long, bitmap: Bitmap): Boolean
    external fun nativeGetPageText(handle: Long): String
    external fun nativeGetMetadata(handle: Long): Array<String>
    external fun nativeGetTocTitles(handle: Long): Array<String>
    external fun nativeGetTocPages(handle: Long): IntArray
    external fun nativeGetTocLevels(handle: Long): IntArray
    external fun nativeGetLink(handle: Long, x: Int, y: Int): String
    external fun nativeFollowLink(handle: Long, href: String): Boolean
    external fun nativeGetPosPercent(handle: Long): Int
    external fun nativeGetMemoryInfo(handle: Long): String
    external fun nativeClearImageCache(handle: Long)
    external fun nativeSetBackgroundImage(handle: Long, path: String?)
}

object CrengineVersion {
    @JvmStatic
    fun engineInfo(): String {
        CrengineLog.ensureNativeLogConfigured()
        return CrengineNative.nativeEngineInfo()
    }
}

object CrengineFonts {
    private val installed = java.util.concurrent.atomic.AtomicBoolean(false)

    fun registerFont(path: String): Boolean {
        CrengineLog.ensureNativeLogConfigured()
        return CrengineNative.nativeRegisterFont(path)
    }

    /**
     * Registers CREngine's usable fonts once: bundled res/font TTFs (extracted to cache so the
     * native font manager can read them), the user's custom fonts folder, and /system/fonts.
     * Modeled on CoolReader's Engine.findFonts() + initInternal(). Safe to call from any thread.
     */
    fun ensureFontsInstalled(context: android.content.Context, customFontsDir: String? = null) {
        if (installed.getAndSet(true)) return
        val paths = mutableListOf<String>()
        val fontCacheDir = java.io.File(context.cacheDir, "crengine-fonts").apply { mkdirs() }
        val bundled = mapOf(
            "literata.ttf" to "literata",
            "plus_jakarta_sans.ttf" to "plus_jakarta_sans",
            "jetbrains_mono.ttf" to "jetbrains_mono"
        )
        for ((fileName, resName) in bundled) {
            val resId = context.resources.getIdentifier(resName, "font", context.packageName)
            if (resId == 0) continue
            val out = java.io.File(fontCacheDir, fileName)
            try {
                if (!out.exists() || out.length() == 0L) {
                    context.resources.openRawResource(resId).use { input ->
                        java.io.FileOutputStream(out).use { output -> input.copyTo(output) }
                    }
                }
                paths += out.absolutePath
            } catch (e: Exception) {
                CrengineLog.error("CrengineFonts", "Failed to extract bundled font $fileName", e)
            }
        }
        customFontsDir?.let { dirPath ->
            if (dirPath.isNotBlank()) {
                val dir = java.io.File(dirPath)
                dir.listFiles()?.filter { f ->
                    f.isFile && f.name.lowercase().let { n ->
                        n.endsWith(".ttf") || n.endsWith(".otf") || n.endsWith(".ttc") || n.endsWith(".otc")
                    }
                }?.forEach { paths += it.absolutePath }
            }
        }
        if (paths.isNotEmpty()) {
            CrengineNative.nativeRegisterFonts(paths.toTypedArray())
        }
    }
}
