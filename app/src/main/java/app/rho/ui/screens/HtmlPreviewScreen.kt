package app.rho.ui.screens

import android.annotation.SuppressLint
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import app.rho.ui.components.prepareHtmlForPreview
import app.rho.ui.components.rememberCodeDownloader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun HtmlPreviewScreen(
    html: String,
    title: String,
    defaultSaveDirUri: String? = null,
    defaultSaveDirName: String? = null,
    onBack: () -> Unit,
) {
    val clipboard = LocalClipboardManager.current
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    var copied by remember { mutableStateOf(false) }
    var downloaded by remember { mutableStateOf(false) }
    var loadProgress by remember { mutableIntStateOf(0) }
    var pageReady by remember { mutableStateOf(false) }
    var pageError by remember { mutableStateOf<String?>(null) }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var canGoBackInWeb by remember { mutableStateOf(false) }
    var mountWebView by remember { mutableStateOf(false) }

    val preparedHtml by produceState<String?>(initialValue = null, key1 = html) {
        value = withContext(Dispatchers.Default) { prepareHtmlForPreview(html) }
    }
    val surfaceArgb = MaterialTheme.colorScheme.surface.toArgb()

    // Defer heavy WebView initialization until after the page slide-in animation completes
    // so navigation feels instant with a smooth loading indicator.
    LaunchedEffect(Unit) {
        delay(280L)
        mountWebView = true
    }

    val downloadCode = rememberCodeDownloader(
        defaultSaveDirUri = defaultSaveDirUri,
        defaultSaveDirName = defaultSaveDirName,
    ) { success, message ->
        if (success) downloaded = true
        scope.launch { snackbarHostState.showSnackbar(message) }
    }

    LaunchedEffect(copied) {
        if (copied) {
            delay(1500)
            copied = false
        }
    }

    LaunchedEffect(downloaded) {
        if (downloaded) {
            delay(1500)
            downloaded = false
        }
    }

    BackHandler(enabled = canGoBackInWeb) {
        webViewRef?.goBack()
    }

    DisposableEffect(Unit) {
        onDispose {
            webViewRef?.let { wv ->
                wv.stopLoading()
                wv.loadUrl("about:blank")
                wv.clearHistory()
                wv.removeAllViews()
                wv.destroy()
            }
            webViewRef = null
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = title.ifBlank { "HTML 预览" },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                            contentDescription = "返回",
                        )
                    }
                },
                actions = {
                    IconButton(
                        onClick = {
                            val content = preparedHtml ?: return@IconButton
                            pageError = null
                            pageReady = false
                            loadProgress = 0
                            webViewRef?.loadDataWithBaseURL(
                                PREVIEW_BASE_URL,
                                content,
                                "text/html",
                                "UTF-8",
                                null,
                            )
                        },
                        enabled = preparedHtml != null,
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Refresh,
                            contentDescription = "重新加载",
                        )
                    }
                    IconButton(
                        onClick = { downloadCode(html, "html", null) },
                    ) {
                        Icon(
                            imageVector = if (downloaded) Icons.Outlined.Check else Icons.Outlined.Download,
                            contentDescription = "下载 HTML",
                        )
                    }
                    IconButton(
                        onClick = {
                            clipboard.setText(AnnotatedString(html))
                            copied = true
                        },
                    ) {
                        Icon(
                            imageVector = if (copied) Icons.Outlined.Check else Icons.Outlined.ContentCopy,
                            contentDescription = "复制 HTML",
                        )
                    }
                },
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            AnimatedVisibility(visible = loadProgress in 1..99) {
                LinearProgressIndicator(
                    progress = { loadProgress / 100f },
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                val content = preparedHtml
                if (mountWebView && content != null) {
                    AndroidView(
                        modifier = Modifier.fillMaxSize(),
                        factory = { ctx ->
                            WebView(ctx).apply {
                                setBackgroundColor(surfaceArgb)
                                settings.apply {
                                    javaScriptEnabled = true
                                    domStorageEnabled = true
                                    useWideViewPort = true
                                    loadWithOverviewMode = true
                                    builtInZoomControls = true
                                    displayZoomControls = false
                                    allowFileAccess = false
                                    allowContentAccess = false
                                    setSupportMultipleWindows(false)
                                    mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                                }
                                webChromeClient = object : WebChromeClient() {
                                    override fun onProgressChanged(view: WebView?, newProgress: Int) {
                                        loadProgress = newProgress
                                        if (newProgress >= 100) {
                                            pageReady = true
                                        }
                                    }
                                }
                                webViewClient = object : WebViewClient() {
                                    override fun onPageFinished(view: WebView?, url: String?) {
                                        loadProgress = 100
                                        pageReady = true
                                        canGoBackInWeb = view?.canGoBack() == true
                                    }

                                    override fun onReceivedError(
                                        view: WebView?,
                                        request: WebResourceRequest?,
                                        error: WebResourceError?,
                                    ) {
                                        if (request?.isForMainFrame == true) {
                                            pageError = error?.description?.toString() ?: "页面加载失败"
                                            pageReady = true
                                        }
                                    }
                                }
                                tag = content
                                loadDataWithBaseURL(
                                    PREVIEW_BASE_URL,
                                    content,
                                    "text/html",
                                    "UTF-8",
                                    null,
                                )
                                webViewRef = this
                            }
                        },
                        update = { webView ->
                            webView.setBackgroundColor(surfaceArgb)
                            if (webView.tag != content) {
                                webView.tag = content
                                pageError = null
                                pageReady = false
                                loadProgress = 0
                                webView.loadDataWithBaseURL(
                                    PREVIEW_BASE_URL,
                                    content,
                                    "text/html",
                                    "UTF-8",
                                    null,
                                )
                            }
                        },
                    )
                }

                androidx.compose.animation.AnimatedVisibility(
                    visible = !pageReady && pageError == null,
                    enter = fadeIn(),
                    exit = fadeOut(),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(MaterialTheme.colorScheme.surface)
                            .padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(32.dp), strokeWidth = 3.dp)
                        Text(
                            text = "正在加载 HTML 预览…",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                pageError?.let { err ->
                    Column(
                        modifier = Modifier
                            .align(Alignment.Center)
                            .padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(
                            text = "无法渲染 HTML：$err",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error,
                        )
                        Button(
                            onClick = {
                                val retryHtml = preparedHtml ?: return@Button
                                pageError = null
                                pageReady = false
                                loadProgress = 0
                                webViewRef?.loadDataWithBaseURL(
                                    PREVIEW_BASE_URL,
                                    retryHtml,
                                    "text/html",
                                    "UTF-8",
                                    null,
                                )
                            },
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Refresh,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Text("重试", modifier = Modifier.padding(start = 6.dp))
                        }
                    }
                }
            }
        }
    }
}

private const val PREVIEW_BASE_URL = "https://rho.local/"
