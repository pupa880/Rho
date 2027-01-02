package app.rho.debug

import android.os.Bundle
import android.webkit.WebView
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.rho.core.model.ThemeMode
import app.rho.core.model.WebPreviewNetworkPolicy
import app.rho.ui.audio.AudioMiniBarHost
import app.rho.ui.audio.AudioPlaybackController
import app.rho.ui.components.MarkdownText
import app.rho.ui.components.ProvideRhoMarkdownEnvironment
import app.rho.platform.installRhoImageLoader
import app.rho.ui.components.widget.LocalWidgetWebViewPool
import app.rho.ui.components.widget.RhoWidgetCard
import app.rho.ui.components.widget.RhoWidgetCardColors
import app.rho.ui.components.widget.WebNetworkPermissionDialog
import app.rho.ui.components.widget.WidgetWebViewPool
import app.rho.ui.theme.RhoTheme
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin

/**
 * Isolated debug harness verifying:
 * 1) Markdown native audio card (`![title](media/fairy_lights.wav)`) via production MarkdownText.
 * 2) `rho-widget` `<audio src="media/fairy_lights.wav">` loading & seeking from session workspace.
 * 3) Component external network permission prompt (`ASK` / `ALLOW` / `BLOCK`).
 */
class AudioAndNetworkHarnessActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        installRhoImageLoader()
        WebView.setWebContentsDebuggingEnabled(true)
        enableEdgeToEdge()
        val workspaceDir = prepareHarnessWorkspace(File(cacheDir, "audio_harness_ws"))
        val showNetworkWidget = intent.getBooleanExtra("test_network", false)
        val useDark = intent.getBooleanExtra("dark", false)
        AudioPlaybackController.attach(applicationContext)
        setContent {
            RhoTheme(themeMode = if (useDark) ThemeMode.DARK else ThemeMode.LIGHT) {
                AudioAndNetworkHarnessScreen(
                    workspaceDir = workspaceDir,
                    initialShowNetworkWidget = showNetworkWidget,
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AudioAndNetworkHarnessScreen(
    workspaceDir: File,
    initialShowNetworkWidget: Boolean,
) {
    val appContext = LocalContext.current.applicationContext
    val pool = remember(appContext) { WidgetWebViewPool(appContext) }
    var policy by remember { mutableStateOf(WebPreviewNetworkPolicy.ASK) }
    var showNetworkWidget by remember { mutableStateOf(initialShowNetworkWidget) }

    LaunchedEffect(pool, workspaceDir, policy) {
        pool.updateEnvironment(workspaceDir = workspaceDir, policy = policy)
        pool.requestActivate("harness_audio_widget")
        if (showNetworkWidget) {
            pool.requestActivate("harness_network_widget")
        }
    }
    LaunchedEffect(pool, showNetworkWidget) {
        if (showNetworkWidget) {
            pool.requestActivate("harness_network_widget")
        }
    }
    DisposableEffect(pool) {
        onDispose { pool.release() }
    }

    Scaffold(
        topBar = {
            Column(modifier = Modifier.fillMaxWidth()) {
                TopAppBar(title = { Text("音频与组件网络权限测试") })
                AudioMiniBarHost(onLocateTrack = {})
            }
        },
    ) { innerPadding ->
        ProvideRhoMarkdownEnvironment(workspaceRoot = workspaceDir) {
            CompositionLocalProvider(LocalWidgetWebViewPool provides pool) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        listOf(
                            WebPreviewNetworkPolicy.ASK to "每次询问",
                            WebPreviewNetworkPolicy.ALLOW to "始终允许",
                            WebPreviewNetworkPolicy.BLOCK to "始终禁止",
                        ).forEach { (item, label) ->
                            FilterChip(
                                selected = policy == item,
                                onClick = { policy = item },
                                label = { Text(label) },
                            )
                        }
                    }

                    Text("1. Markdown 原生音频卡片", style = MaterialTheme.typography.titleSmall)
                    MarkdownText(
                        markdown = """
                            下面是工作区音频渲染效果：

                            ![Fairy Lights Demo](media/fairy_lights.wav)
                        """.trimIndent(),
                    )

                    Text("2. rho-widget 加载工作区音频", style = MaterialTheme.typography.titleSmall)
                    RhoWidgetCard(
                        widgetKey = "harness_audio_widget",
                        code = AUDIO_WIDGET_CODE,
                        colors = RhoWidgetCardColors(
                            header = MaterialTheme.colorScheme.surfaceContainerHigh,
                            body = MaterialTheme.colorScheme.surfaceContainerLow,
                        ),
                        title = "工作区音频播放器",
                        heightHintDp = 240,
                        isStreaming = false,
                    )

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = showNetworkWidget,
                            onClick = { showNetworkWidget = !showNetworkWidget },
                            label = { Text(if (showNetworkWidget) "隐藏外网测试组件" else "挂载外网测试组件") },
                        )
                    }

                    if (showNetworkWidget) {
                        RhoWidgetCard(
                            widgetKey = "harness_network_widget",
                            code = EXTERNAL_NETWORK_WIDGET_CODE,
                            colors = RhoWidgetCardColors(
                                header = MaterialTheme.colorScheme.surfaceContainerHigh,
                                body = MaterialTheme.colorScheme.surfaceContainerLow,
                            ),
                            title = "外网图片测试组件",
                            heightHintDp = 160,
                            isStreaming = false,
                        )
                    }
                }
            }
        }
    }

    pool.pendingNetworkPrompt?.let { prompt ->
        WebNetworkPermissionDialog(
            prompt = prompt,
            onAllow = { pool.respondToNetworkPrompt(allow = true) },
            onDeny = { pool.respondToNetworkPrompt(allow = false) },
        )
    }
}

