package com.example.ui.reader.viewers

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import android.view.GestureDetector
import android.view.MotionEvent
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BookmarkAdd
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ContentCut
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.FastForward
import androidx.compose.material.icons.filled.FastRewind
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.webkit.WebViewAssetLoader
import com.example.engine.reflowable.ContrastAndTexture
import com.example.model.AudioSettings
import com.example.model.AudioSkipUnit
import com.example.model.BookFormat
import com.example.model.ComicColorMode
import com.example.model.ComicLayoutMode
import com.example.model.ComicSettings
import com.example.model.DjvuSettings
import com.example.model.PageDirection
import com.example.model.PageTurnAnimation
import com.example.model.PdfSettings
import com.example.model.RflBackgroundType
import com.example.model.RflDisplayMode
import com.example.model.RflSettings
import com.example.model.SecuritySettings
import com.example.model.SvgSettings
import com.example.model.XpsSettings
import com.example.services.audio.AudioPlayerController
import com.example.services.sync.BrowserBridge
import com.example.ui.components.CoverImage
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * Conditional Cut/Paste helper class: only reveals Cut/Paste actions when an editable
 * text input is actually focused and available.
 */
object ConditionalCutPaste {
    fun shouldShowCutPaste(hasEditableInputFocus: Boolean): Boolean = hasEditableInputFocus
}

@Composable
fun CustomSelectionMenuBar(
    selectedText: String,
    hasEditableInputFocus: Boolean = false,
    onCopy: (String) -> Unit,
    onHighlight: (String) -> Unit,
    onDictionaryLookup: (String) -> Unit,
    onCut: () -> Unit = {},
    onPaste: () -> Unit = {},
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier.testTag("custom_selection_menu"),
        shape = RoundedCornerShape(16.dp),
        tonalElevation = 8.dp,
        shadowElevation = 8.dp,
        color = MaterialTheme.colorScheme.surface
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            IconButton(onClick = { onCopy(selectedText); onDismiss() }) {
                Icon(Icons.Default.ContentCopy, contentDescription = "Copy")
            }
            IconButton(onClick = { onHighlight(selectedText); onDismiss() }) {
                Icon(Icons.Default.BookmarkAdd, contentDescription = "Highlight & Note")
            }
            IconButton(
                onClick = { onDictionaryLookup(selectedText); onDismiss() },
                modifier = Modifier.testTag("selection_dict_button")
            ) {
                Icon(Icons.Default.Translate, contentDescription = "Dictionary")
            }
            if (ConditionalCutPaste.shouldShowCutPaste(hasEditableInputFocus)) {
                IconButton(onClick = { onCut(); onDismiss() }) {
                    Icon(Icons.Default.ContentCut, contentDescription = "Cut")
                }
                IconButton(onClick = { onPaste(); onDismiss() }) {
                    Icon(Icons.Default.ContentPaste, contentDescription = "Paste")
                }
            }
        }
    }
}

