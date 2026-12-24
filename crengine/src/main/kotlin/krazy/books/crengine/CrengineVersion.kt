package krazy.books.crengine

import android.graphics.Bitmap

internal object CrengineNative {
    init {
        System.loadLibrary("krazycrengine")
    }

    external fun nativeEngineInfo(): String
    external fun nativeInit()
    external fun nativeCreate(): Long
    external fun nativeDestroy(handle: Long)
    external fun nativeOpen(handle: Long, path: String, cacheDir: String): Boolean
    external fun nativeConfigure(
        handle: Long,
        width: Int,
        height: Int,
        fontSizePx: Int,
        lineHeightPct: Int,
        marginLeft: Int,
        marginRight: Int,
        marginTop: Int,
        marginBottom: Int,
        fontFace: String,
        textColor: Int,
        backgroundColor: Int,
        css: String,
        viewMode: Int,
        hyphenation: Boolean
    )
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
}

object CrengineVersion {
    @JvmStatic
    fun engineInfo(): String = CrengineNative.nativeEngineInfo()
}
