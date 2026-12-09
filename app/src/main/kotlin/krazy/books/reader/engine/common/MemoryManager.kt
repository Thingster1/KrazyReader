package krazy.books.reader.engine.common

import android.os.Handler
import android.webkit.WebView
import java.lang.ref.WeakReference
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Mirrors KrazySuite's BooksReaderActivity MemoryManager.
 *
 * Tracks live resources, child destroyables and WebViews so the reader can tear them down
 * deterministically instead of dropping or clipping content while reading. It intentionally
 * imposes NO size limits on assets — assets are owned elsewhere and must stay intact.
 */
class MemoryManager {

    interface Destroyable {
        fun destroy()
    }

    private data class ResourceEntry(
        val resource: Any,
        val cleanupFn: ((Any) -> Unit)? = null
    )

    private val resources = ConcurrentHashMap.newKeySet<ResourceEntry>()
    private val children = ConcurrentHashMap.newKeySet<Destroyable>()
    private val views = ConcurrentHashMap.newKeySet<WeakReference<WebView>>()
    private val isDestroyed = AtomicBoolean(false)

    fun <T : Any> registerResource(resource: T, cleanupFn: ((T) -> Unit)? = null): T {
        if (isDestroyed.get()) return resource
        resources.add(ResourceEntry(resource, cleanupFn?.let { fn -> { obj: Any -> fn(obj as T) } }))
        return resource
    }

    fun <T : Destroyable> registerChild(child: T): T {
        if (isDestroyed.get()) return child
        children.add(child)
        return child
    }

    fun registerWebView(webView: WebView): WebView {
        if (isDestroyed.get()) return webView
        views.removeAll { it.get() == null }
        views.add(WeakReference(webView))
        return webView
    }

    fun unregisterWebView(webView: WebView?) {
        if (webView == null) return
        views.removeAll { it.get() == null || it.get() === webView }
    }

    fun postDelayed(handler: Handler, delayMs: Long, block: () -> Unit) {
        if (isDestroyed.get()) return
        handler.postDelayed({ if (!isDestroyed.get()) block() }, delayMs)
    }

    fun destroy() {
        if (isDestroyed.getAndSet(true)) return
        for (entry in resources) {
            try {
                entry.cleanupFn?.invoke(entry.resource)
                when (entry.resource) {
                    is Destroyable -> entry.resource.destroy()
                    is AutoCloseable -> entry.resource.close()
                }
            } catch (_: Exception) {
            }
        }
        resources.clear()
        for (child in children) {
            try { child.destroy() } catch (_: Exception) {}
        }
        children.clear()
        for (ref in views) {
            safeDestroyWebView(ref.get())
        }
        views.clear()
    }

    fun safeDestroyWebView(webView: WebView?) {
        if (webView == null) return
        try {
            webView.stopLoading()
            webView.clearHistory()
            webView.clearCache(true)
            webView.loadUrl("about:blank")
            webView.removeAllViews()
            webView.destroy()
        } catch (_: Exception) {
        }
    }
}