@Composable
fun ComicViewerSurface(
    host: ComicViewerHost,
    comicSettings: ComicSettings,
    rflBgThemeHex: Long,
    tapToTurnPages: Boolean,
    swipeToTurnPages: Boolean,
    onTapLeft: () -> Unit,
    onTapCenter: () -> Unit,
    onTapRight: () -> Unit
) {
    val locator by host.locatorFlow.collectAsState()
    val totalPages = host.reader?.pageCount ?: 1
    var scale by remember(comicSettings.zoomLock) { mutableFloatStateOf(1f) }
    var offset by remember(comicSettings.zoomLock) { mutableStateOf(Offset.Zero) }

    val colorFilter: ColorFilter? = remember(comicSettings.colorMode, rflBgThemeHex) {
        when (comicSettings.colorMode) {
            ComicColorMode.COLOR -> null
            ComicColorMode.BLACK_AND_WHITE -> ColorFilter.colorMatrix(
                androidx.compose.ui.graphics.ColorMatrix().apply { setToSaturation(0f) }
            )
            // Flushed with 80% transparency tint of reflowable BG theme or texture/image primary color
            ComicColorMode.THEMED_80 -> {
                val base = Color(rflBgThemeHex)
                ColorFilter.tint(base.copy(alpha = 0.80f), BlendMode.Multiply)
            }
        }
    }

    val transformState = rememberTransformableState { zoomChange, panChange, _ ->
        if (!comicSettings.zoomLock) {
            scale = (scale * zoomChange).coerceIn(1f, 4f)
            offset = if (scale > 1.05f) offset + panChange else Offset.Zero
        }
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .pointerInput(tapToTurnPages, comicSettings.zoomLock, comicSettings.direction) {
                detectTapGestures { tap ->
                    val xRatio = tap.x / size.width
                    when {
                        tapToTurnPages && xRatio < 0.28f -> onTapLeft()
                        tapToTurnPages && xRatio > 0.72f -> onTapRight()
                        else -> onTapCenter()
                    }
                }
            }
            .pointerInput(swipeToTurnPages, comicSettings.direction, comicSettings.layoutMode, comicSettings.zoomLock, scale) {
                if (swipeToTurnPages && comicSettings.layoutMode != ComicLayoutMode.SCROLL && scale <= 1.05f) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        var totalDx = 0f
                        var totalDy = 0f
                        var lastPos = down.position
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!change.pressed) break
                            val delta = change.position - lastPos
                            totalDx += delta.x
                            totalDy += delta.y
                            lastPos = change.position
                        }
                        val threshold = 70f
                        if (comicSettings.direction == PageDirection.HORIZONTAL) {
                            if (abs(totalDx) > abs(totalDy) && abs(totalDx) > threshold) {
                                if (totalDx < 0f) onTapRight() else onTapLeft()
                            }
                        } else {
                            if (abs(totalDy) > abs(totalDx) && abs(totalDy) > threshold) {
                                if (totalDy < 0f) onTapRight() else onTapLeft()
                            }
                        }
                    }
                }
            }
            .then(
                if (!comicSettings.zoomLock) Modifier.transformable(transformState) else Modifier
            )
    ) {
        val targetW = constraints.maxWidth.coerceAtLeast(720)
        val targetH = constraints.maxHeight.coerceAtLeast(1080)

        if (comicSettings.layoutMode == ComicLayoutMode.SCROLL) {
            if (comicSettings.direction == PageDirection.VERTICAL) {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.spacedBy(0.dp) // Zero gap everywhere
                ) {
                    items(totalPages) { idx ->
                        ComicBitmapPage(host, idx, targetW, targetH, colorFilter, Modifier.fillMaxWidth())
                    }
                }
            } else {
                LazyRow(
                    modifier = Modifier.fillMaxSize(),
                    horizontalArrangement = Arrangement.spacedBy(0.dp) // Zero gap everywhere
                ) {
                    items(totalPages) { idx ->
                        ComicBitmapPage(host, idx, targetW, targetH, colorFilter, Modifier.fillParentMaxHeight())
                    }
                }
            }
        } else {
            val idx = locator.pageIndex
            var leftBmp by remember(idx) { mutableStateOf<Bitmap?>(null) }
            var rightBmp by remember(idx, comicSettings.layoutMode) { mutableStateOf<Bitmap?>(null) }

            LaunchedEffect(idx, comicSettings.layoutMode, comicSettings.skipCoverInTwoPage) {
                leftBmp = host.loadPage(idx, targetW, targetH)
                val showTwo = comicSettings.layoutMode == ComicLayoutMode.TWO_PAGE &&
                    !(comicSettings.skipCoverInTwoPage && idx == 0) &&
                    leftBmp?.let { host.reader?.isSpreadAspectRatio(it) == false } == true &&
                    idx + 1 < totalPages
                rightBmp = if (showTwo) host.loadPage(idx + 1, targetW / 2, targetH) else null
            }

            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer(
                        scaleX = scale,
                        scaleY = scale,
                        translationX = offset.x,
                        translationY = offset.y
                    ),
                horizontalArrangement = Arrangement.spacedBy(0.dp), // Zero gap spreads
                verticalAlignment = Alignment.CenterVertically
            ) {
                val bmp1 = leftBmp
                if (bmp1 == null) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator()
                    }
                } else {
                    Image(
                        bitmap = bmp1.asImageBitmap(),
                        contentDescription = "Comic page ${idx + 1}",
                        contentScale = ContentScale.Fit,
                        colorFilter = colorFilter,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                    )
                    rightBmp?.let { bmp2 ->
                        Image(
                            bitmap = bmp2.asImageBitmap(),
                            contentDescription = "Comic page ${idx + 2}",
                            contentScale = ContentScale.Fit,
                            colorFilter = colorFilter,
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ComicBitmapPage(
    host: ComicViewerHost,
    index: Int,
    targetW: Int,
    targetH: Int,
    colorFilter: ColorFilter?,
    modifier: Modifier = Modifier
) {
    var bmp by remember(index) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(index) {
        bmp = host.loadPage(index, targetW, targetH)
    }
    val current = bmp
    if (current != null && !current.isRecycled) {
        Image(
            bitmap = current.asImageBitmap(),
            contentDescription = "Comic page ${index + 1}",
            contentScale = ContentScale.FillWidth,
            colorFilter = colorFilter,
            modifier = modifier
        )
    } else {
        Box(modifier = modifier.height(360.dp), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(modifier = Modifier.size(28.dp))
        }
    }
}

@SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
@Composable
fun ReflowableViewerSurface(
    host: ReflowableViewerHost,
    rflSettings: RflSettings,
    securitySettings: SecuritySettings,
    tapToTurnPages: Boolean,
    swipeToTurnPages: Boolean,
    onTapLeft: () -> Unit,
    onTapCenter: () -> Unit,
    onTapRight: () -> Unit,
    onSelectionChanged: (String) -> Unit,
    onExternalLink: (String) -> Unit
) {
    val html by host.currentHtml.collectAsState()
    val meta by host.metadataFlow.collectAsState()
    val settingsTick by host.settingsTick.collectAsState()
    val turnEpoch by host.turnEpoch.collectAsState()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    val primaryBg = rflSettings.primaryBgColorHex()
    val textureBmp = remember(rflSettings.backgroundType, primaryBg) {
        if (rflSettings.backgroundType == RflBackgroundType.SOLID) null
        else ContrastAndTexture.generateProceduralTexture(rflSettings.backgroundType, primaryBg)
    }

    val assetLoader = remember(host) {
        WebViewAssetLoader.Builder()
            .addPathHandler("/book/", host.engine?.createAssetPathHandler() ?: WebViewAssetLoader.PathHandler { null })
            .build()
    }

    // Re-inject styled HTML whenever RFL settings or JS permission change
    val locator by host.locatorFlow.collectAsState()
    LaunchedEffect(settingsTick, securitySettings.allowBookJs) {
        host.loadChapter(locator.chapterIndex, locator.scrollOffsetRatio)
    }

    // Smooth single-WebView page turn animation state
    val effectiveAnim = rflSettings.pageTurnAnimation.effective()
    val animProgress = remember { Animatable(1f) }
    LaunchedEffect(turnEpoch, locator.chapterIndex) {
        if (turnEpoch > 0 && effectiveAnim != PageTurnAnimation.NONE) {
            animProgress.snapTo(0f)
            animProgress.animateTo(1f, animationSpec = tween(durationMillis = 230))
        } else {
            animProgress.snapTo(1f)
        }
    }

    // Keep fresh lambdas for WebView touch gesture listener
    var isSelectionModeActive by remember { mutableStateOf(false) }
    val latestTapTurn = androidx.compose.runtime.rememberUpdatedState(tapToTurnPages)
    val latestSwipeTurn = androidx.compose.runtime.rememberUpdatedState(swipeToTurnPages)
    val latestDirection = androidx.compose.runtime.rememberUpdatedState(rflSettings.direction)
    val latestDisplayMode = androidx.compose.runtime.rememberUpdatedState(rflSettings.displayMode)
    val latestOnLeft = androidx.compose.runtime.rememberUpdatedState(onTapLeft)
    val latestOnCenter = androidx.compose.runtime.rememberUpdatedState(onTapCenter)
    val latestOnRight = androidx.compose.runtime.rememberUpdatedState(onTapRight)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(primaryBg)),
        contentAlignment = Alignment.Center
    ) {
        // Second view behind transparent WebView: solid color or procedural texture
        if (textureBmp != null) {
            Image(
                bitmap = textureBmp.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        }

        val frameModifier = if (meta.isFixedLayoutRfxl) {
            Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f) // RFXL emulated 16:9 screen
        } else {
            Modifier.fillMaxSize()
        }

        val turnDir = host.lastTurnDirection.let { if (it == 0) 1 else it }
        val p = animProgress.value
        val animatedModifier = frameModifier.graphicsLayer {
            when (effectiveAnim) {
                PageTurnAnimation.NONE -> Unit
                PageTurnAnimation.FADE -> {
                    alpha = 0.25f + 0.75f * p
                }
                PageTurnAnimation.SLIDE -> {
                    if (rflSettings.direction == PageDirection.HORIZONTAL) {
                        translationX = turnDir * (1f - p) * size.width * 0.35f
                    } else {
                        translationY = turnDir * (1f - p) * size.height * 0.25f
                    }
                    alpha = 0.55f + 0.45f * p
                }
                PageTurnAnimation.CURL -> {
                    cameraDistance = 16f * density
                    rotationY = -turnDir * (1f - p) * 26f
                    scaleX = 0.94f + 0.06f * p
                    alpha = 0.45f + 0.55f * p
                }
            }
        }

        Box(modifier = animatedModifier) {
            AndroidView(
                factory = { ctx ->
                    KrazyWebView(ctx).apply {
                        setBackgroundColor(AndroidColor.TRANSPARENT)
                        settings.javaScriptEnabled = true // Needed for KrazyBridge; book <script> tags are stripped when allowBookJs is false
                        settings.allowFileAccess = false
                        settings.allowContentAccess = false
                        settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                        settings.useWideViewPort = meta.isFixedLayoutRfxl
                        settings.loadWithOverviewMode = meta.isFixedLayoutRfxl
                        isLongClickable = true

                        val jsBridge = WebViewJsInterface(
                            onSelection = { txt ->
                                host.lastSelectedText = txt
                                onSelectionChanged(txt)
                            },
                            onLink = { href ->
                                if (href.startsWith("http://") || href.startsWith("https://")) {
                                    onExternalLink(href)
                                } else {
                                    val chIdx = host.engine?.resolveInternalLinkChapterIndex(href)
                                    if (chIdx != null) {
                                        scope.launch { host.loadChapter(chIdx) }
                                    }
                                }
                            }
                        )
                        addJavascriptInterface(jsBridge, WebViewJsInterface.BRIDGE_NAME)

                        onSelectionActionMode = { active ->
                            isSelectionModeActive = active
                            if (!active) {
                                host.lastSelectedText = ""
                                onSelectionChanged("")
                            }
                        }
                        onPollSelectionText = {
                            evaluateJavascript("(function(){ var s = window.getSelection(); return s ? s.toString() : ''; })()") { raw ->
                                val cleaned = raw?.trim()?.removeSurrounding("\"")?.replace("\\n", "\n")?.trim().orEmpty()
                                if (cleaned.isNotBlank()) {
                                    host.lastSelectedText = cleaned
                                    onSelectionChanged(cleaned)
                                }
                            }
                        }

                        val gestureDetector = GestureDetector(
                            ctx,
                            object : GestureDetector.SimpleOnGestureListener() {
                                override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                                    if (isSelectionModeActive) return false
                                    val hit = hitTestResult
                                    if (hit.type == WebView.HitTestResult.SRC_ANCHOR_TYPE ||
                                        hit.type == WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE
                                    ) {
                                        return false
                                    }
                                    val w = width.coerceAtLeast(1)
                                    val xRatio = e.x / w.toFloat()
                                    when {
                                        latestTapTurn.value && xRatio < 0.28f -> latestOnLeft.value.invoke()
                                        latestTapTurn.value && xRatio > 0.72f -> latestOnRight.value.invoke()
                                        else -> latestOnCenter.value.invoke()
                                    }
                                    return true
                                }

                                override fun onFling(
                                    e1: MotionEvent?,
                                    e2: MotionEvent,
                                    velocityX: Float,
                                    velocityY: Float
                                ): Boolean {
                                    if (!latestSwipeTurn.value || isSelectionModeActive || e1 == null) return false
                                    val dx = e2.x - e1.x
                                    val dy = e2.y - e1.y
                                    val distThreshold = 90f
                                    if (latestDirection.value == PageDirection.HORIZONTAL) {
                                        if (abs(dx) > abs(dy) && abs(dx) > distThreshold) {
                                            if (dx < 0f) latestOnRight.value.invoke() else latestOnLeft.value.invoke()
                                            return true
                                        }
                                    } else if (latestDisplayMode.value == RflDisplayMode.PAGE) {
                                        if (abs(dy) > abs(dx) && abs(dy) > distThreshold) {
                                            if (dy < 0f) latestOnRight.value.invoke() else latestOnLeft.value.invoke()
                                            return true
                                        }
                                    }
                                    return false
                                }
                            }
                        )

                        setOnTouchListener { _, event ->
                            gestureDetector.onTouchEvent(event)
                            // Always return false so WebView retains long-press selection handles, scroll, and link clicks!
                            false
                        }

                        webViewClient = object : WebViewClient() {
                            override fun shouldInterceptRequest(
                                view: WebView?,
                                request: WebResourceRequest?
                            ): WebResourceResponse? {
                                val u = request?.url ?: return null
                                return assetLoader.shouldInterceptRequest(u)
                            }

                            override fun shouldOverrideUrlLoading(
                                view: WebView?,
                                request: WebResourceRequest?
                            ): Boolean {
                                val url = request?.url?.toString() ?: return true
                                if (url.startsWith("http://") || url.startsWith("https://")) {
                                    if (!url.startsWith("https://appassets.androidplatform.net/")) {
                                        BrowserBridge.openExternalUrl(context, url)
                                    }
                                }
                                return true
                            }
                        }

                        host.webViewRef = this
                    }
                },
                update = { wv ->
                    wv.settings.javaScriptEnabled = true
                    if (html.isNotBlank() && wv.tag != html.hashCode()) {
                        wv.tag = html.hashCode()
                        wv.loadDataWithBaseURL(
                            "https://appassets.androidplatform.net/book/",
                            html,
                            "text/html",
                            "UTF-8",
                            null
                        )
                    }
                },
                modifier = Modifier.fillMaxSize()
            )
        }
    }
}

