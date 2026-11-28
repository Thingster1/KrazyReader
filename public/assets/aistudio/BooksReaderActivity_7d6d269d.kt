package com.krazy.suite.books.reader

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.ComponentCallbacks2
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.text.Html
import android.util.Base64
import android.util.Log
import android.view.GestureDetector
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import com.krazy.suite.books.library.LibraryCoverRenderer
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.WebMessageCompat
import androidx.webkit.WebViewAssetLoader
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.krazy.suite.KrazyQuickActivity
import com.krazy.suite.ReaderSettingsActivity
import com.krazy.suite.ReaderTocActivity
import com.krazy.suite.R
import com.krazy.suite.books.render.BookChapter
import com.krazy.suite.books.render.BookIo
import com.krazy.suite.books.render.ComicBookEngine
import com.krazy.suite.books.render.EpubExtractor
import com.krazy.suite.books.render.EpubRenderer
import com.krazy.suite.books.render.FictionBookRenderer
import com.krazy.suite.books.render.HtmlBookEngine
import com.krazy.suite.books.render.MobiRenderer
import com.krazy.suite.books.render.ParsedReflowableBook
import com.krazy.suite.books.settings.TextureFactory
import com.krazy.suite.core.KrazyFileResolver
import com.krazy.suite.core.KrazyPDFRenderer
import com.krazy.suite.db.KrazyDatabaseManager
import com.krazy.suite.dictionary.DictionaryEngine
import com.krazy.suite.dictionary.DictionaryPopup

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.net.URLDecoder
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.thread
import kotlin.math.max

// ================================================================
//  MEMORY MANAGER
// ================================================================

interface Destroyable {
    fun destroy()
}

class MemoryManager {
    companion object {
        private const val TAG = "MemoryManager"
    }

    private val resources = ConcurrentHashMap.newKeySet<ResourceEntry>()
    private val pendingRunnables = ConcurrentHashMap.newKeySet<Pair<Handler, Runnable>>()
    private val children = ConcurrentHashMap.newKeySet<Destroyable>()
    private val closeables = ConcurrentHashMap.newKeySet<java.lang.ref.WeakReference<AutoCloseable>>()
    private val views = ConcurrentHashMap.newKeySet<java.lang.ref.WeakReference<View>>()
    private val isDestroyed = AtomicBoolean(false)

    private data class ResourceEntry(
        val resource: Any,
        val cleanupFn: ((Any) -> Unit)? = null
    )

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

    fun registerView(view: View): View {
        if (isDestroyed.get()) return view
        views.add(java.lang.ref.WeakReference(view))
        return view
    }

    fun postDelayed(handler: Handler, delayMs: Long, runnable: Runnable): Runnable {
        if (isDestroyed.get()) return runnable
        lateinit var pair: Pair<Handler, Runnable>
        val wrapped = Runnable {
            try {
                if (!isDestroyed.get()) runnable.run()
            } finally {
                pendingRunnables.remove(pair)
            }
        }
        pair = Pair(handler, wrapped)
        pendingRunnables.add(pair)
        handler.postDelayed(wrapped, delayMs)
        return wrapped
    }

    fun destroy() {
        if (isDestroyed.getAndSet(true)) return

        val runnableSnapshot = pendingRunnables.toList()
        for ((handler, runnable) in runnableSnapshot) {
            try { handler.removeCallbacks(runnable) } catch (_: Exception) {}
        }
        pendingRunnables.clear()

        val resourceSnapshot = resources.toList()
        for (entry in resourceSnapshot) {
            try {
                if (entry.cleanupFn != null) {
                    entry.cleanupFn.invoke(entry.resource)
                } else {
                    when (entry.resource) {
                        is Destroyable -> entry.resource.destroy()
                        is AutoCloseable -> entry.resource.close()
                    }
                }
            } catch (t: Throwable) {
                Log.w(TAG, "resource cleanup failed", t)
            }
        }
        resources.clear()

        val childSnapshot = children.toList()
        for (child in childSnapshot) {
            try { child.destroy() } catch (t: Throwable) { Log.w(TAG, "child destroy failed", t) }
        }
        children.clear()

        val closeableSnapshot = closeables.toList()
        for (ref in closeableSnapshot) {
            try { ref.get()?.close() } catch (_: Exception) {}
        }
        closeables.clear()

        val viewSnapshot = views.toList()
        for (ref in viewSnapshot) {
            try {
                val view = ref.get() ?: continue
                view.clearAnimation()
                (view.parent as? ViewGroup)?.removeView(view)
            } catch (_: Exception) {}
        }
        views.clear()
    }

    fun safeDestroyWebView(webView: WebView?) {
        if (webView == null) return
        try { webView.stopLoading() } catch (_: Exception) {}
        try { webView.clearHistory() } catch (_: Exception) {}
        try { webView.clearCache(true) } catch (_: Exception) {}
        try { webView.loadUrl("about:blank") } catch (_: Exception) {}
        try { webView.removeAllViews() } catch (_: Exception) {}
        try { (webView.parent as? ViewGroup)?.removeView(webView) } catch (_: Exception) {}
        try { webView.destroy() } catch (t: Throwable) { Log.w(TAG, "webView.destroy failed", t) }
    }
}

// ================================================================
//  BACKGROUND CHAPTER MEASURER
// ================================================================

private class BackgroundChapterMeasurer(
    private val activity: AppCompatActivity,
    private val book: ParsedReflowableBook,
    private val prefsCssPayload: String,
    private val fontFaceCssPayload: String,
    private val readerScript: String,
    private val assetLoader: WebViewAssetLoader,
    private val viewportW: Int,
    private val viewportH: Int,
    private val perChapterTimeoutMs: Long,
    private val sequentialSlots: Int,
    private val alreadyMeasured: (Int) -> Boolean,
    private val chapterLoader: (Int) -> String,
    private val onChapterMeasured: (index: Int, cols: Int) -> Unit,
    private val onComplete: () -> Unit
) {
    companion object {
        private const val TAG = "BackgroundMeasure"
        const val DEFAULT_SEQUENTIAL_SLOTS = 8
        private const val BRIDGE = "measureBridge"
        private const val ASSET_HOST = "appassets.androidplatform.net"
        private const val ASSET_PATH_PREFIX = "/krazy/"
        private const val VIRTUAL_DOMAIN = "https://$ASSET_HOST$ASSET_PATH_PREFIX"

        private val BASE_TAG_RE = Regex(
            "<base\\b[^>]*>",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
        )
        private val AT_IMPORT_RE = Regex(
            "@import\\s+(?:url\\()?[^;]+;",
            RegexOption.IGNORE_CASE
        )
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private var webView: WebView? = null

    private val measured = ConcurrentHashMap.newKeySet<Int>()
    private val inFlight = ConcurrentHashMap.newKeySet<Int>()
    private val failed = ConcurrentHashMap.newKeySet<Int>()
    private val queue = ArrayDeque<Int>()

    @Volatile private var sequentialAnchor: Int = 0
    @Volatile private var currentIndex: Int = -1

    private var gen = 0
    private var pendingGen = -1
    private var timeoutRunnable: Runnable? = null

    @Volatile private var finished = false
    @Volatile private var cancelled = false

    @Volatile private var pausedUntil = 0L
    private val resumeRunnable = Runnable { pump() }

    fun start(initialChapter: Int) {
        sequentialAnchor = initialChapter.coerceAtLeast(0)
        synchronized(this) { seedSequentialWindowLocked() }
        mainHandler.post { createAndStart() }
    }

    fun navigateExplicit(chapterIndex: Int) {
        if (finished || cancelled) return
        if (chapterIndex < 0 || chapterIndex >= book.chapters.size) return
        if (alreadyMeasured(chapterIndex)) return
        mainHandler.post {
            if (finished || cancelled) return@post
            failed.remove(chapterIndex)
            synchronized(this) {
                queue.remove(chapterIndex)
                queue.addFirst(chapterIndex)
            }
            if (pendingGen != -1 && currentIndex != chapterIndex) {
                timeoutRunnable?.let { mainHandler.removeCallbacks(it) }
                timeoutRunnable = null
                val abandoned = currentIndex
                pendingGen = -1
                currentIndex = -1
                if (abandoned >= 0) {
                    inFlight.remove(abandoned)
                    synchronized(this) { queue.add(1.coerceAtMost(queue.size), abandoned) }
                }
            }
            pump()
        }
    }

    fun reanchor(chapterIndex: Int) {
        if (finished || cancelled) return
        val newAnchor = chapterIndex.coerceAtLeast(0)
        if (newAnchor == sequentialAnchor) return
        sequentialAnchor = newAnchor
        synchronized(this) { seedSequentialWindowLocked() }
        mainHandler.post { pump() }
    }

    fun pauseFor(ms: Long) {
        pausedUntil = SystemClock.uptimeMillis() + ms
    }

    private fun seedSequentialWindowLocked() {
        val total = book.chapters.size
        var added = 0
        var i = sequentialAnchor
        while (i < total && added < sequentialSlots) {
            if (i !in measured && i !in inFlight && i !in failed &&
                !alreadyMeasured(i) && !queue.contains(i)) {
                queue.addLast(i)
                added++
            }
            i++
        }
    }

    private fun createAndStart() {
        if (finished || cancelled) return

        val wv = try {
            WebView(activity)
        } catch (t: Throwable) {
            Log.w(TAG, "WebView create failed", t)
            finishAndCleanup()
            return
        }

        wv.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            loadWithOverviewMode = false
            useWideViewPort = false
            allowFileAccess = false
            allowContentAccess = false
            setAllowFileAccessFromFileURLs(false)
            setAllowUniversalAccessFromFileURLs(false)
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            blockNetworkLoads = true
        }

        val root = activity.findViewById<ViewGroup>(android.R.id.content)
        val lp = FrameLayout.LayoutParams(viewportW, viewportH).apply {
            leftMargin = 0
            topMargin = -viewportH * 4
        }
        try {
            root.addView(wv, lp)
        } catch (t: Throwable) {
            Log.w(TAG, "addView failed", t)
            try { wv.destroy() } catch (_: Throwable) {}
            finishAndCleanup()
            return
        }

        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            try {
                if (fontFaceCssPayload.isNotEmpty()) {
                    WebViewCompat.addDocumentStartJavaScript(wv, fontFaceCssPayload, setOf("*"))
                }
                WebViewCompat.addDocumentStartJavaScript(wv, prefsCssPayload, setOf("*"))
                WebViewCompat.addDocumentStartJavaScript(wv, readerScript, setOf("*"))
            } catch (t: Throwable) {
                Log.w(TAG, "addDocumentStartJavaScript failed", t)
            }
        }

        wv.addJavascriptInterface(object {
            @android.webkit.JavascriptInterface
            fun onMeasured(idx: Int, cols: Int) {
                mainHandler.post {
                    if (finished || cancelled) return@post
                    if (pendingGen == -1 || idx != currentIndex) return@post
                    timeoutRunnable?.let { mainHandler.removeCallbacks(it) }
                    timeoutRunnable = null
                    pendingGen = -1
                    currentIndex = -1
                    measured.add(idx)
                    inFlight.remove(idx)
                    onChapterMeasured(idx, cols.coerceAtLeast(1))
                    pump()
                }
            }
        }, BRIDGE)

        wv.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(
                view: WebView?,
                request: WebResourceRequest?
            ): WebResourceResponse? {
                val url = request?.url ?: return null
                return try {
                    assetLoader.shouldInterceptRequest(url)
                } catch (_: Throwable) { null }
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                if (finished || cancelled) return
                val wv = view ?: return
                try { wv.evaluateJavascript(prefsCssPayload, null) } catch (_: Throwable) {}
                if (fontFaceCssPayload.isNotEmpty()) {
                    try { wv.evaluateJavascript(fontFaceCssPayload, null) } catch (_: Throwable) {}
                }
                try {
                    wv.evaluateJavascript(
                        "(function(){" +
                        "function kick(){" +
                        "  try { if (window.__kkRemeasure) window.__kkRemeasure(); } catch(e){}" +
                        "  try { if (window.__kkResettle) window.__kkResettle(); } catch(e){}" +
                        "}" +
                        "kick();" +
                        "setTimeout(kick, 80);" +
                        "setTimeout(kick, 250);" +
                        "setTimeout(kick, 700);" +
                        "document.addEventListener('selectionchange', function() {" +
                        "  const sel = window.getSelection().toString().trim();" +
                        "  if (sel.length > 0) window.readerStream.showContextMenu(sel, 0, 0);" +
                        "});" +
                        "})();",
                        null
                    )
                } catch (_: Throwable) {}
            }
        }

        webView = wv

        try {
            activity.findViewById<View>(R.id.readerWebView)?.bringToFront()
        } catch (_: Throwable) {}

        pump()
    }

    private fun pump() {
        mainHandler.post {
            if (finished || cancelled) return@post
            if (pendingGen != -1) return@post

            val now = SystemClock.uptimeMillis()
            if (now < pausedUntil) {
                mainHandler.removeCallbacks(resumeRunnable)
                mainHandler.postDelayed(resumeRunnable, pausedUntil - now)
                return@post
            }

            val next: Int = synchronized(this) {
                seedSequentialWindowLocked()
                while (queue.isNotEmpty() &&
                    (queue.first() in measured || queue.first() in failed ||
                        alreadyMeasured(queue.first()))) {
                    queue.removeFirst()
                }
                queue.removeFirstOrNull()
            } ?: return@post

            val chapter = book.chapters.getOrNull(next) ?: run {
                measured.add(next)
                onChapterMeasured(next, 1)
                pump()
                return@post
            }

            val html: String = try {
                chapterLoader(next)
            } catch (_: Throwable) {
                ""
            }

            if (html.isNullOrEmpty()) {
                measured.add(next)
                onChapterMeasured(next, 1)
                pump()
                return@post
            }

            gen++
            pendingGen = gen
            val myGen = gen
            currentIndex = next
            inFlight.add(next)

            timeoutRunnable?.let { mainHandler.removeCallbacks(it) }
            val t = Runnable {
                if (pendingGen != myGen) return@Runnable
                Log.w(TAG, "chapter $next timed out")
                pendingGen = -1
                currentIndex = -1
                inFlight.remove(next)
                failed.add(next)
                pump()
            }
            timeoutRunnable = t
            mainHandler.postDelayed(t, perChapterTimeoutMs)

            val href = chapter.href.trimStart('/')
            val base = "$VIRTUAL_DOMAIN$href"
            try {
                webView?.loadDataWithBaseURL(
                    base,
                    wrapWithMeasureBeacon(html, next),
                    "text/html",
                    "UTF-8",
                    null
                )
            } catch (ex: Throwable) {
                Log.w(TAG, "load failed for chapter $next", ex)
                mainHandler.removeCallbacks(t)
                pendingGen = -1
                currentIndex = -1
                inFlight.remove(next)
                failed.add(next)
                pump()
            }
        }
    }

    private fun wrapWithMeasureBeacon(bodyHtml: String, index: Int): String {
        val beacon = """
            <script>
            (function(){
                var __lastCaps = -1;
                function measure(){
                    var COL = document.body;
                    if (!COL) return -1;
                    var de = document.documentElement;
                    var axis = (de && de.getAttribute('data-kk-axis')) || 'h';
                    var caps = 1;
                    try {
                        if (axis === 'v') {
                            var vh = window.innerHeight || 1;
                            var bb = COL.getBoundingClientRect();
                            var sh = Math.max(COL.scrollHeight || 0, bb.height || 0);
                            var ch2 = COL.children;
                            for (var j = 0; j < ch2.length; j++) {
                                var rb = ch2[j].getBoundingClientRect();
                                var bottom = rb.bottom + (window.scrollY || 0);
                                if (bottom > sh) sh = bottom;
                            }
                            caps = Math.max(1, Math.ceil(sh / (vh > 0 ? vh : 1)));
                        } else {
                            var cs = getComputedStyle(COL);
                            var gap = parseFloat(cs.columnGap) || 0;
                            var cw = parseFloat(cs.columnWidth) || 0;
                            var stride = cw > 0 ? cw + gap : (window.innerWidth || 1);
                            if (!(stride > 0)) stride = window.innerWidth || 1;
                            var w = COL.scrollWidth || 0;
                            var b = de ? (de.scrollWidth || 0) : 0;
                            if (b > w) w = b;
                            var box = COL.getBoundingClientRect();
                            var pl = parseFloat(cs.paddingLeft) || 0;
                            var ch = COL.children;
                            for (var i = 0; i < ch.length; i++) {
                                var r = ch[i].getBoundingClientRect();
                                var right = r.right - box.left + pl;
                                if (right > w) w = right;
                            }
                            caps = Math.max(1, Math.round((w + gap) / (stride || window.innerWidth || 1)));
                        }
                    } catch (e) { caps = 1; }
                    return caps;
                }
                function report(){
                    var c = measure();
                    if (c <= 0) return;
                    if (c === __lastCaps) return;
                    __lastCaps = c;
                    try {
                        if (window.$BRIDGE) window.$BRIDGE.onMeasured($index, c);
                    } catch (e) {}
                }
                window.__kkRemeasure = report;
                function go(){
                    var pending = 0;
                    var imgs = document.querySelectorAll('img');
                    for (var i = 0; i < imgs.length; i++) {
                        (function(img){
                            if (img.complete) return;
                            pending++;
                            img.addEventListener('load', function(){
                                if (--pending <= 0) { setTimeout(report, 120); }
                            });
                            img.addEventListener('error', function(){
                                if (--pending <= 0) { setTimeout(report, 120); }
                            });
                        })(imgs[i]);
                    }
                    setTimeout(report, 50);
                    setTimeout(report, 180);
                    if (pending === 0) setTimeout(report, 350);
                }
                if (document.fonts && document.fonts.ready) {
                    document.fonts.ready.then(function(){
                        setTimeout(report, 30);
                        go();
                    });
                } else {
                    if (document.readyState === 'complete') go();
                    else window.addEventListener('load', go);
                }
                var attempts = 0;
                var timer = setInterval(function(){
                    attempts++;
                    report();
                    if (attempts >= 25) clearInterval(timer);
                }, 200);
                setTimeout(report, 1500);
                setTimeout(report, 3000);
            })();
            </script>
        """.trimIndent()

        val idx = bodyHtml.lastIndexOf("</body>", ignoreCase = true)
        return if (idx >= 0) {
            bodyHtml.substring(0, idx) + beacon + bodyHtml.substring(idx)
        } else {
            bodyHtml + beacon
        }
    }

    private fun finishAndCleanup() {
        if (finished) return
        finished = true

        mainHandler.removeCallbacks(resumeRunnable)
        timeoutRunnable?.let { mainHandler.removeCallbacks(it) }
        timeoutRunnable = null

        val wv = webView
        webView = null
        if (wv != null) {
            try { wv.stopLoading() } catch (_: Throwable) {}
            try { wv.removeJavascriptInterface(BRIDGE) } catch (_: Throwable) {}
            try { (wv.parent as? ViewGroup)?.removeView(wv) } catch (_: Throwable) {}
            try { wv.destroy() } catch (_: Throwable) {}
        }

        onComplete()
    }

    fun cancel() {
        cancelled = true
        mainHandler.post { finishAndCleanup() }
    }
}

// ================================================================
//  BOOKS READER ACTIVITY
// ================================================================

class BooksReaderActivity : AppCompatActivity(), Destroyable {

    private enum class Phase { IDLE, PARSING, READING }

    private lateinit var webView: WebView
    private lateinit var imgBookCover: ImageView
    private lateinit var readerTitle: TextView
    private lateinit var readerAuthor: TextView
    private lateinit var readerPageInfo: TextView
    private lateinit var pageSlider: SeekBar
    private lateinit var pageCurrent: TextView
    private lateinit var pageTotal: TextView
    private lateinit var readerToolbar: View
    private lateinit var bottomBar: View

    private lateinit var loaderOverlay: View
    private lateinit var loaderProgress: ProgressBar
    private lateinit var loaderStatus: TextView

    private var filePath: String = ""
    private var bookTitle: String = ""
    private var format: String = ""

    private var currentPage = 0
    private var totalPages = 1
    private var currentSubPage = 0
    private var totalSubPages = 1

    private val chapterPageCounts = ArrayList<Int>()
    private val chapterIsMeasured = ArrayList<Boolean>()
    private var globalTotalPages = 1

    private val hrefToChapterIndex = HashMap<String, Int>(64)

    @Volatile private var phase: Phase = Phase.IDLE
    private var measurer: BackgroundChapterMeasurer? = null

    private var chromeVisible = false
    private var lastSettingsHash = 0
    private var lastLayoutHash = 0
    private var lastModeSignature = 0
    private var lastChromeSignature = 0
    private var lastBgSignature = 0
    private var chromeToggleLock = false

    @Volatile private var chapterReady = false
    @Volatile private var chapterLoadGen = 0
    @Volatile private var gestureLockUntil = 0L
    @Volatile private var linkClickLockUntil = 0L

    @Volatile private var turnLockUntil = 0L

    @Volatile private var pendingSubPage: Int = -1
    @Volatile private var subPageScrollInFlight = false
    private val scrollEvalRunnable = Runnable { flushSubPageScroll() }

    private val bookmarkLock = Any()
    @Volatile private var bookmarkSaveScheduled = false

    private var wantLastSubPage = false
    @Volatile private var pendingAnchor: String? = null

    @Volatile private var currentOffset = -1

    @Volatile private var firstRevealPending = false

