package krazy.books.reader.ui.reader.viewers

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.Canvas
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
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.graphics.asAndroidColorFilter
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.webkit.WebViewAssetLoader
import krazy.books.reader.engine.reflowable.ContrastAndTexture
import krazy.books.reader.model.AnimationSettings
import krazy.books.reader.model.AudioSettings
import krazy.books.reader.model.BookFormat
import krazy.books.reader.model.ComicColorMode
import krazy.books.reader.model.ComicLayoutMode
import krazy.books.reader.model.ComicSettings
import krazy.books.reader.model.DjvuSettings
import krazy.books.reader.model.PageDirection
import krazy.books.reader.model.PageTurnAnimation
import krazy.books.reader.model.PdfSettings
import krazy.books.reader.model.RflBackgroundType
import krazy.books.reader.model.RflDisplayMode
import krazy.books.reader.model.RflSettings
import krazy.books.reader.model.RflWallpaperMode
import krazy.books.reader.model.ReaderPageBackgroundSettings
import krazy.books.reader.model.ReaderThemeSettings
import krazy.books.reader.model.ToolbarAppearanceMode
import krazy.books.reader.model.SecuritySettings
import krazy.books.reader.model.SvgSettings
import krazy.books.reader.model.ToolbarSettings
import krazy.books.reader.model.XpsSettings
import krazy.books.reader.services.audio.AudioPlayerController
import krazy.books.reader.services.sync.BrowserBridge
import krazy.books.reader.ui.components.CoverImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import androidx.compose.foundation.layout.aspectRatio


object ConditionalCutPaste {
    fun shouldShowCutPaste(hasEditableInputFocus: Boolean): Boolean = hasEditableInputFocus
}

@Composable
fun CustomSelectionMenuBar(
    selectedText: String,
    hasEditableInputFocus: Boolean = false,
    onCopy: (String) -> Unit,
    onHighlight: (String, Long) -> Unit,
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
        Column(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                IconButton(onClick = { onCopy(selectedText); onDismiss() }) {
                    Icon(Icons.Default.ContentCopy, contentDescription = "Copy")
                }
                IconButton(onClick = { onHighlight(selectedText, DEFAULT_HIGHLIGHT_COLOR); onDismiss() }) {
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
            if (!hasEditableInputFocus) {
                Row(
                    modifier = Modifier.padding(start = 8.dp, end = 8.dp, bottom = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    HIGHLIGHT_PALETTE.forEach { (tag, color) ->
                        val swatch = Color(color)
                        Box(
                            modifier = Modifier
                                .size(22.dp)
                                .background(swatch, CircleShape)
                                .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.4f), CircleShape)
                                .clickable { onHighlight(selectedText, color); onDismiss() }
                                .testTag("selection_highlight_$tag")
                        )
                    }
                }
            }
        }
    }
}

private const val DEFAULT_HIGHLIGHT_COLOR: Long = 0xFFFFF59D

private val HIGHLIGHT_PALETTE = listOf(
    "yellow" to 0xFFFFF59D,
    "green" to 0xFFA5D6A7,
    "blue" to 0xFF90CAF9,
    "pink" to 0xFFF48FB1,
    "dim" to 0xFFBDBDBD
)

