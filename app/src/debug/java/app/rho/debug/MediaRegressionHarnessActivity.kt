package app.rho.debug

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Bundle
import android.webkit.WebView
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import app.rho.ui.components.MarkdownProseChunk
import app.rho.ui.components.MarkdownText
import app.rho.ui.components.ProvideRhoMarkdownEnvironment
import app.rho.platform.imageReferer
import app.rho.platform.installRhoImageLoader
import app.rho.ui.components.markdown.MarkdownImageCard
import app.rho.ui.components.markdown.MarkdownRenderChunk
import app.rho.ui.components.markdown.splitMarkdownIntoRenderChunks
import app.rho.ui.components.widget.LocalWidgetWebViewPool
import app.rho.ui.components.widget.RhoWidgetCard
import app.rho.ui.components.widget.RhoWidgetCardColors
import app.rho.ui.components.widget.WidgetWebViewPool
import app.rho.ui.theme.RhoTheme
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import java.io.File
import java.io.FileOutputStream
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
        val manyImagesMode = intent.getBooleanExtra("many_images", false)
        val pool = WidgetWebViewPool(this)
        setContent {
            RhoTheme {
                Surface(Modifier.fillMaxSize()) {
                    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
                        if (manyImagesMode) {
                            ManyImagesStressHarness(cacheDir = cacheDir)
                        } else if (imageMode) {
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
                                        RhoWidgetCard(
                                            widgetKey = "media-regression",
                                            code = longWidget,
                                            colors = RhoWidgetCardColors(
                                                header = MaterialTheme.colorScheme.surface,
                                                body = MaterialTheme.colorScheme.surface,
                                            ),
                                        )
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

private data class ManyImagesFixture(
    val workspaceDir: File,
    val chunks: List<MarkdownRenderChunk>,
    val imageChunkCount: Int,
)

@Composable
private fun ManyImagesStressHarness(cacheDir: File) {
    val fixture by produceState<ManyImagesFixture?>(initialValue = null, key1 = cacheDir) {
        value = withContext(Dispatchers.IO) { buildManyImagesFixture(cacheDir) }
    }
    val current = fixture
    if (current == null) {
        Text("正在生成 30 张高分辨率测试图…", Modifier.padding(16.dp))
        return
    }
    Text(
        text = "多图渲染压测：共 ${current.chunks.size} 个虚拟化块（图片块 ${current.imageChunkCount}）",
        style = MaterialTheme.typography.titleSmall,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
    )
    ProvideRhoMarkdownEnvironment(workspaceRoot = current.workspaceDir) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            itemsIndexed(
                items = current.chunks,
                key = { idx, chunk -> "$idx:${chunk.javaClass.simpleName}" },
                contentType = { _, chunk -> chunk.javaClass.simpleName },
            ) { _, chunk ->
                when (chunk) {
                    is MarkdownRenderChunk.ImageBlock -> MarkdownImageCard(
                        url = chunk.url,
                        alt = chunk.alt,
                        isStreaming = false,
                        referer = chunk.referer,
                    )

                    is MarkdownRenderChunk.Prose -> MarkdownProseChunk(
                        markdown = chunk.markdown,
                        isStreaming = false,
                    )

                    else -> Unit
                }
            }
        }
    }
}

private fun buildManyImagesFixture(cacheDir: File): ManyImagesFixture {
    val dir = File(cacheDir, "many_image_harness_v1").apply { mkdirs() }
    val palette = intArrayOf(
        Color.rgb(52, 108, 176),
        Color.rgb(46, 139, 107),
        Color.rgb(176, 98, 52),
        Color.rgb(122, 74, 168),
        Color.rgb(168, 66, 92),
    )
    val specs = listOf(
        2400 to 1600,
        1600 to 2400,
        2800 to 1200,
        2000 to 2000,
    )
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 140f
        textAlign = Paint.Align.CENTER
    }
    val md = buildString {
        appendLine("## 30 张高分辨率图片连续返回测试")
        appendLine()
        appendLine("下面模拟 LLM 一次输出 30 张 2K–3K 分辨率图片（横图、竖图、宽图、方图交替），验证虚拟化与降采样流畅度。")
        appendLine()
        for (i in 1..30) {
            val file = File(dir, "img_%02d.jpg".format(i))
            if (!file.isFile || file.length() == 0L) {
                val (w, h) = specs[(i - 1) % specs.size]
                val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(bmp)
                canvas.drawColor(palette[(i - 1) % palette.size])
                canvas.drawText("#$i  ${w}x${h}", w / 2f, h / 2f + 40f, paint)
                FileOutputStream(file).use { out ->
                    bmp.compress(Bitmap.CompressFormat.JPEG, 85, out)
                }
                bmp.recycle()
            }
            if (i % 6 == 1) {
                appendLine("### 第 ${(i - 1) / 6 + 1} 组图片")
                appendLine()
            }
            appendLine("![测试图 #$i](${file.name})")
        }
        appendLine()
        appendLine("末尾验证失效图片占位：")
        appendLine("![不存在的图](https://127.0.0.1:1/missing.png)")
    }
    val chunks = splitMarkdownIntoRenderChunks(md, useCache = false)
    val imageCount = chunks.count { it is MarkdownRenderChunk.ImageBlock }
    return ManyImagesFixture(dir, chunks, imageCount)
}
