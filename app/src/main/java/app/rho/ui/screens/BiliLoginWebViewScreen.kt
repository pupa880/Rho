package app.rho.ui.screens

import android.annotation.SuppressLint
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import app.rho.core.protocol.BiliNavInfo
import kotlinx.coroutines.launch

private const val BILI_LOGIN_URL = "https://passport.bilibili.com/login"

@OptIn(ExperimentalMaterial3Api::class)
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun BiliLoginWebViewScreen(
    onSaveCookie: suspend (String) -> Result<BiliNavInfo>,
    onLoginSuccess: (BiliNavInfo) -> Unit,
    onBack: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var loadProgress by remember { mutableIntStateOf(0) }
    var isVerifying by remember { mutableStateOf(false) }
    var statusText by remember { mutableStateOf("请在下方登录 B 站账号，成功后会自动提取登录态") }
    var isError by remember { mutableStateOf(false) }
    var loginCompleted by remember { mutableStateOf(false) }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }

    fun collectMergedCookie(): String {
        val cm = CookieManager.getInstance()
        val sources = listOf(
            "https://www.bilibili.com",
            "https://api.bilibili.com",
            "https://passport.bilibili.com",
        )
        val pairs = LinkedHashMap<String, String>()
        for (url in sources) {
            val raw = cm.getCookie(url).orEmpty()
            for (part in raw.split(';')) {
                val eq = part.indexOf('=')
                if (eq <= 0) continue
                val key = part.substring(0, eq).trim()
                val value = part.substring(eq + 1).trim()
                if (key.isNotEmpty()) pairs[key] = value
            }
        }
        return pairs.entries.joinToString("; ") { "${it.key}=${it.value}" }
    }

    fun tryVerifyAndSave(manual: Boolean) {
        if (isVerifying || loginCompleted) return
        val cookie = collectMergedCookie()
        val hasSessData = cookie.contains("SESSDATA=")
        if (!hasSessData) {
            if (manual) {
                isError = true
                statusText = "暂未检测到 B 站登录 Cookie，请先完成登录"
            }
            return
        }
        isVerifying = true
        isError = false
        statusText = "检测到登录态，正在验证并加密保存…"
        scope.launch {
            CookieManager.getInstance().flush()
            val res = onSaveCookie(cookie)
            isVerifying = false
            res.fold(
                onSuccess = { nav ->
                    loginCompleted = true
                    onLoginSuccess(nav)
                },
                onFailure = { err ->
                    isError = true
                    statusText = err.message ?: "登录态验证失败，请重试"
                },
            )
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
                title = { Text("登录 B 站") },
                navigationIcon = {
                    IconButton(onClick = onBack, enabled = !isVerifying) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    TextButton(
                        onClick = { tryVerifyAndSave(manual = true) },
                        enabled = !isVerifying && !loginCompleted,
                    ) {
                        if (isVerifying) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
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
            if (loadProgress in 1..99) {
                LinearProgressIndicator(
                    progress = { loadProgress / 100f },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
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
                        style = MaterialTheme.typography.bodySmall,
                        color = if (isError) {
                            MaterialTheme.colorScheme.onErrorContainer
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                }
            }
            AndroidView(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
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
                            override fun shouldOverrideUrlLoading(
                                view: WebView?,
                                request: WebResourceRequest?,
                            ): Boolean {
                                val scheme = request?.url?.scheme?.lowercase()
                                // Block external app deep-links (e.g. bilibili://) so login stays inside WebView.
                                return scheme != null && scheme != "http" && scheme != "https"
                            }

                            override fun onPageFinished(view: WebView?, url: String?) {
                                super.onPageFinished(view, url)
                                tryVerifyAndSave(manual = false)
                            }
                        }
                        loadUrl(BILI_LOGIN_URL)
                        webViewRef = this
                    }
                },
            )
        }
    }
}