@Composable
fun ComicViewerSurface(
    host: ComicViewerHost,
    comicSettings: ComicSettings,
    animationSettings: AnimationSettings,
    rflBgThemeHex: Long,
    tapToTurnPages: Boolean,
    swipeToTurnPages: Boolean,
    toolbarSettings: ToolbarSettings = ToolbarSettings(),
    onTapLeft: () -> Unit,
    onTapCenter: () -> Unit,
    onTapRight: () -> Unit
) {
    val locator by host.locatorFlow.collectAsState()
    val turnEpoch by host.turnEpoch.collectAsState()
    val curlBitmap by host.curlSnapshot.collectAsState()
    val totalPages = host.reader?.pageCount ?: 1
    var scale by remember(comicSettings.zoomLock) { mutableFloatStateOf(1f) }
    var offset by remember(comicSettings.zoomLock) { mutableStateOf(Offset.Zero) }
    val density = LocalDensity.current
    val swipeThresholdPx = with(density) { toolbarSettings.swipeThresholdDp.coerceIn(24f, 160f).dp.toPx() }
    val tapFrac = toolbarSettings.tapZoneWidthFraction.coerceIn(0.15f, 0.40f)
    val themeSurface = MaterialTheme.colorScheme.surface

    val colorFilter: ColorFilter? = remember(comicSettings.colorMode, comicSettings.tintWithTheme, rflBgThemeHex, themeSurface) {
        when {
            comicSettings.colorMode == ComicColorMode.BLACK_AND_WHITE -> ColorFilter.colorMatrix(
                androidx.compose.ui.graphics.ColorMatrix().apply { setToSaturation(0f) }
            )
            comicSettings.colorMode == ComicColorMode.THEMED_80 -> {
                ColorFilter.tint(Color(rflBgThemeHex).copy(alpha = 0.80f), BlendMode.Multiply)
            }
            comicSettings.tintWithTheme -> {
                ColorFilter.tint(themeSurface.copy(alpha = 0.90f), BlendMode.Multiply)
            }
            else -> null
        }
    }

    val transformState = rememberTransformableState { zoomChange, panChange, _ ->
        if (!comicSettings.zoomLock) {
            scale = (scale * zoomChange).coerceIn(1f, 4f)
            offset = if (scale > 1.05f) offset + panChange else Offset.Zero
        }
    }

    val animProgress = remember { Animatable(1f) }
    val effectiveAnim = animationSettings.pageTurnAnimation
    val effectiveDuration = effectiveTurnDurationMs(animationSettings.durationMs)
    var loadedComicKey by remember(host) { mutableStateOf<ComicPageLoadKey?>(null) }
    LaunchedEffect(effectiveAnim) {
        if (effectiveAnim == PageTurnAnimation.NONE) host.clearCurlSnapshot()
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(if (comicSettings.tintWithTheme) themeSurface else Color.Black)
            .pointerInput(tapToTurnPages, tapFrac, comicSettings.zoomLock, comicSettings.direction) {
                detectTapGestures { tap ->
                    val xRatio = tap.x / size.width
                    when {
                        tapToTurnPages && xRatio < tapFrac -> onTapLeft()
                        tapToTurnPages && xRatio > (1f - tapFrac) -> onTapRight()
                        else -> onTapCenter()
                    }
                }
            }
            .pointerInput(swipeToTurnPages, swipeThresholdPx, comicSettings.direction, comicSettings.layoutMode, comicSettings.zoomLock, scale) {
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
                        if (comicSettings.direction == PageDirection.HORIZONTAL) {
                            if (abs(totalDx) > abs(totalDy) && abs(totalDx) > swipeThresholdPx) {
                                if (totalDx < 0f) onTapRight() else onTapLeft()
                            }
                        } else {
                            if (abs(totalDy) > abs(totalDx) && abs(totalDy) > swipeThresholdPx) {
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
        val idx = locator.pageIndex
        val requestedLoadKey = if (comicSettings.layoutMode != ComicLayoutMode.SCROLL) {
            ComicPageLoadKey(
                index = idx,
                layoutMode = comicSettings.layoutMode,
                skipCover = comicSettings.skipCoverInTwoPage,
                targetW = targetW,
                targetH = targetH
            )
        } else null
        val contentReady = requestedLoadKey == null || loadedComicKey == requestedLoadKey
        val snapshotOverlayActive =
            (effectiveAnim == PageTurnAnimation.SLIDE || effectiveAnim == PageTurnAnimation.FADE) &&
                curlBitmap != null

        LaunchedEffect(turnEpoch, effectiveAnim, contentReady) {
            val shouldAnimate = turnEpoch > 0 &&
                host.lastTurnDirection != 0 &&
                effectiveAnim != PageTurnAnimation.NONE &&
                effectiveAnim != PageTurnAnimation.CURL
            if (shouldAnimate) {
                animProgress.snapTo(0f)
                if (contentReady) {
                    animProgress.animateTo(1f, tween(effectiveDuration))
                }
            } else {
                animProgress.snapTo(1f)
            }
        }

        if (comicSettings.layoutMode == ComicLayoutMode.SCROLL) {
            if (comicSettings.direction == PageDirection.VERTICAL) {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.spacedBy(0.dp)
                ) {
                    items(totalPages) { pageIndex ->
                        ComicBitmapPage(host, pageIndex, targetW, targetH, colorFilter, Modifier.fillMaxWidth())
                    }
                }
            } else {
                LazyRow(
                    modifier = Modifier.fillMaxSize(),
                    horizontalArrangement = Arrangement.spacedBy(0.dp)
                ) {
                    items(totalPages) { pageIndex ->
                        ComicBitmapPage(host, pageIndex, targetW, targetH, colorFilter, Modifier.fillParentMaxHeight())
                    }
                }
            }
        } else {
            var leftBmp by remember(host) { mutableStateOf<Bitmap?>(null) }
            var rightBmp by remember(host) { mutableStateOf<Bitmap?>(null) }

            val surfaceBg = (if (comicSettings.tintWithTheme) themeSurface else Color.Black).toArgb()
            val snapW = constraints.maxWidth
            val snapH = constraints.maxHeight
            DisposableEffect(host, colorFilter, surfaceBg, snapW, snapH) {
                host.snapshotRequester = {
                    composeFitSnapshot(snapW, snapH, surfaceBg, leftBmp, rightBmp, colorFilter?.asAndroidColorFilter())
                }
                onDispose { host.snapshotRequester = null }
            }

            LaunchedEffect(requestedLoadKey) {
                val key = requestedLoadKey ?: return@LaunchedEffect
                val newLeft = host.loadPage(key.index, key.targetW, key.targetH)
                val showTwo = key.layoutMode == ComicLayoutMode.TWO_PAGE &&
                    !(key.skipCover && key.index == 0) &&
                    newLeft?.let { host.reader?.isSpreadAspectRatio(it) == false } == true &&
                    key.index + 1 < totalPages
                val newRight = if (showTwo) {
                    host.loadPage(key.index + 1, key.targetW / 2, key.targetH)
                } else null
                if (!isActive) return@LaunchedEffect
                leftBmp = newLeft
                rightBmp = newRight
                loadedComicKey = key
            }

            val turnDir = host.lastTurnDirection.let { if (it == 0) 1 else it }
            val p = animProgress.value
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        scaleX = scale
                        scaleY = scale
                        translationX = offset.x
                        translationY = offset.y
                        if (!snapshotOverlayActive) {
                            translationX += if (effectiveAnim == PageTurnAnimation.SLIDE) {
                                turnDir * (1f - p) * size.width * 0.35f
                            } else 0f
                            alpha = if (effectiveAnim == PageTurnAnimation.FADE) 0.25f + 0.75f * p else 1f
                        }
                    },
                horizontalArrangement = Arrangement.spacedBy(0.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val bmp1 = leftBmp
                if (bmp1 == null || bmp1.isRecycled) {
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
                    rightBmp?.takeIf { !it.isRecycled }?.let { bmp2 ->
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

        val snapshot = curlBitmap
        if (snapshotOverlayActive && snapshot != null && !snapshot.isRecycled) {
            PageTurnSnapshotOverlay(
                bitmap = snapshot,
                turnEpoch = turnEpoch,
                turnDirection = host.lastTurnDirection,
                animation = effectiveAnim,
                durationMs = animationSettings.durationMs,
                verticalSlide = comicSettings.direction == PageDirection.VERTICAL,
                startAnimation = contentReady,
                onAnimationFinished = { finished -> host.clearCurlSnapshot(finished) },
                modifier = Modifier.fillMaxSize()
            )
        }

        val activeCurl = curlBitmap
        if (effectiveAnim == PageTurnAnimation.CURL) {
            PageTurnWrinkleGLView(
                bitmap = activeCurl?.takeIf { !it.isRecycled },
                turnDirection = host.lastTurnDirection,
                enableWrinkleMesh = animationSettings.enableWrinkleMesh,
                meshPoints = animationSettings.meshPoints,
                durationMs = animationSettings.durationMs,
                tintColor = if (comicSettings.tintWithTheme) themeSurface else Color.White,
                onAnimationFinished = { finished -> host.clearCurlSnapshot(finished) },
                turnEpoch = turnEpoch,
                startAnimation = contentReady,
                modifier = Modifier.fillMaxSize()
            )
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

private data class ComicPageLoadKey(
    val index: Int,
    val layoutMode: ComicLayoutMode,
    val skipCover: Boolean,
    val targetW: Int,
    val targetH: Int
)

private data class FxlPageLoadKey(
    val index: Int,
    val twoPage: Boolean,
    val skipCover: Boolean,
    val highRes: Boolean,
    val invertNight: Boolean,
    val targetWidth: Int
)

/** Per-surface bookkeeping for which LoadedChapterPage version the WebView is showing. */
private class ChapterLoadState {
    @Volatile
    var page: LoadedChapterPage? = null

    @Volatile
    var appliedVersion: Int = -1
}

@SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
@Composable
fun ReflowableViewerSurface(
    host: ReflowableViewerHost,
    rflSettings: RflSettings,
    animationSettings: AnimationSettings,
    securitySettings: SecuritySettings,
    tapToTurnPages: Boolean,
    swipeToTurnPages: Boolean,
    toolbarSettings: ToolbarSettings = ToolbarSettings(),
    readerTheme: ReaderThemeSettings = ReaderThemeSettings(),
    pageBackground: ReaderPageBackgroundSettings = ReaderPageBackgroundSettings(),
    onTapLeft: () -> Unit,
    onTapCenter: () -> Unit,
    onTapRight: () -> Unit,
    onSelectionChanged: (String) -> Unit,
    onSelectionRectChanged: (android.graphics.RectF?) -> Unit = {},
    onExternalLink: (String) -> Unit
) {
    val chapterPage by host.chapterPage.collectAsState()
    val meta by host.metadataFlow.collectAsState()
    val turnEpoch by host.turnEpoch.collectAsState()
    val curlBitmap by host.curlSnapshot.collectAsState()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val density = LocalDensity.current
    val loadState = remember(host) { ChapterLoadState() }
    var contentReadyVersion by remember(host) { mutableStateOf(-1) }

    val surfaceColor = MaterialTheme.colorScheme.surface
    val primaryBg = when (readerTheme.appearanceMode) {
        ToolbarAppearanceMode.CUSTOM_PALETTE,
        ToolbarAppearanceMode.SYNC_VIEWER_BG -> surfaceColor.toArgb().toLong() and 0xFFFFFFFFL
        else -> pageBackground.primaryBgColorHex()
    }
    var wallpaperBmp by remember { mutableStateOf<Bitmap?>(null) }


    LaunchedEffect(pageBackground) {
        wallpaperBmp = withContext(Dispatchers.IO) {
            when {
                pageBackground.wallpaperMode != RflWallpaperMode.NONE -> {
                    ContrastAndTexture.resolveWallpaperBitmap(
                        context = context,
                        presetId = pageBackground.wallpaperPresetId,
                        customUri = pageBackground.wallpaperCustomUri,
                        maxDimension = 720
                    )
                }
                pageBackground.backgroundType != RflBackgroundType.SOLID &&
                    pageBackground.backgroundType != RflBackgroundType.IMAGE -> {
                    ContrastAndTexture.generateProceduralTexture(pageBackground.backgroundType, primaryBg)
                }
                else -> null
            }
        }
    }

    val assetLoader = remember(host) {
        WebViewAssetLoader.Builder()
            .addPathHandler(
                "/book/",
                WebViewAssetLoader.PathHandler { path -> host.engine?.createAssetPathHandler()?.handle(path) }
            )
            .build()
    }

    val locator by host.locatorFlow.collectAsState()

    // The host's open() already loaded the chapter with the current settings, so the very first
    // run of this effect must not load it again (that was the double load). Later settings
    // changes reload the chapter at the current position.
    var skipInitialReload by remember(host) { mutableStateOf(true) }
    LaunchedEffect(
        rflSettings,
        securitySettings.allowBookJs
    ) {
        if (skipInitialReload) {
            skipInitialReload = false
            return@LaunchedEffect
        }
        val current = host.locatorFlow.value
        host.loadChapter(current.chapterIndex, current.scrollOffsetRatio)
    }

    LaunchedEffect(readerTheme, pageBackground) {
        host.pushThemeToWebView()
    }

    DisposableEffect(host, primaryBg, wallpaperBmp, pageBackground.wallpaperMode) {
        host.snapshotRequester = {
            val wv = host.webViewRef
            if (wv != null && wv.width > 0 && wv.height > 0) {
                runCatching {
                    val bmp = Bitmap.createBitmap(wv.width, wv.height, Bitmap.Config.ARGB_8888)
                    val canvas = Canvas(bmp)
                    canvas.drawColor((primaryBg or 0xFF000000L).toInt())
                    wallpaperBmp?.takeIf { !it.isRecycled }?.let { wp ->
                        val wpPaint = android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG)
                        wpPaint.alpha = if (pageBackground.wallpaperMode == RflWallpaperMode.ADAPTIVE) 56 else 255
                        canvas.drawBitmap(
                            wp, null,
                            android.graphics.RectF(0f, 0f, wv.width.toFloat(), wv.height.toFloat()),
                            wpPaint
                        )
                    }
                    wv.draw(canvas)
                    bmp
                }.getOrNull()
            } else null
        }
        onDispose { host.snapshotRequester = null }
    }

    val effectiveAnim = animationSettings.pageTurnAnimation
    val effectiveDuration = effectiveTurnDurationMs(animationSettings.durationMs)
    val contentReady = contentReadyVersion == chapterPage.version
    val snapshotOverlayActive =
        (effectiveAnim == PageTurnAnimation.SLIDE || effectiveAnim == PageTurnAnimation.FADE) &&
            curlBitmap != null
    val animProgress = remember { Animatable(1f) }
    LaunchedEffect(turnEpoch, effectiveAnim, contentReady) {
        val shouldAnimate = turnEpoch > 0 &&
            host.lastTurnDirection != 0 &&
            effectiveAnim != PageTurnAnimation.NONE &&
            effectiveAnim != PageTurnAnimation.CURL
        if (shouldAnimate) {
            animProgress.snapTo(0f)
            if (contentReady) {
                animProgress.animateTo(1f, animationSpec = tween(durationMillis = effectiveDuration))
            }
        } else {
            animProgress.snapTo(1f)
        }
    }
    LaunchedEffect(effectiveAnim) {
        if (effectiveAnim == PageTurnAnimation.NONE) host.clearCurlSnapshot()
    }

    var isSelectionModeActive by remember { mutableStateOf(false) }
    val swipeThresholdPx = with(density) { toolbarSettings.swipeThresholdDp.coerceIn(24f, 160f).dp.toPx() }
    val tapFrac = toolbarSettings.tapZoneWidthFraction.coerceIn(0.15f, 0.40f)

    val latestTapTurn = androidx.compose.runtime.rememberUpdatedState(tapToTurnPages)
    val latestSwipeTurn = androidx.compose.runtime.rememberUpdatedState(swipeToTurnPages)
    val latestTapFrac = androidx.compose.runtime.rememberUpdatedState(tapFrac)
    val latestSwipeThreshold = androidx.compose.runtime.rememberUpdatedState(swipeThresholdPx)
    val latestFlingVelocity = androidx.compose.runtime.rememberUpdatedState(toolbarSettings.flingVelocityThreshold)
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
        val bgBmp = wallpaperBmp
        if (bgBmp != null && !bgBmp.isRecycled) {
            Image(
                bitmap = bgBmp.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.FillBounds,
                alpha = if (pageBackground.wallpaperMode == RflWallpaperMode.ADAPTIVE) 0.22f else 1f,
                modifier = Modifier.fillMaxSize()
            )
        }

        val frameModifier = if (meta.isFixedLayoutRfxl) {
            Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
        } else {
            Modifier.fillMaxSize()
        }

        val turnDir = host.lastTurnDirection.let { if (it == 0) 1 else it }
        val p = animProgress.value
        val animatedModifier = frameModifier.graphicsLayer {
            if (!snapshotOverlayActive) {
                when (effectiveAnim) {
                    PageTurnAnimation.NONE, PageTurnAnimation.CURL -> Unit
                    PageTurnAnimation.FADE -> alpha = 0.25f + 0.75f * p
                    PageTurnAnimation.SLIDE -> {
                        if (rflSettings.displayMode == RflDisplayMode.PAGE || rflSettings.direction == PageDirection.HORIZONTAL) {
                            translationX = turnDir * (1f - p) * size.width * 0.35f
                        } else {
                            translationY = turnDir * (1f - p) * size.height * 0.25f
                        }
                        alpha = 0.55f + 0.45f * p
                    }
                }
            }
        }

        Box(modifier = animatedModifier) {
            AndroidView(
                factory = { ctx ->
                    KrazyWebView(ctx).apply {
                        setBackgroundColor(AndroidColor.TRANSPARENT)
                        settings.javaScriptEnabled = true
                        settings.allowFileAccess = false
                        settings.allowContentAccess = false
                        settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                        settings.useWideViewPort = meta.isFixedLayoutRfxl
                        settings.loadWithOverviewMode = meta.isFixedLayoutRfxl
                        isLongClickable = true

                        // If the WebView is resized after the page was laid out (first layout pass,
                        // toolbar/inset changes), the columns were built for the wrong height.
                        // Re-measure so a chapter can never stay stuck at a bogus size.
                        addOnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
                            val sizeChanged = (right - left) != (oldRight - oldLeft) ||
                                (bottom - top) != (oldBottom - oldTop)
                            if (sizeChanged && right - left > 0 && bottom - top > 0) {
                                evaluateJavascript("if(window.krazyMeasure){window.krazyMeasure();}", null)
                            }
                        }

                        val jsBridge = WebViewJsInterface(
                            onSelection = { txt ->
                                host.lastSelectedText = txt
                                onSelectionChanged(txt)
                                if (txt.isBlank()) onSelectionRectChanged(null)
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
                            },
                            onSubPageChangedCallback = { pIdx, pTot ->
                                host.updateSubPageState(pIdx, pTot)
                            },
                            onSelectionBounds = { rect ->
                                onSelectionRectChanged(rect)
                            },
                            onThemeRequestCallback = { host.pushThemeToWebView() }
                        )
                        addJavascriptInterface(jsBridge, WebViewJsInterface.BRIDGE_NAME)

                        onSelectionActionMode = { active ->
                            isSelectionModeActive = active
                            if (!active) {
                                host.lastSelectedText = ""
                                onSelectionChanged("")
                                onSelectionRectChanged(null)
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
                                    val zone = latestTapFrac.value
                                    when {
                                        latestTapTurn.value && xRatio < zone -> latestOnLeft.value.invoke()
                                        latestTapTurn.value && xRatio > (1f - zone) -> latestOnRight.value.invoke()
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
                                    val distThreshold = latestSwipeThreshold.value
                                    val minVel = latestFlingVelocity.value
                                    if (latestDisplayMode.value == RflDisplayMode.PAGE ||
                                        latestDirection.value == PageDirection.HORIZONTAL
                                    ) {
                                        if (abs(dx) > abs(dy) && (abs(dx) > distThreshold || abs(velocityX) > minVel)) {
                                            if (dx < 0f) latestOnRight.value.invoke() else latestOnLeft.value.invoke()
                                            return true
                                        }
                                    }
                                    return false
                                }
                            }
                        )

                        setOnTouchListener { _, event ->
                            gestureDetector.onTouchEvent(event)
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

                            override fun onPageFinished(view: WebView?, url: String?) {
                                super.onPageFinished(view, url)
                                // The start position belongs to the page that was loaded, not to
                                // shared mutable host state, so a second load can never steal it.
                                val page = loadState.page ?: return
                                if (loadState.appliedVersion == page.version) return
                                loadState.appliedVersion = page.version

                                val atEnd = page.startAtEnd
                                val prog = page.progress
                                val anchor = page.anchorId
                                host.pendingStartAtEnd = false
                                host.pendingProgress = 0f
                                host.pendingAnchorId = null

                                val js = buildString {
                                    append("if(window.krazyMeasure){window.krazyMeasure();}")
                                    if (atEnd) {
                                        append("if(window.krazyGoLastSubPage){window.krazyGoLastSubPage();}")
                                    } else if (!anchor.isNullOrBlank()) {
                                        val safeAnchor = anchor.replace("\\", "\\\\").replace("'", "\\'")
                                        append("if(!window.krazyScrollToAnchor || !window.krazyScrollToAnchor('$safeAnchor')){")
                                        if (prog > 0f) append("if(window.krazyGoToProgress){window.krazyGoToProgress($prog);}")
                                        append("}")
                                    } else if (prog > 0f) {
                                        append("if(window.krazyGoToProgress){window.krazyGoToProgress($prog);}")
                                    }
                                }
                                val targetView = view
                                if (targetView == null) {
                                    contentReadyVersion = page.version
                                } else {
                                    targetView.evaluateJavascript(js) {
                                        contentReadyVersion = page.version
                                    }
                                }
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

                        host.attachWebView(this)
                    }
                },
                onRelease = { wv -> host.detachWebView(wv) },
                update = { wv ->
                    wv.settings.javaScriptEnabled = true
                    val page = chapterPage
                    // Each published version is loaded exactly once, with its own base URL.
                    if (page.html.isNotBlank() && loadState.page?.version != page.version) {
                        loadState.page = page
                        val baseUrl = page.baseUrl.ifBlank { "https://appassets.androidplatform.net/book/" }
                        wv.loadDataWithBaseURL(
                            baseUrl,
                            page.html,
                            "text/html",
                            "UTF-8",
                            null
                        )
                    }
                },
                modifier = Modifier.fillMaxSize()
            )
        }

        if (snapshotOverlayActive) {
            val snapshot = curlBitmap
            if (snapshot != null && !snapshot.isRecycled) {
                PageTurnSnapshotOverlay(
                    bitmap = snapshot,
                    turnEpoch = turnEpoch,
                    turnDirection = host.lastTurnDirection,
                    animation = effectiveAnim,
                    durationMs = animationSettings.durationMs,
                    verticalSlide = rflSettings.displayMode != RflDisplayMode.PAGE &&
                        rflSettings.direction != PageDirection.HORIZONTAL,
                    startAnimation = contentReady,
                    onAnimationFinished = { finished -> host.clearCurlSnapshot(finished) },
                    modifier = Modifier.fillMaxSize()
                )
            }
        }

        val activeCurl = curlBitmap
        if (effectiveAnim == PageTurnAnimation.CURL) {
            PageTurnWrinkleGLView(
                bitmap = activeCurl?.takeIf { !it.isRecycled },
                turnDirection = host.lastTurnDirection,
                enableWrinkleMesh = animationSettings.enableWrinkleMesh,
                meshPoints = animationSettings.meshPoints,
                durationMs = animationSettings.durationMs,
                tintColor = if (pageBackground.wallpaperMode == RflWallpaperMode.ADAPTIVE) surfaceColor else Color.White,
                onAnimationFinished = { finished -> host.clearCurlSnapshot(finished) },
                turnEpoch = turnEpoch,
                startAnimation = contentReady,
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
    animationSettings: AnimationSettings,
    tapToTurnPages: Boolean,
    swipeToTurnPages: Boolean,
    toolbarSettings: ToolbarSettings = ToolbarSettings(),
    onTapLeft: () -> Unit,
    onTapCenter: () -> Unit,
    onTapRight: () -> Unit
) {
    val locator by host.locatorFlow.collectAsState()
    val turnEpoch by host.turnEpoch.collectAsState()
    val curlBitmap by host.curlSnapshot.collectAsState()
    val totalPages = host.engine?.pageCount ?: 1
    val density = LocalDensity.current
    val swipeThresholdPx = with(density) { toolbarSettings.swipeThresholdDp.coerceIn(24f, 160f).dp.toPx() }
    val tapFrac = toolbarSettings.tapZoneWidthFraction.coerceIn(0.15f, 0.40f)
    val themeSurface = MaterialTheme.colorScheme.surface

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
    val tintWithTheme = when (host.format) {
        BookFormat.PDF -> pdfSettings.tintWithTheme
        BookFormat.DJVU -> djvuSettings.tintWithTheme
        BookFormat.XPS -> xpsSettings.tintWithTheme
        BookFormat.SVG -> svgSettings.tintWithTheme
        else -> true
    }
    val twoPage = host.isTwoPage()
    val skipCover = host.isSkipCover()

    val pageColorFilter: ColorFilter? = remember(tintWithTheme, invertNight, themeSurface) {
        if (!tintWithTheme) null
        else if (invertNight) ColorFilter.tint(themeSurface.copy(alpha = 0.85f), BlendMode.Screen)
        else ColorFilter.tint(themeSurface.copy(alpha = 0.92f), BlendMode.Multiply)
    }

    var scale by remember(zoomLock) { mutableFloatStateOf(1f) }
    var offset by remember(zoomLock) { mutableStateOf(Offset.Zero) }
    val transformState = rememberTransformableState { zoomChange, panChange, _ ->
        if (!zoomLock) {
            scale = (scale * zoomChange).coerceIn(1f, 4f)
            offset = if (scale > 1.05f) offset + panChange else Offset.Zero
        }
    }

    val animProgress = remember { Animatable(1f) }
    val effectiveAnim = animationSettings.pageTurnAnimation
    val effectiveDuration = effectiveTurnDurationMs(animationSettings.durationMs)
    var loadedFxlKey by remember(host) { mutableStateOf<FxlPageLoadKey?>(null) }
    LaunchedEffect(effectiveAnim) {
        if (effectiveAnim == PageTurnAnimation.NONE) host.clearCurlSnapshot()
    }

    val surfaceBg = when {
        invertNight -> Color(0xFF0B0F17)
        tintWithTheme -> themeSurface
        else -> Color(0xFF1E293B)
    }
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(surfaceBg)
            .pointerInput(tapToTurnPages, tapFrac, zoomLock) {
                detectTapGestures { tap ->
                    val xRatio = tap.x / size.width
                    when {
                        tapToTurnPages && xRatio < tapFrac -> onTapLeft()
                        tapToTurnPages && xRatio > (1f - tapFrac) -> onTapRight()
                        else -> onTapCenter()
                    }
                }
            }
            .pointerInput(swipeToTurnPages, swipeThresholdPx, direction, zoomLock, scale) {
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
                        if (direction == PageDirection.HORIZONTAL) {
                            if (abs(totalDx) > abs(totalDy) && abs(totalDx) > swipeThresholdPx) {
                                if (totalDx < 0f) onTapRight() else onTapLeft()
                            }
                        } else {
                            if (abs(totalDy) > abs(totalDx) && abs(totalDy) > swipeThresholdPx) {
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
        val requestedLoadKey = FxlPageLoadKey(
            index = idx,
            twoPage = twoPage,
            skipCover = skipCover,
            highRes = highRes,
            invertNight = invertNight,
            targetWidth = targetW
        )
        val contentReady = loadedFxlKey == requestedLoadKey
        val snapshotOverlayActive =
            (effectiveAnim == PageTurnAnimation.SLIDE || effectiveAnim == PageTurnAnimation.FADE) &&
                curlBitmap != null

        LaunchedEffect(turnEpoch, effectiveAnim, contentReady) {
            val shouldAnimate = turnEpoch > 0 &&
                host.lastTurnDirection != 0 &&
                effectiveAnim != PageTurnAnimation.NONE &&
                effectiveAnim != PageTurnAnimation.CURL
            if (shouldAnimate) {
                animProgress.snapTo(0f)
                if (contentReady) {
                    animProgress.animateTo(1f, tween(effectiveDuration))
                }
            } else {
                animProgress.snapTo(1f)
            }
        }

        var leftBmp by remember(host) { mutableStateOf<Bitmap?>(null) }
        var rightBmp by remember(host) { mutableStateOf<Bitmap?>(null) }

        val snapW = constraints.maxWidth
        val snapH = constraints.maxHeight
        DisposableEffect(host, pageColorFilter, surfaceBg, snapW, snapH) {
            host.snapshotRequester = {
                composeFitSnapshot(snapW, snapH, surfaceBg.toArgb(), leftBmp, rightBmp, pageColorFilter?.asAndroidColorFilter())
            }
            onDispose { host.snapshotRequester = null }
        }

        LaunchedEffect(requestedLoadKey) {
            val key = requestedLoadKey
            val pageWidth = if (key.twoPage) key.targetWidth / 2 else key.targetWidth
            val newLeft = host.engine?.renderPage(
                key.index,
                pageWidth,
                key.highRes,
                key.invertNight
            )
            val showSecond = key.twoPage &&
                !(key.skipCover && key.index == 0) &&
                key.index + 1 < totalPages
            val newRight = if (showSecond) {
                host.engine?.renderPage(
                    key.index + 1,
                    key.targetWidth / 2,
                    key.highRes,
                    key.invertNight
                )
            } else null
            if (!isActive) return@LaunchedEffect
            leftBmp = newLeft
            rightBmp = newRight
            loadedFxlKey = key
        }

        val turnDir = host.lastTurnDirection.let { if (it == 0) 1 else it }
        val p = animProgress.value
        Row(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                    translationX = offset.x
                    translationY = offset.y
                    if (!snapshotOverlayActive) {
                        translationX += if (effectiveAnim == PageTurnAnimation.SLIDE) {
                            turnDir * (1f - p) * size.width * 0.35f
                        } else 0f
                        alpha = if (effectiveAnim == PageTurnAnimation.FADE) 0.25f + 0.75f * p else 1f
                    }
                },
            horizontalArrangement = Arrangement.spacedBy(0.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            val bmp1 = leftBmp
            if (bmp1 == null || bmp1.isRecycled) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
            } else {
                Image(
                    bitmap = bmp1.asImageBitmap(),
                    contentDescription = "Page ${idx + 1}",
                    contentScale = ContentScale.Fit,
                    colorFilter = pageColorFilter,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                )
                rightBmp?.takeIf { !it.isRecycled }?.let { bmp2 ->
                    Image(
                        bitmap = bmp2.asImageBitmap(),
                        contentDescription = "Page ${idx + 2}",
                        contentScale = ContentScale.Fit,
                        colorFilter = pageColorFilter,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                    )
                }
            }
        }

        val snapshot = curlBitmap
        if (snapshotOverlayActive && snapshot != null && !snapshot.isRecycled) {
            PageTurnSnapshotOverlay(
                bitmap = snapshot,
                turnEpoch = turnEpoch,
                turnDirection = host.lastTurnDirection,
                animation = effectiveAnim,
                durationMs = animationSettings.durationMs,
                verticalSlide = direction != PageDirection.HORIZONTAL,
                startAnimation = contentReady,
                onAnimationFinished = { finished -> host.clearCurlSnapshot(finished) },
                modifier = Modifier.fillMaxSize()
            )
        }

        val activeCurl = curlBitmap
        if (effectiveAnim == PageTurnAnimation.CURL) {
            PageTurnWrinkleGLView(
                bitmap = activeCurl?.takeIf { !it.isRecycled },
                turnDirection = host.lastTurnDirection,
                enableWrinkleMesh = animationSettings.enableWrinkleMesh,
                meshPoints = animationSettings.meshPoints,
                durationMs = animationSettings.durationMs,
                tintColor = if (tintWithTheme) themeSurface else Color.White,
                onAnimationFinished = { finished -> host.clearCurlSnapshot(finished) },
                turnEpoch = turnEpoch,
                startAnimation = contentReady,
                modifier = Modifier.fillMaxSize()
            )
        }
    }
}

@Composable
private fun PageTurnSnapshotOverlay(
    bitmap: Bitmap,
    turnEpoch: Int,
    turnDirection: Int,
    animation: PageTurnAnimation,
    durationMs: Int,
    verticalSlide: Boolean,
    startAnimation: Boolean,
    onAnimationFinished: (Bitmap) -> Unit,
    modifier: Modifier = Modifier
) {
    if (bitmap.isRecycled) return
    val effectiveDuration = effectiveTurnDurationMs(durationMs)
    var finished by remember(bitmap, turnEpoch, animation, effectiveDuration) { mutableStateOf(false) }
    val progress = remember(bitmap, turnEpoch, animation, effectiveDuration) { Animatable(0f) }

    LaunchedEffect(bitmap, turnEpoch, animation, effectiveDuration, startAnimation) {
        progress.snapTo(0f)
        if (!startAnimation) return@LaunchedEffect
        progress.animateTo(1f, tween(effectiveDuration))
        if (!finished) {
            finished = true
            onAnimationFinished(bitmap)
        }
    }
    LaunchedEffect(bitmap, turnEpoch, animation, effectiveDuration, startAnimation) {
        if (startAnimation) {
            delay(effectiveDuration + 250L)
            if (!finished) {
                finished = true
                onAnimationFinished(bitmap)
            }
        }
    }

    val p = progress.value
    val dir = if (turnDirection < 0) -1 else 1
    Image(
        bitmap = bitmap.asImageBitmap(),
        contentDescription = null,
        contentScale = ContentScale.FillBounds,
        modifier = modifier
            .fillMaxSize()
            .graphicsLayer {
                when (animation) {
                    PageTurnAnimation.SLIDE -> {
                        alpha = 1f - p
                        if (verticalSlide) {
                            translationY = -dir * p * size.height * 0.25f
                        } else {
                            translationX = -dir * p * size.width * 0.35f
                        }
                    }
                    PageTurnAnimation.FADE -> alpha = 1f - p
                    else -> Unit
                }
            }
    )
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
        if (audioState.author.isNotBlank()) {
            Text(audioState.author, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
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
            OutlinedButton(onClick = {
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
            OutlinedButton(onClick = {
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