private val AUDIO_WIDGET_CODE = """
<script>
function App(){
  const ref = useRef(null);
  const [t, setT] = useState(0), [d, setD] = useState(0), [play, setPlay] = useState(false);
  useEffect(()=>{
    const a = ref.current;
    const up = ()=>setT(a.currentTime);
    const md = ()=>setD(a.duration||0);
    a.addEventListener('timeupdate',up); a.addEventListener('loadedmetadata',md);
    a.addEventListener('play',()=>setPlay(true)); a.addEventListener('pause',()=>setPlay(false));
    return ()=>{ a.removeEventListener('timeupdate',up); a.removeEventListener('loadedmetadata',md); };
  },[]);
  const toggle = ()=>{ const a=ref.current; a.paused? a.play().catch(e=>console.log('play fail',e)) : a.pause(); };
  return html`<div class="stack">
    <div class="card">
      <div class="muted">fairy_lights.wav</div>
      <audio ref=${'$'}{ref} src="media/fairy_lights.wav" preload="metadata"></audio>
      <div class="row" style="gap:8px;margin-top:8px">
        <button class="primary" onClick=${'$'}{toggle}>${'$'}{play?'⏸ 暂停':'▶ 播放'}</button>
        <span class="num muted">${'$'}{t.toFixed(1)}s / ${'$'}{d?d.toFixed(1):'?'}s</span>
      </div>
      <progress max=${'$'}{d||1} value=${'$'}{t} style="width:100%;margin-top:8px"></progress>
      <input type="range" min="0" max=${'$'}{d||1} step="0.1" value=${'$'}{t} style="width:100%"
        onInput=${'$'}{e=>{ ref.current.currentTime=+e.target.value; }} />
    </div>
  </div>`;
}
render(html`<${'$'}{App} />`, document.getElementById('app'));
</script>
""".trimIndent()

private val EXTERNAL_NETWORK_WIDGET_CODE = """
<script>
function App(){
  return html`<div class="card stack">
    <div class="muted">尝试加载外部域名资源：</div>
    <img src="https://httpbin.org/image/png" alt="external" style="max-width:100%;height:72px;object-fit:contain" />
  </div>`;
}
render(html`<${'$'}{App} />`, document.getElementById('app'));
</script>
""".trimIndent()

private fun prepareHarnessWorkspace(dir: File): File {
    val mediaDir = File(dir, "media").apply { mkdirs() }
    val wavFile = File(mediaDir, "fairy_lights.wav")
    if (!wavFile.isFile || wavFile.length() < 1024L) {
        writeSineChordWav(wavFile, durationSeconds = 4, sampleRate = 22050)
    }
    return dir
}

private fun writeSineChordWav(file: File, durationSeconds: Int, sampleRate: Int) {
    val numSamples = durationSeconds * sampleRate
    val dataSize = numSamples * 2
    val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
        put("RIFF".toByteArray(Charsets.US_ASCII))
        putInt(36 + dataSize)
        put("WAVE".toByteArray(Charsets.US_ASCII))
        put("fmt ".toByteArray(Charsets.US_ASCII))
        putInt(16)
        putShort(1) // PCM
        putShort(1) // mono
        putInt(sampleRate)
        putInt(sampleRate * 2)
        putShort(2)
        putShort(16)
        put("data".toByteArray(Charsets.US_ASCII))
        putInt(dataSize)
    }.array()
    FileOutputStream(file).use { out ->
        out.write(header)
        val pcm = ByteArray(dataSize)
        var idx = 0
        for (i in 0 until numSamples) {
            val sec = i.toDouble() / sampleRate.toDouble()
            val env = when {
                sec < 0.05 -> sec / 0.05
                sec > durationSeconds - 0.1 -> (durationSeconds - sec) / 0.1
                else -> 1.0
            }.coerceIn(0.0, 1.0)
            val s = (sin(2.0 * PI * 440.0 * sec) * 0.5 + sin(2.0 * PI * 554.37 * sec) * 0.35) * env
            val sample = (s * 12000.0).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
            pcm[idx++] = (sample and 0xFF).toByte()
            pcm[idx++] = ((sample shr 8) and 0xFF).toByte()
        }
        out.write(pcm)
    }
}
