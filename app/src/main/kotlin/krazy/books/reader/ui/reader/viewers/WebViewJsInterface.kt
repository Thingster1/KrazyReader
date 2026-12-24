package krazy.books.reader.ui.reader.viewers

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.ActionMode
import android.view.Menu
import android.view.MenuItem
import android.webkit.JavascriptInterface
import android.webkit.WebView
import androidx.annotation.Keep

/**
 * Dedicated JavascriptInterface class for KrazyWebView communication.
 * Annotated @Keep to guarantee R8/ProGuard preserves @JavascriptInterface entrypoints.
 */
@Keep
class WebViewJsInterface(
    private val onSelection: (String) -> Unit,
    private val onLink: (String) -> Unit,
    private val onTapAction: (String) -> Unit = {},
    private val onSwipeAction: (String) -> Unit = {},
    private val onSubPageChangedCallback: (Int, Int, Int) -> Unit = { _, _, _ -> },
    private val onSelectionBounds: (android.graphics.RectF) -> Unit = {},
    private val onThemeRequestCallback: () -> Unit = {},
    private val onChapterReadyCallback: (Int) -> Unit = {}
) {
    private val mainHandler = Handler(Looper.getMainLooper())

    @JavascriptInterface
    fun onSelectionChanged(text: String) {
        val cleaned = text.trim()
        mainHandler.post { onSelection(cleaned) }
    }

    @JavascriptInterface
    fun onSelectionRect(left: Float, top: Float, right: Float, bottom: Float) {
        val rect = android.graphics.RectF(left, top, right, bottom)
        mainHandler.post { onSelectionBounds(rect) }
    }

    @JavascriptInterface
    fun onLinkClicked(href: String) {
        mainHandler.post { onLink(href) }
    }

    @JavascriptInterface
    fun onTapZone(zone: String) {
        mainHandler.post { onTapAction(zone) }
    }

    @JavascriptInterface
    fun onSwipe(direction: String) {
        mainHandler.post { onSwipeAction(direction) }
    }

    @JavascriptInterface
    fun onSubPageChanged(pageIndex: Int, totalPages: Int, generation: Int) {
        mainHandler.post { onSubPageChangedCallback(pageIndex, totalPages, generation) }
    }

    @JavascriptInterface
    fun onChapterReady(generation: Int) {
        mainHandler.post { onChapterReadyCallback(generation) }
    }

    @JavascriptInterface
    fun onThemeRequested() {
        mainHandler.post { onThemeRequestCallback() }
    }


    @JavascriptInterface
    fun onThemeApplied() {
        // Acknowledge only; nothing to do.
    }

    companion object {
        const val BRIDGE_NAME = "KrazyBridge"
    }
}

/**
 * Custom WebView subclass that preserves native long-press text selection handles
 * while routing action mode triggers to Krazy Reader's CustomSelectionMenuBar.
 */
class KrazyWebView(context: Context) : WebView(context) {

    var onSelectionActionMode: ((Boolean) -> Unit)? = null
    var onPollSelectionText: (() -> Unit)? = null

    override fun startActionMode(callback: ActionMode.Callback?): ActionMode? {
        return startActionMode(callback, ActionMode.TYPE_FLOATING)
    }

    override fun startActionMode(callback: ActionMode.Callback?, type: Int): ActionMode? {
        if (callback == null) return super.startActionMode(null, type)
        val wrapped = if (callback is ActionMode.Callback2) {
            object : ActionMode.Callback2() {
                override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean {
                    val created = callback.onCreateActionMode(mode, menu)
                    menu.clear()
                    onSelectionActionMode?.invoke(true)
                    onPollSelectionText?.invoke()
                    return created
                }

                override fun onPrepareActionMode(mode: ActionMode, menu: Menu): Boolean {
                    menu.clear()
                    onPollSelectionText?.invoke()
                    return false
                }

                override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean {
                    return callback.onActionItemClicked(mode, item)
                }

                override fun onDestroyActionMode(mode: ActionMode) {
                    callback.onDestroyActionMode(mode)
                    onSelectionActionMode?.invoke(false)
                }

                override fun onGetContentRect(mode: ActionMode, view: android.view.View, outRect: android.graphics.Rect) {
                    callback.onGetContentRect(mode, view, outRect)
                }
            }
        } else {
            object : ActionMode.Callback {
                override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean {
                    val created = callback.onCreateActionMode(mode, menu)
                    menu.clear()
                    onSelectionActionMode?.invoke(true)
                    onPollSelectionText?.invoke()
                    return created
                }

                override fun onPrepareActionMode(mode: ActionMode, menu: Menu): Boolean {
                    menu.clear()
                    onPollSelectionText?.invoke()
                    return false
                }

                override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean {
                    return callback.onActionItemClicked(mode, item)
                }

                override fun onDestroyActionMode(mode: ActionMode) {
                    callback.onDestroyActionMode(mode)
                    onSelectionActionMode?.invoke(false)
                }
            }
        }
        return super.startActionMode(wrapped, type)
    }
}
