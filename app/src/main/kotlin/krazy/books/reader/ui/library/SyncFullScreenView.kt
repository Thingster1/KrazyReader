package krazy.books.reader.ui.library

import android.annotation.SuppressLint
import android.net.Uri
import android.webkit.DownloadListener
import android.webkit.URLUtil
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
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
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.LinkOff
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import krazy.books.reader.ui.components.KrazyOutlinedChip
import krazy.books.reader.ui.components.KrazyTooltipIconButton
import krazy.books.reader.ui.components.KrazyUnderlinedTab
import kotlinx.coroutines.launch
import java.io.File

/**
 * Full-screen Sync & Embedded Book Browser view (keeps system/app toolbar intact, not a pop-up).
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun SyncFullScreenView(
    onBookDownloaded: (Uri) -> Unit,
    onSyncCloud: (CloudProvider, String, String) -> Unit,
    onStreamUrl: (String) -> Unit,
    onDismiss: () -> Unit
) {
    BackHandler { onDismiss() }

    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var activeTab by remember { mutableIntStateOf(0) } // 0 = Browser, 1 = Cloud & Range Sync

    var urlInput by remember { mutableStateOf("https://www.gutenberg.org/") }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var pageProgress by remember { mutableIntStateOf(100) }
    var downloadStatus by remember { mutableStateOf<String?>(null) }
    var showAddressBar by remember { mutableStateOf(true) }

    var provider by remember { mutableStateOf(CloudProvider.CUSTOM_SERVER) }
    var endpoint by remember { mutableStateOf("https://") }
    var token by remember { mutableStateOf("") }
    var streamUrl by remember { mutableStateOf("https://") }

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
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                KrazyTooltipIconButton(
                    tooltip = "Return to Books",
                    onClick = onDismiss,
                    modifier = Modifier.testTag("sync_back_button")
                ) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back to Books")
                }
                Text(
                    "Books Web",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f)
                )
                if (activeTab == 0) {
                    KrazyTooltipIconButton(
                        tooltip = if (showAddressBar) "Hide address bar" else "Show address bar",
                        onClick = { showAddressBar = !showAddressBar },
                        modifier = Modifier.testTag("toggle_address_bar_button")
                    ) {
                        Icon(
                            if (showAddressBar) Icons.Default.LinkOff else Icons.Default.Link,
                            contentDescription = "Toggle URL address bar"
                        )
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
                    label = "Cloud Sync",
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
                if (showAddressBar) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 6.dp)
                            .testTag("books_web_address_bar"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        IconButton(onClick = { if (webViewRef?.canGoBack() == true) webViewRef?.goBack() }) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Page Back")
                        }
                        IconButton(onClick = { if (webViewRef?.canGoForward() == true) webViewRef?.goForward() }) {
                            Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = "Page Forward")
                        }
                        OutlinedTextField(
                            value = urlInput,
                            onValueChange = { urlInput = it },
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                            placeholder = { Text("https://") }
                        )
                        Button(onClick = {
                            val normalized = if (urlInput.startsWith("http://") || urlInput.startsWith("https://")) {
                                urlInput
                            } else {
                                "https://$urlInput"
                            }
                            urlInput = normalized
                            webViewRef?.loadUrl(normalized)
                        }) {
                            Text("Go")
                        }
                        IconButton(onClick = { webViewRef?.reload() }) {
                            Icon(Icons.Default.Refresh, contentDescription = "Reload")
                        }
                    }
                }

                if (pageProgress < 100) {
                    LinearProgressIndicator(
                        progress = { pageProgress / 100f },
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                AndroidView(
                    factory = { ctx ->
                        WebView(ctx).apply {
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            webChromeClient = object : WebChromeClient() {
                                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                                    pageProgress = newProgress
                                }
                            }
                            webViewClient = object : WebViewClient() {
                                override fun shouldOverrideUrlLoading(
                                    view: WebView?,
                                    request: WebResourceRequest?
                                ): Boolean {
                                    val next = request?.url?.toString() ?: return false
                                    urlInput = next
                                    return false
                                }
                            }
                            setDownloadListener(DownloadListener { dlUrl, _, contentDisposition, mimeType, _ ->
                                val name = URLUtil.guessFileName(dlUrl, contentDisposition, mimeType)
                                val baseDir = StorageVolumeEnumerator.defaultKrazyReaderFolder(ctx)
                                    ?.apply { mkdirs() }
                                    ?.takeIf { it.exists() && it.canWrite() }
                                    ?: File(ctx.filesDir, "downloads").apply { mkdirs() }
                                val dest = File(baseDir, name)
                                downloadStatus = "Downloading $name..."
                                scope.launch {
                                    val res = CloudSyncManager.downloadWithResume(dlUrl, dest)
                                    res.onSuccess { file ->
                                        downloadStatus = "Downloaded ${file.name} — added to Books"
                                        onBookDownloaded(Uri.fromFile(file))
                                    }.onFailure { err ->
                                        downloadStatus = "Download failed: ${err.message}"
                                    }
                                }
                            })
                            loadUrl(urlInput)
                            webViewRef = this
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                )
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
                                label = p.name.replace('_', ' '),
                                selected = provider == p,
                                onClick = { provider = p }
                            )
                        }
                    }
                    if (provider == CloudProvider.CUSTOM_SERVER) {
                        OutlinedTextField(
                            value = endpoint,
                            onValueChange = { endpoint = it },
                            label = { Text("Custom Server / WebDAV URL") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    OutlinedTextField(
                        value = token,
                        onValueChange = { token = it },
                        label = { Text("OAuth / Bearer Token") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Button(
                        onClick = { onSyncCloud(provider, endpoint, token) },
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
        }
    }
}