@Composable
fun FxlViewerSurface(
    host: FxlViewerHost,
    pdfSettings: PdfSettings,
    djvuSettings: DjvuSettings,
    xpsSettings: XpsSettings,
    svgSettings: SvgSettings,
    tapToTurnPages: Boolean,
    swipeToTurnPages: Boolean,
    onTapLeft: () -> Unit,
    onTapCenter: () -> Unit,
    onTapRight: () -> Unit
) {
    val locator by host.locatorFlow.collectAsState()
    val totalPages = host.engine?.pageCount ?: 1

    val direction = when (host.format) {
        BookFormat.PDF -> pdfSettings.direction
        BookFormat.DJVU -> djvuSettings.direction
        BookFormat.XPS -> xpsSettings.direction
        BookFormat.SVG -> svgSettings.direction
        else -> PageDirection.HORIZONTAL
    }
    val zoomLock = when (host.format) {
        BookFormat.PDF -> pdfSettings.zoomLock
        BookFormat.DJVU -> djvuSettings.zoomLock
        BookFormat.XPS -> xpsSettings.zoomLock
        BookFormat.SVG -> svgSettings.zoomLock
        else -> false
    }
    val highRes = when (host.format) {
        BookFormat.PDF -> pdfSettings.highResRendering
        BookFormat.XPS -> xpsSettings.highResRendering
        else -> false
    }
    val invertNight = when (host.format) {
        BookFormat.PDF -> pdfSettings.invertRasterInNightMode
        BookFormat.DJVU -> djvuSettings.invertRasterInNightMode
        BookFormat.XPS -> xpsSettings.invertRasterInNightMode
        BookFormat.SVG -> svgSettings.invertRasterInNightMode
        else -> false
    }
    val twoPage = host.isTwoPage()
    val skipCover = host.isSkipCover()

    var scale by remember(zoomLock) { mutableFloatStateOf(1f) }
    var offset by remember(zoomLock) { mutableStateOf(Offset.Zero) }
    val transformState = rememberTransformableState { zoomChange, panChange, _ ->
        if (!zoomLock) {
            scale = (scale * zoomChange).coerceIn(1f, 4f)
            offset = if (scale > 1.05f) offset + panChange else Offset.Zero
        }
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(if (invertNight) Color(0xFF0B0F17) else Color(0xFF1F2937))
            .pointerInput(tapToTurnPages, zoomLock) {
                detectTapGestures { tap ->
                    val xRatio = tap.x / size.width
                    when {
                        tapToTurnPages && xRatio < 0.25f -> onTapLeft()
                        tapToTurnPages && xRatio > 0.75f -> onTapRight()
                        else -> onTapCenter()
                    }
                }
            }
            .pointerInput(swipeToTurnPages, direction, zoomLock, scale) {
                if (swipeToTurnPages && scale <= 1.05f) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        var totalDx = 0f
                        var totalDy = 0f
                        var lastPos = down.position
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!change.pressed) break
                            val delta = change.position - lastPos
                            totalDx += delta.x
                            totalDy += delta.y
                            lastPos = change.position
                        }
                        val threshold = 70f
                        if (direction == PageDirection.HORIZONTAL) {
                            if (abs(totalDx) > abs(totalDy) && abs(totalDx) > threshold) {
                                if (totalDx < 0f) onTapRight() else onTapLeft()
                            }
                        } else {
                            if (abs(totalDy) > abs(totalDx) && abs(totalDy) > threshold) {
                                if (totalDy < 0f) onTapRight() else onTapLeft()
                            }
                        }
                    }
                }
            }
            .then(if (!zoomLock) Modifier.transformable(transformState) else Modifier)
    ) {
        val targetW = constraints.maxWidth.coerceAtLeast(720)
        val idx = locator.pageIndex
        var leftBmp by remember(idx, highRes, invertNight) { mutableStateOf<Bitmap?>(null) }
        var rightBmp by remember(idx, twoPage, highRes, invertNight) { mutableStateOf<Bitmap?>(null) }

        LaunchedEffect(idx, twoPage, skipCover, highRes, invertNight) {
            leftBmp = host.engine?.renderPage(idx, if (twoPage) targetW / 2 else targetW, highRes, invertNight)
            val showSecond = twoPage && !(skipCover && idx == 0) && idx + 1 < totalPages
            rightBmp = if (showSecond) {
                host.engine?.renderPage(idx + 1, targetW / 2, highRes, invertNight)
            } else null
        }

        Row(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer(
                    scaleX = scale,
                    scaleY = scale,
                    translationX = offset.x,
                    translationY = offset.y
                ),
            horizontalArrangement = Arrangement.spacedBy(0.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            val bmp1 = leftBmp
            if (bmp1 == null) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
            } else {
                Image(
                    bitmap = bmp1.asImageBitmap(),
                    contentDescription = "Page ${idx + 1}",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                )
                rightBmp?.let { bmp2 ->
                    Image(
                        bitmap = bmp2.asImageBitmap(),
                        contentDescription = "Page ${idx + 2}",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                    )
                }
            }
        }
    }
}

