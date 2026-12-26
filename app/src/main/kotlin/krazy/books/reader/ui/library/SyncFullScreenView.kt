package krazy.books.reader.ui.library

import android.annotation.SuppressLint
import android.net.Uri
import android.webkit.DownloadListener
import android.webkit.URLUtil
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.webkit.JsPromptResult
import android.webkit.JsResult
import android.os.Build
import android.view.View
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import krazy.books.reader.data.scanner.StorageVolumeEnumerator
import krazy.books.reader.services.sync.CloudProvider
import krazy.books.reader.services.sync.CloudSyncManager
import krazy.books.reader.services.sync.OAuthBridge
import krazy.books.reader.BuildConfig
import krazy.books.reader.ui.components.KrazyOutlinedChip
import krazy.books.reader.ui.components.KrazyUnderlinedTab
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Full-screen Sync & Embedded Book Browser view (keeps system/app toolbar intact, not a pop-up).
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun SyncFullScreenView(
    initialUrl: String? = null,
    onBookDownloaded: (Uri) -> Unit,
    onSyncCloud: (CloudProvider, String, String, String) -> Unit,
    onStreamUrl: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var activeTab by remember { mutableIntStateOf(0) } // 0 = Browser, 1 = Cloud & Range Sync

    var urlInput by remember(initialUrl) { mutableStateOf(initialUrl.orEmpty()) }
    var currentPageUrl by remember(initialUrl) { mutableStateOf(initialUrl) }
    var lastVisitedUrl by remember {
        mutableStateOf(
            context.getSharedPreferences("krazy_browser", 0).getString("last_visited_url", null)
        )
    }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var pageProgress by remember { mutableIntStateOf(100) }
    var downloadStatus by remember { mutableStateOf<String?>(null) }
    var webDialog by remember { mutableStateOf<WebDialogState?>(null) }

    var provider by remember { mutableStateOf(CloudProvider.CUSTOM_SERVER) }
    var endpoint by remember { mutableStateOf("https://") }
    val oauthToken by OAuthBridge.token.collectAsState(initial = OAuthBridge.cachedToken(context).orEmpty())
    var token by remember(oauthToken) { mutableStateOf(oauthToken.orEmpty()) }
    var supabaseApiKey by remember { mutableStateOf("") }
    var streamUrl by remember { mutableStateOf("https://") }

    BackHandler {
        when {
            activeTab != 0 -> activeTab = 0
            webViewRef?.canGoBack() == true -> webViewRef?.goBack()
            currentPageUrl != null -> {
                currentPageUrl = null
                urlInput = ""
            }
            else -> onDismiss()
        }
    }

    fun openUrl(raw: String) {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return
        val normalized = if (
            trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true)
        ) trimmed else "https://$trimmed"
        urlInput = normalized
        currentPageUrl = normalized
        webViewRef?.loadUrl(normalized)
    }

    Surface(
        modifier = Modifier
            .fillMaxSize()
            .testTag("sync_fullscreen_view"),
        color = MaterialTheme.colorScheme.background
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
        ) {
            if (activeTab == 0) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                        .testTag("books_web_address_bar"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    OutlinedTextField(
                        value = urlInput,
                        onValueChange = { urlInput = it },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                        placeholder = { Text("Search or enter address") }
                    )
                    Button(onClick = { openUrl(urlInput) }) { Text("Go") }
                    if (currentPageUrl != null) {
                        IconButton(onClick = { webViewRef?.reload() }) {
                            Icon(Icons.Default.Refresh, contentDescription = "Reload")
                        }
                    }
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                KrazyUnderlinedTab(
                    label = "Browser",
                    selected = activeTab == 0,
                    onClick = { activeTab = 0 },
                    leadingIcon = { Icon(Icons.Default.Public, contentDescription = null, modifier = Modifier.size(16.dp)) },
                    modifier = Modifier.weight(1f)
                )
                KrazyUnderlinedTab(
                    label = "Sync",
                    selected = activeTab == 1,
                    onClick = { activeTab = 1 },
                    leadingIcon = { Icon(Icons.Default.CloudUpload, contentDescription = null, modifier = Modifier.size(16.dp)) },
                    modifier = Modifier.weight(1f)
                )
            }
            HorizontalDivider()

            downloadStatus?.let { status ->
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    Text(
                        status,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(10.dp)
                    )
                }
            }

            if (activeTab == 0) {
                if (pageProgress < 100) {
                    LinearProgressIndicator(
                        progress = { pageProgress / 100f },
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                if (currentPageUrl == null) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 20.dp, vertical = 24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Text(
                            "Krazy Browser",
                            style = MaterialTheme.typography.headlineMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        Spacer(Modifier.height(16.dp))
                        lastVisitedUrl?.let { last ->
                            OutlinedButton(onClick = { openUrl(last) }) {
                                Text("Continue: $last", maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                            }
                            Spacer(Modifier.height(20.dp))
                        }
                        Text("Popular book sites", style = MaterialTheme.typography.titleMedium)
                        listOf(
                            "Project Gutenberg" to "https://www.gutenberg.org/",
                            "Internet Archive" to "https://archive.org/details/texts",
                            "Standard Ebooks" to "https://standardebooks.org/",
                            "Google Play Books" to "https://play.google.com/store/books",
                            "Open Library" to "https://openlibrary.org/"
                        ).forEach { (label, url) ->
                            OutlinedButton(
                                onClick = { openUrl(url) },
                                modifier = Modifier.fillMaxWidth()
                            ) { Text(label) }
                        }
                    }
                } else {
                    AndroidView(
                        factory = { ctx ->
                            WebView(ctx).apply {
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                                    importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_YES
                                }
                                settings.javaScriptEnabled = true
                                settings.domStorageEnabled = true
                                settings.databaseEnabled = true
                                settings.javaScriptCanOpenWindowsAutomatically = true
                                settings.setSupportMultipleWindows(true)
                                webChromeClient = object : WebChromeClient() {
                                    override fun onProgressChanged(view: WebView?, newProgress: Int) {
                                        pageProgress = newProgress
                                    }

                                    override fun onJsAlert(view: WebView?, url: String?, message: String?, result: JsResult?): Boolean {
                                        result ?: return false
                                        webDialog = WebDialogState(message.orEmpty(), WebDialogKind.ALERT, result)
                                        return true
                                    }

                                    override fun onJsConfirm(view: WebView?, url: String?, message: String?, result: JsResult?): Boolean {
                                        result ?: return false
                                        webDialog = WebDialogState(message.orEmpty(), WebDialogKind.CONFIRM, result)
                                        return true
                                    }

                                    override fun onJsPrompt(
                                        view: WebView?,
                                        url: String?,
                                        message: String?,
                                        defaultValue: String?,
                                        result: JsPromptResult?
                                    ): Boolean {
                                        result ?: return false
                                        webDialog = WebDialogState(message.orEmpty(), WebDialogKind.PROMPT, result, defaultValue.orEmpty())
                                        return true
                                    }
                                }
                                webViewClient = object : WebViewClient() {
                                    override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                                        if (request?.isForMainFrame == true) {
                                            request.url.toString().takeIf { it.startsWith("http://") || it.startsWith("https://") }
                                                ?.let { urlInput = it }
                                        }
                                        return false
                                    }

                                    override fun onPageFinished(view: WebView?, url: String?) {
                                        val visited = url ?: return
                                        currentPageUrl = visited
                                        urlInput = visited
                                        lastVisitedUrl = visited
                                        context.getSharedPreferences("krazy_browser", 0)
                                            .edit()
                                            .putString("last_visited_url", visited)
                                            .apply()
                                    }
                                }
                                setDownloadListener(DownloadListener { dlUrl, _, contentDisposition, mimeType, _ ->
                                    val name = URLUtil.guessFileName(dlUrl, contentDisposition, mimeType)
                                    downloadStatus = "Downloading $name..."
                                    scope.launch {
                                        val dest = withContext(Dispatchers.IO) {
                                            val baseDir = StorageVolumeEnumerator.defaultDownloadsFolder(ctx)
                                                ?.apply { mkdirs() }
                                                ?.takeIf { it.exists() && it.canWrite() }
                                                ?: File(ctx.filesDir, "downloads").apply { mkdirs() }
                                            File(baseDir, name)
                                        }
                                        val res = CloudSyncManager.downloadWithResume(dlUrl, dest)
                                        res.onSuccess { file ->
                                            downloadStatus = "Downloaded ${file.name} — added to Books"
                                            onBookDownloaded(Uri.fromFile(file))
                                        }.onFailure { err ->
                                            downloadStatus = "Download failed: ${err.message}"
                                        }
                                    }
                                })
                                webViewRef = this
                                loadUrl(currentPageUrl ?: return@apply)
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                    )
                }
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .verticalScroll(rememberScrollState())
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        "Cloud Sync (Books, Notion/OneNote Notes, KOReader .sdr)",
                        style = MaterialTheme.typography.titleMedium
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        CloudProvider.entries.forEach { p ->
                            KrazyOutlinedChip(
                                label = p.label,
                                selected = provider == p,
                                onClick = { provider = p }
                            )
                        }
                    }
                    if (provider == CloudProvider.GOOGLE_DRIVE || provider == CloudProvider.ONEDRIVE || provider == CloudProvider.ONENOTE) {
                        OutlinedButton(
                            onClick = {
                                runCatching {
                                    if (provider == CloudProvider.GOOGLE_DRIVE) {
                                        OAuthBridge.startGoogle(context, BuildConfig.GOOGLE_DRIVE_CLIENT_ID)
                                    } else {
                                        OAuthBridge.startMicrosoft(context, BuildConfig.MICROSOFT_GRAPH_CLIENT_ID)
                                    }
                                }.onFailure { downloadStatus = it.message }
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                if (provider == CloudProvider.GOOGLE_DRIVE)
                                    "Choose Google account"
                                else
                                    "Choose Microsoft account"
                            )
                        }
                    }
                    if (provider == CloudProvider.CUSTOM_SERVER || provider == CloudProvider.SUPABASE) {
                        OutlinedTextField(
                            value = endpoint,
                            onValueChange = { endpoint = it },
                            label = {
                                Text(
                                    if (provider == CloudProvider.SUPABASE) "Supabase Project URL"
                                    else "Custom Server / WebDAV URL"
                                )
                            },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    OutlinedTextField(
                        value = token,
                        onValueChange = { token = it },
                        label = {
                            Text(
                                when (provider) {
                                    CloudProvider.SUPABASE -> "Supabase user access token"
                                    CloudProvider.GOOGLE_DRIVE -> "Google Drive access token"
                                    CloudProvider.ONEDRIVE, CloudProvider.ONENOTE -> "Microsoft Graph access token"
                                    CloudProvider.CUSTOM_SERVER -> "Bearer Token (optional)"
                                }
                            )
                        },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (provider == CloudProvider.SUPABASE) {
                        OutlinedTextField(
                            value = supabaseApiKey,
                            onValueChange = { supabaseApiKey = it },
                            label = { Text("Supabase anon key") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    Button(
                        onClick = { onSyncCloud(provider, endpoint, token, supabaseApiKey) },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Default.CloudUpload, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Sync Reading Data to ${provider.label}")
                    }

                    HorizontalDivider()
                    Text("Direct Book Download (HTTP Range Resume + Retry)", style = MaterialTheme.typography.titleMedium)
                    OutlinedTextField(
                        value = streamUrl,
                        onValueChange = { streamUrl = it },
                        label = { Text("Direct EPUB / PDF / CBZ / Audio URL") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedButton(
                        onClick = { onStreamUrl(streamUrl) },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Download & Import to Books")
                    }
                }
            }

            webDialog?.let { dialog ->
                var promptValue by remember(dialog) { mutableStateOf(dialog.defaultValue) }
                AlertDialog(
                    onDismissRequest = {
                        dialog.result.cancel()
                        webDialog = null
                    },
                    title = { Text(if (dialog.kind == WebDialogKind.PROMPT) "Website input" else "Website message") },
                    text = {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(dialog.message)
                            if (dialog.kind == WebDialogKind.PROMPT) {
                                OutlinedTextField(
                                    value = promptValue,
                                    onValueChange = { promptValue = it },
                                    singleLine = true
                                )
                            }
                        }
                    },
                    confirmButton = {
                        TextButton(onClick = {
                            when (val result = dialog.result) {
                                is JsPromptResult -> result.confirm(promptValue)
                                else -> result.confirm()
                            }
                            webDialog = null
                        }) { Text("OK") }
                    },
                    dismissButton = {
                        if (dialog.kind != WebDialogKind.ALERT) {
                            TextButton(onClick = {
                                dialog.result.cancel()
                                webDialog = null
                            }) { Text("Cancel") }
                        }
                    }
                )
            }
        }

        private enum class WebDialogKind { ALERT, CONFIRM, PROMPT }

        private data class WebDialogState(
            val message: String,
            val kind: WebDialogKind,
            val result: JsResult,
            val defaultValue: String = ""
        )
    }
}
