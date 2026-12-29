package app.rho.ui.screens

import android.annotation.SuppressLint
import android.os.Handler
import android.os.Looper
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.WrapText
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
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
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import app.rho.core.model.WebPreviewNetworkPolicy
import app.rho.ui.LocalOverlayTransitionSettled
import app.rho.ui.components.QuoteInterceptingClipboard
import app.rho.ui.components.QuoteTextToolbar
import app.rho.ui.components.copyPlainText
import app.rho.ui.components.prepareHtmlForPreview
import app.rho.ui.components.previewFadeThroughEnter
import app.rho.ui.components.previewFadeThroughExit
import app.rho.ui.components.previewIconFadeThroughTransform
import app.rho.ui.components.widget.PREVIEW_BASE_URL
import app.rho.ui.components.widget.WIDGET_BASE_URL
import app.rho.ui.components.widget.WebNetworkPermissionDialog
import app.rho.ui.components.widget.WebNetworkPermissionPrompt
import app.rho.ui.components.widget.buildThemeUpdateScript
import app.rho.ui.components.widget.handleWidgetUrlLoading
import app.rho.ui.components.widget.interceptWebPreviewRequest
import app.rho.ui.components.widget.prepareWidgetHtml
import app.rho.ui.components.widget.rememberWidgetThemeTokens
import app.rho.ui.theme.LocalRhoIsDark
import java.io.File
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * Unified full-screen viewer for HTML documents and `rho-widget` blocks.
 * Supports switching in-place between interactive preview and syntax-highlighted source code
 * without stacking a second navigation screen.
 */