@Composable
fun AudioViewerSurface(
    host: AudioViewerHost,
    uriString: String,
    cacheKey: String,
    audioSettings: AudioSettings,
    onTapCenter: () -> Unit
) {
    val audioState by AudioPlayerController.state.collectAsState()
    val meta by host.metadataFlow.collectAsState()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .pointerInput(Unit) { detectTapGestures { onTapCenter() } }
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        CoverImage(
            uriString = uriString,
            format = BookFormat.AUDIO,
            cacheKey = cacheKey,
            contentDescription = meta.title,
            modifier = Modifier.width(200.dp)
        )
        Spacer(Modifier.height(20.dp))
        Text(audioState.title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        if (audioState.isStreaming) {
            Text(
                "Streaming via Media3 (Retry/Resume Enabled)",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary
            )
        }
        audioState.errorMessage?.let {
            Spacer(Modifier.height(6.dp))
            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }

        Spacer(Modifier.height(20.dp))
        val dur = audioState.durationMs.coerceAtLeast(1L).toFloat()
        Slider(
            value = (audioState.positionMs / dur).coerceIn(0f, 1f),
            onValueChange = { frac -> AudioPlayerController.seekTo((frac * dur).toLong()) },
            modifier = Modifier.fillMaxWidth()
        )
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(formatMs(audioState.positionMs), style = MaterialTheme.typography.labelMedium)
            Text(formatMs(audioState.durationMs), style = MaterialTheme.typography.labelMedium)
        }

        Spacer(Modifier.height(16.dp))
        Row(
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            FilledTonalButton(onClick = {
                AudioPlayerController.skip(audioSettings.skipUnit, forward = false, settings = audioSettings)
            }) {
                Icon(Icons.Default.FastRewind, contentDescription = "Revert ${audioSettings.skipUnit.name}")
            }
            Button(
                onClick = { AudioPlayerController.togglePlayPause() },
                modifier = Modifier.size(64.dp),
                shape = RoundedCornerShape(32.dp)
            ) {
                Icon(
                    if (audioState.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                    contentDescription = "Play or Pause"
                )
            }
            FilledTonalButton(onClick = {
                AudioPlayerController.skip(audioSettings.skipUnit, forward = true, settings = audioSettings)
            }) {
                Icon(Icons.Default.FastForward, contentDescription = "Skip ${audioSettings.skipUnit.name}")
            }
        }
        Spacer(Modifier.height(12.dp))
        Text(
            "Skip Unit: ${audioSettings.skipUnit.name} • Speed: ${String.format("%.2fx", audioState.speed)}",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

private fun formatMs(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val min = totalSec / 60
    val sec = totalSec % 60
    return "%02d:%02d".format(min, sec)
}
