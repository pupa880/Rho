package app.rho.debug

import android.os.Bundle
import android.webkit.WebView
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import app.rho.ui.components.MarkdownText
import app.rho.ui.components.imageReferer
import app.rho.ui.components.installRhoImageLoader
import app.rho.ui.components.widget.LocalWidgetWebViewPool
import app.rho.ui.components.widget.RhoWidgetCard
import app.rho.ui.components.widget.WidgetWebViewPool
import app.rho.ui.theme.RhoTheme
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Isolates actual production rendering without creating conversations or calling an LLM. */
class MediaRegressionHarnessActivity : ComponentActivity() {
    private var networkReport by mutableStateOf("正在验证图片请求…")
    private val imageUrl = "https://wx1.sinaimg.cn/mw2000/006Kf4xYly1ikbuyyjzphj30u01hcu0x.jpg"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        installRhoImageLoader()
        WebView.setWebContentsDebuggingEnabled(true)
        val imageMode = intent.getBooleanExtra("images", false)
        val pool = WidgetWebViewPool(this)
        setContent {
            RhoTheme {
                Surface(Modifier.fillMaxSize()) {
                    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
                        if (imageMode) {
                            Text(networkReport, Modifier.padding(12.dp))
                            LazyColumn(Modifier.weight(1f)) {
                                item {
                                    MarkdownText("""独立图片（点图打开全屏）：

![微博配图]($imageUrl "referer: https://weibo.com/")

行内图片：前文 ![配图]($imageUrl "referer: https://weibo.com/") 后文。

引用式图片：

![引用配图][photo]

[photo]: $imageUrl "referer: https://weibo.com/"
""", Modifier.padding(12.dp))
                                }
                            }
                        } else {
                            WidgetMetrics(pool)
                            CompositionLocalProvider(LocalWidgetWebViewPool provides pool) {
                                LaunchedEffect(Unit) { pool.requestActivate("media-regression") }
                                LazyColumn(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                                    item { Text("上方列表标记", Modifier.padding(vertical = 16.dp)) }
                                    item {
                                        RhoWidgetCard(widgetKey = "media-regression", code = longWidget,
                                            headerColor = MaterialTheme.colorScheme.surface,
                                            bodyColor = MaterialTheme.colorScheme.surface)
                                    }
                                    item { Text("下方列表标记", Modifier.padding(vertical = 16.dp)) }
                                    item { Spacer(Modifier.height(600.dp)) }
                                }
                            }
                        }
                    }
                }
            }
        }
        if (imageMode) checkImageRequests()
    }

    @Composable
    private fun WidgetMetrics(pool: WidgetWebViewPool) {
        var metrics by remember { mutableStateOf("正在加载长 Widget…") }
        LaunchedEffect(pool) {
            while (true) {
                delay(250)
                val view = pool.slots.firstOrNull()?.webView ?: continue
                metrics = "原生滚动 ${view.scrollX}, ${view.scrollY} · 高度 ${view.height}px"
            }
        }
        Text("长 Widget 回归测试\n$metrics", Modifier.padding(12.dp))
    }

    private fun checkImageRequests() {
        lifecycleScope.launch {
            val loader = SingletonImageLoader.get(this@MediaRegressionHarnessActivity)
            val lines = mutableListOf<String>()
            for (ref in listOf("https://weibo.com/", null, "https://weibo.com/")) {
                val request = ImageRequest.Builder(this@MediaRegressionHarnessActivity)
                    .data(imageUrl).imageReferer(imageUrl, ref).size(128).build()
                val result = loader.execute(request)
                val success = result is SuccessResult
                lines += "${if (ref == null) "无 Referer" else "带 Referer"}: ${if (success) "成功" else "失败"}"
                networkReport = lines.joinToString("\n")
                withContext(Dispatchers.IO) {
                    File(filesDir, "media-rendering-regression.txt").writeText(networkReport)
                }
            }
        }
    }

    private val longWidget = """
<div id="app" class="stack" style="padding:12px">
  <h2>长 Widget 顶部完整性标记</h2>
  <p>短距离上下拖动后，本行和标题应保持完整。</p>
  <label>滑块 <input type="range" min="0" max="100" value="30"></label>
  <label>输入框 <input type="text" placeholder="检查键盘避让"></label>
  <div data-interactive style="touch-action:pan-y;height:110px;overflow:auto;border:1px solid var(--border)">
    <div style="height:350px;padding:8px">局部滚动区域顶部</div><p>局部滚动区域底部</p>
  </div>
  ${(1..16).joinToString("\n") { "<section style='height:90px;border-bottom:1px solid var(--border)'><h3>区块 $it</h3><p>外层列表滚动测试</p></section>" }}
  <label>底部输入框 <input type="text" placeholder="检查底部键盘避让"></label>
  <p>长 Widget 结束标记</p>
</div>
""".trimIndent()
}