    private val chapterHtmlCache = object : LinkedHashMap<Int, String>(4, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, String>?): Boolean {
            if (size <= 1) return false
            var totalBytes = 0L
            for (v in values) totalBytes += v.length.toLong() * 2L
            return totalBytes > 8L * 1024L * 1024L
        }
    }

    private var chapterReadyTimeoutRunnable: Runnable? = null

    private var pdfRenderer: KrazyPDFRenderer? = null
    @Volatile private var reflowableBook: ParsedReflowableBook? = null

    @Volatile private var comicBook: HtmlBookEngine.BookData? = null
    @Volatile private var comicModeActive = false

    @Volatile private var parseThread: Thread? = null

    private val bookLock = ReentrantReadWriteLock()

    private var tocJson: String = "[]"
    private lateinit var gesture: GestureDetector
    private var isReflowable = false
    private var dbManager: KrazyDatabaseManager? = null

    private val mm = MemoryManager()
    private val dictionaryEngine by lazy { mm.registerResource(DictionaryEngine(this)) { it.close() } }

    private val isDestroyed = AtomicBoolean(false)
    private val mainHandler = Handler(Looper.getMainLooper())

    private lateinit var bookAssetLoader: WebViewAssetLoader

    private var readerBackgroundColor: Int = 0

    private var appliedPrefsCss: String = ""
    private var appliedFontFaceCss: String = ""

    private var useWebMessageListener = false
    private var useDocumentStartScript = false

    private val prefsStartHandlers = ArrayList<Any>()
    private val fontStartHandlers = ArrayList<Any>()
    private val highlightStartHandlers = ArrayList<Any>()

    private var lastBookmarkPosition: String = ""

    private data class PageLink(
        val x: Float, val y: Float, val w: Float, val h: Float, val target: String
    )
    private var currentPageLinks: List<PageLink> = emptyList()
    private var currentPageViewportW: Int = 1
    private var currentPageViewportH: Int = 1

    private var streamMode = false

    private val longPressMs = ViewConfiguration.getLongPressTimeout().toLong()

    private var touchSlop: Int = 0

    private var downX = 0f
    private var downY = 0f
    private var downTime = 0L
    private var touchMoved = false

    // -----------------------------------------------------------------
    //  Background helpers
    // -----------------------------------------------------------------

    private data class BgInfo(val color: Int, val url: String?)

    private fun currentBg(): BgInfo {
        val slot = ReaderPrefs.activeBgSlot(this)
        val color = if (slot.kind == "img") {
            if (ReaderPrefs.isNight(this)) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()
        } else {
            ReaderPrefs.activeBgColor(this)
        }
        if (slot.kind != "tex" && slot.kind != "img") return BgInfo(color, null)

        val dm = resources.displayMetrics
        val w = dm.widthPixels.coerceAtLeast(1)
        val h = dm.heightPixels.coerceAtLeast(1)

        val sb = StringBuilder()
        sb.append(if (ReaderPrefs.isNight(this)) 'n' else 'd')
        sb.append('|').append(slot.kind)
        sb.append('|').append(slot.payload)
        sb.append('|').append(w).append('x').append(h)
        if (slot.kind == "img") {
            val lm = bgSourceLastModified(slot.payload)
            if (lm >= 0L) sb.append('|').append(lm)
        }
        sb.append("|v2")
        val ver = Integer.toHexString(sb.toString().hashCode())
        return BgInfo(color, VIRTUAL_DOMAIN + "user_bg/" + ver)
    }

    private fun applyReaderSurface(color: Int) {
        readerBackgroundColor = color
        window.setBackgroundDrawable(ColorDrawable(color))
        findViewById<View>(android.R.id.content).setBackgroundColor(color)
        if (this::webView.isInitialized) webView.setBackgroundColor(color)
        if (this::loaderOverlay.isInitialized) loaderOverlay.setBackgroundColor(color)
    }

    private fun bgSignature(): Int {
        var h = 31
        val slot = ReaderPrefs.activeBgSlot(this)
        h = h * 31 + ReaderPrefs.activeBgColor(this)
        h = h * 31 + slot.kind.hashCode()
        h = h * 31 + slot.payload.hashCode()
        h = h * 31 + (if (ReaderPrefs.isNight(this)) 1 else 0)
        return h
    }

    private fun bgSourceLastModified(uriString: String): Long {
        if (uriString.isEmpty()) return -1L
        return try {
            when {
                uriString.startsWith("content://") -> {
                    val uri = Uri.parse(uriString)
                    val isDocument =
                        uri.pathSegments?.any { it == "document" || it == "tree" } == true
                    val column = if (isDocument) {
                        DocumentsContract.Document.COLUMN_LAST_MODIFIED
                    } else {
                        MediaStore.MediaColumns.DATE_MODIFIED
                    }
                    val fromProvider = runCatching {
                        contentResolver.query(
                            uri, arrayOf(column), null, null, null
                        )?.use { c ->
                            if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else -1L
                        } ?: -1L
                    }.getOrDefault(-1L)

                    if (fromProvider >= 0L) fromProvider
                    else fallbackDocId(uri)
                }
                uriString.startsWith("file://") -> {
                    File(Uri.parse(uriString).path ?: "").lastModified()
                }
                else -> File(uriString).lastModified()
            }
        } catch (_: Throwable) { -1L }
    }

    private fun fallbackDocId(uri: Uri): Long {
        return try {
            val last = uri.lastPathSegment
            val numeric = last?.toLongOrNull()
            if (numeric != null) numeric
            else {
                val h = uri.toString().hashCode().toLong() and 0xFFFFFFFFL
                if (h == 0L) -1L else h
            }
        } catch (_: Throwable) { -1L }
    }

    private fun bgCacheDir(): File = File(cacheDir, "reader_bg")

    private fun renderBgFile(
        slot: ReaderPrefs.BgSlot,
        color: Int,
        w: Int,
        h: Int,
        ver: String
    ): File? {
        try {
            if (w <= 0 || h <= 0 || ver.isEmpty()) return null
            val dir = bgCacheDir()
            if (!dir.isDirectory && !dir.mkdirs()) return null
            val file = File(dir, "$ver.jpg")
            if (file.isFile && file.length() > 0L) return file

            var base: Bitmap? = null
            try {
                base = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(base)
                canvas.drawColor(color)

                if (slot.kind == "tex" && slot.payload.isNotEmpty() &&
                    slot.payload != "none") {
                    var tex: Bitmap? = null
                    try {
                        tex = TextureFactory.render(this, slot.payload, w, h)
                        if (tex != null) {
                            canvas.drawBitmap(tex, 0f, 0f, Paint().apply { alpha = 0xCC })
                        }
                    } finally {
                        try { tex?.recycle() } catch (_: Throwable) {}
                    }
                } else if (slot.kind == "img" && slot.payload.isNotEmpty()) {
                    var img: Bitmap? = null
                    try {
                        img = loadBgBitmap(slot.payload, max(w, h) * 2)
                        if (img != null) {
                            val sx = w.toFloat() / img.width.toFloat()
                            val sy = h.toFloat() / img.height.toFloat()
                            val scale = max(sx, sy)
                            val dw = img.width * scale
                            val dh = img.height * scale
                            val left = (w - dw) / 2f
                            val top = (h - dh) / 2f
                            canvas.save()
                            canvas.translate(left, top)
                            canvas.scale(scale, scale)
                            canvas.drawBitmap(
                                img, 0f, 0f,
                                Paint(Paint.FILTER_BITMAP_FLAG).apply { alpha = 0xFF }
                            )
                            canvas.restore()
                        }
                    } finally {
                        try { img?.recycle() } catch (_: Throwable) {}
                    }
                }

                val tmp = File(dir, "$ver.jpg.tmp")
                var out: FileOutputStream? = null
                try {
                    out = FileOutputStream(tmp)
                    base.compress(Bitmap.CompressFormat.JPEG, 88, out)
                    out.flush()
                } finally {
                    try { out?.close() } catch (_: Throwable) {}
                }
                if (file.exists()) file.delete()
                if (!tmp.renameTo(file)) {
                    try { tmp.delete() } catch (_: Throwable) {}
                    return null
                }

                trimBgCache(dir)
                return file
            } finally {
                try { base?.recycle() } catch (_: Throwable) {}
            }
        } catch (t: Throwable) {
            Log.w(TAG, "renderBgFile failed", t)
            return null
        }
    }

    private fun loadBgBitmap(uriString: String, maxSide: Int): Bitmap? {
        if (uriString.isEmpty()) return null
        val open: () -> java.io.InputStream? = when {
            uriString.startsWith("content://") -> ({
                try { contentResolver.openInputStream(Uri.parse(uriString)) }
                catch (_: Throwable) { null }
            })
            uriString.startsWith("file://") -> ({
                try { File(Uri.parse(uriString).path ?: "").inputStream() }
                catch (_: Throwable) { null }
            })
            else -> ({
                try { File(uriString).inputStream() } catch (_: Throwable) { null }
            })
        }

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        open()?.use { BitmapFactory.decodeStream(it, null, bounds) } ?: return null
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        val larger = max(bounds.outWidth, bounds.outHeight)
        var sample = 1
        while (larger / (sample * 2) >= maxSide.coerceAtLeast(1)) sample *= 2

        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return open()?.use { BitmapFactory.decodeStream(it, null, opts) }
    }

    private fun trimBgCache(dir: File) {
        try {
            val files = dir.listFiles { f -> f.isFile && f.extension == "jpg" }
                ?.sortedByDescending { it.lastModified() }
                ?: return
            for (i in 4 until files.size) {
                try { files[i].delete() } catch (_: Throwable) {}
            }
        } catch (_: Throwable) {}
    }

    companion object {
        private const val TAG = "BooksReaderActivity"
        private const val CHANNEL_NAME = "krazyReader"

        private val REFLOWABLE_FORMATS =
            setOf("epub", "fb2", "fbz", "mobi", "prc", "azw", "azw3", "chm", "md", "txt", "rtf")

        private val COMIC_FORMATS = setOf("cbz", "cbr", "cb7", "cbt")

        private val KNOWN_FORMATS = setOf(
            "epub", "fb2", "fbz", "mobi", "prc", "pdb", "azw", "azw3", "chm",
            "cbz", "cbr", "cb7", "cbt", "pdf", "xps", "djvu", "djv",
            "md", "markdown", "txt", "rtf", "html", "htm", "xhtml", "zip"
        )

        private const val TOC_REQUEST_CODE = 1001

        private const val ASSET_HOST = "appassets.androidplatform.net"
        private const val ASSET_PATH_PREFIX = "/krazy/"
        private const val VIRTUAL_DOMAIN = "https://$ASSET_HOST$ASSET_PATH_PREFIX"
        private const val ORIGIN = "https://$ASSET_HOST"

        private const val NEUTRAL_MARGIN_REM = 1f

        private const val MEASURE_TIMEOUT_MS = 8000L
        private const val CHAPTER_READY_TIMEOUT_MS = 2500L

        private const val MAX_RESOURCE_BYTES = 12 * 1024 * 1024
        private const val MAX_MEDIA_BYTES = 128 * 1024 * 1024
        private const val BOOKMARK_DEBOUNCE_MS = 1000L

        private val BASE_TAG_RE = Regex(
            "<base\\b[^>]*>",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
        )
        private val AT_IMPORT_RE = Regex(
            "@import\\s+(?:url\\()?[^;]+;",
            RegexOption.IGNORE_CASE
        )

        private val EXTERNAL_SCHEMES = setOf("http", "https", "mailto", "tel")

        private const val TURN_DEBOUNCE_MS = 150L
        private const val FIXED_TURN_DEBOUNCE_MS = 120L

        private val TRIVIAL_LABEL_RE = Regex(
            """^(?:
                \d+[.)]?(?:\s*[:.\-–—]\s*.*)?
              | (?:chapter|ch\.?|part|section|book|volume|vol\.?|bk\.?)\s*
                (?:[0-9]+|[ivxlcdm]+|[a-z]+)
                (?:\s*[:.\-–—]\s*.*)?
              | [ivxlcdm]+[.)]?
              | (?:one|two|three|four|five|six|seven|eight|nine|ten|
                   eleven|twelve|thirteen|fourteen|fifteen|sixteen|
                   seventeen|eighteen|nineteen|twenty)(?:\s*[:.\-–—]\s*.*)?
            )$""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.COMMENTS)
        )
        private val HEADING_TAG_RE = Regex(
            "<h([1-6])\\b([^>]*)>(.*?)</h\\1\\s*>",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
        )
        private val HEADING_ID_RE = Regex(
            """(?:id|name)\s*=\s*["']([^"']+)["']""",
            RegexOption.IGNORE_CASE
        )
        private val TITLE_TAG_RE = Regex(
            "<title\\b[^>]*>(.*?)</title\\s*>",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
        )
        private val TAG_STRIP_RE = Regex("<[^>]+>")
        private const val HEADING_SCAN_LIMIT = 32 * 1024
    }

    private fun isUser(src: String?) = src.equals("user", ignoreCase = true)

    private fun useUserFont() = isUser(ReaderPrefs.fontFamilySource(this))

    private fun buildPrefsCss(): String {
        val fontSizeRem = ReaderPrefs.fontSize(this)
        val lineHeight = ReaderPrefs.lineHeight(this)
        val paraSpacingEm = ReaderPrefs.paragraphSpacing(this)
        val marginTop = ReaderPrefs.marginTop(this)
        val marginRight = ReaderPrefs.marginRight(this)
        val marginBottom = ReaderPrefs.marginBottom(this)
        val marginLeft = ReaderPrefs.marginLeft(this)
        val indentEm = ReaderPrefs.indentSize(this)
        val indentMode = ReaderPrefs.indentMode(this)
        val familyCss = fontFamilyCss()
        val textAlign = ReaderPrefs.textAlign(this)
        val fontWeight = ReaderPrefs.fontWeight(this)
        val hyphens = ReaderPrefs.hyphenation(this)
        val resolvedColor = ReaderPrefs.effectiveTextColor(this)
        val textColorHex = String.format(
            "#%06X",
            0xFFFFFF and (resolvedColor ?: ReaderPrefs.textColor(this))
        )

        val uSize   = isUser(ReaderPrefs.fontSizeSource(this))
        val uFamily = useUserFont()
        val uWeight = isUser(ReaderPrefs.fontWeightSource(this))
        val uColor  = resolvedColor != null
        val uLine   = isUser(ReaderPrefs.lineHeightSource(this))
        val uPara   = isUser(ReaderPrefs.paragraphSpacingSource(this))
        val uIndent = isUser(ReaderPrefs.indentModeSource(this))
        val uHyph   = isUser(ReaderPrefs.hyphenationSource(this))
        val uAlign  = isUser(ReaderPrefs.textAlignSource(this))

        val bg = currentBg()
        val bgHex = String.format("#%06X", 0xFFFFFF and bg.color)
        val bgImageCss = if (bg.url == null) "none"
                         else "url('${bg.url.replace("\\", "\\\\").replace("'", "\\'")}')"

        val mTop = if (isUser(ReaderPrefs.marginTopSource(this)))
            marginTop else NEUTRAL_MARGIN_REM
        val mRight = if (isUser(ReaderPrefs.marginRightSource(this)))
            marginRight else NEUTRAL_MARGIN_REM
        val mBottom = if (isUser(ReaderPrefs.marginBottomSource(this)))
            marginBottom else NEUTRAL_MARGIN_REM
        val mLeft = if (isUser(ReaderPrefs.marginLeftSource(this)))
            marginLeft else NEUTRAL_MARGIN_REM

        val hyphensAuto = "auto"
        val hyphensNone = "none"
        val hyphVal = if (hyphens) hyphensAuto else hyphensNone

        val indentRule = if (uIndent) {
            when (indentMode) {
                "first" ->
                    "html.kk-reader body :where(p) { text-indent: var(--kk-indent) !important; }"
                "hanging" ->
                    "html.kk-reader body :where(p) { " +
                        "text-indent: calc(-1 * var(--kk-indent)) !important; " +
                        "padding-left: var(--kk-indent) !important; }"
                else ->
                    "html.kk-reader body :where(p) { text-indent: 0 !important; }"
            }
        } else ""

        val E = "p, li, dd, dt, div, blockquote, td, th, section, article, span"

        val sizeInheritTargets = "p, li, dd, dt, div, blockquote, td, th, section, article"

        val forceSize = if (uSize)
            "html.kk-reader body, " +
            "html.kk-reader body :where($sizeInheritTargets) " +
            "{ font-size: inherit !important; }" else ""

        val linkFix =
            "html.kk-reader body { overflow-wrap: break-word !important; word-break: break-word !important; -webkit-tap-highlight-color: transparent !important; }\n" +
            "html.kk-reader body a { " +
            "  color: inherit !important; " +
            "  text-decoration: none !important; " +
            "  -webkit-text-fill-color: currentColor !important; " +
            "  -webkit-tap-highlight-color: transparent !important; " +
            "} \n" +
            "html.kk-reader body a[href^='http'], html.kk-reader body a[href^='mailto'] { " +
            "  border-bottom: 0.0625rem solid currentColor !important; " +
            "} \n" +
            "html.kk-reader body a:visited, html.kk-reader body a:active { " +
            "  color: inherit !important; -webkit-text-fill-color: currentColor !important; " +
            "} \n" +
            "html.kk-reader body a * { " +
            "  color: inherit !important; text-decoration: none !important; " +
            "  -webkit-text-fill-color: currentColor !important; " +
            "}"

        val forceFamily = if (uFamily)
            "html.kk-reader body, html.kk-reader body :where($E) { font-family: inherit !important; }" else ""
        val forceWeight = if (uWeight)
            "html.kk-reader body, html.kk-reader body :where($E) { font-weight: inherit !important; }" else ""
        val forceLine = if (uLine)
            "html.kk-reader body, html.kk-reader body :where($E) { line-height: inherit !important; }" else ""
        val forceAlignBody = if (uAlign)
            "html.kk-reader body { text-align: $textAlign !important; }" else ""
        val forceAlignElems = if (uAlign)
            "html.kk-reader body :where(p, li, div, blockquote, section, article) " +
                "{ text-align: $textAlign !important; }" else ""
        val forceHyph = if (uHyph)
            "html.kk-reader body :where($E) { " +
                "hyphens: $hyphVal !important; -webkit-hyphens: $hyphVal !important; }" else ""
        val forceColorBody = if (uColor)
            "html.kk-reader body { color: var(--kk-text-color) !important; }" else ""
        val forceColorElems = if (uColor)
            "html.kk-reader body :where($E, h1, h2, h3, h4, h5, h6) " +
                "{ color: inherit !important; }" else ""
        val forcePara = if (uPara)
            "html.kk-reader body :where(p, blockquote) { " +
                "margin-block-start: var(--kk-para-spacing) !important; " +
                "margin-block-end: var(--kk-para-spacing) !important; }" else ""

        val htmlSize   = if (uSize) "font-size: var(--kk-font-size) !important;" else ""
        val htmlFamily = if (uFamily) "font-family: var(--kk-font-family), serif !important;" else ""
        val htmlWeight = if (uWeight) "font-weight: $fontWeight !important;" else ""
        val htmlLine   = if (uLine) "line-height: var(--kk-line-height) !important;" else ""
        val htmlHyph = if (uHyph)
            "-webkit-hyphens: $hyphVal !important; hyphens: $hyphVal !important;" else ""

        val rootVars = StringBuilder()
        if (uSize) rootVars.append("--kk-font-size: ${fontSizeRem}rem;\n")
        if (uLine) rootVars.append("--kk-line-height: $lineHeight;\n")
        if (uPara) rootVars.append("--kk-para-spacing: ${paraSpacingEm}em;\n")
        rootVars.append("--kk-margin-top: ${mTop}rem;\n")
        rootVars.append("--kk-margin-right: ${mRight}rem;\n")
        rootVars.append("--kk-margin-bottom: ${mBottom}rem;\n")
        rootVars.append("--kk-margin-left: ${mLeft}rem;\n")
        rootVars.append("--kk-padH: calc(var(--kk-margin-left) + var(--kk-margin-right));\n")
        rootVars.append("--kk-padV: calc(var(--kk-margin-top) + var(--kk-margin-bottom));\n")
        if (uFamily) rootVars.append("--kk-font-family: $familyCss;\n")
        if (uIndent) rootVars.append("--kk-indent: ${indentEm}em;\n")
        rootVars.append("--kk-bg-color: $bgHex;\n")
        rootVars.append("--kk-bg-image: $bgImageCss;\n")
        if (uColor) rootVars.append("--kk-text-color: $textColorHex;\n")

        return """
            @layer kk-prefs, kk-book;

            :root {
                $rootVars
            }

            html.kk-reader {
                margin: 0 !important;
                padding: 0 !important;
                width: 100vw !important;
                height: 100vh !important;
                overflow: hidden !important;
                background-color: var(--kk-bg-color) !important;
                background-image: var(--kk-bg-image) !important;
                background-size: cover !important;
                background-position: center center !important;
                background-repeat: no-repeat !important;
            }

            html.kk-reader body {
                margin: 0 !important;
                box-sizing: border-box !important;
                width: 100vw !important;
                height: 100vh !important;
                overflow: visible !important;
                padding: var(--kk-margin-top) var(--kk-margin-right)
                         var(--kk-margin-bottom) var(--kk-margin-left) !important;
                column-width: calc(100vw - var(--kk-padH)) !important;
                column-gap: var(--kk-padH) !important;
                column-fill: auto;
                will-change: transform;
                transform-origin: 0 0;
                backface-visibility: hidden;
                background-color: transparent !important;
                background-image: none !important;
            }

            @layer kk-prefs {
                html.kk-reader {
                    $htmlSize
                    $htmlLine
                    $htmlFamily
                    $htmlWeight
                    $htmlHyph
                }

                $forceSize
                $linkFix
                $forceFamily
                $forceWeight
                $forceLine
                $forceAlignBody
                $forceAlignElems
                $forceHyph
                $forcePara
                $forceColorBody
                $forceColorElems
                $indentRule

                html.kk-reader body img,
                html.kk-reader body video {
                    max-width: 100%;
                    max-height: 100vh;
                    height: auto;
                }

                html.kk-reader body audio {
                    display: block;
                    width: 100%;
                    margin: 0.5em 0;
                }
            }

            html.kk-reader[data-kk-axis="v"] body {
                column-width: auto !important;
                column-count: 1 !important;
                column-gap: 0 !important;
                column-fill: balance;
                height: auto !important;
                min-height: 100vh !important;
                width: 100vw !important;
                transform: none !important;
                will-change: auto;
            }

            html.kk-reader[data-kk-mode="scroll"] {
                overscroll-behavior: contain;
                -webkit-overflow-scrolling: touch;
            }

            html.kk-reader[data-kk-mode="scroll"][data-kk-axis="h"] {
                overflow-x: auto !important;
                overflow-y: hidden !important;
            }

            html.kk-reader[data-kk-mode="scroll"][data-kk-axis="h"] body {
                height: 100vh !important;
                column-fill: auto !important;
            }

            html.kk-reader[data-kk-mode="scroll"][data-kk-axis="v"] {
                overflow-x: hidden !important;
                overflow-y: auto !important;
            }
        """.trimIndent()
    }

    private fun buildFontFaceCss(): String {
        if (!useUserFont()) return ""
        val sb = StringBuilder()

        val faces = ReaderPrefs.fontFaces(this)
        if (faces.isNotEmpty()) {
            faces.forEachIndexed { i, face ->
                val file = File(face.path)
                if (!file.isFile) return@forEachIndexed
                val ver = "${file.length()}-${file.lastModified()}"
                val style = if (face.italic) "italic" else "normal"
                sb.append("@font-face{font-family:'KrazyUserFont';")
                sb.append("font-weight:${face.weight};font-style:$style;font-display:swap;")
                sb.append("src:url('${VIRTUAL_DOMAIN}user_font/face/$ver/$i') format('${face.format}');}\n")
            }
            return sb.toString()
        }

        val raw = ReaderPrefs.fontFamily(this)
        val url: String = when {
            raw.startsWith("data:") -> raw
            resolvedUserFontPath() != null ->
                VIRTUAL_DOMAIN.trimEnd('/') + "/user_font"
            else -> return ""
        }

        sb.append("@font-face{")
        sb.append("font-family:'KrazyUserFont';")
        sb.append("font-display:swap;")
        sb.append("src:url('$url') format('${formatHintFor(url)}');")
        sb.append("}\n")
        return sb.toString()
    }

    private fun fontFamilyCss(): String {
        val faces = ReaderPrefs.fontFaces(this)
        val raw = ReaderPrefs.fontFamily(this)
        val isData = raw.startsWith("data:")
        val isPath = resolvedUserFontPath() != null
        if (faces.isNotEmpty() || isData || isPath) return "'KrazyUserFont'"
        return if (raw.isBlank()) "serif"
        else if (raw.contains(' ') && !raw.contains(',') &&
                 !raw.startsWith("'") && !raw.startsWith("\"")) "'$raw'" else raw
    }

    private fun resolvedUserFontPath(): String? {
        val raw = ReaderPrefs.fontFamily(this)
        if (raw.startsWith("data:")) return null
        val path = when {
            raw.startsWith("file://") -> raw.removePrefix("file://")
            raw.startsWith("file:") -> raw.removePrefix("file:")
            else -> raw
        }
        if (!path.startsWith("/")) return null
        val f = File(path)
        return if (f.exists() && f.canRead()) path else null
    }

    private fun formatHintFor(dataUriOrPath: String): String {
        val lower = dataUriOrPath.substringBefore(';').lowercase()
        return when {
            lower.contains("otf") -> "opentype"
            lower.contains("woff2") -> "woff2"
            lower.contains("woff") -> "woff"
            lower.contains("collection") || lower.endsWith(".ttc") -> "truetype"
            else -> "truetype"
        }
    }

    private fun readerModeKey(): String =
        if (ReaderPrefs.readingMode(this) == "scroll") "scroll" else "paginate"

    private fun readerAxisKey(): String {
        val vertical = if (ReaderPrefs.readingMode(this) == "scroll") {
            ReaderPrefs.scrollMode(this) == "v-only"
        } else {
            ReaderPrefs.paginationMode(this) == "v-only"
        }
        return if (vertical) "v" else "h"
    }

    private fun prefsStylePayload(css: String): String {
        val quoted = JSONObject.quote(css)
        val mode = readerModeKey()
        val axis = readerAxisKey()
        val pagMode = ReaderPrefs.paginationMode(this)
        val divide = ReaderPrefs.divideByViewport(this)
        val center = ReaderPrefs.scrollCenterMode(this)
        val chapterBreak = ReaderPrefs.chapterBreak(this)
        val gesture = ReaderPrefs.chapterBreakGesture(this)
        val sens = ReaderPrefs.flingSensitivity(this)
        return """
            (function(){
                var de = document.documentElement;
                if (!de) return;
                de.setAttribute('data-kk-mode', '$mode');
                de.setAttribute('data-kk-axis', '$axis');
                de.setAttribute('data-kk-divide', '$divide');
                de.setAttribute('data-kk-center', '$center');
                window.__kkMode = '$mode';
                window.__kkAxis = '$axis';
                window.__kkPagMode = '$pagMode';
                window.__kkDivide = $divide;
                window.__kkCenter = '$center';
                window.__kkChapterBreak = $chapterBreak;
                window.__kkGesture = '$gesture';
                window.__kkSens = $sens;
                var root = document.head || de;
                if (!root) return;
                var existing = document.querySelector('style[data-kk="prefs"]');
                if (existing && existing.parentNode) existing.parentNode.removeChild(existing);
                var s = document.createElement('style');
                s.setAttribute('data-kk', 'prefs');
                s.textContent = $quoted;
                root.appendChild(s);
            })();
        """.trimIndent()
    }

    private fun fontFacePayload(css: String): String {
        val quoted = JSONObject.quote(css)
        return """
            (function(){
                var de = document.documentElement;
                if (!de) return;
                var root = document.head || de;
                if (!root) return;
                var existing = document.querySelector('style[data-kk="fonts"]');
                if (existing && existing.parentNode) existing.parentNode.removeChild(existing);
                if (!$quoted.length) return;
                var s = document.createElement('style');
                s.setAttribute('data-kk', 'fonts');
                s.textContent = $quoted;
                root.appendChild(s);
            })();
        """.trimIndent()
    }

    private fun highlightCssPayload(): String {
        val css =
            "::highlight(kk-yellow){background-color:rgba(255,235,59,0.45);}" +
            "::highlight(kk-green){background-color:rgba(76,175,80,0.35);}" +
            "::highlight(kk-pink){background-color:rgba(233,30,99,0.30);}" +
            "::highlight(kk-blue){background-color:rgba(33,150,243,0.30);}" +
            "::highlight(kk-underline){text-decoration:underline;text-decoration-thickness:0.125rem;}"
        val quoted = JSONObject.quote(css)
        return """
            (function(){
                var de = document.documentElement;
                if (!de) return;
                var root = document.head || de;
                if (!root) return;
                var existing = document.querySelector('style[data-kk="highlights"]');
                if (existing && existing.parentNode) existing.parentNode.removeChild(existing);
                var s = document.createElement('style');
                s.setAttribute('data-kk', 'highlights');
                s.textContent = $quoted;
                root.appendChild(s);
            })();
        """.trimIndent()
    }

    private fun buildReaderScript(): String {
        val channel = CHANNEL_NAME
        val useMessage = useWebMessageListener

        val bridgeInit = if (useMessage) """
            var __port = null;
            function __bindPort() {
                if (__port) return true;
                var p = window['$channel'];
                if (p) {
                    __port = p;
                    try {
                        __port.onmessage = function(e) {
                            try { __handle(JSON.parse(e.data)); } catch (err) {}
                        };
                    } catch (err) {}
                    return true;
                }
                return false;
            }
            function __send(obj) {
                if (!__bindPort()) return;
                try { __port.postMessage(JSON.stringify(obj)); } catch (e) {}
            }
            try { __bindPort(); } catch (e) {}
        """ else """
            function __send(obj) { /* no bridge available */ }
        """.trimIndent()

        return """
        (function() {
        'use strict';
        if (window.__kkInstalled) return;
        window.__kkInstalled = true;
        $bridgeInit

        var COL = null;
        var __sent = -1;
        var __ready = false;
        var __revealed = false;
        var __sub = 0;
        var __cols = 1;
        var __userMoved = false;
        var __chrome = false;
        var __edgeAt = 0;
        var __anchorOff = -1;
        var __locTimer = 0;
        var __locIdx = 0;
        var __tn = null;
        var __ts = null;
        var __down = null;

        var __mode = 'paginate';
        var __axis = 'h';
        var __pagMode = 'paginated';
        var __divide = false;
        var __center = 'continuous';
        var __chapterBreak = false;
        var __gesture = 'fling';
        var __sens = 5;
        var __scrollTimer = 0;

        function gen() { return window.__kkGen | 0; }

        function isH() { return __axis !== 'v'; }
        function viewport() {
            var v = isH() ? (window.innerWidth || 1) : (window.innerHeight || 1);
            return v > 0 ? v : 1;
        }
        function readScroll() {
            var de = document.documentElement || {};
            var bd = document.body || {};
            return isH()
                ? (window.scrollX || de.scrollLeft || bd.scrollLeft || 0)
                : (window.scrollY || de.scrollTop || bd.scrollTop || 0);
        }
        function maxScroll() {
            var de = document.documentElement || {};
            var bd = document.body || {};
            var size = isH() ? (de.scrollWidth || bd.scrollWidth || 0)
                             : (de.scrollHeight || bd.scrollHeight || 0);
            return Math.max(0, size - viewport());
        }
        function scrollToAxis(pos) {
            try {
                if (isH()) window.scrollTo(pos, 0); else window.scrollTo(0, pos);
            } catch (e) {}
        }
        function countPages() {
            if (isH()) return countCols();
            var bd = document.body;
            if (!bd) return 1;
            var sh = bd.scrollHeight || 0;
            try {
                var bb = bd.getBoundingClientRect();
                if (bb && bb.height > sh) sh = bb.height;
            } catch (e) {}
            var kids = bd.children;
            for (var i = 0; i < kids.length; i++) {
                var r = kids[i].getBoundingClientRect();
                var b = r.bottom + (window.scrollY || 0);
                if (b > sh) sh = b;
            }
            var v = viewport();
            return Math.max(1, Math.ceil(sh / (v > 0 ? v : 1)));
        }

        function applyIndentAttr() {
            try {
                var mode = document.documentElement.getAttribute('data-kk-indent-mode') || 'first';
                document.documentElement.setAttribute('data-kk-indent', mode);
            } catch (e) {}
        }

        function totalColumnWidth() {
            if (!COL) return 0;
            var w = COL.scrollWidth || 0;
            var b = document.documentElement.scrollWidth || 0;
            if (b > w) w = b;
            var box = COL.getBoundingClientRect();
            var pl = parseFloat(getComputedStyle(COL).paddingLeft) || 0;
            var ch = COL.children;
            for (var i = 0; i < ch.length; i++) {
                var r = ch[i].getBoundingClientRect();
                var right = r.right - box.left + pl;
                if (right > w) w = right;
            }
            return w;
        }

        function countCols() {
            if (!COL) return 1;
            var cs = getComputedStyle(COL);
            var gap = parseFloat(cs.columnGap) || 0;
            var cw = parseFloat(cs.columnWidth) || 0;
            var stride = cw > 0 ? cw + gap : window.innerWidth;
            if (!(stride > 0)) stride = window.innerWidth;
            var sw = totalColumnWidth();
            if (sw <= 0) return 1;
            return Math.max(1, Math.round((sw + gap) / stride));
        }

        function strideWidth() {
            if (!COL) return window.innerWidth;
            var cs = getComputedStyle(COL);
            var cw = parseFloat(cs.columnWidth) || 0;
            var gap = parseFloat(cs.columnGap) || 0;
            if (cw > 0) return cw + gap;
            return window.innerWidth;
        }

        function clampSub(n) {
            return Math.max(0, Math.min(__cols - 1, n | 0));
        }

        function setSub(n) {
            __sub = n;
            if (!COL) return;
            if (__mode === 'paginate' && isH()) {
                COL.style.transform = n > 0
                    ? 'translateX(' + (-n * strideWidth()) + 'px)'
                    : 'translateX(0)';
                return;
            }
            scrollToAxis(n * viewport());
        }

        function buildNodes() {
            if (__tn) return;
            __tn = [];
            __ts = [];
            var total = 0;
            var walker = document.createTreeWalker(
                document.body, NodeFilter.SHOW_TEXT,
                { acceptNode: function(n) {
                    var p = n.parentNode;
                    if (!p) return NodeFilter.FILTER_REJECT;
                    var t = p.nodeName;
                    if (t === 'SCRIPT' || t === 'STYLE' || t === 'NOSCRIPT')
                        return NodeFilter.FILTER_REJECT;
                    return NodeFilter.FILTER_ACCEPT;
                } },
                false
            );
            var n;
            while ((n = walker.nextNode())) {
                __tn.push(n);
                __ts.push(total);
                total += n.nodeValue.length;
            }
        }

        function lastRectOfNode(i) {
            var r = document.createRange();
            r.selectNodeContents(__tn[i]);
            var rs = r.getClientRects();
            for (var k = rs.length - 1; k >= 0; k--) {
                if (rs[k].width > 0 || rs[k].height > 0) return rs[k];
            }
            return null;
        }

        function charBefore(n, i) {
            var len = n.nodeValue.length;
            var r = document.createRange();
            for (var j = i; j < len && j < i + 16; j++) {
                r.setStart(n, j);
                r.setEnd(n, j + 1);
                var rs = r.getClientRects();
                if (rs.length && (rs[0].width > 0 || rs[0].height > 0)) {
                    return isH() ? rs[0].right <= 0.5 : rs[0].bottom <= 0.5;
                }
            }
            return false;
        }

        function locate() {
            if (!COL) return -1;
            buildNodes();
            var cnt = __tn.length;
            if (!cnt) return 0;
            var i = Math.min(__locIdx, cnt - 1);
            var r;
            while (i > 0) {
                r = lastRectOfNode(i);
                if (r && (isH() ? r.right <= 0.5 : r.bottom <= 0.5)) break;
                i--;
            }
            while (i < cnt) {
                r = lastRectOfNode(i);
                if (r && (isH() ? r.right > 0.5 : r.bottom > 0.5)) break;
                i++;
            }
            if (i >= cnt) i = cnt - 1;
            __locIdx = i;
            var n = __tn[i];
            var lo = 0, hi = n.nodeValue.length;
            while (lo < hi) {
                var mid = (lo + hi) >> 1;
                if (charBefore(n, mid)) lo = mid + 1; else hi = mid;
            }
            return __ts[i] + lo;
        }

        function pageOfRect(rect) {
            var box = COL.getBoundingClientRect();
            if (isH()) {
                var padL = parseFloat(getComputedStyle(COL).paddingLeft) || 0;
                var x = rect.left - box.left - padL;
                return Math.max(0, Math.floor(x / viewport() + 0.01));
            }
            var padT = parseFloat(getComputedStyle(COL).paddingTop) || 0;
            var y = rect.top - box.top - padT;
            return Math.max(0, Math.floor(y / viewport() + 0.01));
        }

        function pageForOffset(off) {
            if (!COL || off < 0) return -1;
            buildNodes();
            var cnt = __tn.length;
            if (!cnt) return -1;
            var lo = 0, hi = cnt - 1;
            while (lo < hi) {
                var mid = (lo + hi + 1) >> 1;
                if (__ts[mid] <= off) lo = mid; else hi = mid - 1;
            }
            var n = __tn[lo];
            var len = n.nodeValue.length;
            var o = Math.max(0, Math.min(off - __ts[lo], len));
            var rect = null;
            var r = document.createRange();
            for (var j = o; j < len && j < o + 16 && !rect; j++) {
                r.setStart(n, j);
                r.setEnd(n, j + 1);
                var rs = r.getClientRects();
                if (rs.length && (rs[0].width > 0 || rs[0].height > 0)) rect = rs[0];
            }
            if (!rect && n.parentNode && n.parentNode.getBoundingClientRect) {
                rect = n.parentNode.getBoundingClientRect();
            }
            if (!rect) return -1;
            return pageOfRect(rect);
        }

        function anchorPage(id) {
            if (!COL || !id) return -1;
            var el = document.getElementById(id) || document.getElementsByName(id)[0];
            if (!el) return -1;
            return pageOfRect(el.getBoundingClientRect());
        }

        function targetPage() {
            var t = window.__kkTarget;
            if (!t) return 0;
            var p = -1;
            if (t.anchor) p = anchorPage(t.anchor);
            if (p < 0 && t.off >= 0) p = pageForOffset(t.off);
            if (p < 0) p = (t.sub < 0) ? (__cols - 1) : t.sub;
            return clampSub(p);
        }

        function notifyPage() {
            __send({ type: 'page', gen: gen(), sub: __sub, cols: __cols });
            clearTimeout(__locTimer);
            __locTimer = setTimeout(function() {
                var off = -1;
                try { off = locate(); } catch (e) {}
                __send({ type: 'loc', gen: gen(), sub: __sub, off: off });
            }, 350);
        }

        function reportCols() {
            if (!COL) return;
            var c = countPages();
            var changed = (c !== __cols);
            __cols = c;
            if (c !== __sent) {
                __sent = c;
                __send({ type: 'columns', gen: gen(), cols: c });
            }
            if (!__revealed) return;
            if (changed && !__userMoved) {
                setSub(targetPage());
                notifyPage();
            } else if (changed && __sub >= c) {
                setSub(clampSub(__sub));
                notifyPage();
            }
        }

        function reveal() {
            __revealed = true;
            var s = document.getElementById('kk-hide');
            if (s && s.parentNode) s.parentNode.removeChild(s);
        }

        function stylesReady() {
            var links = document.querySelectorAll('link[rel~="stylesheet"]');
            for (var i = 0; i < links.length; i++) {
                if (!links[i].sheet && !links[i].disabled) return false;
            }
            return true;
        }

        function settle() {
            var t0 = Date.now();
            var finished = false;
            var announced = false;
            function announce() {
                if (announced) return;
                announced = true;
                reveal();
                if (!__ready) {
                    __ready = true;
                    __cols = countPages();
                    __sent = __cols;
                    __send({ type: 'columns', gen: gen(), cols: __cols });
                    __send({ type: 'chapterReady', gen: gen() });
                }
                notifyPage();
            }
            function finish() {
                if (finished) return;
                finished = true;
                __cols = countPages();
                __sent = __cols;
                setSub(targetPage());
                requestAnimationFrame(announce);
                setTimeout(announce, 120);
            }
            function poll() {
                if (finished) return;
                try { COL.getBoundingClientRect(); } catch (e) {}
                var fontsBusy = !!(document.fonts && document.fonts.status === 'loading');
                if ((stylesReady() && !fontsBusy) || Date.now() - t0 > 600) finish();
                else setTimeout(poll, 16);
            }
            poll();
        }

        function sendEdge(dir) {
            var now = Date.now();
            if (now - __edgeAt <= 700) return;
            __edgeAt = now;
            __send({ type: 'edge', gen: gen(), dir: dir });
        }

        function turn(dir) {
            if (!COL || !__revealed) return 0;
            __userMoved = true;
            __anchorOff = -1;

            if (__mode === 'scroll') {
                var pos = readScroll();
                var max = maxScroll();
                if (dir > 0 ? pos >= max - 2 : pos <= 2) {
                    sendEdge(dir);
                    return dir;
                }
                var target = Math.max(0, Math.min(max, pos + dir * viewport()));
                scrollToAxis(target);
                __sub = Math.round(target / viewport());
                notifyPage();
                return 0;
            }

            var n = __sub + dir;
            if (n < 0 || n >= __cols) {
                sendEdge(dir);
                return dir;
            }
            setSub(n);
            window.__kkTarget = { sub: n, off: -1, anchor: null };
            notifyPage();
            return 0;
        }

        function boundarySwipe(dx, dy, dt) {
            if (__mode !== 'scroll') return false;
            var delta = isH() ? dx : dy;
            var dist = Math.abs(delta);
            if (dist < 24) return false;
            var pos = readScroll();
            var max = maxScroll();
            var forward = delta < 0;
            if (forward && pos >= max - 4) {
                if (!__chapterBreak) { sendEdge(1); return true; }
                if (__gesture === 'fling' &&
                    dist > (30 + __sens * 12) && dt < 420) {
                    sendEdge(1); return true;
                }
            } else if (!forward && pos <= 4) {
                if (!__chapterBreak) { sendEdge(-1); return true; }
                if (__gesture === 'fling' &&
                    dist > (30 + __sens * 12) && dt < 420) {
                    sendEdge(-1); return true;
                }
            }
            return false;
        }

        function boundaryTap(zone) {
            if (__mode !== 'scroll') return false;
            var pos = readScroll();
            var max = maxScroll();
            if (zone === 'next' && pos >= max - 4 &&
                (!__chapterBreak || __gesture === 'tap')) {
                sendEdge(1); return true;
            }
            if (zone === 'prev' && pos <= 4 &&
                (!__chapterBreak || __gesture === 'tap')) {
                sendEdge(-1); return true;
            }
            return false;
        }

        function tapZone(x, y) {
            var w = window.innerWidth || 1;
            var h = window.innerHeight || 1;
            if (__mode === 'scroll') {
                if (isH()) {
                    if (x < w / 3) return 'prev';
                    if (x > w * 2 / 3) return 'next';
                    return 'center';
                }
                if (y > h * 2 / 3) return 'next';
                if (y < h / 3) return 'prev';
                return 'center';
            }
            if (isH()) {
                if (x < w / 3) return 'prev';
                if (x > w * 2 / 3) return 'next';
                return 'center';
            }
            if (y < h / 3) return 'prev';
            if (y > h * 2 / 3) return 'next';
            return 'center';
        }

        function hasSel() {
            try {
                var s = window.getSelection();
                return !!(s && !s.isCollapsed);
            } catch (e) { return false; }
        }

        function onLink(el) {
            try { return !!(el && el.closest && el.closest('a[href]')); } catch (e) { return false; }
        }

        function installInput() {
            try { document.documentElement.style.touchAction = 'manipulation'; } catch (e) {}
            var opts = { passive: true, capture: true };
            document.addEventListener('touchstart', function(e) {
                if (!e.touches || e.touches.length !== 1) { __down = null; return; }
                var t = e.touches[0];
                __down = { x: t.clientX, y: t.clientY, t: Date.now(), sel: hasSel(), link: onLink(e.target) };
            }, opts);
            document.addEventListener('touchcancel', function() { __down = null; }, opts);
            document.addEventListener('touchend', function(e) {
                var d = __down;
                __down = null;
                if (!d || !__revealed || !e.changedTouches || !e.changedTouches.length) return;
                var t = e.changedTouches[0];
                var dx = t.clientX - d.x;
                var dy = t.clientY - d.y;
                var dt = Date.now() - d.t;
                var adx = Math.abs(dx), ady = Math.abs(dy);
                if (d.sel || hasSel()) return;

                if (__mode === 'scroll') {
                    if (adx < 12 && ady < 12 && dt < 450) {
                        if (d.link) return;
                        var zoneS = tapZone(t.clientX, t.clientY);
                        if (__chrome || zoneS === 'center') {
                            __send({ type: 'tap', gen: gen(), zone: zoneS });
                        } else if (!boundaryTap(zoneS)) {
                            turn(zoneS === 'next' ? 1 : -1);
                        }
                        return;
                    }
                    if (!__chrome) boundarySwipe(dx, dy, dt);
                    return;
                }

                var swipeAllowed = __pagMode !== 'paginated';
                var main = isH() ? dx : dy;
                var cross = isH() ? adx : ady;
                var other = isH() ? ady : adx;
                if (swipeAllowed && cross > 50 && cross > other * 1.5 && dt < 800) {
                    if (__chrome) return;
                    turn(main < 0 ? 1 : -1);
                    return;
                }
                if (adx < 12 && ady < 12 && dt < 450) {
                    if (d.link) return;
                    var zone = tapZone(t.clientX, t.clientY);
                    if (zone === 'center' || __chrome) {
                        __send({ type: 'tap', gen: gen(), zone: zone });
                    } else {
                        turn(zone === 'next' ? 1 : -1);
                    }
                }
            }, opts);
        }

        function onScroll() {
            if (!__revealed || __mode !== 'scroll') return;
            var total = __cols > 0 ? __cols : countPages();
            var p = Math.max(0, Math.min(total - 1,
                Math.round(readScroll() / viewport())));
            var changed = p !== __sub;
            __sub = p;
            __userMoved = true;
            if (changed) notifyPage();
            if (__divide && __center === 'centered') {
                clearTimeout(__scrollTimer);
                __scrollTimer = setTimeout(function() {
                    scrollToAxis(__sub * viewport());
                }, 140);
            }
        }

        function init() {
            COL = document.body;
            if (!COL) return;
            __chrome = !!window.__kkChrome;
            var de = document.documentElement;
            __mode = (window.__kkMode === 'scroll') ? 'scroll' : 'paginate';
            __axis = (window.__kkAxis === 'v') ? 'v' : 'h';
            if (!window.__kkMode) {
                __mode = de.getAttribute('data-kk-mode') === 'scroll' ? 'scroll' : 'paginate';
            }
            if (!window.__kkAxis) {
                __axis = de.getAttribute('data-kk-axis') === 'v' ? 'v' : 'h';
            }
            __pagMode = window.__kkPagMode || (__axis === 'v' ? 'v-only' : 'paginated');
            __divide = !!window.__kkDivide || de.getAttribute('data-kk-divide') === 'true';
            __center = window.__kkCenter || 'continuous';
            __chapterBreak = !!window.__kkChapterBreak;
            __gesture = (window.__kkGesture === 'tap') ? 'tap' : 'fling';
            __sens = Math.max(1, Math.min(10, (window.__kkSens | 0) || 5));
            document.documentElement.classList.add('kk-reader');
            applyIndentAttr();
            installInput();
            window.addEventListener('scroll', onScroll, { passive: true });
            var imgs = document.querySelectorAll('img');
            for (var i = 0; i < imgs.length; i++) {
                if (!imgs[i].complete) {
                    imgs[i].addEventListener('load', function() { setTimeout(reportCols, 50); });
                }
            }
            settle();
        }

        window.kkInitChapter = function() {};
        window.kkTurn = turn;
        window.kkSetChrome = function(v) { __chrome = !!v; };

        window.kkGoToPage = function(idx) {
            if (!COL) return;
            __userMoved = true;
            __anchorOff = -1;
            setSub(clampSub(idx));
            window.__kkTarget = { sub: clampSub(idx), off: -1, anchor: null };
            notifyPage();
        };

        window.kkAnchorPage = function(id) {
            return anchorPage(id);
        };

        window.kkCaptureAnchor = function() {
            if (!__revealed) return;
            try { __anchorOff = locate(); } catch (e) { __anchorOff = -1; }
        };

        function reflowSeek() {
            if (!COL) return;
            __cols = countPages();
            var p = (__anchorOff >= 0) ? pageForOffset(__anchorOff) : -1;
            setSub(clampSub(p >= 0 ? p : __sub));
            __sent = __cols;
            __send({ type: 'reflowed', gen: gen(), cols: __cols });
            notifyPage();
        }

        window.__kkResettle = function() {
            if (!COL) return;
            __cols = countPages();
            __sent = __cols;
            __send({ type: 'columns', gen: gen(), cols: __cols });
            var p = -1;
            if (__anchorOff >= 0) p = pageForOffset(__anchorOff);
            if (p < 0) p = __userMoved ? __sub : targetPage();
            setSub(clampSub(p));
            notifyPage();
        };

        window.kkApplyPrefs = function(vars) {
            var r = document.documentElement.style;
            for (var k in vars) {
                if (Object.prototype.hasOwnProperty.call(vars, k)) {
                    r.setProperty(k, vars[k]);
                }
            }
            requestAnimationFrame(reflowSeek);
        };

        window.kkSetIndentMode = function(mode) {
            try {
                document.documentElement.setAttribute('data-kk-indent-mode', mode);
                document.documentElement.setAttribute('data-kk-indent', mode);
            } catch (e) {}
            requestAnimationFrame(reflowSeek);
        };

        var HIGHLIGHT_SUPPORTED = (typeof CSS !== 'undefined' && CSS.highlights);

        function rangeFromOffsets(start, end) {
            var walker = document.createTreeWalker(
                document.body, NodeFilter.SHOW_TEXT,
                { acceptNode: function(n) {
                    var p = n.parentNode;
                    if (!p) return NodeFilter.FILTER_REJECT;
                    var t = p.nodeName;
                    if (t === 'SCRIPT' || t === 'STYLE' || t === 'NOSCRIPT')
                        return NodeFilter.FILTER_REJECT;
                    return NodeFilter.FILTER_ACCEPT;
                } },
                false
            );
            var total = 0, startNode, startOff, endNode, endOff, n;
            while ((n = walker.nextNode())) {
                var len = n.nodeValue.length;
                if (startNode === undefined && total + len > start) {
                    startNode = n; startOff = start - total;
                }
                if (total + len >= end) {
                    endNode = n; endOff = end - total;
                    break;
                }
                total += len;
            }
            if (startNode === undefined || endNode === undefined) return null;
            var r = document.createRange();
            r.setStart(startNode, startOff);
            r.setEnd(endNode, endOff);
            return r;
        }

        window.kkApplyHighlights = function(list) {
            if (!HIGHLIGHT_SUPPORTED) return;
            CSS.highlights.clear();
            for (var i = 0; i < list.length; i++) {
                var h = list[i];
                var r = rangeFromOffsets(h.start, h.end);
                if (!r) continue;
                var hl = new Highlight(r);
                CSS.highlights.set(h.id, hl);
            }
        };

        window.addEventListener('load', function() {
            setTimeout(reportCols, 60);
            setTimeout(reportCols, 400);
            setTimeout(reportCols, 1200);
        });

        if (document.fonts && document.fonts.ready) {
            document.fonts.ready.then(function() {
                setTimeout(reportCols, 50);
                setTimeout(reportCols, 400);
            });
        }

        setTimeout(function() { try { window.__kkResettle(); } catch (e) {} }, 1500);
        setTimeout(reportCols, 2500);

        if (document.readyState === 'loading') {
            document.addEventListener('DOMContentLoaded', init);
        } else {
            init();
        }
        })();
        """.trimIndent()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        touchSlop = ViewConfiguration.get(this).scaledTouchSlop

        setContentView(R.layout.activity_books_reader)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (chromeVisible) {
                    finish()
                } else {
                    toggleChrome()
                }
            }
        })

        mm.registerView(findViewById(android.R.id.content))

        webView = findViewById(R.id.readerWebView)
        mm.registerView(webView)

        readerTitle = findViewById(R.id.readerTitle)
        readerAuthor = findViewById(R.id.readerAuthor)
        readerPageInfo = findViewById(R.id.readerPageInfo)
        pageSlider = findViewById(R.id.pageSlider)
        pageCurrent = findViewById(R.id.pageCurrent)
        pageTotal = findViewById(R.id.pageTotal)
        readerToolbar = findViewById(R.id.readerToolbar)
        bottomBar = findViewById(R.id.bottomBar)

        readerToolbar.bringToFront()
        bottomBar.bringToFront()

        applyReaderSurface(currentBg().color)

        resolveIntentPath(intent)
        Log.d(TAG, "onCreate path=$filePath format=$format")

        readerTitle.text = bookTitle
        readerAuthor.text = ""
        lastSettingsHash = ReaderPrefs.settingsHash(this)
        lastLayoutHash = computeLayoutHash()
        lastModeSignature = computeModeSignature()
        lastChromeSignature = computeChromeSignature()
        lastBgSignature = bgSignature()

        useWebMessageListener =
            WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)
        useDocumentStartScript =
            WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)

        setupWebView()
        setupLoaderOverlay()
        setupToolbar()
        setupPageSlider()
        setupGestures()

        applyChromeVisibility()

        routeContent()
    }

    private fun resolveIntentPath(intent: Intent?) {
        if (intent == null) {
            filePath = ""
            bookTitle = ""
            format = ""
            return
        }

        val explicitPath = intent.getStringExtra("open_path") ?: ""
        val resolved: File? = when {
            explicitPath.isNotEmpty() -> {
                if (explicitPath.startsWith("content://") ||
                    explicitPath.startsWith("file://")) {
                    KrazyFileResolver.resolveToFile(this, explicitPath)
                } else {
                    File(explicitPath).takeIf { it.isFile }
                }
            }
            intent.data != null ->
                KrazyFileResolver.resolveToFile(this, intent.data.toString())
            else -> null
        }

        if (resolved == null) {
            filePath = ""
            bookTitle = intent.getStringExtra("open_title") ?: ""
            format = intent.getStringExtra("open_format") ?: ""
            return
        }

        filePath = resolved.absolutePath
        bookTitle = intent.getStringExtra("open_title")
            ?: resolved.nameWithoutExtension
        format = resolveReaderFormat(
            resolved.name,
            intent.getStringExtra("open_format")
        )
    }

    private fun resolveReaderFormat(name: String, declared: String?): String {
        val lower = name.lowercase()
        if (lower.endsWith(".fb2.zip")) return "fb2"
        val ext = lower.substringAfterLast('.', "")
        if (ext.isNotEmpty() && ext in KNOWN_FORMATS) return ext

        val hint = (declared ?: "").lowercase()
        return when {
            hint.contains("epub") -> "epub"
            hint.contains("fictionbook") || hint.contains("fb2") -> "fb2"
            hint.contains("mobipocket") || hint.contains("mobi") || hint.contains("prc") -> "mobi"
            hint.contains("azw3") || hint.contains("kf8") -> "azw3"
            hint.contains("azw") -> "azw"
            hint.contains("djvu") -> "djvu"
            hint.contains("xps") -> "xps"
            hint.contains("pdf") -> "pdf"
            hint.contains("cbz") || hint.contains("comicbook") -> "cbz"
            hint.contains("cbr") || hint.contains("rar") -> "cbr"
            hint.contains("cb7") || hint.contains("7z") -> "cb7"
            hint.contains("cbt") || hint.contains("tar") -> "cbt"
            hint.contains("chm") -> "chm"
            hint.contains("markdown") -> "md"
            hint.contains("text/plain") -> "txt"
            hint.contains("rtf") -> "rtf"
            hint.contains("html") -> "html"
            hint.contains("zip") -> "zip"
            hint.isNotEmpty() && hint in KNOWN_FORMATS -> hint
            else -> ext
        }
    }

    private fun computeLayoutHash(): Int {
        var h = 17
        h = h * 31 + ReaderPrefs.fontSize(this).toBits()
        h = h * 31 + ReaderPrefs.marginTop(this).toBits()
        h = h * 31 + ReaderPrefs.marginRight(this).toBits()
        h = h * 31 + ReaderPrefs.marginBottom(this).toBits()
        h = h * 31 + ReaderPrefs.marginLeft(this).toBits()
        h = h * 31 + ReaderPrefs.lineHeight(this).toBits()
        h = h * 31 + ReaderPrefs.paragraphSpacing(this).toBits()
        h = h * 31 + ReaderPrefs.indentMode(this).hashCode()
        h = h * 31 + ReaderPrefs.indentSize(this).toBits()
        h = h * 31 + ReaderPrefs.fontFamily(this).hashCode()
        h = h * 31 + ReaderPrefs.fontFaces(this).hashCode()
        h = h * 31 + (ReaderPrefs.fontFamilySource(this) ?: "").hashCode()
        h = h * 31 + (ReaderPrefs.fontSizeSource(this) ?: "").hashCode()
        h = h * 31 + (ReaderPrefs.fontWeightSource(this) ?: "").hashCode()
        h = h * 31 + (ReaderPrefs.textColorSource(this) ?: "").hashCode()
        h = h * 31 + ReaderPrefs.resolvedTextColor(this)
        h = h * 31 + (ReaderPrefs.lineHeightSource(this) ?: "").hashCode()
        h = h * 31 + (ReaderPrefs.paragraphSpacingSource(this) ?: "").hashCode()
        h = h * 31 + (ReaderPrefs.indentModeSource(this) ?: "").hashCode()
        h = h * 31 + (ReaderPrefs.hyphenationSource(this) ?: "").hashCode()
        h = h * 31 + (ReaderPrefs.textAlignSource(this) ?: "").hashCode()
        h = h * 31 + (ReaderPrefs.marginTopSource(this) ?: "").hashCode()
        h = h * 31 + (ReaderPrefs.marginBottomSource(this) ?: "").hashCode()
        h = h * 31 + (ReaderPrefs.marginLeftSource(this) ?: "").hashCode()
        h = h * 31 + (ReaderPrefs.marginRightSource(this) ?: "").hashCode()
        h = h * 31 + ReaderPrefs.textAlign(this).hashCode()
        h = h * 31 + (if (ReaderPrefs.hyphenation(this)) 1 else 0)
        h = h * 31 + ReaderPrefs.fontWeight(this)
        return h
    }

    private fun computeModeSignature(): Int {
        var h = 23
        h = h * 31 + ReaderPrefs.readingMode(this).hashCode()
        h = h * 31 + ReaderPrefs.paginationMode(this).hashCode()
        h = h * 31 + ReaderPrefs.scrollMode(this).hashCode()
        h = h * 31 + (if (ReaderPrefs.divideByViewport(this)) 1 else 0)
        h = h * 31 + ReaderPrefs.scrollCenterMode(this).hashCode()
        h = h * 31 + (if (ReaderPrefs.chapterBreak(this)) 1 else 0)
        h = h * 31 + ReaderPrefs.chapterBreakGesture(this).hashCode()
        h = h * 31 + ReaderPrefs.flingSensitivity(this)
        return h
    }

    private fun computeChromeSignature(): Int {
        var h = 41
        h = h * 31 + ReaderPrefs.chromeOrder(this).hashCode()
        h = h * 31 + ReaderPrefs.chapterReadoutSize(this).hashCode()
        h = h * 31 + (if (ReaderPrefs.useChapterDialogForToc(this)) 1 else 0)
        return h
    }

    private fun applyReadingModeChange() {
        if (isDestroyed.get()) return
        val book = reflowableBook ?: return
        try { measurer?.cancel() } catch (_: Throwable) {}
        measurer = null
        for (i in chapterIsMeasured.indices) chapterIsMeasured[i] = false
        for (i in chapterPageCounts.indices) chapterPageCounts[i] = 1
        recomputeGlobalTotal()
        appliedPrefsCss = buildPrefsCss()
        val ch = currentPage.coerceIn(0, (book.chapters.size - 1).coerceAtLeast(0))
        val sub = currentSubPage.coerceAtLeast(0)
        startMeasurer(ch)
        loadChapter(ch, targetSubPage = sub, explicit = true)
    }

    override fun onResume() {
        super.onResume()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        if (isDestroyed.get()) return

        val bgSig = bgSignature()
        val bgChanged = bgSig != lastBgSignature
        if (bgChanged) {
            lastBgSignature = bgSig
            applyReaderSurface(currentBg().color)
        }

        if (phase != Phase.READING) return

        val chromeSig = computeChromeSignature()
        if (chromeSig != lastChromeSignature) {
            lastChromeSignature = chromeSig
            setupToolbar()
            updatePageInfo()
            if (computeLayoutHash() == lastLayoutHash &&
                computeModeSignature() == lastModeSignature && !bgChanged) {
                lastSettingsHash = when {
                    comicModeActive -> ReaderPrefs.comicSettingsHash(this)
                    !isReflowable -> ReaderPrefs.fixedSettingsHash(this)
                    else -> ReaderPrefs.settingsHash(this)
                }
            }
            return
        }

        if (comicModeActive) {
            val currentHash = ReaderPrefs.comicSettingsHash(this)
            if (currentHash != lastSettingsHash || bgChanged) {
                lastSettingsHash = currentHash
                renderComicPage(currentPage)
            }
            return
        }

        if (!isReflowable || reflowableBook == null) {
            val currentHash = ReaderPrefs.fixedSettingsHash(this)
            if (currentHash != lastSettingsHash || bgChanged) {
                lastSettingsHash = currentHash
                if (pdfRenderer != null) {
                    if (isFixedScrollMode()) loadStream(filePath)
                    else renderPage(currentPage)
                }
            }
            return
        }

        val layoutHash = computeLayoutHash()
        val generalHash = ReaderPrefs.settingsHash(this)

        val modeHash = computeModeSignature()
        if (modeHash != lastModeSignature) {
            lastModeSignature = modeHash
            lastLayoutHash = layoutHash
            lastSettingsHash = generalHash
            applyReadingModeChange()
            return
        }

        if (layoutHash != lastLayoutHash) {
            lastLayoutHash = layoutHash
            lastSettingsHash = generalHash
            applyPrefsLive()
            return
        }

        if (bgChanged) {
            val css = buildPrefsCss()
            appliedPrefsCss = css
            refreshDocumentStartScripts()
            webView.evaluateJavascript(prefsStylePayload(css), null)
            lastSettingsHash = generalHash
            return
        }

        if (generalHash != lastSettingsHash) {
            lastSettingsHash = generalHash
            applyPrefsLive()
        }
    }

    override fun onPause() {
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        saveCurrentBookmark(force = true)
        super.onPause()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            try { measurer?.cancel() } catch (_: Throwable) {}
            measurer = null
            synchronized(chapterHtmlCache) { chapterHtmlCache.clear() }
            Log.d(TAG, "onTrimMemory: dropped measurer + chapter cache (level=$level)")
        }
    }

    override fun onDestroy() {
        destroy()
        super.onDestroy()
    }

    override fun destroy() {
        if (isDestroyed.getAndSet(true)) return

        try { measurer?.cancel() } catch (_: Throwable) {}
        measurer = null
        try { synchronized(chapterHtmlCache) { chapterHtmlCache.clear() } } catch (_: Throwable) {}

        try { parseThread?.interrupt() } catch (_: Exception) {}
        parseThread = null

        mainHandler.removeCallbacks(scrollEvalRunnable)
        chapterReadyTimeoutRunnable?.let { mainHandler.removeCallbacks(it) }
        chapterReadyTimeoutRunnable = null

        try { pdfRenderer?.setStreamWebView(null) } catch (_: Throwable) {}
        try { pdfRenderer?.close(); pdfRenderer = null } catch (_: Exception) {}

        mm.safeDestroyWebView(webView)

        bookLock.writeLock().lock()
        try {
            try { reflowableBook?.destroy() } catch (_: Exception) {}
            reflowableBook = null
            comicModeActive = false
            comicBook = null
        } finally {
            bookLock.writeLock().unlock()
        }

        try { dbManager?.destroy(); dbManager = null } catch (_: Exception) {}

        mm.destroy()
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWebView() {
        webView.setBackgroundColor(readerBackgroundColor)
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            loadWithOverviewMode = false
            useWideViewPort = false
            allowFileAccess = false
            allowContentAccess = false
            setAllowFileAccessFromFileURLs(false)
            setAllowUniversalAccessFromFileURLs(false)
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            blockNetworkLoads = false
            mediaPlaybackRequiresUserGesture = false
        }
        webView.isLongClickable = true
        webView.isFocusable = true
        webView.isFocusableInTouchMode = true

        try { webView.clearCache(true) } catch (_: Throwable) {}

        bookAssetLoader = WebViewAssetLoader.Builder()
            .setDomain(ASSET_HOST)
            .addPathHandler(ASSET_PATH_PREFIX, BookAssetPathHandler())
            .build()

        webView.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(
                view: WebView?,
                request: WebResourceRequest?
            ): WebResourceResponse? {
                if (isDestroyed.get()) return null
                val url = request?.url ?: return null
                return try {
                    bookAssetLoader.shouldInterceptRequest(url)
                } catch (t: Throwable) {
                    Log.w(TAG, "asset loader failed for $url", t)
                    null
                }
            }

            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?
            ): Boolean {
                if (isDestroyed.get()) return true
                if (phase != Phase.READING) return true
                val url = request?.url?.toString() ?: return false

                if (url.startsWith("krazy-chapter:")) {
                    handleInternalChapterLink(url); return true
                }
                if (url.startsWith("page://")) {
                    val p = url.substring(7).toIntOrNull() ?: 0
                    goToPage(p); return true
                }
                if (url.startsWith(ORIGIN) || url.startsWith(VIRTUAL_DOMAIN)) {
                    handleInternalAssetLink(url); return true
                }
                if (url.startsWith("http://") || url.startsWith("https://") ||
                    url.startsWith("mailto:") || url.startsWith("tel:")) {
                    openExternal(url)
                    return true
                }
                return false
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                super.onPageStarted(view, url, favicon)
                if (isDestroyed.get()) return
                if (phase != Phase.READING) return
                if (!isReflowable) return

                webView.evaluateJavascript(fontFacePayload(appliedFontFaceCss), null)
                webView.evaluateJavascript(prefsStylePayload(appliedPrefsCss), null)
                webView.evaluateJavascript(highlightCssPayload(), null)
                webView.evaluateJavascript(buildReaderScript(), null)
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                if (isDestroyed.get()) return
                if (phase != Phase.READING) return
                if (!isReflowable) return

                webView.evaluateJavascript(prefsStylePayload(appliedPrefsCss), null)
                if (appliedFontFaceCss.isNotEmpty()) {
                    webView.evaluateJavascript(fontFacePayload(appliedFontFaceCss), null)
                }

                webView.evaluateJavascript(
                    "(function(){" +
                    "function kick(){" +
                    "  try { if (window.__kkResettle) window.__kkResettle(); } catch(e){}" +
                    "}" +
                    "kick();" +
                    "setTimeout(kick, 80);" +
                    "setTimeout(kick, 250);" +
                    "setTimeout(kick, 700);" +
                    "setTimeout(kick, 1500);" +
                    "})();",
                    null
                )

                val payload = highlightsJsonFor(currentPage)
                webView.evaluateJavascript(
                    "window.kkApplyHighlights && window.kkApplyHighlights($payload);",
                    null
                )
            }
        }
        webView.webChromeClient = object : WebChromeClient() {
            override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
                super.onShowCustomView(view, callback)
            }
            override fun onHideCustomView() {
                super.onHideCustomView()
            }
        }

        appliedPrefsCss = buildPrefsCss()
        appliedFontFaceCss = buildFontFaceCss()
        val readerScript = buildReaderScript()

        if (useDocumentStartScript) {
            try {
                if (appliedFontFaceCss.isNotEmpty()) {
                    fontStartHandlers.add(
                        WebViewCompat.addDocumentStartJavaScript(
                            webView, fontFacePayload(appliedFontFaceCss), setOf(ORIGIN)
                        )
                    )
                }
                prefsStartHandlers.add(
                    WebViewCompat.addDocumentStartJavaScript(
                        webView, prefsStylePayload(appliedPrefsCss), setOf(ORIGIN)
                    )
                )
                highlightStartHandlers.add(
                    WebViewCompat.addDocumentStartJavaScript(
                        webView, highlightCssPayload(), setOf(ORIGIN)
                    )
                )
                WebViewCompat.addDocumentStartJavaScript(
                    webView, readerScript, setOf(ORIGIN)
                )
            } catch (t: Throwable) {
                Log.w(TAG, "addDocumentStartJavaScript failed", t)
                useDocumentStartScript = false
            }
        }

        if (!useWebMessageListener) {
            Log.e(TAG, "WEB_MESSAGE_LISTENER unsupported; reader is read-only")
        } else {
            try {
                WebViewCompat.addWebMessageListener(
                    webView,
                    CHANNEL_NAME,
                    setOf(ORIGIN),
                    object : WebViewCompat.WebMessageListener {
                        override fun onPostMessage(
                            view: WebView,
                            message: WebMessageCompat,
                            sourceOrigin: Uri,
                            isMainFrame: Boolean,
                            replyProxy: JavaScriptReplyProxy
                        ) {
                            val data = message.data ?: return
                            handleReaderMessage(data)
                        }
                    }
                )
            } catch (t: Throwable) {
                Log.e(TAG, "addWebMessageListener failed", t)
                useWebMessageListener = false
            }
        }
    }

    private fun refreshDocumentStartScripts() {
        if (!useDocumentStartScript) return
        try {
            for (h in prefsStartHandlers) {
                try { (h as? androidx.webkit.ScriptHandler)?.remove() } catch (_: Throwable) {}
            }
            prefsStartHandlers.clear()
            for (h in fontStartHandlers) {
                try { (h as? androidx.webkit.ScriptHandler)?.remove() } catch (_: Throwable) {}
            }
            fontStartHandlers.clear()
            for (h in highlightStartHandlers) {
                try { (h as? androidx.webkit.ScriptHandler)?.remove() } catch (_: Throwable) {}
            }
            highlightStartHandlers.clear()

            if (appliedFontFaceCss.isNotEmpty()) {
                fontStartHandlers.add(
                    WebViewCompat.addDocumentStartJavaScript(
                        webView, fontFacePayload(appliedFontFaceCss), setOf(ORIGIN)
                    )
                )
            }
            prefsStartHandlers.add(
                WebViewCompat.addDocumentStartJavaScript(
                    webView, prefsStylePayload(appliedPrefsCss), setOf(ORIGIN)
                )
            )
            highlightStartHandlers.add(
                WebViewCompat.addDocumentStartJavaScript(
                    webView, highlightCssPayload(), setOf(ORIGIN)
                )
            )
        } catch (t: Throwable) {
            Log.w(TAG, "refreshDocumentStartScripts failed", t)
        }
    }

    private fun openExternal(url: String) {
        val uri = try { Uri.parse(url) } catch (_: Exception) { return }
        val scheme = uri.scheme?.lowercase() ?: return
        if (scheme !in EXTERNAL_SCHEMES) {
            Log.w(TAG, "refusing external URL with scheme=$scheme")
            return
        }
        try {
            val intent = Intent(Intent.ACTION_VIEW, uri)
            val chooser = Intent.createChooser(intent, null)
            chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(chooser)
        } catch (_: Exception) {}
    }

    private inner class BookAssetPathHandler : WebViewAssetLoader.PathHandler {
        override fun handle(path: String): WebResourceResponse? {
            if (isDestroyed.get()) return null

            var normalized = path
                .replace('\\', '/')
                .trimStart('/')
            while (normalized.contains("//")) {
                normalized = normalized.replace("//", "/")
            }

            if (normalized.startsWith("user_bg/")) {
                val ver = normalized.substringAfter("user_bg/").substringBefore('/')
                if (ver.isEmpty()) return emptyResponse(404)
                val slot = ReaderPrefs.activeBgSlot(this@BooksReaderActivity)
                if (slot.kind != "tex" && slot.kind != "img") {
                    return emptyResponse(404)
                }
                val current = currentBg()
                val expectedVer = current.url?.substringAfterLast('/') ?: ""
                if (expectedVer != ver) return emptyResponse(404)

                val dm = resources.displayMetrics
                val file = renderBgFile(
                    slot,
                    current.color,
                    dm.widthPixels.coerceAtLeast(1),
                    dm.heightPixels.coerceAtLeast(1),
                    ver
                ) ?: return emptyResponse(404)

                val headers = HashMap<String, String>(2)
                headers["Cache-Control"] = "public, max-age=31536000, immutable"
                headers["Access-Control-Allow-Origin"] = "*"
                return try {
                    WebResourceResponse(
                        "image/jpeg", null, 200, "OK", headers, file.inputStream()
                    )
                } catch (_: Exception) {
                    emptyResponse(500)
                }
            }

            if (normalized.startsWith("user_font/face/")) {
                val idx = normalized.substringAfterLast('/').toIntOrNull() ?: return emptyResponse(404)
                val face = ReaderPrefs.fontFaces(this@BooksReaderActivity).getOrNull(idx) ?: return emptyResponse(404)
                val f = File(face.path)
                if (!f.isFile || !f.canRead()) return emptyResponse(404)
                val mime = if (face.format == "opentype") "font/otf" else "font/ttf"
                val headers = HashMap<String, String>(2)
                headers["Cache-Control"] = "public, max-age=31536000, immutable"
                headers["Access-Control-Allow-Origin"] = "*"
                return try {
                    WebResourceResponse(mime, null, 200, "OK", headers, f.inputStream())
                } catch (_: Exception) { emptyResponse(500) }
            }

            if (normalized == "user_font" || normalized.startsWith("user_font/")) {
                val fontPath = resolvedUserFontPath()
                    ?: return emptyResponse(404)
                val fontFile = File(fontPath)
                if (!fontFile.exists() || !fontFile.canRead()) {
                    return emptyResponse(404)
                }
                val mime = when (fontFile.extension.lowercase()) {
                    "ttf" -> "font/ttf"
                    "otf" -> "font/otf"
                    "woff" -> "font/woff"
                    "woff2" -> "font/woff2"
                    else -> "font/ttf"
                }
                val headers = HashMap<String, String>(2)
                headers["Cache-Control"] = "public, max-age=31536000, immutable"
                headers["Access-Control-Allow-Origin"] = "*"
                return try {
                    WebResourceResponse(
                        mime, null, 200, "OK", headers,
                        fontFile.inputStream()
                    )
                } catch (_: Exception) {
                    emptyResponse(500)
                }
            }

            // EPUB fast path: stream assets from the on-disk extraction cache.
            if (format == "epub") {
                val root = EpubExtractor.getExtractedRoot(
                    this@BooksReaderActivity, filePath
                ) ?: return emptyResponse(404)

                val rel = normalized.removePrefix("krazy/")
                val decoded = decodePathSafely(rel) ?: return emptyResponse(404)

                if (decoded.contains("..") || decoded.startsWith("/") ||
                    decoded.contains("\u0000")) {
                    Log.w(TAG, "rejecting traversal: [$decoded]")
                    return emptyResponse(400)
                }

                val file = File(root, decoded)
                if (!file.isFile || !file.canRead() ||
                    !file.canonicalPath.startsWith(root.canonicalPath)) {
                    return emptyResponse(404)
                }
                if (file.length() > MAX_RESOURCE_BYTES) {
                    Log.w(TAG, "asset too large: $decoded ${file.length()}b")
                    return emptyResponse(413)
                }

                val ext = file.extension.lowercase()
                val mime = when (ext) {
                    "css" -> "text/css"
                    "js" -> "application/javascript"
                    "svg" -> "image/svg+xml"
                    "xml", "opf", "ncx" -> "application/xml"
                    "xhtml", "html", "htm" -> "application/xhtml+xml"
                    "jpg", "jpeg" -> "image/jpeg"
                    "png" -> "image/png"
                    "gif" -> "image/gif"
                    "webp" -> "image/webp"
                    "bmp" -> "image/bmp"
                    "ttf" -> "font/ttf"
                    "otf" -> "font/otf"
                    "woff" -> "font/woff"
                    "woff2" -> "font/woff2"
                    "eot" -> "application/vnd.ms-fontobject"
                    "mp3", "m4a", "aac", "ogg", "oga", "opus", "wav", "flac", "weba" ->
                        BookIo.mimeForAudio(ext)
                    "mp4", "m4v", "webm", "ogv", "mov", "mkv", "3gp" ->
                        BookIo.mimeForVideo(ext)
                    else -> BookIo.guessMime(decoded).ifBlank { "application/octet-stream" }
                }

                val headers = HashMap<String, String>(4)
                headers["Cache-Control"] = "public, max-age=31536000, immutable"
                headers["Access-Control-Allow-Origin"] = "*"
                headers["Access-Control-Allow-Methods"] = "GET, OPTIONS"
                if (BookIo.isMediaExt(ext)) headers["Accept-Ranges"] = "none"

                return try {
                    WebResourceResponse(mime, null, 200, "OK", headers, file.inputStream())
                } catch (t: Throwable) {
                    Log.w(TAG, "streaming failed for $decoded", t)
                    emptyResponse(500)
                }
            }

            // Fallback: in-memory resource map (FB2/MOBI/etc.)
            val book = reflowableBook ?: return emptyResponse(404)

            val rel = when {
                normalized.startsWith("krazy/") ->
                    normalized.substring("krazy/".length)
                else -> normalized
            }

            val decoded = decodePathSafely(rel) ?: return emptyResponse(404)

            if (decoded.contains("..") || decoded.startsWith("/") ||
                decoded.contains("\u0000")) {
                Log.w(TAG, "rejecting traversal: [$decoded]")
                return emptyResponse(400)
            }

            var bytes: ByteArray? = null
            var bookMime = ""
            bookLock.readLock().lock()
            try {
                if (isDestroyed.get()) return emptyResponse(503)
                bytes = BookIo.getAsset(book, decoded)
                if (bytes != null && bytes.isNotEmpty()) {
                    bookMime = BookIo.getAssetContentType(book, decoded)
                }
            } finally {
                bookLock.readLock().unlock()
            }

            if (bytes == null || bytes.isEmpty()) {
                return emptyResponse(404)
            }

            val ext = decoded.substringAfterLast('.', "")
                .substringBefore('?').substringBefore('#').lowercase()

            var servedBytes = bytes
            if (ext == "css") {
                var cssText = String(bytes, Charsets.UTF_8)
                val cssDir = decoded.substringBeforeLast('/', "")
                cssText = BookIo.rewriteCssUrlsAsset(cssText, cssDir, VIRTUAL_DOMAIN)
                servedBytes = cssText.toByteArray(Charsets.UTF_8)
            }

            val isMedia = BookIo.isMediaExt(ext)
            val sizeLimit = if (isMedia) MAX_MEDIA_BYTES else MAX_RESOURCE_BYTES
            if (servedBytes.size > sizeLimit) {
                Log.w(TAG, "asset too large: $decoded ${servedBytes.size}b")
                return emptyResponse(413)
            }

            val mime = when {
                ext == "css" -> "text/css"
                ext == "js" -> "application/javascript"
                ext == "svg" -> "image/svg+xml"
                ext == "xml" || ext == "opf" || ext == "ncx" -> "application/xml"
                ext == "xhtml" || ext == "html" || ext == "htm" -> "application/xhtml+xml"
                ext == "jpg" || ext == "jpeg" -> "image/jpeg"
                ext == "png" -> "image/png"
                ext == "gif" -> "image/gif"
                ext == "webp" -> "image/webp"
                ext == "bmp" -> "image/bmp"
                ext == "ttf" -> "font/ttf"
                ext == "otf" -> "font/otf"
                ext == "woff" -> "font/woff"
                ext == "woff2" -> "font/woff2"
                ext == "eot" -> "application/vnd.ms-fontobject"
                BookIo.isAudioExt(ext) -> BookIo.mimeForAudio(ext)
                BookIo.isVideoExt(ext) -> BookIo.mimeForVideo(ext)
                else -> bookMime
                    .ifBlank { BookIo.guessMime(decoded) }
                    .ifBlank { "application/octet-stream" }
            }

            val headers = HashMap<String, String>(4)
            headers["Cache-Control"] = "public, max-age=31536000, immutable"
            headers["Access-Control-Allow-Origin"] = "*"
            headers["Access-Control-Allow-Methods"] = "GET, OPTIONS"
            if (isMedia) headers["Accept-Ranges"] = "none"

            return try {
                WebResourceResponse(
                    mime, null, 200, "OK", headers,
                    ByteArrayInputStream(servedBytes)
                )
            } catch (t: Throwable) {
                Log.w(TAG, "streaming failed for $decoded", t)
                emptyResponse(500)
            }
        }

        private fun emptyResponse(status: Int): WebResourceResponse {
            val reason = when (status) {
                404 -> "Not Found"
                400 -> "Bad Request"
                413 -> "Payload Too Large"
                500 -> "Internal Server Error"
                503 -> "Service Unavailable"
                else -> "Error"
            }
            val headers = HashMap<String, String>(2)
            headers["Access-Control-Allow-Origin"] = "*"
            return WebResourceResponse(
                "text/plain", "UTF-8", status, reason, headers,
                ByteArrayInputStream(ByteArray(0))
            )
        }
    }

    private fun decodePathSafely(raw: String): String? {
        if (raw.isEmpty()) return null
        val pathOnly = raw.substringBefore('?').substringBefore('#')
        if (pathOnly.isEmpty()) return null
        val lower = pathOnly.lowercase()
        if (lower.contains("%2e%2e") || lower.contains("%2f")) return null
        val decoded = try {
            URLDecoder.decode(pathOnly.replace("+", "%2B"), "UTF-8")
        } catch (_: Exception) {
            return null
        }
        return decoded.ifEmpty { null }
    }

    private fun setupLoaderOverlay() {
        val root = findViewById<ViewGroup>(android.R.id.content)

        val overlay = FrameLayout(this).apply {
            setBackgroundColor(currentBg().color)
            visibility = View.GONE
            isClickable = true
            isFocusable = true
        }

        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
        }

        val status = TextView(this).apply {
            text = "Loading..."
            setTextColor(
                ReaderPrefs.effectiveTextColor(this@BooksReaderActivity)
                    ?: ReaderPrefs.resolvedTextColor(this@BooksReaderActivity)
            )
            textSize = 16f
            gravity = Gravity.CENTER
        }

        val progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = true
        }

        val lp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            leftMargin = 80
            rightMargin = 80
            topMargin = 24
        }

        column.addView(status)
        column.addView(progress, lp)

        val centerLp = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { gravity = Gravity.CENTER }
        overlay.addView(column, centerLp)

        root.addView(overlay, ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        ))

        readerToolbar.bringToFront()
        bottomBar.bringToFront()

        loaderOverlay = overlay
        loaderStatus = status
        loaderProgress = progress
    }

    private fun setupToolbar() {
        imgBookCover = findViewById<ImageView>(R.id.imgBookCover)
        val btnInfo = findViewById<ImageButton>(R.id.btnInfo)
        val btnLibrary = findViewById<ImageButton>(R.id.btnLibrary)
        val btnToc = findViewById<ImageButton>(R.id.btnToc)
        val btnDark = findViewById<ImageButton>(R.id.btnDark)
        val btnSettings = findViewById<ImageButton>(R.id.btnSettings)

        val cover = LibraryCoverRenderer.coverBitmap(this, filePath)
        if (cover != null) imgBookCover.setImageBitmap(cover)
        
        imgBookCover?.setOnClickListener { openQuick() }
        readerPageInfo?.setOnClickListener { openToc() }
        btnInfo?.setOnClickListener {
            val i = Intent(this, KrazyQuickActivity::class.java)
            i.putExtra("open_path", filePath)
            startActivity(i)
        }
        btnToc?.setOnClickListener { openToc() }
        btnSettings?.setOnClickListener {
            val i = Intent(this, ReaderSettingsActivity::class.java)
            i.putExtra("open_path", filePath)
            i.putExtra("open_format", format)
            startActivity(i)
        }

        imgBookCover?.let { mm.registerView(it) }
        btnInfo?.let { mm.registerView(it) }
        btnToc?.let { mm.registerView(it) }
        btnSettings?.let { mm.registerView(it) }

        val controlsBar = btnToc?.parent as? ViewGroup
            ?: btnInfo?.parent as? ViewGroup
            ?: btnSettings?.parent as? ViewGroup
        if (controlsBar == null) {
            Log.w(TAG, "chrome reorder: no container for action buttons")
            readerPageInfo.textSize = ReaderPrefs.chapterReadoutSize(this)
            return
        }

        val bar: ViewGroup = controlsBar
        bar.removeAllViews()
        val order = ReaderPrefs.chromeOrder(this)
        val known = setOf("library", "toc", "quick", "dark", "settings")
        val added = HashSet<View>()
        fun addOnce(v: View?) {
            if (v != null && added.add(v)) bar.addView(v)
        }

        for (raw in order) {
            val id = raw.trim().lowercase()
            if (id !in known) {
                Log.w(TAG, "unknown chrome id: $raw")
                continue
            }
            when (id) {
                "library" -> {
                    btnLibrary?.setOnClickListener { finish() }
                    addOnce(btnLibrary)
                }
                "toc" -> {
                    btnToc?.setOnClickListener { openToc() }
                    addOnce(btnToc)
                }
                "quick" -> {
                    btnInfo?.setOnClickListener { openQuick() }
                    addOnce(btnInfo)
                }
                "dark" -> {
                    btnDark?.setOnClickListener { toggleNightMode() }
                    addOnce(btnDark)
                }
                "settings" -> {
                    btnSettings?.setOnClickListener { openSettings() }
                    addOnce(btnSettings)
                }
            }
        }
        if (order.none { it.equals("settings", ignoreCase = true) }) {
            addOnce(btnSettings)
        }

        readerPageInfo.textSize = ReaderPrefs.chapterReadoutSize(this)
    }

    private fun openToc() {
        if (isReflowable && ReaderPrefs.useChapterDialogForToc(this)) {
            showChapterDialog()
            return
        }
        val i = Intent(this, ReaderTocActivity::class.java)
        i.putExtra("book_path", filePath)
        i.putExtra("open_title", bookTitle)
        i.putExtra("open_page", currentPage)
        i.putExtra("open_format", format)

        if (isReflowable) {
            // Always build from the document itself so every h1-h6 heading
            // appears, not just the top-level entries of the EPUB nav.
            i.putExtra("toc_json", buildCleanTocJson())
        } else {
            i.putExtra("toc_json", tocJson)
        }

        i.putExtra("page_count", totalPages)
        startActivityForResult(i, TOC_REQUEST_CODE)
    }

    private fun showChapterDialog() {
        if (!isReflowable) return
        val book = reflowableBook ?: return
        val titles = book.chapters.mapIndexed { i, ch ->
            ch.title.ifEmpty { "Chapter ${i + 1}" }
        }
        if (titles.isEmpty()) return
        var picked = -1
        AlertDialog.Builder(this)
            .setTitle("Chapters")
            .setSingleChoiceItems(titles.toTypedArray(), -1) { d, which ->
                picked = which
                d.dismiss()
            }
            .setOnDismissListener {
                if (picked >= 0) goToReflowablePage(picked, 0, "")
            }
            .show()
    }

    private fun setupPageSlider() {
        pageSlider.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser || isDestroyed.get()) return
                if (phase != Phase.READING) return

                if (isReflowable) {
                    if (globalTotalPages <= 1) return
                    val (chapter, sub) = findChapterForGlobalPage(progress)
                    if (chapter == currentPage && sub == currentSubPage) return
                    pendingAnchor = null
                    wantLastSubPage = false
                    loadChapter(chapter, targetSubPage = sub, explicit = true)
                } else {
                    if (progress == currentPage) return
                    goToPage(progress)
                }
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {}

            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })
        mm.registerView(pageSlider)
    }

    private fun navIsUsable(json: String): Boolean {
        if (json.isBlank()) return false
        return try {
            val arr = JSONArray(json)
            if (arr.length() > 0) navHasTitle(arr)
            else false
        } catch (_: Throwable) {
            false
        }
    }

    private fun navHasTitle(arr: JSONArray): Boolean {
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val label = obj.optString("title", "")
                .ifBlank { obj.optString("label", "") }
                .trim()
            if (label.isNotEmpty()) return true
            val kids = obj.optJSONArray("children")
            if (kids != null && navHasTitle(kids)) return true
        }
        return false
    }

    private data class Heading(val level: Int, val text: String, val id: String)

    /**
     * Full reflow TOC: every chapter plus every h1-h6 heading inside it.
     * Lazy chapters (Readium) are read from their source document rather
     * than requiring the whole book to have been materialised first.
     */
    private fun buildCleanTocJson(): String {
        val book = reflowableBook ?: return "[]"
        return try {
            val arr = JSONArray()
            for ((idx, ch) in book.chapters.withIndex()) {
                val html = chapterHtmlForToc(idx, ch)
                val headings = extractHeadings(html)
                val chapterLabel = bestChapterTitle(html)
                    ?: headings.firstOrNull()?.text
                    ?: "Chapter ${idx + 1}"
                val obj = JSONObject()
                obj.put("label", chapterLabel)
                obj.put("chapter", idx)
                obj.put("fragment", headings.firstOrNull()?.id.orEmpty())
                val children = buildHeadingTree(headings, idx, chapterLabel)
                obj.put("children", children)
                arr.put(obj)
            }
            arr.toString()
        } catch (t: Throwable) {
            Log.w(TAG, "buildCleanTocJson failed", t)
            "[]"
        }
    }

    private fun buildChapterHeadingsJson(): String {
        val book = reflowableBook ?: return "{}"
        return try {
            val obj = JSONObject()
            for ((idx, ch) in book.chapters.withIndex()) {
                val heading = extractHeadings(chapterHtmlForToc(idx, ch))
                    .firstOrNull()?.text
                    ?: bestChapterTitle(ch.html)
                if (!heading.isNullOrEmpty()) obj.put(idx.toString(), heading)
            }
            obj.toString()
        } catch (_: Throwable) {
            "{}"
        }
    }

    private fun chapterHtmlForToc(index: Int, ch: BookChapter): String {
        if (ch.html.isNotEmpty()) return ch.html
        if (!ch.lazySource) return ""
        val href = ch.href.trimStart('/')
        if (href.isEmpty()) return ""
        val raw = try { readChapterSource(href) } catch (_: Throwable) { null } ?: return ""
        return try {
            BookIo.splitChapterDocument(raw).bodyHtml
        } catch (_: Throwable) {
            ""
        }
    }

    private fun extractHeadings(html: String): List<Heading> {
        if (html.isEmpty()) return emptyList()
        val head = html.substring(0, minOf(html.length, HEADING_SCAN_LIMIT * 2))
        val out = ArrayList<Heading>()
        for (m in HEADING_TAG_RE.findAll(head)) {
            val level = m.groupValues[1].toIntOrNull() ?: continue
            val attrs = m.groupValues[2]
            val text = cleanHeading(m.groupValues[3])
            if (text.isEmpty()) continue
            val id = HEADING_ID_RE.find(attrs)?.groupValues?.getOrNull(1).orEmpty()
            out.add(Heading(level, text, id))
        }
        return out
    }

    private fun buildHeadingTree(
        headings: List<Heading>,
        chapterIndex: Int,
        chapterLabel: String
    ): JSONArray {
        val roots = ArrayList<JSONObject>()
        val stack = ArrayList<Pair<Int, JSONArray>>()

        headings.forEachIndexed { i, h ->
            if (i == 0 && h.text.equals(chapterLabel, ignoreCase = true)) return@forEachIndexed
            while (stack.isNotEmpty() && stack.last().first >= h.level) {
                stack.removeAt(stack.size - 1)
            }
            val entry = JSONObject()
            entry.put("label", h.text)
            entry.put("chapter", chapterIndex)
            entry.put("fragment", h.id)
            val kids = JSONArray()
            entry.put("children", kids)
            if (stack.isEmpty()) roots.add(entry)
            else stack.last().second.put(entry)
            stack.add(h.level to kids)
        }
        return JSONArray(roots)
    }

    private fun bestChapterTitle(html: String): String? {
        if (html.isNullOrEmpty()) return null
        val head = html.substring(0, minOf(html.length, HEADING_SCAN_LIMIT))

        for (m in HEADING_TAG_RE.findAll(head)) {
            val cleaned = cleanHeading(m.groupValues[3])
            if (cleaned.isNotEmpty()) return cleaned
        }

        val boldRegex = Regex(
            """<(b|strong)\b[^>]*>(.*?)</\1>""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
        )
        for (m in boldRegex.findAll(head)) {
            val cleaned = cleanHeading(m.groupValues[2])
            if (cleaned.isNotEmpty() && cleaned.length < 100) {
                return cleaned
            }
        }

        TITLE_TAG_RE.find(head)?.let { m ->
            val cleaned = cleanHeading(m.groupValues[1])
            if (cleaned.isNotEmpty() && !cleaned.equals(bookTitle, ignoreCase = true)) {
                return cleaned
            }
        }

        return null
    }

    private fun cleanHeading(raw: String): String {
        val noTags = TAG_STRIP_RE.replace(raw, " ")
        val unescaped = try {
            Html.fromHtml(noTags, Html.FROM_HTML_MODE_LEGACY).toString()
        } catch (_: Throwable) {
            noTags
        }
        return unescaped.replace("&amp;", "&").replace(Regex("\\s+"), " ").trim()
    }

    private fun initializePagination(book: ParsedReflowableBook) {
        chapterPageCounts.clear()
        chapterIsMeasured.clear()
        hrefToChapterIndex.clear()

        val uniqueChapters = ArrayList<BookChapter>()
        var lastHtml = ""

        for (ch in book.chapters) {
            val cleanHtml = ch.html.replace(Regex("\\s+"), "")
            if (ch.lazySource || (cleanHtml != lastHtml && cleanHtml.isNotEmpty())) {
                uniqueChapters.add(ch)
                lastHtml = cleanHtml
            }
        }

        for ((i, ch) in uniqueChapters.withIndex()) {
            chapterPageCounts.add(1)
            chapterIsMeasured.add(false)
            val full = BookIo.normalizeFullPath(ch.href)
            val base = BookIo.normalizeHref(ch.href)
            if (full.isNotEmpty()) hrefToChapterIndex[full] = i
            if (base.isNotEmpty()) hrefToChapterIndex.putIfAbsent(base, i)
        }
        globalTotalPages = uniqueChapters.size.coerceAtLeast(1)
    }

    private fun recomputeGlobalTotal() {
        globalTotalPages = chapterPageCounts.sum().coerceAtLeast(1)
    }

    private fun globalPageFor(chapter: Int, subPage: Int): Int {
        var offset = 0
        for (i in 0 until chapter.coerceAtMost(chapterPageCounts.size)) {
            offset += chapterPageCounts[i]
        }
        return offset + subPage
    }

    private fun findChapterForGlobalPage(page: Int): Pair<Int, Int> {
        if (chapterPageCounts.isEmpty()) return 0 to 0
        var remaining = page.coerceAtLeast(0)
        for (i in chapterPageCounts.indices) {
            val count = chapterPageCounts[i].coerceAtLeast(1)
            if (remaining < count) {
                val measured = chapterIsMeasured.getOrElse(i) { false }
                return i to (if (measured) remaining else 0)
            }
            remaining -= count
        }
        val lastIdx = chapterPageCounts.size - 1
        val measured = chapterIsMeasured.getOrElse(lastIdx) { false }
        return lastIdx to (if (measured) (chapterPageCounts[lastIdx] - 1).coerceAtLeast(0) else 0)
    }

    private fun recordMeasurement(chapterIndex: Int, measuredCols: Int) {
        if (chapterIndex !in chapterPageCounts.indices) return
        if (chapterIsMeasured.getOrElse(chapterIndex) { false }) return
        chapterPageCounts[chapterIndex] = measuredCols.coerceAtLeast(1)
        chapterIsMeasured[chapterIndex] = true
        recomputeGlobalTotal()
    }

    private fun applyAuthoritativeColumns(cols: Int) {
        if (isDestroyed.get()) return
        val idx = currentPage
        if (idx !in chapterPageCounts.indices) return
        val c = cols.coerceAtLeast(1)
        chapterPageCounts[idx] = c
        chapterIsMeasured[idx] = true
        recomputeGlobalTotal()
        totalSubPages = c
        if (currentSubPage >= c) currentSubPage = c - 1
        if (pendingAnchor != null) resolveAnchor()
        updatePageInfo()
    }

    private fun startMeasurer(aroundChapter: Int) {
        if (isDestroyed.get()) return
        val book = reflowableBook ?: return
        measurer?.cancel()
        measurer = null

        val dm = resources.displayMetrics
        val m = BackgroundChapterMeasurer(
            activity = this,
            book = book,
            prefsCssPayload = prefsStylePayload(buildPrefsCss()),
            fontFaceCssPayload = fontFacePayload(buildFontFaceCss()),
            readerScript = buildReaderScript(),
            assetLoader = bookAssetLoader,
            viewportW = webView.width.takeIf { it > 0 } ?: dm.widthPixels,
            viewportH = webView.height.takeIf { it > 0 } ?: dm.heightPixels,
            perChapterTimeoutMs = MEASURE_TIMEOUT_MS,
            sequentialSlots = BackgroundChapterMeasurer.DEFAULT_SEQUENTIAL_SLOTS,
            alreadyMeasured = { idx -> chapterIsMeasured.getOrElse(idx) { false } },
            chapterLoader = { idx ->
                val ch = book.chapters.getOrNull(idx)
                if (ch == null) "" else chapterHtmlFor(idx, ch)
            },
            onChapterMeasured = { idx, cols ->
                mainHandler.post {
                    if (isDestroyed.get()) return@post
                    recordMeasurement(idx, cols)
                    if (idx == currentPage) {
                        val measured = chapterPageCounts.getOrElse(idx) { 1 }.coerceAtLeast(1)
                        totalSubPages = measured
                        if (currentSubPage >= measured) {
                            currentSubPage = (measured - 1).coerceAtLeast(0)
                        }
                    }
                    updatePageInfo()
                }
            },
            onComplete = {
                mainHandler.post {
                    if (isDestroyed.get()) return@post
                    measurer = null
                    updatePageInfo()
                }
            }
        )
        measurer = m
        m.start(aroundChapter.coerceAtLeast(0))
    }

    private fun setupGestures() {
        gesture = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean = true

            override fun onLongPress(e: MotionEvent) {
            }

            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                if (isDestroyed.get()) return true
                if (phase != Phase.READING) return true
                if (isReflowable && useWebMessageListener) return true
                if (isReflowable && !chapterReady) return true
                if (System.currentTimeMillis() < gestureLockUntil) return true
                if (System.currentTimeMillis() < linkClickLockUntil) return true
                if (System.currentTimeMillis() < turnLockUntil) return true

                if (chromeVisible) {
                    val w = webView.width
                    if (w <= 0) return true
                    if (e.x in (w / 3f)..(w * 2f / 3f)) toggleChrome()
                    return true
                }

                if (!isReflowable && !streamMode) {
                    if (handleFixedLayoutTap(e)) return true
                }

                if (!isReflowable && streamMode) return true

                val x = e.x
                val w = webView.width
                if (w <= 0) {
                    toggleChrome()
                    return true
                }
                val action = when {
                    x < w / 3f -> TapAction.PREV
                    x > w * 2f / 3f -> TapAction.NEXT
                    else -> TapAction.TOGGLE
                }
                mm.postDelayed(mainHandler, 80L) {
                    if (isDestroyed.get()) return@postDelayed
                    if (System.currentTimeMillis() < linkClickLockUntil) return@postDelayed
                    if (System.currentTimeMillis() < turnLockUntil) return@postDelayed
                    when (action) {
                        TapAction.PREV -> prevPage()
                        TapAction.NEXT -> nextPage()
                        TapAction.TOGGLE -> toggleChrome()
                    }
                }
                return true
            }

            override fun onFling(
                e1: MotionEvent?,
                e2: MotionEvent,
                vx: Float,
                vy: Float
            ): Boolean {
                if (isDestroyed.get() || e1 == null) return false
                if (phase != Phase.READING) return false
                if (isReflowable && useWebMessageListener) return false
                if (isReflowable && !chapterReady) return false
                if (System.currentTimeMillis() < gestureLockUntil) return false
                if (System.currentTimeMillis() < linkClickLockUntil) return false
                if (System.currentTimeMillis() < turnLockUntil) return false
                if (chromeVisible) return false
                if (streamMode) return false

                val dx = e2.x - e1.x
                val dy = e2.y - e1.y
                if (Math.abs(dx) > Math.abs(dy) * 1.5 && Math.abs(dx) > 80) {
                    if (dx < 0) nextPage() else prevPage()
                    return true
                }
                return false
            }
        })

        webView.setOnTouchListener { _, event ->
            if (isDestroyed.get()) return@setOnTouchListener false

            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.x
                    downY = event.y
                    downTime = SystemClock.uptimeMillis()
                    touchMoved = false
                    gesture.onTouchEvent(event)
                    false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.x - downX
                    val dy = event.y - downY
                    if (Math.abs(dx) > touchSlop || Math.abs(dy) > touchSlop) {
                        touchMoved = true
                    }
                    gesture.onTouchEvent(event)
                    false
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val elapsed = SystemClock.uptimeMillis() - downTime
                    val dx = event.x - downX
                    val dy = event.y - downY
                    val moved = touchMoved ||
                        Math.abs(dx) > touchSlop ||
                        Math.abs(dy) > touchSlop ||
                        elapsed > longPressMs

                    gesture.onTouchEvent(event)

                    if (elapsed >= longPressMs) {
                        return@setOnTouchListener false
                    }
                    if (moved) return@setOnTouchListener false
                    false
                }
                else -> {
                    gesture.onTouchEvent(event)
                    false
                }
            }
        }
    }

    private enum class TapAction { PREV, NEXT, TOGGLE }

    private fun handleFixedLayoutTap(e: MotionEvent): Boolean {
        if (currentPageLinks.isEmpty()) return false
        val vw = currentPageViewportW.coerceAtLeast(1)
        val vh = currentPageViewportH.coerceAtLeast(1)
        for (link in currentPageLinks) {
            val l = link.x * vw
            val t = link.y * vh
            val r = l + link.w * vw
            val b = t + link.h * vh
            if (e.x in l..r && e.y in t..b) {
                if (link.target.startsWith("page://")) {
                    val p = link.target.substring(7).toIntOrNull()
                    if (p != null) { goToPage(p) }
                } else if (link.target.startsWith("http://") ||
                           link.target.startsWith("https://") ||
                           link.target.startsWith("mailto:") ||
                           link.target.startsWith("tel:")) {
                    openExternal(link.target)
                }
                linkClickLockUntil = System.currentTimeMillis() + 400L
                return true
            }
        }
        return false
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (isDestroyed.get()) return super.onKeyDown(keyCode, event)
        if (phase != Phase.READING) return true
        if (isReflowable && !chapterReady) return true
        if (chromeVisible) return true
        if (streamMode) return true
        if (!isReflowable && ReaderPrefs.lockPage(this)) return true
        if (ReaderPrefs.volumePaginate(this)) {
            if (keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) { nextPage(); return true }
            if (keyCode == KeyEvent.KEYCODE_VOLUME_UP)   { prevPage(); return true }
        }
        return super.onKeyDown(keyCode, event)
    }

    private fun prevPage() {
        if (isDestroyed.get()) return
        if (!isReflowable && ReaderPrefs.lockPage(this)) return
        if (System.currentTimeMillis() < turnLockUntil) return

        pendingAnchor = null
        wantLastSubPage = false

        if (isReflowable) {
            if (useWebMessageListener) {
                webView.evaluateJavascript("window.kkTurn && window.kkTurn(-1);", null)
                return
            }
            if (currentSubPage > 0) {
                currentSubPage--
                scheduleSubPageScroll(currentSubPage)
            } else if (currentPage > 0) {
                turnLockUntil = System.currentTimeMillis() + TURN_DEBOUNCE_MS
                loadChapter(currentPage - 1, targetSubPage = -1, explicit = true)
            }
            return
        }

        if (comicModeActive) {
            if (currentPage > 0) {
                renderComicPage(currentPage - 1)
                turnLockUntil = System.currentTimeMillis() + FIXED_TURN_DEBOUNCE_MS
            }
            return
        }

        if (streamMode) return

        if (ReaderPrefs.fixedDisplayMode(this) == "paginate") {
            if (currentPage > 0) {
                currentPage--
                turnLockUntil = System.currentTimeMillis() + FIXED_TURN_DEBOUNCE_MS
                renderPage(currentPage)
            }
        }
    }

    private fun nextPage() {
        if (isDestroyed.get()) return
        if (!isReflowable && ReaderPrefs.lockPage(this)) return
        if (System.currentTimeMillis() < turnLockUntil) return

        pendingAnchor = null
        wantLastSubPage = false

        if (isReflowable) {
            if (useWebMessageListener) {
                webView.evaluateJavascript("window.kkTurn && window.kkTurn(1);", null)
                return
            }
            if (currentSubPage < totalSubPages - 1) {
                currentSubPage++
                scheduleSubPageScroll(currentSubPage)
            } else if (currentPage < totalPages - 1) {
                turnLockUntil = System.currentTimeMillis() + TURN_DEBOUNCE_MS
                loadChapter(currentPage + 1, targetSubPage = 0, explicit = true)
            }
            return
        }

        if (comicModeActive) {
            if (currentPage < totalPages - 1) {
                renderComicPage(currentPage + 1)
                turnLockUntil = System.currentTimeMillis() + FIXED_TURN_DEBOUNCE_MS
            }
            return
        }

        if (streamMode) return

        if (ReaderPrefs.fixedDisplayMode(this) == "paginate") {
            if (currentPage < totalPages - 1) {
                currentPage++
                turnLockUntil = System.currentTimeMillis() + FIXED_TURN_DEBOUNCE_MS
                renderPage(currentPage)
            }
        }
    }

    private fun handleEdge(dir: Int) {
        if (isDestroyed.get()) return
        if (!isReflowable && ReaderPrefs.lockPage(this)) return
        if (comicModeActive) return
        if (!isReflowable || phase != Phase.READING) return
        val now = System.currentTimeMillis()
        if (now < turnLockUntil) return
        pendingAnchor = null
        wantLastSubPage = false
        if (dir > 0 && currentPage < totalPages - 1) {
            turnLockUntil = now + TURN_DEBOUNCE_MS
            loadChapter(currentPage + 1, targetSubPage = 0, explicit = true)
        } else if (dir < 0 && currentPage > 0) {
            turnLockUntil = now + TURN_DEBOUNCE_MS
            loadChapter(currentPage - 1, targetSubPage = -1, explicit = true)
        }
    }

    private fun handleReaderTap(zone: String) {
        if (isDestroyed.get() || phase != Phase.READING) return
        if (System.currentTimeMillis() < linkClickLockUntil) return
        if (zone == "center") toggleChrome()
    }

    private fun goToPage(p: Int) {
        if (isDestroyed.get()) return
        if (comicModeActive) {
            val t = p.coerceIn(0, (totalPages - 1).coerceAtLeast(0))
            renderComicPage(t)
            return
        }
        pendingAnchor = null
        wantLastSubPage = false
        val t = p.coerceIn(0, (totalPages - 1).coerceAtLeast(0))
        currentPage = t

        if (isReflowable) {
            loadChapter(currentPage, targetSubPage = 0, explicit = true)
            return
        }

        if (streamMode) {
            webView.evaluateJavascript(
                "(function(){var s=document.getElementById('slot-$t');" +
                "if(s)s.scrollIntoView({behavior:'smooth',block:'start',inline:'start'});})();",
                null
            )
            updatePageInfo()
            return
        }

        if (ReaderPrefs.fixedDisplayMode(this) == "paginate") {
            renderPage(currentPage)
        }
        updatePageInfo()
    }

    private fun goToReflowablePage(chapterIndex: Int, subPage: Int = 0, fragment: String = "") {
        if (isDestroyed.get() || !isReflowable) return
        val chapterCount = reflowableBook?.chapters?.size ?: 0
        if (chapterIndex !in 0 until chapterCount) return

        pendingAnchor = fragment.takeIf { it.isNotEmpty() }?.let {
            try { URLDecoder.decode(it, "UTF-8") } catch (_: Exception) { it }
        }

        if (chapterIndex == currentPage && chapterReady && pendingAnchor != null) {
            resolveAnchor()
            return
        }
        loadChapter(chapterIndex, targetSubPage = subPage, explicit = true)
    }

    private fun resolveAnchor() {
        val a = pendingAnchor ?: return
        if (isDestroyed.get()) return
        val quoted = JSONObject.quote(a)
        webView.evaluateJavascript(
            "(window.kkAnchorPage ? window.kkAnchorPage($quoted) : -1)"
        ) { v ->
            if (isDestroyed.get()) return@evaluateJavascript
            val p = v?.trim('"')?.toDoubleOrNull()?.toInt() ?: -1
            if (p >= 0) {
                pendingAnchor = null
                val clamped = p.coerceIn(0, (totalSubPages - 1).coerceAtLeast(0))
                if (clamped != currentSubPage) {
                    currentSubPage = clamped
                    scheduleSubPageScroll(clamped)
                }
            }
        }
    }

    private fun handleInternalChapterLink(url: String) {
        val afterScheme = url.substringAfter("krazy-chapter:")
        val chapterStr = afterScheme.substringBefore('#')
        val chapter = chapterStr.toIntOrNull() ?: return
        val fragment = afterScheme.substringAfter('#', "")
        linkClickLockUntil = System.currentTimeMillis() + 400L
        goToReflowablePage(chapter, 0, fragment)
    }

    private fun handleInternalAssetLink(url: String) {
        if (isDestroyed.get() || !isReflowable) return
        reflowableBook ?: return

        val pathAfterHost: String = when {
            url.startsWith(VIRTUAL_DOMAIN) ->
                url.substring(VIRTUAL_DOMAIN.length)
            url.startsWith("$ORIGIN$ASSET_PATH_PREFIX") ->
                url.substring("$ORIGIN$ASSET_PATH_PREFIX".length)
            url.startsWith(ORIGIN) ->
                url.substring(ORIGIN.length).trimStart('/')
            else -> url
        }

        val fragment = pathAfterHost.substringAfter('#', "")
        val filePart = pathAfterHost.substringBefore('#').substringBefore('?').trimStart('/')

        if (filePart.isEmpty()) {
            if (fragment.isNotEmpty()) goToReflowablePage(currentPage, 0, fragment)
            return
        }

        val target = findChapterByHref(filePart)
        if (target != null) {
            if (target == currentPage && fragment.isEmpty()) return
            linkClickLockUntil = System.currentTimeMillis() + 400L
            goToReflowablePage(target, 0, fragment)
            return
        }

        if (fragment.isNotEmpty()) goToReflowablePage(currentPage, 0, fragment)
    }

    private fun findChapterByHref(filePart: String): Int? {
        val clean = filePart.substringBefore('?').substringBefore('#').trimStart('/')
        if (clean.isEmpty()) return null

        val full = BookIo.normalizeFullPath(clean)
        val base = BookIo.normalizeHref(clean)

        hrefToChapterIndex[full]?.let { return it }
        hrefToChapterIndex[base]?.let { return it }
        hrefToChapterIndex[clean]?.let { return it }
        hrefToChapterIndex[clean.lowercase()]?.let { return it }

        val book = reflowableBook ?: return null

        for ((idx, ch) in book.chapters.withIndex()) {
            if (ch.href.equals(clean, ignoreCase = true)) return idx
        }
        for ((idx, ch) in book.chapters.withIndex()) {
            val chBase = ch.href.substringAfterLast('/')
                .substringBefore('?')
                .substringBefore('#')
            if (chBase.equals(base, ignoreCase = true)) return idx
        }
        for ((idx, ch) in book.chapters.withIndex()) {
            val chFull = BookIo.normalizeFullPath(ch.href)
            if (chFull.endsWith(full) || full.endsWith(chFull)) return idx
        }
        val targetNum = extractDigitRun(base) ?: return null
        for ((idx, ch) in book.chapters.withIndex()) {
            val chNum = extractDigitRun(ch.href) ?: continue
            if (chNum == targetNum) return idx
        }
        return null
    }

    private fun extractDigitRun(s: String): Int? {
        val m = Regex("(\\d+)").find(s) ?: return null
        return m.groupValues[1].toIntOrNull()
    }

    private fun toggleChrome() {
        if (isDestroyed.get() || chromeToggleLock) return
        chromeToggleLock = true
        chromeVisible = !chromeVisible
        applyChromeVisibility()
        if (isReflowable) {
            webView.evaluateJavascript(
                "window.kkSetChrome && window.kkSetChrome($chromeVisible);", null
            )
        }
        webView.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        mm.postDelayed(mainHandler, 200) { chromeToggleLock = false }
    }

    private fun toggleNightMode() {
        val current = ReaderPrefs.isNight(this)
        ReaderPrefs.setNightOverride(this, if (current) "day" else "night")
        applyThemeLive()
    }

    private fun applyThemeLive() {
        if (isDestroyed.get()) return
        applyReaderSurface(currentBg().color)
        if (phase == Phase.READING) {
            when {
                comicModeActive -> renderComicPage(currentPage)
                !isReflowable -> {
                    if (pdfRenderer != null) {
                        if (isFixedScrollMode()) loadStream(filePath)
                        else renderPage(currentPage)
                    }
                }
                reflowableBook != null -> {
                    appliedPrefsCss = buildPrefsCss()
                    refreshDocumentStartScripts()
                    webView.evaluateJavascript(prefsStylePayload(appliedPrefsCss), null)
                    webView.invalidate()
                }
            }
        }
        lastBgSignature = bgSignature()
        lastLayoutHash = computeLayoutHash()
        lastModeSignature = computeModeSignature()
        lastSettingsHash = when {
            comicModeActive -> ReaderPrefs.comicSettingsHash(this)
            !isReflowable -> ReaderPrefs.fixedSettingsHash(this)
            else -> ReaderPrefs.settingsHash(this)
        }
    }

    private fun openQuick() {
        val i = Intent(this, KrazyQuickActivity::class.java)
        i.putExtra("open_path", filePath)
        startActivity(i)
    }

    private fun openSettings() {
        val i = Intent(this, ReaderSettingsActivity::class.java)
        i.putExtra("open_path", filePath)
        i.putExtra("open_format", format)
        startActivity(i)
    }

    private fun applyChromeVisibility() {
        readerToolbar.visibility = if (chromeVisible) View.VISIBLE else View.GONE
        bottomBar.visibility = if (chromeVisible) View.VISIBLE else View.GONE
        if (chromeVisible) {
            readerToolbar.bringToFront()
            bottomBar.bringToFront()
        }
    }

    private fun isFixedScrollMode(): Boolean {
        if (isReflowable) return false
        return ReaderPrefs.fixedDisplayMode(this) == "stream"
    }

    private fun routeContent() {
        if (filePath.isEmpty()) {
            Toast.makeText(this, "No file specified", Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        if (format == "djvu" || format == "djv") {
            showUnsupportedFormat()
            return
        }

        if (ComicBookEngine.supported(format) || format in COMIC_FORMATS) {
            isReflowable = false
            loadComicBookDedicated()
            return
        }

        if (format in REFLOWABLE_FORMATS) {
            isReflowable = true
            loadReflowableBook()
            return
        }

        try {
            pdfRenderer = KrazyPDFRenderer()
            mm.registerResource(pdfRenderer!!) { it.close() }

            val info = pdfRenderer!!.open(filePath)
            val pages = info.optInt("pageCount", 0)
            readerTitle.text = info.optString("title", bookTitle)
            readerAuthor.text = info.optString("author", "")
            tocJson = info.optJSONArray("tableOfContents")?.toString() ?: "[]"
            totalPages = if (pages > 0) pages else 1

            phase = Phase.READING
            lastChromeSignature = computeChromeSignature()
            lastSettingsHash = ReaderPrefs.fixedSettingsHash(this)
            updatePageInfo()
            if (isFixedScrollMode()) {
                streamMode = true
                loadStream(filePath)
            } else {
                streamMode = false
                renderPage(0)
            }
        } catch (e: Exception) {
            fail("Failed to open document", e)
        }
    }

    private fun parseReflowableFile(resolved: String): ParsedReflowableBook? {
        val lower = resolved.substringAfterLast('/').lowercase()
        val ext = lower.substringAfterLast('.', "")
        return when {
            lower.endsWith(".fb2.zip") || ext == "fbz" || ext == "fb2" ->
                FictionBookRenderer.render(resolved) as ParsedReflowableBook

            ext == "mobi" || ext == "prc" || ext == "azw" || ext == "azw3" ->
                if (HtmlBookEngine.NATIVE_MOBI_OK) MobiRenderer.render(resolved) as ParsedReflowableBook
                else throw IllegalArgumentException("Mobi native support disabled")

            ext == "epub" || ext == "zip" -> {
                (com.krazy.suite.books.render.EpubRenderer.render(resolved) as ParsedReflowableBook).also {
                    Thread({
                        try { EpubExtractor.ensureExtracted(applicationContext, resolved) } catch (_: Throwable) {}
                    }, "EpubExtract").start()
                }
            }

            else ->
                throw IllegalArgumentException("Unsupported reflowable format: .$ext")
        }
    }

    private fun loadReflowableBook() {
        phase = Phase.PARSING
        loaderOverlay.visibility = View.VISIBLE
        loaderStatus.text = "Loading..."
        loaderProgress.isIndeterminate = true

        try {
            dbManager = KrazyDatabaseManager(this)
            mm.registerResource(dbManager!!) { it.destroy() }

            val resolved = filePath

            parseThread = thread(name = "BookParse", start = true) {
                val parsed: ParsedReflowableBook? = try {
                    parseReflowableFile(resolved)
                } catch (t: Throwable) {
                    Log.w(TAG, "Book parse threw for $resolved", t)
                    null
                }

                if (isDestroyed.get()) {
                    try { parsed?.destroy() } catch (_: Throwable) {}
                    return@thread
                }

                if (parsed == null || parsed.chapters.isEmpty()) {
                    try { parsed?.destroy() } catch (_: Throwable) {}
                    runOnUiThreadSafely { fail("Failed to load book", null) }
                    return@thread
                }

                mainHandler.post {
                    if (isDestroyed.get()) {
                        try { parsed.destroy() } catch (_: Throwable) {}
                        return@post
                    }
                    try {
                        reflowableBook = parsed

                        readerTitle.text = parsed.title.ifEmpty { bookTitle }
                        readerAuthor.text = parsed.author
                        tocJson = parsed.tocJson()
                        totalPages = parsed.chapters.size.coerceAtLeast(1)

                        initializePagination(parsed)

                        phase = Phase.READING

                        lastLayoutHash = computeLayoutHash()
                        lastSettingsHash = ReaderPrefs.settingsHash(this)
                        lastModeSignature = computeModeSignature()
                        lastChromeSignature = computeChromeSignature()
                        lastBgSignature = bgSignature()

                        val lastPos = lastLocation()
                        val parts = lastPos.split(':')
                        val restoredChapter = parts.getOrNull(0)?.toIntOrNull() ?: 0
                        val restoredSubPage = parts.getOrNull(1)?.toIntOrNull() ?: 0
                        val safeChapter = restoredChapter.coerceIn(
                            0, (parsed.chapters.size - 1).coerceAtLeast(0)
                        )
                        val safeSub = restoredSubPage.coerceAtLeast(0)
                        val restoredOffset = parts.getOrNull(2)?.toIntOrNull() ?: -1

                        firstRevealPending = true
                        startMeasurer(safeChapter)
                        loadChapter(
                            safeChapter,
                            targetSubPage = safeSub,
                            explicit = false,
                            targetOffset = restoredOffset
                        )
                    } catch (t: Throwable) {
                        firstRevealPending = false
                        Log.w(TAG, "post-parse setup failed", t)
                    } finally {
                        if (!isDestroyed.get() && !firstRevealPending) {
                            loaderOverlay.visibility = View.GONE
                        }
                    }
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "loadReflowableBook failed", t)
            loaderOverlay.visibility = View.GONE
            fail("Failed to open book", null)
        }
    }

    private fun loadComicBookDedicated() {
        phase = Phase.PARSING
        loaderOverlay.visibility = View.VISIBLE
        loaderStatus.text = "Loading comic..."
        loaderProgress.isIndeterminate = true

        try {
            dbManager = KrazyDatabaseManager(this)
            mm.registerResource(dbManager!!) { it.destroy() }

            val resolved = filePath

            parseThread = thread(name = "ComicParse", start = true) {
                val data: HtmlBookEngine.BookData? = try {
                    ComicBookEngine.parse(resolved)
                } catch (t: Throwable) {
                    Log.w(TAG, "Comic parse threw for $resolved", t)
                    null
                }

                if (isDestroyed.get()) return@thread

                if (data == null || data.chapters.isEmpty()) {
                    runOnUiThreadSafely { fail("Failed to load comic", null) }
                    return@thread
                }

                mainHandler.post {
                    if (isDestroyed.get()) return@post
                    try {
                        comicBook = data
                        comicModeActive = true
                        isReflowable = false

                        readerTitle.text = data.title.ifEmpty { bookTitle }
                        readerAuthor.text = data.author
                        tocJson = data.tocJson
                        totalPages = data.chapters.size.coerceAtLeast(1)

                        phase = Phase.READING
                        lastLayoutHash = computeLayoutHash()
                        lastSettingsHash = ReaderPrefs.comicSettingsHash(this)
                        lastModeSignature = computeModeSignature()
                        lastChromeSignature = computeChromeSignature()
                        lastBgSignature = bgSignature()

                        val restored = lastLocation().substringBefore(':')
                            .toIntOrNull() ?: 0
                        currentPage = restored.coerceIn(0, (totalPages - 1).coerceAtLeast(0))

                        renderComicPage(currentPage)
                        if (!isDestroyed.get()) {
                            loaderOverlay.visibility = View.GONE
                        }
                    } catch (t: Throwable) {
                        Log.w(TAG, "post-comic setup failed", t)
                    } finally {
                        if (!isDestroyed.get()) {
                            loaderOverlay.visibility = View.GONE
                        }
                    }
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "loadComicBookDedicated failed", t)
            loaderOverlay.visibility = View.GONE
            fail("Failed to open comic", null)
        }
    }

    private fun renderComicPage(page: Int) {
        if (isDestroyed.get()) return
        val data = comicBook ?: return
        if (page !in data.chapters.indices) return
        Log.d(TAG, "comic page $page")
        val html = data.chapters[page]
        val css = buildComicCss()
        val wrapped = wrapComicHtml(html, css)
        webView.loadDataWithBaseURL(null, wrapped, "text/html", "UTF-8", null)
        currentPage = page
        chapterReady = true
        currentPageLinks = emptyList()
        updatePageInfo()
        scheduleBookmarkSave()
    }

    private fun buildComicCss(): String {
        val fit = ReaderPrefs.comicFit(this).let {
            if (it == "width" || it == "stretch" || it == "height") it else "screen"
        }
        val invert = ReaderPrefs.effectiveInvertComic(this)
        val sb = StringBuilder()
        sb.append("html,body{margin:0;padding:0;width:100vw;height:100vh;")
        sb.append("overflow:hidden;background-color:transparent;")
        sb.append("display:flex;align-items:center;justify-content:center;}")
        val fitRule = when (fit) {
            "width"   -> "width:100vw;height:auto;max-width:none;max-height:none;"
            "stretch" -> "width:100vw;height:100vh;object-fit:fill;"
            "height"  -> "height:100vh;width:auto;max-width:none;max-height:none;"
            else      -> "max-width:100vw;max-height:100vh;width:auto;height:auto;object-fit:contain;"
        }
        sb.append("img{").append(fitRule)
        if (invert) sb.append("filter:invert(1) hue-rotate(180deg);")
        sb.append("}")
        return sb.toString()
    }

    private fun wrapComicHtml(innerHtml: String, css: String): String = """
        <!DOCTYPE html>
        <html>
        <head>
            <meta charset="utf-8">
            <meta name="viewport" content="width=device-width, initial-scale=1.0, maximum-scale=1.0, user-scalable=no">
            <meta http-equiv="Content-Security-Policy" content="default-src 'none'; img-src https://$ASSET_HOST data:; style-src 'unsafe-inline';">
            <style>$css</style>
        </head>
        <body>$innerHtml</body>
        </html>
    """.trimIndent()

    private fun loadChapter(
        chapterIndex: Int,
        targetSubPage: Int = 0,
        explicit: Boolean = false,
        targetOffset: Int = -1
    ) {
        if (isDestroyed.get()) return
        val book = reflowableBook ?: return
        val chapter = book.chapters.getOrNull(chapterIndex) ?: return

        chapterLoadGen++
        val gen = chapterLoadGen

        currentPage = chapterIndex

        val known = chapterPageCounts.getOrElse(chapterIndex) { 1 }.coerceAtLeast(1)
        val isMeasured = chapterIsMeasured.getOrElse(chapterIndex) { false }
        wantLastSubPage = false
        if (isMeasured) {
            totalSubPages = known
            currentSubPage = if (targetSubPage >= 0) {
                targetSubPage.coerceIn(0, known - 1)
            } else {
                known - 1
            }
        } else {
            wantLastSubPage = targetSubPage < 0
            currentSubPage = targetSubPage.coerceAtLeast(0)
            totalSubPages = max(known, currentSubPage + 1)
        }
        currentOffset = targetOffset
        chapterReady = false

        val anchor = pendingAnchor
        pendingAnchor = null

        val chapterHref = chapter.href.trimStart('/')
        val chapterUrl = "$VIRTUAL_DOMAIN$chapterHref"

        thread(name = "ChapterLoad", start = true) {
            if (isDestroyed.get()) return@thread
            val rawHtml = try {
                chapterHtmlFor(chapterIndex, chapter)
            } catch (_: Throwable) {
                ""
            }
            if (isDestroyed.get()) return@thread
            if (chapterLoadGen != gen) return@thread
            if (rawHtml.isEmpty()) {
                mainHandler.post {
                    if (chapterLoadGen == gen) markChapterReady()
                }
                return@thread
            }
            val html = injectChapterBoot(
                rawHtml, gen, targetSubPage, targetOffset, anchor
            )
            mainHandler.post {
                if (isDestroyed.get()) return@post
                if (chapterLoadGen != gen) return@post

                webView.loadDataWithBaseURL(chapterUrl, html, "text/html", "UTF-8", null)

                chapterReadyTimeoutRunnable?.let { mainHandler.removeCallbacks(it) }
                val t = Runnable {
                    if (chapterLoadGen == gen && !chapterReady) markChapterReady()
                }
                chapterReadyTimeoutRunnable = t
                mainHandler.postDelayed(t, CHAPTER_READY_TIMEOUT_MS)
            }
        }

        if (explicit) {
            measurer?.navigateExplicit(chapterIndex)
        } else {
            measurer?.reanchor(chapterIndex)
        }

        updatePageInfo()
    }

    private fun injectChapterBoot(
        html: String, gen: Int, sub: Int, off: Int, anchor: String?
    ): String {
        val a = if (anchor.isNullOrEmpty()) "null" else JSONObject.quote(anchor)
        val mode = readerModeKey()
        val axis = readerAxisKey()
        val pagMode = ReaderPrefs.paginationMode(this)
        val divide = ReaderPrefs.divideByViewport(this)
        val center = ReaderPrefs.scrollCenterMode(this)
        val chapterBreak = ReaderPrefs.chapterBreak(this)
        val gesture = ReaderPrefs.chapterBreakGesture(this)
        val sens = ReaderPrefs.flingSensitivity(this)
        val boot = "<style id=\"kk-hide\">html{visibility:hidden!important}</style>" +
            "<script>window.__kkGen=$gen;" +
            "window.__kkTarget={sub:$sub,off:$off,anchor:$a};" +
            "window.__kkChrome=$chromeVisible;" +
            "window.__kkMode='$mode';" +
            "window.__kkAxis='$axis';" +
            "window.__kkPagMode='$pagMode';" +
            "window.__kkDivide=$divide;" +
            "window.__kkCenter='$center';" +
            "window.__kkChapterBreak=$chapterBreak;" +
            "window.__kkGesture='$gesture';" +
            "window.__kkSens=$sens;" +
            "(function(){var d=document.documentElement;" +
            "d.setAttribute('data-kk-mode','$mode');" +
            "d.setAttribute('data-kk-axis','$axis');" +
            "d.setAttribute('data-kk-divide','$divide');" +
            "d.setAttribute('data-kk-center','$center');})();" +
            "setTimeout(function(){var s=document.getElementById('kk-hide');" +
            "if(s&&s.parentNode)s.parentNode.removeChild(s);},2500);</script>"
        val i = html.indexOf("<head>")
        return if (i >= 0) {
            html.substring(0, i + 6) + boot + html.substring(i + 6)
        } else {
            boot + html
        }
    }

    private fun chapterHtmlFor(index: Int, chapter: BookChapter): String {
        synchronized(chapterHtmlCache) { chapterHtmlCache[index] }?.let { return it }

        val html = if (chapter.lazySource && chapter.html.isEmpty()) {
            reconstructLazyChapterHtml(chapter)
        } else {
            reconstructChapterHtml(
                chapter,
                "$VIRTUAL_DOMAIN${chapter.href.trimStart('/')}"
            )
        }

        if (html.isNotEmpty()) {
            synchronized(chapterHtmlCache) { chapterHtmlCache[index] = html }
        }
        return html
    }

    private fun reconstructLazyChapterHtml(chapter: BookChapter): String {
        val href = chapter.href.trimStart('/')
        if (href.isEmpty()) return ""

        val raw = readChapterSource(href) ?: return ""
        if (raw.isBlank()) return ""

        val ext = href.substringAfterLast('.', "").lowercase()
        if (ext.isEmpty() || (ext != "xhtml" && ext != "html" && ext != "htm" && ext != "xml")) {
            return ""
        }

        val parts = try {
            BookIo.splitChapterDocument(raw)
        } catch (_: Throwable) {
            return ""
        }
        if (parts.bodyHtml.isBlank()) return ""

        var bodyHtml = BookIo.removeScriptsOnly(parts.bodyHtml)
        bodyHtml = BookIo.rewriteStylesheetLinks(bodyHtml, href, VIRTUAL_DOMAIN)
        bodyHtml = BookIo.rewriteInlineStyleBlocks(bodyHtml, href, VIRTUAL_DOMAIN)
        bodyHtml = BookIo.rewriteInlineStyleAttributes(bodyHtml, href, VIRTUAL_DOMAIN)
        bodyHtml = BookIo.rewriteImageSources(bodyHtml, href, VIRTUAL_DOMAIN)
        bodyHtml = BookIo.processEpub3Elements(bodyHtml)

        if (bodyHtml.indexOf("<a ") >= 0) {
            val rewritten = BookIo.rewriteInternalAnchors(bodyHtml, href, hrefToChapterIndex)
            if (rewritten !== bodyHtml) bodyHtml = rewritten
        }

        val effective = chapter.copy(
            html = bodyHtml,
            bodyClass = parts.bodyClass.ifEmpty { chapter.bodyClass },
            bodyId = parts.bodyId.ifEmpty { chapter.bodyId },
            bodyStyle = parts.bodyStyle.ifEmpty { chapter.bodyStyle },
            htmlClass = parts.htmlClass.ifEmpty { chapter.htmlClass },
            htmlLang = parts.htmlLang.ifEmpty { chapter.htmlLang },
            htmlDir = parts.htmlDir.ifEmpty { chapter.htmlDir },
            inlineStyles = if (chapter.inlineStyles.isEmpty()) parts.inlineStyles else chapter.inlineStyles,
            lazySource = false
        )

        return reconstructChapterHtml(
            effective,
            "$VIRTUAL_DOMAIN$href"
        )
    }

    private fun readChapterSource(href: String): String? {
        if (format == "epub") {
            val root = EpubExtractor.getExtractedRoot(this, filePath)
            if (root != null) {
                val safe = href.removePrefix("/")
                if (!safe.contains("..") && !safe.startsWith("/")) {
                    val file = File(root, safe)
                    if (file.isFile && file.canRead() &&
                        file.canonicalPath.startsWith(root.canonicalPath)) {
                        return try {
                            file.readText(Charsets.UTF_8)
                        } catch (_: Throwable) {
                            null
                        }
                    }
                }
            }
        }

        val book = reflowableBook ?: return null
        val bytes = try {
            BookIo.getAsset(book, href)
        } catch (_: Throwable) {
            null
        } ?: return null
        if (bytes.isEmpty()) return null
        var s = String(bytes, Charsets.UTF_8)
        if (s.startsWith("\uFEFF")) s = s.substring(1)
        return s
    }

    private fun warmChapterHtml(index: Int) {
        val book = reflowableBook ?: return
        if (index !in book.chapters.indices) return
        synchronized(chapterHtmlCache) {
            if (chapterHtmlCache.containsKey(index)) return
        }
        thread(name = "ChapterWarm", start = true) {
            if (isDestroyed.get()) return@thread
            try {
                val ch = book.chapters[index]
                val html = chapterHtmlFor(index, ch)
                if (isDestroyed.get()) return@thread
                if (html.isNotEmpty()) {
                    synchronized(chapterHtmlCache) { chapterHtmlCache[index] = html }
                }
            } catch (_: Throwable) {}
        }
    }

    private fun markChapterReady() {
        chapterReadyTimeoutRunnable?.let { mainHandler.removeCallbacks(it) }
        chapterReadyTimeoutRunnable = null
        val wasReady = chapterReady
        chapterReady = true
        if (firstRevealPending) {
            firstRevealPending = false
            loaderOverlay.visibility = View.GONE
        }
        if (!wasReady) {
            warmChapterHtml(currentPage + 1)
            warmChapterHtml(currentPage - 1)
        }
    }

    private fun sanitizeBookContent(html: String): String {
        if (html.isEmpty()) return html
        return BASE_TAG_RE.replace(html, "")
    }

    private fun sanitizeCss(css: String): String {
        if (css.isEmpty()) return css
        return AT_IMPORT_RE.replace(css, "")
    }

    private fun reconstructChapterHtml(chapter: BookChapter, baseUrl: String): String {
        val bodyHtml = sanitizeBookContent(chapter.html)
        val cssLinks = chapter.cssLinks.joinToString("\n") { href ->
            "<link rel=\"stylesheet\" href=\"${escapeAttr(href)}\">"
        }
        val inlineStyles = chapter.inlineStyles.joinToString("\n") { css ->
            "<style>@layer kk-book {" +
            sanitizeCss(css).replace("</style", "<\\/style", ignoreCase = true) +
            "}</style>"
        }
        val htmlAttrs = buildString {
            if (chapter.htmlClass.isNotEmpty()) append(" class=\"${escapeAttr(chapter.htmlClass)}\"")
            if (chapter.htmlLang.isNotEmpty()) append(" lang=\"${escapeAttr(chapter.htmlLang)}\"")
            if (chapter.htmlDir.isNotEmpty()) append(" dir=\"${escapeAttr(chapter.htmlDir)}\"")
        }
        val bodyAttrs = buildString {
            if (chapter.bodyClass.isNotEmpty()) append(" class=\"${escapeAttr(chapter.bodyClass)}\"")
            if (chapter.bodyId.isNotEmpty()) append(" id=\"${escapeAttr(chapter.bodyId)}\"")
            if (chapter.bodyStyle.isNotBlank()) append(" style=\"${escapeAttr(chapter.bodyStyle)}\"")
        }
        val csp = "default-src 'none'; " +
            "img-src https://$ASSET_HOST data:; " +
            "media-src https://$ASSET_HOST data: blob:; " +
            "style-src https://$ASSET_HOST 'unsafe-inline'; " +
            "font-src https://$ASSET_HOST data:; " +
            "script-src 'unsafe-inline'; " +
            "connect-src 'none'; " +
            "object-src 'none'; " +
            "frame-src 'none';"

        return """
            <!DOCTYPE html>
            <html$htmlAttrs>
            <head>
                <meta charset="utf-8">
                <meta name="viewport" content="width=device-width, initial-scale=1.0, maximum-scale=1.0, user-scalable=no">
                <meta http-equiv="Content-Security-Policy" content="$csp">
                <base href="${escapeAttr(baseUrl)}">
                $cssLinks
                $inlineStyles
            </head>
            <body$bodyAttrs>
                $bodyHtml
            </body>
            </html>
        """.trimIndent()
    }

    private fun escapeAttr(s: String): String =
        s.replace("&", "&amp;")
            .replace("\"", "&quot;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")

    private fun applyPrefsLive() {
        if (isDestroyed.get()) return
        if (!isReflowable) return

        webView.evaluateJavascript("window.kkCaptureAnchor && window.kkCaptureAnchor();", null)

        val fontFaceCss = buildFontFaceCss()
        val fontChanged = fontFaceCss != appliedFontFaceCss
        if (fontChanged) {
            appliedFontFaceCss = fontFaceCss
        }

        val css = buildPrefsCss()
        val cssChanged = css != appliedPrefsCss
        if (cssChanged) {
            appliedPrefsCss = css
        }

        if (cssChanged || fontChanged) {
            refreshDocumentStartScripts()
        }

        if (fontChanged) {
            webView.evaluateJavascript(fontFacePayload(fontFaceCss), null)
        }
        if (cssChanged) {
            webView.evaluateJavascript(prefsStylePayload(css), null)
        }

        val fontSizeRem = ReaderPrefs.fontSize(this)
        val paraEm = ReaderPrefs.paragraphSpacing(this)
        val indentEm = ReaderPrefs.indentSize(this)

        val sizeUser = isUser(ReaderPrefs.fontSizeSource(this))
        val weightUser = isUser(ReaderPrefs.fontWeightSource(this))
        val effectiveColor = ReaderPrefs.effectiveTextColor(this)
        val colorUser = effectiveColor != null
        val familyUser = useUserFont()
        val lineUser = isUser(ReaderPrefs.lineHeightSource(this))
        val paraUser = isUser(ReaderPrefs.paragraphSpacingSource(this))
        val indentUser = isUser(ReaderPrefs.indentModeSource(this))
        val hyphUser = isUser(ReaderPrefs.hyphenationSource(this))
        val alignUser = isUser(ReaderPrefs.textAlignSource(this))

        val bg = currentBg()
        val bgHex = String.format("#%06X", 0xFFFFFF and bg.color)
        val bgImageCss = if (bg.url == null) "none"
                         else "url('${bg.url.replace("\\", "\\\\").replace("'", "\\'")}')"

        val vars = JSONObject().apply {
            if (sizeUser) put("--kk-font-size", "${fontSizeRem}rem")
            if (lineUser) put("--kk-line-height",
                ReaderPrefs.lineHeight(this@BooksReaderActivity).toString())
            if (paraUser) put("--kk-para-spacing", "${paraEm}em")
            if (familyUser) put("--kk-font-family", fontFamilyCss())
            if (indentUser) put("--kk-indent", "${indentEm}em")
            if (colorUser) {
                put("--kk-text-color",
                    String.format("#%06X", 0xFFFFFF and (effectiveColor ?: 0)))
            }
            put("--kk-bg-color", bgHex)
            put("--kk-bg-image", bgImageCss)
        }

        val removeProps = ArrayList<String>(6)
        if (!familyUser) removeProps.add("--kk-font-family")
        if (!sizeUser) removeProps.add("--kk-font-size")
        if (!weightUser) removeProps.add("--kk-font-weight")
        if (!colorUser) removeProps.add("--kk-text-color")
        if (!lineUser) removeProps.add("--kk-line-height")
        if (!paraUser) removeProps.add("--kk-para-spacing")
        if (!indentUser) removeProps.add("--kk-indent")
        if (removeProps.isNotEmpty()) {
            val propsJson = JSONArray(removeProps).toString()
            webView.evaluateJavascript(
                "(function(){var r=document.documentElement.style;" +
                "var p=$propsJson;" +
                "for(var i=0;i<p.length;i++){r.removeProperty(p[i]);}})();",
                null
            )
        }

        val varsJson = vars.toString()
        webView.evaluateJavascript(
            "window.kkApplyPrefs && window.kkApplyPrefs($varsJson);",
            null
        )

        if (indentUser) {
            val indentQuoted = JSONObject.quote(ReaderPrefs.indentMode(this))
            webView.evaluateJavascript(
                "window.kkSetIndentMode && window.kkSetIndentMode($indentQuoted);",
                null
            )
        } else {
            webView.evaluateJavascript(
                "(function(){var d=document.documentElement;" +
                "d.removeAttribute('data-kk-indent-mode');" +
                "d.removeAttribute('data-kk-indent');})();",
                null
            )
        }

        val book = reflowableBook
        if (book != null) {
            val ch = currentPage.coerceIn(0, (book.chapters.size - 1).coerceAtLeast(0))
            for (i in chapterIsMeasured.indices) chapterIsMeasured[i] = false
            for (i in chapterPageCounts.indices) chapterPageCounts[i] = 1
            recomputeGlobalTotal()
            startMeasurer(ch)
        }
    }

    private fun handleReaderMessage(json: String) {
        val obj = try { JSONObject(json) } catch (_: Exception) { return }
        val type = obj.optString("type")
        val gen = obj.optInt("gen", -1)

        when (type) {
            "chapterReady" -> {
                if (isDestroyed.get()) return
                if (gen != chapterLoadGen) return
                runOnUiThreadSafely {
                    if (chapterLoadGen != gen) return@runOnUiThreadSafely
                    markChapterReady()
                }
            }
            "columns" -> {
                if (gen != chapterLoadGen) return
                val cols = obj.optInt("cols", -1)
                if (cols <= 0) return
                runOnUiThreadSafely {
                    if (chapterLoadGen != gen) return@runOnUiThreadSafely
                    applyAuthoritativeColumns(cols)
                }
            }
            "reflowed" -> {
                if (gen != chapterLoadGen) return
                val cols = obj.optInt("cols", -1)
                if (cols <= 0) return
                runOnUiThreadSafely {
                    if (chapterLoadGen != gen) return@runOnUiThreadSafely
                    applyAuthoritativeColumns(cols)
                    val payload = highlightsJsonFor(currentPage)
                    webView.evaluateJavascript(
                        "window.kkApplyHighlights && window.kkApplyHighlights($payload);",
                        null
                    )
                }
            }
            "page" -> {
                if (gen != chapterLoadGen) return
                val sub = obj.optInt("sub", 0)
                val cols = obj.optInt("cols", -1)
                runOnUiThreadSafely {
                    if (chapterLoadGen != gen) return@runOnUiThreadSafely
                    pendingAnchor = null
                    if (cols > 0) applyAuthoritativeColumns(cols)
                    currentSubPage = sub.coerceAtLeast(0)
                    currentOffset = -1
                    updatePageInfo()
                    scheduleBookmarkSave()
                }
            }
            "loc" -> {
                if (gen != chapterLoadGen) return
                val sub = obj.optInt("sub", -1)
                val off = obj.optInt("off", -1)
                runOnUiThreadSafely {
                    if (chapterLoadGen != gen) return@runOnUiThreadSafely
                    if (sub == currentSubPage) currentOffset = off
                }
            }
            "edge" -> {
                if (gen != chapterLoadGen) return
                val dir = obj.optInt("dir", 0)
                runOnUiThreadSafely {
                    if (chapterLoadGen != gen) return@runOnUiThreadSafely
                    handleEdge(dir)
                }
            }
            "tap" -> {
                if (gen != chapterLoadGen) return
                val zone = obj.optString("zone")
                runOnUiThreadSafely {
                    if (chapterLoadGen != gen) return@runOnUiThreadSafely
                    handleReaderTap(zone)
                }
            }
            "highlight-tap" -> {
                val id = obj.optString("id")
                if (id.isEmpty()) return
                runOnUiThreadSafely { onHighlightTapped(id) }
            }
        }
    }

    private fun highlightsJsonFor(chapterIndex: Int): String {
        val db = dbManager ?: return "[]"
        val href = reflowableBook?.chapters?.getOrNull(chapterIndex)?.href ?: return "[]"
        return try {
            val escapedHref = href.replace("'", "''")
            val escapedPath = filePath.replace("'", "''")
            val rows = db.query(
                "SELECT id, start, end, color, note FROM highlights " +
                "WHERE app='books' AND filePath='$escapedPath' " +
                "AND chapterHref='$escapedHref'"
            )
            JSONArray(rows).toString()
        } catch (_: Exception) { "[]" }
    }

    private fun onHighlightTapped(id: String) {
    }

    private fun lastLocation(): String {
        val db = dbManager ?: return ""
        return try {
            val escaped = filePath.replace("'", "''")
            val rows = db.query(
                "SELECT position FROM bookmarks " +
                "WHERE app='books' AND filePath='$escaped' ORDER BY id DESC LIMIT 1"
            )
            val arr = JSONArray(rows)
            if (arr.length() > 0) arr.getJSONObject(0).optString("position", "") else ""
        } catch (_: Exception) { "" }
    }

    private fun loadStream(path: String) {
        if (isDestroyed.get()) return
        try {
            streamMode = true
            webView.setBackgroundColor(0xFFFFFFFF.toInt())

            try { pdfRenderer?.setStreamWebView(webView) } catch (_: Throwable) {}

            val sb = StringBuilder()
            sb.append("<!DOCTYPE html><html><head>")
            sb.append("<meta name=\"viewport\" content=\"width=device-width,initial-scale=1.0,maximum-scale=1.0,user-scalable=no\">")
            sb.append("<style>")
            sb.append("html,body{margin:0;padding:0;background:#FFFFFF;}")
            val direction = ReaderPrefs.fixedScrollDirection(this)
            if (direction == "horizontal") {
                sb.append("html,body{width:100vw;height:100vh;overflow-x:auto;overflow-y:hidden;-webkit-overflow-scrolling:touch;}")
                sb.append("body{display:flex;flex-direction:row;align-items:center;width:max-content;height:100vh;}")
                sb.append(".page-slot{height:100vh;width:100vw;display:flex;align-items:center;justify-content:center;background:#FFFFFF;flex-shrink:0;scroll-snap-align:start;}")
                sb.append("img{height:100vh;width:auto;object-fit:contain;}")
            } else {
                sb.append("html,body{width:100vw;min-height:100vh;overflow-y:auto;overflow-x:hidden;-webkit-overflow-scrolling:touch;}")
                sb.append("body{display:flex;flex-direction:column;align-items:center;width:100vw;min-height:100vh;}")
                sb.append(".page-slot{width:100vw;min-height:70vh;display:flex;align-items:center;justify-content:center;margin-bottom:0.5rem;background:#FFFFFF;}")
                sb.append("img{max-width:100vw;height:auto;object-fit:contain;}")
            }
            if (ReaderPrefs.effectiveInvertFixed(this)) {
                sb.append("img{filter:invert(1) hue-rotate(180deg);}")
            }
            val streamZoom = ReaderPrefs.fixedZoom(this)
            if (streamZoom > 1.01f) {
                val z = String.format(Locale.US, "%.3f", streamZoom)
                sb.append("img{transform:scale(").append(z)
                    .append(");transform-origin:center center;object-fit:contain;}")
            }
            sb.append("</style></head><body>")
            for (i in 0 until totalPages) {
                sb.append("<div class=\"page-slot\" id=\"slot-$i\" data-page=\"$i\">Loading page ${i + 1}...</div>")
            }
            sb.append("""
                <script>
                (function(){
                    var loaded = {};
                    var cbSeq = 0;
                    var pending = {};
                    window.__pending = pending;
                    window.__onPageReady = function(cb, b64) {
                        var s = pending[cb];
                        if (!s) return;
                        delete pending[cb];
                        if (b64) {
                            s.innerHTML = '<img src="data:image/jpeg;base64,'+b64+'"/>';
                        } else {
                            var p = parseInt(s.getAttribute('data-page'), 10);
                            s.innerHTML = '[Failed page '+(p+1)+']';
                        }
                    };
                    function load(s) {
                        var p = parseInt(s.getAttribute('data-page'), 10);
                        if (loaded[p]) return;
                        loaded[p] = true;
                        var cb = 'cb-' + p + '-' + (++cbSeq);
                        pending[cb] = s;
                        try {
                            window.readerStream.requestPageAsync(p, cb);
                        } catch (e) {
                            delete pending[cb];
                            s.innerHTML = '[Failed page '+(p+1)+']';
                        }
                    }
                    function onVisible() {
                        var slots = document.querySelectorAll('.page-slot');
                        var mid = window.innerHeight / 2;
                        var best = null, bestDist = 1e9;
                        slots.forEach(function(s){
                            var r = s.getBoundingClientRect();
                            var center = r.top + r.height / 2;
                            var d = Math.abs(center - mid);
                            if (d < bestDist) { bestDist = d; best = s; }
                        });
                        if (best) {
                            var p = parseInt(best.getAttribute('data-page'), 10);
                            if (window.readerStream && window.readerStream.onPageChanged) {
                                window.readerStream.onPageChanged(p);
                            }
                        }
                    }
                    document.addEventListener('DOMContentLoaded', function() {
                        var obs = new IntersectionObserver(function(entries, o) {
                            entries.forEach(function(e) {
                                if (e.isIntersecting) {
                                    load(e.target);
                                }
                            });
                        }, { rootMargin: '400px' });
                        document.querySelectorAll('.page-slot').forEach(function(s){ obs.observe(s); });
                        var t = null;
                        function schedule() {
                            if (t) clearTimeout(t);
                            t = setTimeout(onVisible, 120);
                        }
                        window.addEventListener('scroll', schedule, { passive: true });
                        schedule();
                    });
                })();
                </script>
            """)
            sb.append("</body></html>")

            webView.addJavascriptInterface(object {
                @android.webkit.JavascriptInterface
                fun requestPageAsync(pageIndex: Int, callbackId: String) {
                    if (isDestroyed.get()) return
                    val renderer = pdfRenderer
                    if (renderer == null) {
                        try {
                            webView.post {
                                val js = "window.__onPageReady && window.__onPageReady(" +
                                    JSONObject.quote(callbackId) + ", null);"
                                try { webView.evaluateJavascript(js, null) } catch (_: Throwable) {}
                            }
                        } catch (_: Throwable) {}
                        return
                    }
                    val scale = if (format == "pdf" &&
                        ReaderPrefs.cropWhiteSpace(this@BooksReaderActivity)) {
                        ReaderPrefs.fixedScale(this@BooksReaderActivity)
                    } else {
                        2.0f
                    }
                    val dm = resources.displayMetrics
                    val vw = dm.widthPixels
                    val vh = dm.heightPixels
                    val manualCrop = ReaderPrefs.cropWhiteSpace(this@BooksReaderActivity) &&
                        ReaderPrefs.cropMode(this@BooksReaderActivity) == "manual"
                    if (!manualCrop) {
                        renderer.renderPageAsync(pageIndex, callbackId, scale, vw, vh)
                        return
                    }
                    val cropV = ReaderPrefs.cropVertical(this@BooksReaderActivity)
                    val cropH = ReaderPrefs.cropHorizontal(this@BooksReaderActivity)
                    thread(name = "StreamCrop", start = true) {
                        if (isDestroyed.get()) return@thread
                        val b64 = try {
                            renderer.renderPage(pageIndex, scale, vw, vh)
                        } catch (_: Throwable) {
                            null
                        }
                        val out = if (b64 != null) {
                            cropBase64Jpeg(b64, cropV, cropH) ?: b64
                        } else {
                            null
                        }
                        if (isDestroyed.get()) return@thread
                        try {
                            webView.post {
                                if (isDestroyed.get()) return@post
                                val js = "window.__onPageReady && window.__onPageReady(" +
                                    JSONObject.quote(callbackId) + ", " +
                                    (if (out != null) JSONObject.quote(out) else "null") + ");"
                                try { webView.evaluateJavascript(js, null) } catch (_: Throwable) {}
                            }
                        } catch (_: Throwable) {}
                    }
                }

                @android.webkit.JavascriptInterface
                fun onPageChanged(pageIndex: Int) {
                    runOnUiThreadSafely {
                        if (isDestroyed.get()) return@runOnUiThreadSafely
                        if (pageIndex in 0 until totalPages) {
                            currentPage = pageIndex
                            updatePageInfo()
                        }
                    }
                }

                @android.webkit.JavascriptInterface
                fun showDictionary(word: String) {
                    runOnUiThreadSafely {
                        DictionaryPopup(this@BooksReaderActivity, dictionaryEngine).show(word)
                    }
                }

                @android.webkit.JavascriptInterface
                fun showContextMenu(word: String, x: Int, y: Int) {
                    runOnUiThreadSafely {
                        // Custom context menu logic: copy, paste, dictionary, web
                        // No native Android dialogs
                        Toast.makeText(this@BooksReaderActivity, "Context Menu for: $word", Toast.LENGTH_SHORT).show()
                    }
                }
            }, "readerStream")

            webView.loadDataWithBaseURL(null, sb.toString(), "text/html", "UTF-8", null)

            chapterReady = true
            currentPageLinks = emptyList()
            updatePageInfo()
        } catch (e: Exception) {
            fail("Failed to open stream", e)
        }
    }

    private fun renderPage(page: Int) {
        if (isDestroyed.get()) return
        try {
            streamMode = false
            try { pdfRenderer?.setStreamWebView(null) } catch (_: Throwable) {}

            val renderer = pdfRenderer ?: return
            val scale = if (ReaderPrefs.cropWhiteSpace(this)) {
                ReaderPrefs.fixedScale(this)
            } else {
                2.0f
            }
            webView.setBackgroundColor(0xFFFFFFFF.toInt())
            val dm = resources.displayMetrics
            val viewportW = webView.width.takeIf { it > 0 } ?: dm.widthPixels
            val viewportH = webView.height.takeIf { it > 0 } ?: dm.heightPixels
            val b64 = renderer.renderPage(page, scale, viewportW, viewportH) ?: return

            val rawLinksJson = renderer.getLinks(page)
            currentPageLinks = parsePageLinks(rawLinksJson)
            currentPageViewportW = viewportW
            currentPageViewportH = viewportH

            val manualCrop = ReaderPrefs.cropWhiteSpace(this) &&
                ReaderPrefs.cropMode(this) == "manual"
            if (manualCrop && currentPageLinks.isNotEmpty()) {
                Log.w(TAG, "manual crop: link coordinates unadjusted")
            }
            val zoom = ReaderPrefs.fixedZoom(this)
            if (zoom > 1.01f && currentPageLinks.isNotEmpty()) {
                Log.w(TAG, "fixedZoom: link coordinates unadjusted")
            }

            val invert = ReaderPrefs.effectiveInvertFixed(this)

            if (manualCrop) {
                val cropV = ReaderPrefs.cropVertical(this)
                val cropH = ReaderPrefs.cropHorizontal(this)
                thread(name = "FixedCrop", start = true) {
                    if (isDestroyed.get()) return@thread
                    val cropped = cropBase64Jpeg(b64, cropV, cropH) ?: b64
                    if (isDestroyed.get()) return@thread
                    mainHandler.post {
                        if (isDestroyed.get()) return@post
                        showFixedPage(page, cropped, rawLinksJson, invert, zoom)
                    }
                }
            } else {
                showFixedPage(page, b64, rawLinksJson, invert, zoom)
            }
        } catch (e: Exception) {
            fail("Render error", e)
        }
    }

    private fun showFixedPage(
        page: Int,
        b64: String,
        linksJson: String,
        invert: Boolean,
        zoom: Float
    ) {
        if (isDestroyed.get()) return
        val linksHtml = buildLinksOverlay(linksJson)
        val extraCss = StringBuilder()
        if (invert) {
            extraCss.append("img{filter:invert(1) hue-rotate(180deg);}")
        }
        if (zoom > 1.01f) {
            val z = String.format(Locale.US, "%.3f", zoom)
            extraCss.append("img{transform:scale(").append(z)
                .append(");transform-origin:center center;object-fit:contain;}")
        }
        val html = """
            <!DOCTYPE html><html><head>
            <meta name="viewport" content="width=device-width,initial-scale=1.0,maximum-scale=1.0,user-scalable=no">
            <style>
            html,body{margin:0;padding:0;width:100vw;height:100vh;background:#FFFFFF;overflow:hidden;display:flex;align-items:center;justify-content:center;}
            .page-container{position:relative;width:100vw;height:100vh;display:flex;align-items:center;justify-content:center;background:#FFFFFF;}
            img{max-width:100vw;max-height:100vh;width:100%;height:100%;object-fit:contain;}
            $extraCss
            .link-box{position:absolute;pointer-events:auto;background:rgba(0,0,255,0.08);border:1px solid rgba(0,0,255,0.2);}
            </style></head><body>
            <div class="page-container">
                <img src="data:image/jpeg;base64,$b64"/>
                $linksHtml
            </div></body></html>
        """.trimIndent()
        webView.loadDataWithBaseURL(null, html, "text/html", "UTF-8", null)
        currentPage = page

        chapterReady = true
        updatePageInfo()
    }

    private fun cropBase64Jpeg(b64: String, cropVerticalPct: Int, cropHorizontalPct: Int): String? {
        if (isDestroyed.get()) return null
        var src: Bitmap? = null
        var cropped: Bitmap? = null
        try {
            val raw = Base64.decode(b64, Base64.NO_WRAP)
            if (raw.isEmpty()) return null
            src = BitmapFactory.decodeByteArray(raw, 0, raw.size) ?: return null
            if (isDestroyed.get()) return null
            val rect = manualCropRect(src.width, src.height, cropVerticalPct, cropHorizontalPct)
                ?: return null
            cropped = Bitmap.createBitmap(src, rect.left, rect.top, rect.width(), rect.height())
            if (isDestroyed.get()) return null
            val bos = ByteArrayOutputStream()
            cropped.compress(Bitmap.CompressFormat.JPEG, 88, bos)
            return Base64.encodeToString(bos.toByteArray(), Base64.NO_WRAP)
        } catch (t: Throwable) {
            Log.w(TAG, "manual crop failed", t)
            return null
        } finally {
            try { cropped?.recycle() } catch (_: Throwable) {}
            try { src?.recycle() } catch (_: Throwable) {}
        }
    }

    private fun manualCropRect(
        w: Int,
        h: Int,
        cropVerticalPct: Int,
        cropHorizontalPct: Int
    ): Rect? {
        if (w <= 0 || h <= 0) return null
        var left = (w.toLong() * cropHorizontalPct / 100L).toInt()
        var top = (h.toLong() * cropVerticalPct / 100L).toInt()
        while (w - left * 2 < 16 && left > 0) left--
        while (h - top * 2 < 16 && top > 0) top--
        if (left <= 0 && top <= 0) return null
        return Rect(left, top, w - left, h - top)
    }

    private fun parsePageLinks(linksJson: String): List<PageLink> {
        if (linksJson.isEmpty() || linksJson == "[]") return emptyList()
        return try {
            val arr = JSONArray(linksJson)
            val out = ArrayList<PageLink>(arr.length())
            for (i in 0 until arr.length()) {
                val l = arr.getJSONObject(i)
                val uri = l.optString("uri", "")
                val page = l.optInt("page", -1)
                val b = l.optJSONObject("bounds") ?: continue
                val x = b.optDouble("x", 0.0).toFloat()
                val y = b.optDouble("y", 0.0).toFloat()
                val w = b.optDouble("w", 0.0).toFloat()
                val h = b.optDouble("h", 0.0).toFloat()
                if (w <= 0f || h <= 0f) continue
                val target = if (page >= 0) "page://$page" else uri
                if (target.isEmpty()) continue
                out.add(PageLink(x, y, w, h, target))
            }
            out
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun buildLinksOverlay(linksJsonStr: String): String {
        val sb = StringBuilder()
        try {
            val arr = JSONArray(linksJsonStr)
            for (i in 0 until arr.length()) {
                val l = arr.getJSONObject(i)
                val uri = l.optString("uri", "")
                val page = l.optInt("page", -1)
                val b = l.optJSONObject("bounds") ?: continue
                val x = b.optDouble("x", 0.0)
                val y = b.optDouble("y", 0.0)
                val w = b.optDouble("w", 0.0)
                val h = b.optDouble("h", 0.0)
                val href = if (page >= 0) "page://$page" else uri
                if (href.isNotEmpty()) {
                    sb.append(
                        "<a href=\"$href\" class=\"link-box\" " +
                        "style=\"left:${x}px;top:${y}px;width:${w}px;height:${h}px;\"></a>"
                    )
                }
            }
        } catch (_: Exception) {}
        return sb.toString()
    }

    private fun scheduleSubPageScroll(target: Int) {
        pendingSubPage = target
        mainHandler.removeCallbacks(scrollEvalRunnable)
        mainHandler.post(scrollEvalRunnable)
        updatePageInfo()
        scheduleBookmarkSave()
    }

    private fun flushSubPageScroll() {
        if (isDestroyed.get()) return
        if (subPageScrollInFlight) {
            mainHandler.postDelayed(scrollEvalRunnable, 16L)
            return
        }
        val target = pendingSubPage
        if (target < 0) return
        pendingSubPage = -1
        subPageScrollInFlight = true
        webView.evaluateJavascript(
            "window.kkGoToPage && window.kkGoToPage($target);"
        ) {
            subPageScrollInFlight = false
            if (pendingSubPage >= 0) {
                mainHandler.post(scrollEvalRunnable)
            }
        }
    }

    private fun scheduleBookmarkSave() {
        if (isDestroyed.get()) return
        if (!isReflowable && !comicModeActive) return
        if (phase != Phase.READING || !chapterReady) return
        synchronized(bookmarkLock) {
            if (bookmarkSaveScheduled) return
            bookmarkSaveScheduled = true
        }
        mainHandler.postDelayed({
            bookmarkSaveScheduled = false
            saveCurrentBookmark(force = false)
        }, BOOKMARK_DEBOUNCE_MS)
    }

    private fun showUnsupportedFormat() {
        loaderOverlay.visibility = View.VISIBLE
        loaderProgress.visibility = View.GONE
        loaderStatus.text =
            "DjVu is not supported yet\n\n" +
                "This build has no DjVu renderer. Use a dedicated DjVu reader to open this file."
        loaderOverlay.isClickable = true
        loaderOverlay.setOnClickListener { finish() }
        readerTitle.text = bookTitle
        readerAuthor.text = ""
    }

    private fun saveCurrentBookmark(force: Boolean) {
        if (isDestroyed.get()) return
        if (comicModeActive) {
            if (phase != Phase.READING || !chapterReady) return
            val comicDb = dbManager ?: return
            val position = "$currentPage:0"
            if (!force && position == lastBookmarkPosition) return
            lastBookmarkPosition = position
            val fp = filePath
            val title = bookTitle
            val pg = currentPage
            thread(name = "BookmarkSave", start = true) {
                if (isDestroyed.get()) return@thread
                try {
                    val cv = JSONObject()
                    cv.put("app", "books")
                    cv.put("filePath", fp)
                    cv.put("title", title)
                    cv.put("chapter", pg.toString())
                    cv.put("paragraph", 0)
                    cv.put("position", position)
                    comicDb.insert("bookmarks", cv.toString())
                } catch (_: Exception) {}
            }
            return
        }
        if (!isReflowable) return
        if (phase != Phase.READING || !chapterReady) return
        val db = dbManager ?: return

        val offset = currentOffset
        val position = if (offset >= 0) {
            "$currentPage:$currentSubPage:$offset"
        } else {
            "$currentPage:$currentSubPage"
        }
        if (!force && position == lastBookmarkPosition) return
        lastBookmarkPosition = position

        val fp = filePath
        val title = bookTitle
        val chapter = currentPage
        val paragraph = currentSubPage

        thread(name = "BookmarkSave", start = true) {
            if (isDestroyed.get()) return@thread
            try {
                val cv = JSONObject()
                cv.put("app", "books")
                cv.put("filePath", fp)
                cv.put("title", title)
                cv.put("chapter", chapter.toString())
                cv.put("paragraph", paragraph)
                cv.put("position", position)
                db.insert("bookmarks", cv.toString())
            } catch (_: Exception) {}
        }
    }

    private fun fail(msg: String, e: Exception?) {
        Log.w(TAG, "fail: $msg", e)
        loaderOverlay.visibility = View.GONE
        Toast.makeText(this, "$msg: ${e?.message ?: ""}", Toast.LENGTH_SHORT).show()
        finish()
    }

    private fun updatePageInfo() {
        if (isDestroyed.get()) return

        if (comicModeActive) {
            readerTitle.text = bookTitle
            pageCurrent.text = (currentPage + 1).toString()
            pageTotal.text = "/ $totalPages"
            readerPageInfo.text = "Page ${currentPage + 1} of $totalPages"
            readerPageInfo.textSize = ReaderPrefs.chapterReadoutSize(this)
            if (totalPages > 1) {
                pageSlider.max = totalPages - 1
                pageSlider.progress = currentPage
            } else {
                pageSlider.max = 0
                pageSlider.progress = 0
            }
            return
        }

        if (isReflowable) {
            val book = reflowableBook
            if (book != null && chapterPageCounts.isNotEmpty()) {
                val chIdx = currentPage.coerceIn(0, chapterPageCounts.size - 1)
                val chTitle = book.chapters.getOrNull(chIdx)?.title ?: ""
                val chPageCount = chapterPageCounts[chIdx].coerceAtLeast(1)
                val chSubPage = currentSubPage.coerceIn(0, chPageCount - 1)

                readerTitle.text = bookTitle.ifEmpty { book.title }
                readerPageInfo.text =
                    "Chapter ${chIdx + 1}: $chTitle (Page ${chSubPage + 1} of $chPageCount)"

                val globalPage = globalPageFor(chIdx, chSubPage) + 1
                pageCurrent.text = globalPage.toString()
                pageTotal.text = "/ $globalTotalPages"

                if (globalTotalPages > 1) {
                    pageSlider.max = globalTotalPages - 1
                    pageSlider.progress = globalPage - 1
                } else {
                    pageSlider.max = 0
                    pageSlider.progress = 0
                }
            }
        } else {
            readerTitle.text = bookTitle
            pageCurrent.text = (currentPage + 1).toString()
            pageTotal.text = "/ $totalPages"
            readerPageInfo.text = "Page ${currentPage + 1} of $totalPages"
            if (totalPages > 1) {
                pageSlider.max = totalPages - 1
                pageSlider.progress = currentPage
            }
        }
        readerPageInfo.textSize = ReaderPrefs.chapterReadoutSize(this)
    }

    private inline fun runOnUiThreadSafely(crossinline block: () -> Unit) {
        val r = Runnable {
            if (isDestroyed.get()) return@Runnable
            try { block() } catch (e: Exception) { Log.w(TAG, "UI task failed", e) }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            r.run()
        } else {
            try { runOnUiThread(r) } catch (e: Exception) { Log.w(TAG, "runOnUiThread failed", e) }
        }
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        setIntent(intent)
        resolveIntentPath(intent)
        routeContent()
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (isDestroyed.get()) return
        if (requestCode == TOC_REQUEST_CODE && resultCode == RESULT_OK) {
            if (isReflowable) {
                val chIdx = data?.getIntExtra("chapter", -1) ?: -1
                val pageInCh = data?.getIntExtra("pageInChapter", 0) ?: 0
                val fragment = data?.getStringExtra("fragment") ?: ""
                if (chIdx >= 0) goToReflowablePage(chIdx, pageInCh, fragment)
            } else {
                data?.getIntExtra("page", currentPage)?.let { goToPage(it) }
            }
        }
    }
}
