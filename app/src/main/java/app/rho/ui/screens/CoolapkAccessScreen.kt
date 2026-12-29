package app.rho.ui.screens

import android.annotation.SuppressLint
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.Login
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import app.rho.core.model.CoreJson
import app.rho.core.protocol.CoolapkAccessChallenge
import app.rho.core.protocol.ReadApiException
import app.rho.ui.LocalOverlayTransitionSettled
import app.rho.ui.components.previewFadeThroughEnter
import app.rho.ui.components.previewFadeThroughExit
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine

data class CoolapkAccessActions(
    val saveCookie: suspend (String) -> Result<String>,
    val prepareVerification: suspend () -> Result<CoolapkAccessChallenge?>,
    val completeVerification: suspend (CoolapkAccessChallenge, String) -> Result<Unit>,
    val onVerificationClosed: () -> Unit = {},
)

private class CoolapkSubpageHolder {
    var lastSubpage: String = "verify"
}

/** Account sign-in and human verification are independent operations; both reuse the production session. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CoolapkAccessScreen(
    actions: CoolapkAccessActions,
    onSuccess: () -> Unit,
    onBack: () -> Unit,
    startWithVerification: Boolean = false,
) {
    if (startWithVerification) {
        CoolapkVerificationScreen(actions = actions, onSuccess = onSuccess, onBack = onBack)
        return
    }
    var page by remember { mutableStateOf("menu") }
    val subpageHolder = remember { CoolapkSubpageHolder() }
    if (page != "menu") {
        subpageHolder.lastSubpage = page
    }
    val back = { if (page == "menu") onBack() else page = "menu" }
    BackHandler(page != "menu") { back() }
    Box(Modifier.fillMaxSize()) {
        Scaffold(topBar = {
            TopAppBar(title = { Text("酷安账号与验证") }, navigationIcon = {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "返回") }
            })
        }) { padding ->
            Column(Modifier.padding(padding).padding(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text("酷安可能频繁要求人机验证，登录后也可能出现。遇到限制时可在这里验证；是否放行由服务端决定。")
                Button(onClick = { page = "login" }) {
                    Icon(Icons.AutoMirrored.Outlined.Login, null); Spacer(Modifier.width(8.dp)); Text("登录酷安")
                }
                OutlinedButton(onClick = { page = "verify" }) {
                    Icon(Icons.Outlined.VerifiedUser, null); Spacer(Modifier.width(8.dp)); Text("验证访问")
                }
            }
        }
        AnimatedVisibility(
            visible = page != "menu",
            enter = previewFadeThroughEnter(),
            exit = previewFadeThroughExit(),
            modifier = Modifier.fillMaxSize(),
        ) {
            if (subpageHolder.lastSubpage == "login") {
                ConnectorWebViewLoginScreen(ConnectorWebViewLoginConfigs.COOLAPK, actions.saveCookie, onSuccess, back)
            } else {
                CoolapkVerificationScreen(actions, onSuccess, back)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun CoolapkVerificationScreen(actions: CoolapkAccessActions, onSuccess: () -> Unit, onBack: () -> Unit) {
    DisposableEffect(Unit) { onDispose { actions.onVerificationClosed() } }
    val mountWebView = LocalOverlayTransitionSettled.current
    var challenge by remember { mutableStateOf<CoolapkAccessChallenge?>(null) }
    var status by remember { mutableStateOf("正在检查访问状态…") }
    var busy by remember { mutableStateOf(true) }
    var attempt by remember { mutableIntStateOf(0) }
    var browser by remember { mutableStateOf<WebView?>(null) }
    LaunchedEffect(attempt) {
        busy = true; challenge = null; status = "正在检查访问状态…"
        actions.prepareVerification().fold(onSuccess = {
            if (it == null) onSuccess()
            challenge = it
            status = if (it == null) "当前访问正常，无需验证" else "请按下方提示完成人机验证"
        }, onFailure = { status = if (it is ReadApiException) "暂时无法检查访问状态，请稍后重试" else it.message ?: "检查失败，请重试" })
        busy = false
    }
    val current = challenge
    LaunchedEffect(browser, current, attempt) {
        val web = browser ?: return@LaunchedEffect
        val config = current ?: return@LaunchedEffect
        while (true) {
            delay(500)
            val json = suspendCancellableCoroutine<String> { continuation ->
                web.evaluateJavascript("window.rhoValidation || null") { if (continuation.isActive) continuation.resume(it) }
            }
            val proof = (runCatching { CoreJson.Default.parseToJsonElement(json) }.getOrNull() as? JsonPrimitive)?.contentOrNull
            if (proof.isNullOrBlank()) continue
            busy = true; status = "正在确认验证结果…"
            actions.completeVerification(config, proof).fold(onSuccess = {
                status = "验证成功"; onSuccess()
            }, onFailure = { status = if (it is ReadApiException) "站点尚未接受验证结果，请重新验证后再试" else "验证尚未通过：${it.message ?: "请重试"}" })
            busy = false
            break
        }
    }
    DisposableEffect(Unit) { onDispose { browser?.stopLoading(); browser?.destroy(); browser = null } }
    Scaffold(topBar = {
        TopAppBar(title = { Text("酷安访问验证") }, navigationIcon = {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "返回") }
        }, actions = { IconButton(onClick = { if (!busy) attempt++ }, enabled = !busy) { Icon(Icons.Outlined.Refresh, "重新验证") } })
    }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            Box(Modifier.fillMaxWidth()) {
                Text(status, Modifier.padding(16.dp))
                androidx.compose.animation.AnimatedVisibility(
                    visible = busy,
                    enter = fadeIn(tween(120)),
                    exit = fadeOut(tween(140)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                }
            }
            if (current != null && mountWebView) AndroidView(
                modifier = Modifier.fillMaxWidth().weight(1f),
                factory = { context -> WebView(context).apply {
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.allowFileAccess = false
                    settings.allowContentAccess = false
                    settings.mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
                    webViewClient = object : WebViewClient() {
                        override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean = request?.isForMainFrame == true
                    }
                    browser = this
                } },
                update = { view ->
                    if (view.tag != (current to attempt)) {
                        view.tag = current to attempt
                        view.loadDataWithBaseURL("https://rho-captcha.invalid/", verificationHtml(current.captchaId), "text/html", "UTF-8", null)
                    }
                },
            )
        }
    }
}

/** The provider's official SDK performs verification; native code only receives the user's accepted result. */
private fun verificationHtml(captchaId: String): String = """
<!doctype html><html lang="zh-CN"><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<style>:root{color-scheme:light dark}body{font:16px sans-serif;padding:12px;background:Canvas;color:CanvasText}#widget{margin-top:20px}</style>
<p id="state">正在加载验证组件…</p><div id="widget"></div><script>
window.rhoValidation=null;
function show(t){document.getElementById('state').textContent=t;}
var timer=setTimeout(function(){show('加载超时，请点击右上角重新验证');},20000);
var sdk=document.createElement('script'); sdk.src='https://cstaticdun.126.net/load.min.js';
sdk.onerror=function(){clearTimeout(timer);show('加载失败，请检查网络后重试');};
sdk.onload=function(){
  initNECaptcha({captchaId:'$captchaId',element:'#widget',mode:'embed',protocol:'https',apiVersion:2,
    width:Math.min(320,innerWidth-48)+'px',lang:'zh-CN',onVerify:function(error,data){
      if(!error&&data&&data.validate){window.rhoValidation=data.validate;show('验证已完成，正在确认…');}
      else show('验证未通过，请重试');
    }},function(){clearTimeout(timer);show('请按提示完成验证');},function(){clearTimeout(timer);show('初始化失败，请重新验证');});
}; document.head.appendChild(sdk);
</script></html>
""".trimIndent()
