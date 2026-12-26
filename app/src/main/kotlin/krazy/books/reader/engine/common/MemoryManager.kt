package krazy.books.reader.engine.common

import android.os.Handler
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import krazy.books.crengine.CrengineNative
import krazy.books.reader.services.crash.CrashLogLevel
import krazy.books.reader.services.crash.CrashReporter
import java.lang.ref.WeakReference
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Full KrazySuite BooksReaderActivity MemoryManager adoption, extended for Krazy Reader.
 *
 * Tracks:
 * - registered resources (engines, readers, converters) with optional cleanup
 * - background child destroyables
 * - closeables and views/WebViews (weakly referenced so the manager itself never leaks UI)
 * - delayed Handler callbacks so none can fire after release
 * - trimmable caches so onTrimMemory can free chapter/asset caches without clipping assets
 * - CREngine native document handles with explicit eviction on close/switch
 *
 * It imposes NO size limits on assets. Memory pressure only clears derived caches; archive
 * resources, inline converted-book assets and currently displayed pages stay intact.
 */
class MemoryManager {

    companion object {
        private const val TAG = "MemoryManager"
    }

    interface Destroyable {
        fun destroy()
    }

    fun interface Trimmable {
        fun onTrimMemory(level: Int)
    }

    private data class ResourceEntry(
        val resource: Any,
        val cleanupFn: ((Any) -> Unit)? = null
    )

    /** Tracks CREngine native document handles for explicit eviction. */
    private data class NativeDocumentEntry(
        val handle: Long,
        val uri: String,
        val format: String,
        val openedAt: Long = System.currentTimeMillis()
    )

    private val resources = ConcurrentHashMap.newKeySet<ResourceEntry>()
    private val pendingRunnables = ConcurrentHashMap.newKeySet<Pair<Handler, Runnable>>()
    private val children = ConcurrentHashMap.newKeySet<Destroyable>()
    private val closeables = ConcurrentHashMap.newKeySet<WeakReference<AutoCloseable>>()
    private val views = ConcurrentHashMap.newKeySet<WeakReference<View>>()
    private val trimmables = ConcurrentHashMap.newKeySet<Trimmable>()
    private val nativeDocuments = ConcurrentHashMap.newKeySet<NativeDocumentEntry>()
    private val isDestroyed = AtomicBoolean(false)

    val destroyed: Boolean
        get() = isDestroyed.get()

    /** Number of CREngine native documents currently tracked. */
    val nativeDocumentCount: Int
        get() = nativeDocuments.size

    fun <T : Any> registerResource(resource: T, cleanupFn: ((T) -> Unit)? = null): T {
        if (isDestroyed.get()) return resource
        resources.add(ResourceEntry(resource, cleanupFn?.let { fn -> { obj: Any -> fn(obj as T) } }))
        return resource
    }

    fun unregisterResource(resource: Any): Boolean {
        val entry = resources.firstOrNull { it.resource === resource } ?: return false
        if (resources.remove(entry)) {
            runCatching {
                if (entry.cleanupFn != null) entry.cleanupFn.invoke(entry.resource)
                else cleanupResource(entry.resource)
            }.onFailure { CrashReporter.logReader(CrashLogLevel.WARN, TAG, "resource unregister cleanup failed", it) }
            return true
        }
        return false
    }

    /**
     * Register a CREngine native document handle for lifecycle tracking and memory reporting.
     * The handle is owned by [CrengineDocument]; eviction here only removes tracking and must
     * never call nativeDestroy directly (that would double-free with the owner's close()).
     * Actual document destruction happens through the registered engine resource cleanup.
     */
    fun registerNativeDocument(handle: Long, uri: String, format: String) {
        if (isDestroyed.get() || handle == 0L) return
        nativeDocuments.add(NativeDocumentEntry(handle, uri, format))
    }

    /**
     * Remove a CREngine native document from tracking. The owning engine's close() (invoked via
     * the registered resource cleanup) remains responsible for nativeDestroy. Safe to call
     * multiple times; returns false if the handle was not tracked.
     */
    fun evictNativeDocument(handle: Long): Boolean {
        if (handle == 0L) return false
        val entry = nativeDocuments.firstOrNull { it.handle == handle } ?: return false
        return nativeDocuments.remove(entry)
    }

    /** Stop tracking all CREngine native documents. Owners still close via resource cleanup. */
    fun evictAllNativeDocuments() {
        nativeDocuments.clear()
    }

    /** Returns memory info from CREngine native layer, or null if no documents tracked. */
    fun nativeMemoryInfo(): String? {
        if (nativeDocuments.isEmpty()) return null
        val first = nativeDocuments.first()
        return runCatching {
            CrengineNative.nativeGetMemoryInfo(first.handle)
        }.getOrNull()
    }

    fun <T : Destroyable> registerChild(child: T): T {
        if (isDestroyed.get()) return child
        children.add(child)
        return child
    }

    fun unregisterChild(child: Destroyable): Boolean = children.remove(child)

    fun <T : AutoCloseable> registerCloseable(closeable: T): T {
        if (isDestroyed.get()) return closeable
        closeables.removeAll { it.get() == null }
        closeables.add(WeakReference<AutoCloseable>(closeable))
        return closeable
    }

