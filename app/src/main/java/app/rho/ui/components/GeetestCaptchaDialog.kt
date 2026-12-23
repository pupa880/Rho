package app.rho.ui.components

import android.annotation.SuppressLint
import android.os.Handler
import android.os.Looper
import android.webkit.JavascriptInterface
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.rho.core.protocol.BiliGeetestChallenge
import app.rho.core.protocol.BiliGeetestResult
import java.util.concurrent.atomic.AtomicBoolean

private const val GEETEST_MOBILE_UA =
    "Mozilla/5.0 (Linux; Android 10; SM-G975F) AppleWebKit/537.36 (KHTML, like Gecko) " +
        "Chrome/91.0.4472.101 Mobile Safari/537.36"

private const val GEETEST_JS_URL = "https://static.geetest.com/static/js/fullpage.0.0.0.js"
private const val GEETEST_CONFIG_URL = "https://api.geetest.com/gettype.php"

/**
 * Geetest v3 human-verification dialog modeled after PiliPlus's `GeetestWebviewDialog`.
 * Loads Geetest's official `fullpage.0.0.0.js` inside an isolated WebView and returns
 * the validated `(challenge, validate, seccode)` tuple via JavascriptInterface.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun GeetestCaptchaDialog(
    challenge: BiliGeetestChallenge,
    onResult: (BiliGeetestResult) -> Unit,
    onError: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    val finished = remember(challenge) { AtomicBoolean(false) }
    var isReady by remember(challenge) { mutableStateOf(false) }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }

    val html = remember(challenge.gt, challenge.challenge) {
        buildGeetestHtml(challenge.gt, challenge.challenge)
    }

    DisposableEffect(challenge) {
        onDispose {
            webViewRef?.apply {
                stopLoading()
                removeJavascriptInterface("RhoGeetest")
                destroy()
            }
            webViewRef = null
        }
    }

    Dialog(
        onDismissRequest = {
            if (finished.compareAndSet(false, true)) onDismiss()
        },
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnClickOutside = false,
        ),
    ) {
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 4.dp,
            modifier = Modifier
                .fillMaxWidth(0.94f)
                .height(480.dp),
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 18.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "人机验证",
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(
                        onClick = {
                            if (finished.compareAndSet(false, true)) onDismiss()
                        },
                    ) {
                        Icon(Icons.Outlined.Close, contentDescription = "关闭")
                    }
                }
                HorizontalDivider()
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentAlignment = Alignment.Center,
                ) {
                    AndroidView(
                        modifier = Modifier.fillMaxSize(),
                        factory = { ctx ->
                            WebView(ctx).apply {
                                clearCache(true)
                                settings.apply {
                                    javaScriptEnabled = true
                                    domStorageEnabled = false
                                    allowFileAccess = false
                                    allowContentAccess = false
                                    cacheMode = WebSettings.LOAD_NO_CACHE
                                    mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                                    userAgentString = GEETEST_MOBILE_UA
                                    useWideViewPort = true
                                    loadWithOverviewMode = true
                                }
                                isHorizontalScrollBarEnabled = false
                                isVerticalScrollBarEnabled = false
                                overScrollMode = WebView.OVER_SCROLL_NEVER
                                webViewClient = WebViewClient()
                                addJavascriptInterface(
                                    GeetestJsBridge(
                                        onReady = {
                                            mainHandler.post { isReady = true }
                                        },
                                        onSuccess = { validate, seccode, geeChallenge ->
                                            mainHandler.post {
                                                if (!finished.compareAndSet(false, true)) return@post
                                                if (validate.isBlank() || seccode.isBlank() || geeChallenge.isBlank()) {
                                                    onError("人机验证结果不完整，请重试")
                                                } else {
                                                    onResult(
                                                        BiliGeetestResult(
                                                            challenge = geeChallenge,
                                                            validate = validate,
                                                            seccode = seccode,
                                                            recaptchaToken = challenge.recaptchaToken,
                                                        ),
                                                    )
                                                }
                                            }
                                        },
                                        onError = { msg ->
                                            mainHandler.post {
                                                if (finished.compareAndSet(false, true)) {
                                                    onError(msg.ifBlank { "加载人机验证失败，请稍后重试或使用扫码登录" })
                                                }
                                            }
                                        },
                                        onClose = {
                                            mainHandler.post {
                                                if (finished.compareAndSet(false, true)) onDismiss()
                                            }
                                        },
                                    ),
                                    "RhoGeetest",
                                )
                                loadDataWithBaseURL(
                                    "https://passport.bilibili.com/",
                                    html,
                                    "text/html",
                                    "UTF-8",
                                    null,
                                )
                                webViewRef = this
                            }
                        },
                    )
                    if (!isReady) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(32.dp),
                            strokeWidth = 3.dp,
                        )
                    }
                }
            }
        }
    }
}

private class GeetestJsBridge(
    private val onReady: () -> Unit,
    private val onSuccess: (validate: String, seccode: String, challenge: String) -> Unit,
    private val onError: (String) -> Unit,
    private val onClose: () -> Unit,
) {
    @JavascriptInterface
    fun notifyReady() = onReady()

    @JavascriptInterface
    fun notifySuccess(validate: String?, seccode: String?, challenge: String?) {
        onSuccess(validate.orEmpty(), seccode.orEmpty(), challenge.orEmpty())
    }

    @JavascriptInterface
    fun notifyError(message: String?) = onError(message.orEmpty())

    @JavascriptInterface
    fun notifyClose() = onClose()
}

private fun buildGeetestHtml(gt: String, challenge: String): String {
    val safeGt = escapeJsString(gt)
    val safeChallenge = escapeJsString(challenge)
    val ts = System.currentTimeMillis()
    val js = """
        var C, S, T, t;
        T = function() {
            if (C && S && !t) {
                t = Geetest(C)
                    .onSuccess(function() {
                        var v = t.getValidate() || {};
                        window.RhoGeetest.notifySuccess(
                            v.geetest_validate || "",
                            v.geetest_seccode || "",
                            v.geetest_challenge || ""
                        );
                    })
                    .onError(function(o) {
                        window.RhoGeetest.notifyError(typeof o === "string" ? o : JSON.stringify(o));
                    })
                    .onClose(function() {
                        window.RhoGeetest.notifyClose();
                    });
                t.onReady(function() {
                    window.RhoGeetest.notifyReady();
                    t.verify();
                });
            }
        };
        window.geetest_$ts = function(d) {
            if (!d || d.status !== "success") {
                window.RhoGeetest.notifyError("验证码初始化失败");
                return;
            }
            C = Object.assign({
                gt: "$safeGt",
                challenge: "$safeChallenge",
                offline: false,
                new_captcha: true,
                product: "bind",
                width: "100%",
                https: true,
                protocol: "https://"
            }, d.data);
            T();
        };
        function G() { S = 1; T(); }
        function E() {
            document.getElementById("E").textContent = "人机验证加载失败";
            window.RhoGeetest.notifyError("人机验证脚本加载失败，请检查网络或改用扫码登录");
        }
    """.trimIndent()

    return """
        <!DOCTYPE html>
        <html>
        <head>
            <meta charset="utf-8" />
            <meta name="viewport" content="width=device-width, initial-scale=1.0, maximum-scale=1.0, user-scalable=no" />
            <style>
                html, body { margin: 0; padding: 0; width: 100%; height: 100%; background: transparent; }
                #E { position: fixed; inset: 0; display: flex; align-items: center; justify-content: center; color: #d32f2f; font-size: 14px; padding: 16px; text-align: center; }
            </style>
        </head>
        <body>
            <div id="E"></div>
            <script>$js</script>
            <script src="$GEETEST_JS_URL" onload="G()" onerror="E()"></script>
            <script src="$GEETEST_CONFIG_URL?gt=$safeGt&callback=geetest_$ts" onerror="E()"></script>
        </body>
        </html>
    """.trimIndent()
}

private fun escapeJsString(raw: String): String = buildString(raw.length) {
    for (ch in raw) {
        when (ch) {
            '\\' -> append("\\\\")
            '"' -> append("\\\"")
            '\'' -> append("\\'")
            '\n' -> append("\\n")
            '\r' -> append("\\r")
            '<' -> append("\\u003C")
            '>' -> append("\\u003E")
            else -> append(ch)
        }
    }
}
