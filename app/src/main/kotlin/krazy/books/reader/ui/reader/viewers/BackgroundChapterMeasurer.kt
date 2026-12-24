package krazy.books.reader.ui.reader.viewers

import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.annotation.Keep
import androidx.webkit.WebViewAssetLoader
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

@Keep
internal class BackgroundMeasureBridge(
    private val onMeasured: (Int, Int) -> Unit
) {
    @JavascriptInterface
    fun onMeasured(index: Int, columns: Int) {
        onMeasured(index, columns)
    }
}

internal class BackgroundChapterMeasurer(
    private val activity: Activity,
    private val assetLoader: WebViewAssetLoader,
    private val baseUrlForChapter: (Int) -> String,
    private val totalChapters: Int,
    private val viewportSizeProvider: () -> Pair<Int, Int>,
    private val perChapterTimeoutMs: Long = DEFAULT_TIMEOUT_MS,
    private val sequentialSlots: Int = DEFAULT_SEQUENTIAL_SLOTS,
    private val alreadyMeasured: (Int) -> Boolean,
    private val chapterLoader: suspend (Int) -> String,
    private val onChapterMeasured: (Int, Int) -> Unit,
    private val onComplete: () -> Unit
) {
    companion object {
        private const val TAG = "BackgroundMeasure"
        const val DEFAULT_SEQUENTIAL_SLOTS = 8
        const val DEFAULT_TIMEOUT_MS = 8000L
        private const val BRIDGE = "measureBridge"
        private const val VIRTUAL_DOMAIN = "https://appassets.androidplatform.net/book/"
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val loaderScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var webView: WebView? = null

    private val measured = ConcurrentHashMap.newKeySet<Int>()
    private val inFlight = ConcurrentHashMap.newKeySet<Int>()
    private val failed = ConcurrentHashMap.newKeySet<Int>()
    private val queue = ArrayDeque<Int>()

    @Volatile
    private var sequentialAnchor: Int = 0

    @Volatile
    private var currentIndex: Int = -1

    private var gen = 0
    private var pendingGen = -1
    private var timeoutRunnable: Runnable? = null

    @Volatile
    private var finished = false

    @Volatile
    private var cancelled = false

    @Volatile
    private var pausedUntil: Long = 0L
    private val resumeRunnable = Runnable { pump() }

    fun start(initialChapter: Int) {
        sequentialAnchor = initialChapter.coerceAtLeast(0)
        synchronized(this) { seedSequentialWindowLocked() }
        mainHandler.post { createAndStart() }
    }

    fun navigateExplicit(chapterIndex: Int) {
        if (finished || cancelled) return
        if (chapterIndex < 0 || chapterIndex >= totalChapters) return
        if (alreadyMeasured(chapterIndex) || measured.contains(chapterIndex)) return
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
                    synchronized(this) { queue.add(0, abandoned) }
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
        var added = 0
        var i = sequentialAnchor
        while (i < totalChapters && added < sequentialSlots) {
            if (i !in measured && i !in inFlight && i !in failed &&
                !alreadyMeasured(i) && !queue.contains(i)
            ) {
                queue.addLast(i)
                added++
            }
            i++
        }
    }

    @Suppress("DEPRECATION")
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

        val (w, h) = viewportSize().let { (width, height) ->
            val dm = activity.resources.displayMetrics
            val safeW = width.takeIf { it > 0 } ?: dm.widthPixels.coerceAtLeast(1)
            val safeH = height.takeIf { it > 0 } ?: dm.heightPixels.coerceAtLeast(1)
            safeW to safeH
        }

        val root = activity.findViewById<ViewGroup>(android.R.id.content)
        val lp = FrameLayout.LayoutParams(w, h).apply {
            leftMargin = 0
            topMargin = -h * 4
        }
        try {
            root.addView(wv, lp)
        } catch (t: Throwable) {
            Log.w(TAG, "addView failed", t)
            runCatching { wv.destroy() }
            finishAndCleanup()
            return
        }

        wv.addJavascriptInterface(
            BackgroundMeasureBridge { idx, cols ->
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
            },
            BRIDGE
        )

        wv.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(
                view: WebView?,
                request: WebResourceRequest?
            ): WebResourceResponse? {
                val url = request?.url ?: return null
                return try {
                    assetLoader.shouldInterceptRequest(url)
                } catch (_: Throwable) {
                    null
                }
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                if (finished || cancelled) return
                val target = view ?: return
                try {
                    target.evaluateJavascript(
                        "(function(){" +
                            "try{if(window.krazySettle){window.krazySettle(0);}}catch(e){}" +
                            "try{if(window.__kkRemeasure){window.__kkRemeasure();}}catch(e){}" +
                            "})();",
                        null
                    )
                } catch (_: Throwable) {}
            }
        }

        webView = wv
        pump()
    }

    private fun viewportSize(): Pair<Int, Int> {
        return try {
            viewportSizeProvider()
        } catch (_: Throwable) {
            val dm = activity.resources.displayMetrics
            dm.widthPixels to dm.heightPixels
        }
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

            val next: Int? = synchronized(this) {
                seedSequentialWindowLocked()
                while (queue.isNotEmpty() &&
                    (queue.first() in measured || queue.first() in failed ||
                        alreadyMeasured(queue.first()))
                ) {
                    queue.removeFirst()
                }
                queue.removeFirstOrNull()
            }
            if (next == null) {
                finishAndCleanup()
                return@post
            }

            if (next < 0 || next >= totalChapters) {
                measured.add(next)
                onChapterMeasured(next, 1)
                pump()
                return@post
            }

            gen++
            val myGen = gen
            pendingGen = myGen
            currentIndex = next
            inFlight.add(next)

            timeoutRunnable?.let { mainHandler.removeCallbacks(it) }
            val timeout = Runnable {
                if (pendingGen != myGen) return@Runnable
                Log.w(TAG, "chapter $next timed out")
                pendingGen = -1
                currentIndex = -1
                inFlight.remove(next)
                failed.add(next)
                pump()
            }
            timeoutRunnable = timeout
            mainHandler.postDelayed(timeout, perChapterTimeoutMs)

            loaderScope.launch {
                val html = try {
                    chapterLoader(next)
                } catch (t: Throwable) {
                    Log.w(TAG, "chapter loader failed for $next", t)
                    ""
                }
                mainHandler.post {
                    if (finished || cancelled || pendingGen != myGen || currentIndex != next) {
                        return@post
                    }
                    if (html.isEmpty()) {
                        timeoutRunnable?.let { mainHandler.removeCallbacks(it) }
                        timeoutRunnable = null
                        pendingGen = -1
                        currentIndex = -1
                        inFlight.remove(next)
                        measured.add(next)
                        onChapterMeasured(next, 1)
                        pump()
                        return@post
                    }
                    val base = try {
                        baseUrlForChapter(next).ifBlank { VIRTUAL_DOMAIN }
                    } catch (_: Throwable) {
                        VIRTUAL_DOMAIN
                    }
                    try {
                        webView?.loadDataWithBaseURL(
                            base,
                            wrapWithMeasureBeacon(html, next),
                            "text/html",
                            "UTF-8",
                            null
                        )
                    } catch (t: Throwable) {
                        Log.w(TAG, "load failed for chapter $next", t)
                        timeoutRunnable?.let { mainHandler.removeCallbacks(it) }
                        timeoutRunnable = null
                        pendingGen = -1
                        currentIndex = -1
                        inFlight.remove(next)
                        failed.add(next)
                        pump()
                    }
                }
            }
        }
    }

    private fun wrapWithMeasureBeacon(html: String, index: Int): String {
        val beacon = """
            <script>
            (function(){
                var __lastCaps = -1;
                var __idx = __CHAPTER_INDEX__;
                var __started = Date.now();
                var __imagesPending = 0;
                function __compute(){
                    var c = 0;
                    try {
                        if (typeof window.krazyMeasure === 'function') {
                            var r = window.krazyMeasure();
                            if (r && r > 0) c = r | 0;
                        }
                    } catch (e) {}
                    if (!(c > 0)) {
                        try { if (window.__krazyTotalPages > 0) c = window.__krazyTotalPages | 0; } catch (e) {}
                    }
                    if (!(c > 0)) {
                        try {
                            var de = document.documentElement;
                            var body = document.body;
                            if (window.__krazyHorizontalMode) {
                                var cs = getComputedStyle(body);
                                var gap = parseFloat(cs.columnGap) || 0;
                                var cw = parseFloat(cs.columnWidth) || 0;
                                var stride = window.__krazyStride > 0
                                    ? window.__krazyStride
                                    : (cw > 0 ? cw + gap : (window.innerWidth || 1));
                                if (!(stride > 0)) stride = window.innerWidth || 1;
                                var w = Math.max(
                                    body ? (body.scrollWidth || 0) : 0,
                                    de ? (de.scrollWidth || 0) : 0
                                );
                                c = Math.max(1, Math.round(w / stride));
                            } else {
                                var vh = Math.max(window.innerHeight || 1, 100);
                                var sh = Math.max(
                                    de ? (de.scrollHeight || 0) : 0,
                                    body ? (body.scrollHeight || 0) : 0
                                );
                                c = Math.max(1, Math.ceil(sh / vh));
                            }
                        } catch (e) { c = 1; }
                    }
                    return Math.max(1, c | 0);
                }
                function __report(force){
                    try {
                        if (!force && __imagesPending > 0) return;
                        if (!force && window.__krazyChapterReady !== true &&
                            (Date.now() - __started) < 2200) return;
                        if (document.fonts && document.fonts.status &&
                            document.fonts.status !== 'loaded' && !force) return;
                    } catch (e) {}
                    var c = __compute();
                    if (c <= 0) return;
                    if (c === __lastCaps) return;
                    __lastCaps = c;
                    try {
                        if (window.measureBridge) window.measureBridge.onMeasured(__idx, c);
                    } catch (e) {}
                }
                window.__kkRemeasure = function(){ __report(false); };
                window.__kkResettle = function(){ __report(false); };
                function __go(){
                    try { if (typeof window.krazySettle === 'function') window.krazySettle(0); } catch (e) {}
                    var imgs = document.querySelectorAll('img');
                    var pending = 0;
                    for (var i = 0; i < imgs.length; i++) {
                        (function(img){
                            if (img.complete) return;
                            pending++;
                            __imagesPending++;
                            function done(){
                                if (--pending <= 0) {
                                    __imagesPending = 0;
                                    setTimeout(function(){ __report(false); }, 120);
                                }
                            }
                            img.addEventListener('load', done);
                            img.addEventListener('error', done);
                        })(imgs[i]);
                    }
                    if (pending === 0) {
                        __imagesPending = 0;
                        setTimeout(function(){ __report(false); }, 80);
                        setTimeout(function(){ __report(false); }, 250);
                        setTimeout(function(){ __report(false); }, 650);
                    }
                }
                function __start(){
                    if (document.fonts && document.fonts.ready && document.fonts.ready.then) {
                        document.fonts.ready.then(function(){ setTimeout(__go, 40); });
                    } else if (document.readyState === 'complete') {
                        setTimeout(__go, 40);
                    } else {
                        window.addEventListener('load', function(){ setTimeout(__go, 40); });
                    }
                }
                __start();
                var attempts = 0;
                var timer = setInterval(function(){
                    attempts++;
                    __report(attempts >= 11);
                    if (attempts >= 32) clearInterval(timer);
                }, 250);
                setTimeout(function(){ __report(true); }, 2600);
            })();
            </script>
        """.trimIndent().replace("__CHAPTER_INDEX__", index.toString())

        val idx = html.lastIndexOf("</body>", ignoreCase = true)
        return if (idx >= 0) {
            html.substring(0, idx) + beacon + html.substring(idx)
        } else {
            html + beacon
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
        loaderScope.cancel()
        onComplete()
    }

    fun cancel() {
        cancelled = true
        mainHandler.post { finishAndCleanup() }
    }
}