    fun registerView(view: View): View {
        if (isDestroyed.get()) return view
        views.removeAll { it.get() == null }
        views.add(WeakReference<View>(view))
        return view
    }

    fun unregisterView(view: View?): Boolean {
        if (view == null) return false
        return views.removeAll { it.get() == null || it.get() === view }
    }

    fun registerWebView(webView: WebView): WebView {
        registerView(webView)
        return webView
    }

    fun unregisterWebView(webView: WebView?) {
        unregisterView(webView)
    }

    fun <T : Trimmable> registerTrimmable(trimmable: T): T {
        if (isDestroyed.get()) return trimmable
        trimmables.add(trimmable)
        return trimmable
    }

    fun unregisterTrimmable(trimmable: Trimmable): Boolean = trimmables.remove(trimmable)

    /**
     * Runs the block after [delayMs], unless the manager is destroyed first.
     * The returned runnable can be passed to [removeCallback].
     */
    fun postDelayed(handler: Handler, delayMs: Long, block: () -> Unit): Runnable {
        if (isDestroyed.get()) return Runnable { }
        lateinit var pair: Pair<Handler, Runnable>
        val wrapped = Runnable {
            try {
                if (!isDestroyed.get()) block()
            } finally {
                pendingRunnables.remove(pair)
            }
        }
        pair = Pair(handler, wrapped)
        pendingRunnables.add(pair)
        handler.postDelayed(wrapped, delayMs)
        return wrapped
    }

    fun postDelayed(handler: Handler, delayMs: Long, runnable: Runnable): Runnable =
        postDelayed(handler, delayMs) { runnable.run() }

    fun removeCallback(handler: Handler, runnable: Runnable?) {
        if (runnable == null) return
        pendingRunnables.removeAll { it.first === handler && it.second === runnable }
        runCatching { handler.removeCallbacks(runnable) }
    }

    /** Forwards memory pressure to engine/cache trimmables without destroying live state. */
    fun trimMemory(level: Int) {
        if (isDestroyed.get()) return
        views.removeAll { it.get() == null }
        closeables.removeAll { it.get() == null }
        val snapshot = trimmables.toList()
        for (trimmable in snapshot) {
            try {
                trimmable.onTrimMemory(level)
            } catch (t: Throwable) {
                CrashReporter.logReader(CrashLogLevel.WARN, TAG, "trimMemory callback failed", t)
            }
        }
    }

    fun destroy() {
        if (isDestroyed.getAndSet(true)) return

        val runnableSnapshot = pendingRunnables.toList()
        for ((handler, runnable) in runnableSnapshot) {
            try { handler.removeCallbacks(runnable) } catch (_: Throwable) {}
        }
        pendingRunnables.clear()

        // Explicitly evict all CREngine native documents before releasing other resources.
        evictAllNativeDocuments()

        val resourceSnapshot = resources.toList()
        for (entry in resourceSnapshot) {
            try {
                if (entry.cleanupFn != null) entry.cleanupFn.invoke(entry.resource)
                else cleanupResource(entry.resource)
            } catch (t: Throwable) {
                CrashReporter.logReader(CrashLogLevel.WARN, TAG, "resource cleanup failed", t)
            }
        }
        resources.clear()

        val childSnapshot = children.toList()
        for (child in childSnapshot) {
            try { child.destroy() } catch (t: Throwable) { CrashReporter.logReader(CrashLogLevel.WARN, TAG, "child destroy failed", t) }
        }
        children.clear()

        val closeableSnapshot = closeables.toList()
        for (ref in closeableSnapshot) {
            try { ref.get()?.close() } catch (t: Throwable) { CrashReporter.logReader(CrashLogLevel.WARN, TAG, "closeable cleanup failed", t) }
        }
        closeables.clear()

        val viewSnapshot = views.toList()
        for (ref in viewSnapshot) {
            try {
                val view = ref.get() ?: continue
                if (view is WebView) safeDestroyWebView(view)
                else {
                    view.clearAnimation()
                    (view.parent as? ViewGroup)?.removeView(view)
                }
            } catch (t: Throwable) {
                CrashReporter.logReader(CrashLogLevel.WARN, TAG, "view cleanup failed", t)
            }
        }
        views.clear()
        trimmables.clear()
    }

    private fun cleanupResource(resource: Any) {
        try {
            when (resource) {
                is Destroyable -> resource.destroy()
                is AutoCloseable -> resource.close()
                else -> Unit
            }
        } catch (t: Throwable) {
            CrashReporter.logReader(CrashLogLevel.WARN, TAG, "resource fallback cleanup failed", t)
        }
    }

    fun safeDestroyWebView(webView: WebView?) {
        if (webView == null) return
        try { webView.stopLoading() } catch (_: Throwable) {}
        try { webView.clearHistory() } catch (_: Throwable) {}
        try { webView.clearCache(true) } catch (_: Throwable) {}
        try { webView.loadUrl("about:blank") } catch (_: Throwable) {}
        try { webView.removeAllViews() } catch (_: Throwable) {}
        try { (webView.parent as? ViewGroup)?.removeView(webView) } catch (_: Throwable) {}
        try { webView.destroy() } catch (t: Throwable) { CrashReporter.logReader(CrashLogLevel.WARN, TAG, "webView.destroy failed", t) }
    }
}