@OptIn(ExperimentalMaterial3Api::class)
@SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
@Composable
fun HtmlPreviewScreen(
    html: String,
    title: String,
    isWidget: Boolean = false,
    startInCode: Boolean = false,
    workspaceRoot: File? = null,
    networkPolicy: WebPreviewNetworkPolicy = WebPreviewNetworkPolicy.ASK,
    onQuoteText: (String) -> Unit = {},
    onBack: () -> Unit,
) {
    val realClipboard = LocalClipboard.current
    val view = LocalView.current
    val isDark = LocalRhoIsDark.current
    val surfaceColor = MaterialTheme.colorScheme.surface
    val surfaceArgb = surfaceColor.toArgb()
    val widgetThemeTokens = rememberWidgetThemeTokens(bgOverride = surfaceColor)

    var showCode by remember(html, startInCode) { mutableStateOf(startInCode) }
    var hasVisitedPreview by remember(html, startInCode) { mutableStateOf(!startInCode) }
    val currentShowCode by rememberUpdatedState(showCode)
    var softWrap by remember { mutableStateOf(true) }
    var copied by remember { mutableStateOf(false) }
    var loadProgress by remember { mutableIntStateOf(0) }
    var pageReady by remember { mutableStateOf(false) }
    var pageError by remember { mutableStateOf<String?>(null) }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var canGoBackInWeb by remember { mutableStateOf(false) }
    val mountContent = LocalOverlayTransitionSettled.current
    var codeReady by remember(html, isWidget) { mutableStateOf(false) }

    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    val networkDecisionRef = remember(html, isWidget, networkPolicy) { AtomicReference<Boolean?>(null) }
    var pendingNetworkHosts by remember(html, isWidget, networkPolicy) { mutableStateOf<List<String>>(emptyList()) }
    val currentWorkspaceRoot by rememberUpdatedState(workspaceRoot)
    val currentNetworkPolicy by rememberUpdatedState(networkPolicy)

    val baseUrl = if (isWidget) WIDGET_BASE_URL else PREVIEW_BASE_URL
    val codeLanguage = if (isWidget) "rho-widget" else "html"
    val allowExternalInCsp = networkPolicy != WebPreviewNetworkPolicy.BLOCK
    val preparedHtml by produceState<String?>(initialValue = null, key1 = html, key2 = isWidget, key3 = allowExternalInCsp) {
        value = withContext(Dispatchers.Default) {
            if (isWidget) {
                prepareWidgetHtml(
                    rawContent = html,
                    theme = widgetThemeTokens,
                    isInline = false,
                    allowExternalNetworkInCsp = allowExternalInCsp,
                )
            } else {
                prepareHtmlForPreview(html)
            }
        }
    }
    // Pre-highlight on Dispatchers.Default so toggling into source fades in immediately without spinner flash.
    val preparedCode = rememberPreparedCode(html, codeLanguage, isDark)

    val interceptingClipboard = remember(realClipboard, onQuoteText) {
        QuoteInterceptingClipboard(realClipboard) { quoted -> onQuoteText(quoted) }
    }
    val quoteToolbar = remember(view, interceptingClipboard) {
        QuoteTextToolbar(view) { onCopyRequested -> interceptingClipboard.captureVia(onCopyRequested) }
    }
    DisposableEffect(quoteToolbar) {
        onDispose { quoteToolbar.hide() }
    }

    // Pause underlying WebView timers/animations while covered by source overlay, resume immediately on return.
    LaunchedEffect(showCode, webViewRef) {
        val wv = webViewRef ?: return@LaunchedEffect
        if (showCode) {
            wv.onPause()
        } else {
            wv.onResume()
        }
    }

    // Live theme switch for widget fullscreen mode without reloading the page.
    LaunchedEffect(isWidget, widgetThemeTokens, pageReady, showCode) {
        if (!isWidget || !pageReady || showCode) return@LaunchedEffect
        val wv = webViewRef ?: return@LaunchedEffect
        wv.setBackgroundColor(surfaceArgb)
        wv.evaluateJavascript(buildThemeUpdateScript(widgetThemeTokens), null)
    }

    LaunchedEffect(copied) {
        if (copied) {
            delay(1500)
            copied = false
        }
    }

    BackHandler(enabled = !showCode && canGoBackInWeb) {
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

    val vScroll = rememberScrollState()
    val hScroll = rememberScrollState()

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = title.ifBlank { if (isWidget) "交互演示" else "HTML 预览" },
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
                    AnimatedContent(
                        targetState = showCode,
                        transitionSpec = { previewIconFadeThroughTransform() },
                        label = "html_preview_mode_action",
                    ) { inCodeMode ->
                        if (!inCodeMode) {
                            IconButton(
                                onClick = {
                                    val content = preparedHtml ?: return@IconButton
                                    pageError = null
                                    pageReady = false
                                    loadProgress = 0
                                    webViewRef?.loadDataWithBaseURL(
                                        baseUrl,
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
                        } else {
                            IconButton(
                                onClick = { softWrap = !softWrap },
                                colors = if (softWrap) {
                                    IconButtonDefaults.iconButtonColors(
                                        containerColor = MaterialTheme.colorScheme.secondaryContainer,
                                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                                    )
                                } else {
                                    IconButtonDefaults.iconButtonColors(
                                        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                },
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Outlined.WrapText,
                                    contentDescription = if (softWrap) "切换为横向滚动" else "切换为自动换行",
                                )
                            }
                        }
                    }
                    IconButton(
                        onClick = {
                            val next = !showCode
                            if (!next && !hasVisitedPreview) {
                                hasVisitedPreview = true
                                pageReady = false
                                loadProgress = 0
                            }
                            showCode = next
                        },
                    ) {
                        AnimatedContent(
                            targetState = showCode,
                            transitionSpec = { previewIconFadeThroughTransform() },
                            label = "html_preview_toggle_icon",
                        ) { inCodeMode ->
                            Icon(
                                imageVector = if (inCodeMode) Icons.Outlined.Visibility else Icons.Outlined.Code,
                                contentDescription = if (inCodeMode) "切换到预览" else "查看源码",
                            )
                        }
                    }
                    IconButton(
                        onClick = {
                            realClipboard.copyPlainText(html)
                            copied = true
                        },
                    ) {
                        AnimatedContent(
                            targetState = copied,
                            transitionSpec = { previewIconFadeThroughTransform() },
                            label = "html_preview_copy_icon",
                        ) { isCopied ->
                            Icon(
                                imageVector = if (isCopied) Icons.Outlined.Check else Icons.Outlined.ContentCopy,
                                contentDescription = "复制源码",
                            )
                        }
                    }
                },
            )
        },
    ) { innerPadding ->
        // Keep AndroidView mounted once visited (outside Crossfade/AnimatedVisibility) so
        // toggling preview <-> code avoids Compose detached-LayoutNode crashes AND preserves
        // live WebView scroll / DOM state without reloading.
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            if (hasVisitedPreview) {
                Box(modifier = Modifier.fillMaxSize()) {
                    val content = preparedHtml
                    if (mountContent && content != null) {
                        AndroidView(
                                modifier = Modifier.fillMaxSize(),
                                factory = { ctx ->
                                    WebView(ctx).apply {
                                        setBackgroundColor(surfaceArgb)
                                        setOnTouchListener { _, _ -> currentShowCode }
                                        settings.apply {
                                        javaScriptEnabled = true
                                        domStorageEnabled = !isWidget
                                        useWideViewPort = true
                                        loadWithOverviewMode = !isWidget
                                        builtInZoomControls = !isWidget
                                        displayZoomControls = false
                                        allowFileAccess = false
                                        allowContentAccess = false
                                        mediaPlaybackRequiresUserGesture = false
                                        setSupportMultipleWindows(false)
                                        mixedContentMode = if (currentNetworkPolicy == WebPreviewNetworkPolicy.BLOCK) {
                                            WebSettings.MIXED_CONTENT_NEVER_ALLOW
                                        } else {
                                            WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                                        }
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
                                        override fun shouldOverrideUrlLoading(
                                            view: WebView?,
                                            request: WebResourceRequest?,
                                        ): Boolean = handleWidgetUrlLoading(ctx, request, baseUrl = baseUrl)

                                        override fun shouldInterceptRequest(
                                            view: WebView?,
                                            request: WebResourceRequest?,
                                        ): WebResourceResponse? = interceptWebPreviewRequest(
                                            context = ctx,
                                            request = request,
                                            baseUrl = baseUrl,
                                            workspaceRoot = currentWorkspaceRoot,
                                            networkPolicy = currentNetworkPolicy,
                                            sessionDecision = networkDecisionRef.get(),
                                            serveBundledWidgetAssets = isWidget,
                                            onExternalNetworkAttempt = { host ->
                                                mainHandler.post {
                                                    if (networkDecisionRef.get() == null && host !in pendingNetworkHosts) {
                                                        pendingNetworkHosts = pendingNetworkHosts + host
                                                    }
                                                }
                                            },
                                        )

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
                                        baseUrl,
                                        content,
                                        "text/html",
                                        "UTF-8",
                                        null,
                                    )
                                    webViewRef = this
                                }
                            },
                            onRelease = { wv ->
                                wv.stopLoading()
                                wv.loadUrl("about:blank")
                                wv.clearHistory()
                                wv.removeAllViews()
                                wv.destroy()
                                if (webViewRef === wv) {
                                    webViewRef = null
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
                                        baseUrl,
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
                        enter = fadeIn(tween(140)),
                        exit = fadeOut(tween(160)),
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
                                text = if (isWidget) "正在加载交互演示…" else "正在加载 HTML 预览…",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }

                    AnimatedVisibility(
                        visible = !showCode && loadProgress in 1..99,
                        enter = fadeIn(tween(120)),
                        exit = fadeOut(tween(140)),
                        modifier = Modifier.align(Alignment.TopCenter).fillMaxWidth(),
                    ) {
                        LinearProgressIndicator(
                            progress = { loadProgress / 100f },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }

                    val lastErrorHolder = remember(html, isWidget) { arrayOfNulls<String>(1) }
                    if (pageError != null) lastErrorHolder[0] = pageError
                    AnimatedVisibility(
                        visible = pageError != null,
                        enter = fadeIn(tween(160)),
                        exit = fadeOut(tween(140)),
                        modifier = Modifier.align(Alignment.Center),
                    ) {
                        val err = pageError ?: lastErrorHolder[0].orEmpty()
                        Column(
                            modifier = Modifier.padding(24.dp),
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
                                        baseUrl,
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
        AnimatedVisibility(
            visible = showCode,
            enter = previewFadeThroughEnter(),
            exit = previewFadeThroughExit(),
            modifier = Modifier.fillMaxSize(),
        ) {
            FullCodeViewerBody(
                code = html,
                language = codeLanguage,
                softWrap = softWrap,
                mountCode = mountContent,
                prepared = preparedCode,
                contentReady = codeReady,
                onContentReady = { codeReady = true },
                interceptingClipboard = interceptingClipboard,
                quoteToolbar = quoteToolbar,
                vScroll = vScroll,
                hScroll = hScroll,
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(Unit) {
                        // Consume any unhandled pointer events while overlay is mounted so touches
                        // never leak through to the live WebView underneath.
                        awaitPointerEventScope {
                            while (true) {
                                awaitPointerEvent(PointerEventPass.Final).changes.forEach { it.consume() }
                            }
                        }
                    },
            )
        }
        }
    }

    if (pendingNetworkHosts.isNotEmpty() && networkDecisionRef.get() == null) {
        WebNetworkPermissionDialog(
            prompt = WebNetworkPermissionPrompt(
                componentKey = "fullscreen_preview",
                componentTitle = title.ifBlank { if (isWidget) "交互演示" else "HTML 预览" },
                hosts = pendingNetworkHosts,
            ),
            onAllow = {
                networkDecisionRef.set(true)
                pendingNetworkHosts = emptyList()
                val content = preparedHtml
                if (content != null) {
                    pageError = null
                    pageReady = false
                    loadProgress = 0
                    webViewRef?.loadDataWithBaseURL(baseUrl, content, "text/html", "UTF-8", null)
                }
            },
            onDeny = {
                networkDecisionRef.set(false)
                pendingNetworkHosts = emptyList()
            },
        )
    }
}
