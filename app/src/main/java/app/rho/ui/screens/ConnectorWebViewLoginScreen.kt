package app.rho.ui.screens

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.os.SystemClock
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import app.rho.core.protocol.ConnectorWebSession
import app.rho.core.protocol.ReadApiException
import app.rho.core.protocol.DoubanApiException
import app.rho.core.protocol.CliErrorCode
import app.rho.ui.LocalOverlayTransitionSettled
import app.rho.ui.components.LoadingFeedback
import app.rho.ui.components.RetryFeedback
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

@Immutable
data class ConnectorWebViewLoginConfig(
    val title: String,
    val loginUrl: String,
    val cookieUrl: String,
    val completionHosts: Set<String>,
    val initialHint: String,
    val missingCookieHint: String,
    val hasRequiredCookies: (Map<String, String>) -> Boolean,
)

object ConnectorWebViewLoginConfigs {
    val ZHIHU = ConnectorWebViewLoginConfig(
        title = "登录知乎",
        loginUrl = "https://www.zhihu.com/signin?next=%2F",
        cookieUrl = "https://www.zhihu.com/api/v4/me",
        completionHosts = setOf("www.zhihu.com"),
        initialHint = "请登录知乎，完成后会自动校验并加密保存登录态",
        missingCookieHint = "暂未检测到知乎登录态，请先完成登录",
        hasRequiredCookies = { !it["z_c0"].isNullOrBlank() && !it["d_c0"].isNullOrBlank() },
    )
    val TIEBA = ConnectorWebViewLoginConfig(
        title = "登录贴吧",
        loginUrl = "https://wappass.baidu.com/passport/?login&u=https%3A%2F%2Ftieba.baidu.com%2F",
        cookieUrl = "https://tieba.baidu.com/mo/q/newmoindex?need_user=1",
        completionHosts = setOf("tieba.baidu.com"),
        initialHint = "请登录百度账号并返回贴吧，完成后会自动校验并加密保存登录态",
        missingCookieHint = "暂未检测到贴吧登录态，请先完成登录",
        hasRequiredCookies = { !it["BDUSS"].isNullOrBlank() },
    )
    val COOLAPK = ConnectorWebViewLoginConfig(
        title = "登录酷安",
        loginUrl = "https://account.coolapk.com/auth/login?type=mobile&forward=https%3A%2F%2Fwww.coolapk.com%2F",
        cookieUrl = "https://api.coolapk.com/v6/account/checkLoginInfo",
        completionHosts = setOf("www.coolapk.com", "coolapk.com"),
        initialHint = "请登录酷安，完成后会自动校验并加密保存登录态",
        missingCookieHint = "暂未检测到酷安登录态，请先完成登录",
        hasRequiredCookies = { !it["uid"].isNullOrBlank() && !it["token"].isNullOrBlank() },
    )

    val DOUBAN = ConnectorWebViewLoginConfig(
        title = "登录豆瓣",
        cookieUrl = "https://m.douban.com/mine/",
        completionHosts = setOf("m.douban.com", "www.douban.com", "movie.douban.com"),
        loginUrl = "https://accounts.douban.com/passport/login?redir=https%3A%2F%2Fm.douban.com%2Fmine%2F",
        initialHint = "请在下方登录豆瓣账号，登录完成后会自动提取并加密保存登录态",
        missingCookieHint = "暂未检测到豆瓣登录态（dbcl2），请先完成登录",
        hasRequiredCookies = { cookies -> !cookies["dbcl2"].isNullOrBlank() },
    )

    val HUPU = ConnectorWebViewLoginConfig(
        title = "登录虎扑",
        cookieUrl = "https://my.hupu.com/pcmapi/pc/space/v1/getUserInfo",
        completionHosts = setOf("m.hupu.com", "bbs.hupu.com", "my.hupu.com", "www.hupu.com"),
        loginUrl = "https://passport.hupu.com/v2/login?jumpurl=https%3A%2F%2Fm.hupu.com&from=m",
        initialHint = "请在下方登录虎扑账号，登录完成后会自动提取并加密保存登录态",
        missingCookieHint = "暂未检测到虎扑登录态（euid / u），请先完成登录",
        hasRequiredCookies = { cookies ->
            !cookies["euid"].isNullOrBlank() || !cookies["u"].isNullOrBlank()
        },
    )

    val WEIBO = ConnectorWebViewLoginConfig(
        title = "登录微博",
        cookieUrl = "https://m.weibo.cn/api/config",
        completionHosts = setOf("m.weibo.cn"),
        loginUrl = "https://passport.weibo.com/sso/signin?entry=wapsso&source=wapssowb&url=https%3A%2F%2Fm.weibo.cn%2F",
        initialHint = "请在下方登录微博账号，登录完成后会自动提取并加密保存登录态",
        missingCookieHint = "暂未检测到微博登录态（SUB），请先完成登录",
        hasRequiredCookies = { cookies -> !cookies["SUB"].isNullOrBlank() },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun ConnectorWebViewLoginScreen(
    config: ConnectorWebViewLoginConfig,
    onSaveCookie: suspend (String) -> Result<String>,
    onLoginSuccess: () -> Unit,
    onBack: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var preparing by remember { mutableStateOf(true) }
    var pageFailed by remember { mutableStateOf(false) }
    var attempt by remember { mutableIntStateOf(0) }
    var loadProgress by remember { mutableIntStateOf(0) }
    var isVerifying by remember { mutableStateOf(false) }
    var isSettling by remember { mutableStateOf(false) }
    var loginCompleted by remember { mutableStateOf(false) }
    var cookiesCleared by remember { mutableStateOf(false) }
    var statusText by remember(config) { mutableStateOf(config.initialHint) }
    var isError by remember { mutableStateOf(false) }
    var lastFailedCookie by remember { mutableStateOf<String?>(null) }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    val mountWebView = LocalOverlayTransitionSettled.current
    val session = remember(config) { ConnectorWebSession(config.completionHosts, config.hasRequiredCookies) }

    fun retryPage() {
        if (isVerifying || loginCompleted) return
        session.reset()
        isSettling = false
        pageFailed = false
        preparing = true
        loadProgress = 0
        attempt++
    }

    LaunchedEffect(webViewRef, attempt) {
        val browser = webViewRef ?: return@LaunchedEffect
        try {
            if (!cookiesCleared) {
                val manager = CookieManager.getInstance()
                suspendCancellableCoroutine { continuation ->
                    manager.removeAllCookies { continuation.resume(Unit) }
                }
                withContext(Dispatchers.IO) { manager.flush() }
                cookiesCleared = true
            }
            if (!pageFailed) browser.loadUrl(config.loginUrl)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            pageFailed = true
        }
    }
    LaunchedEffect(attempt, preparing, pageFailed) {
        if (!preparing || pageFailed) return@LaunchedEffect
        delay(30_000)
        pageFailed = true
        webViewRef?.stopLoading()
    }
    val pageAlpha = animateFloatAsState(
        if (preparing || pageFailed) 0f else 1f, tween(160), label = "login_page",
    )

    fun tryVerifyAndSave(manual: Boolean) {
        if (!cookiesCleared || isVerifying || loginCompleted) return
        if (pageFailed) { isSettling = false; return }
        // Ask the browser for exactly the API destination's cookies. Cookies from login
        // domains may share names but represent a different stage of the SSO session.
        val cookie = CookieManager.getInstance().getCookie(config.cookieUrl).orEmpty()
        val cookieMap = ConnectorWebSession.parseCookies(cookie)
        if (!config.hasRequiredCookies(cookieMap)) {
            session.reset()
            isSettling = false
            if (manual) {
                isError = true
                statusText = config.missingCookieHint
            }
            return
        }
        val readyCookie = session.capture(
            cookie, webViewRef?.url, preparing || pageFailed || loadProgress < 100,
            SystemClock.elapsedRealtime(),
        ) ?: run {
            isSettling = true
            isError = false
            statusText = "已检测到登录，正在确认，请稍候…"
            return
        }
        isSettling = false
        if (!manual && readyCookie == lastFailedCookie) return

        isVerifying = true
        isError = false
        statusText = "检测到登录态，正在验证并加密保存…"
        scope.launch {
            val res = try {
                withContext(Dispatchers.IO) { CookieManager.getInstance().flush() }
                onSaveCookie(readyCookie)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
            isVerifying = false
            res.fold(
                onSuccess = {
                    val confirmedCookie = session.capture(
                        CookieManager.getInstance().getCookie(config.cookieUrl).orEmpty(),
                        webViewRef?.url, preparing || pageFailed || loadProgress < 100,
                        SystemClock.elapsedRealtime(),
                    )
                    if (confirmedCookie != readyCookie) {
                        session.reset()
                        isSettling = true
                        statusText = "登录态已更新，正在等待同步完成…"
                    } else {
                        loginCompleted = true
                        onLoginSuccess()
                    }
                },
                onFailure = { err ->
                    lastFailedCookie = readyCookie
                    isError = true
                    statusText = when (err) {
                        is ReadApiException -> if (err.code == CliErrorCode.AUTH_REQUIRED) "登录校验未通过，请确认已完成登录后重试" else "暂时无法校验登录态，请检查网络或站点验证提示后重试"
                        is DoubanApiException -> when (err.code) {
                            "auth_required" -> "豆瓣网页登录态已失效，请重新登录"
                            "session_check_failed" -> "暂时无法确认豆瓣网页登录态，请稍后重试"
                            else -> err.message
                        }
                        else -> err.message ?: "登录态验证失败，请重试"
                    }
                },
            )
        }
    }

    // Periodically check cookies in case login completes via XHR/SPA without a full page reload.
    LaunchedEffect(config, cookiesCleared, loginCompleted) {
        while (cookiesCleared && !loginCompleted) {
            delay(if (isSettling) 250L else 500L)
            tryVerifyAndSave(manual = false)
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            webViewRef?.apply {
                stopLoading()
                destroy()
            }
            webViewRef = null
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(config.title) },
                navigationIcon = {
                    IconButton(onClick = onBack, enabled = !isVerifying) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    IconButton(
                        onClick = {
                            if (pageFailed) retryPage() else webViewRef?.reload()
                        },
                        enabled = !isSettling && !isVerifying && !loginCompleted && (!preparing || pageFailed),
                    ) {
                        Icon(Icons.Outlined.Refresh, contentDescription = "刷新")
                    }
                    TextButton(
                        onClick = { tryVerifyAndSave(manual = true) },
                        enabled = !isSettling && !isVerifying && !loginCompleted && !preparing && !pageFailed,
                    ) {
                        if (isSettling || isVerifying) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("确认中")
                        } else {
                            Icon(Icons.Outlined.Check, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("完成")
                        }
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
            Surface(
                color = if (isError) {
                    MaterialTheme.colorScheme.errorContainer
                } else {
                    MaterialTheme.colorScheme.surfaceContainerLow
                },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = statusText,
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (isError) {
                            MaterialTheme.colorScheme.onErrorContainer
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                }
            }
            Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                if (mountWebView) {
                    AndroidView(
                        modifier = Modifier.fillMaxSize().graphicsLayer { alpha = pageAlpha.value },
                        factory = { ctx ->
                            WebView(ctx).apply {
                                val cm = CookieManager.getInstance()
                                cm.setAcceptCookie(true)
                                cm.setAcceptThirdPartyCookies(this, true)
                                settings.javaScriptEnabled = true
                                settings.domStorageEnabled = true
                                settings.useWideViewPort = true
                                settings.loadWithOverviewMode = true
                                settings.textZoom = 100
                                settings.setSupportZoom(false)
                                settings.userAgentString = settings.userAgentString.replace("; wv", "")
                                webChromeClient = object : WebChromeClient() {
                                    override fun onProgressChanged(view: WebView?, newProgress: Int) {
                                        loadProgress = newProgress
                                    }
                                }
                                webViewClient = object : WebViewClient() {
                                    override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                                        session.reset()
                                        loadProgress = 0
                                    }

                                    override fun onReceivedError(
                                        view: WebView, request: WebResourceRequest, error: WebResourceError,
                                    ) {
                                        if (request.isForMainFrame) pageFailed = true
                                    }

                                    override fun onReceivedHttpError(
                                        view: WebView, request: WebResourceRequest, errorResponse: WebResourceResponse,
                                    ) {
                                        if (request.isForMainFrame) pageFailed = true
                                    }

                                    override fun onPageCommitVisible(view: WebView, url: String?) {
                                        if (!pageFailed && cookiesCleared) preparing = false
                                    }

                                    override fun shouldOverrideUrlLoading(
                                        view: WebView?,
                                        request: WebResourceRequest?,
                                    ): Boolean {
                                        val scheme = request?.url?.scheme?.lowercase()
                                        // Keep login inside WebView; block native app deep-link schemes.
                                        return scheme != null && scheme != "http" && scheme != "https"
                                    }

                                    override fun doUpdateVisitedHistory(
                                        view: WebView?,
                                        url: String?,
                                        isReload: Boolean,
                                    ) {
                                        super.doUpdateVisitedHistory(view, url, isReload)
                                        tryVerifyAndSave(manual = false)
                                    }

                                    override fun onPageFinished(view: WebView?, url: String?) {
                                        super.onPageFinished(view, url)
                                        if (!pageFailed && cookiesCleared && url == view?.url) preparing = false
                                        tryVerifyAndSave(manual = false)
                                    }
                                }
                                webViewRef = this
                            }
                        },
                    )
                }
                if (preparing || pageFailed) {
                    Surface(Modifier.matchParentSize()) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            if (pageFailed) RetryFeedback("登录页面加载失败", ::retryPage)
                            else LoadingFeedback(if (cookiesCleared) "正在加载登录页…" else "正在准备登录环境…")
                        }
                    }
                }
                androidx.compose.animation.AnimatedVisibility(
                    visible = !pageFailed && loadProgress in 1..99,
                    enter = fadeIn(tween(120)),
                    exit = fadeOut(tween(140)),
                    modifier = Modifier.align(Alignment.TopCenter).fillMaxWidth(),
                ) {
                    LinearProgressIndicator(
                        progress = { loadProgress / 100f },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }
}
