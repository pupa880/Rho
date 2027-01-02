package app.rho.debug

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import app.rho.core.data.BuiltInToolExecutor
import app.rho.core.data.ToolExecutionRequest
import app.rho.core.model.BuiltInToolId
import app.rho.core.model.ContentBlock
import app.rho.core.model.ToolCallStatus
import app.rho.core.protocol.llm.ToolCallInvocation
import app.rho.core.protocol.cli.VirtualCliRouter
import app.rho.core.protocol.cli.VirtualCliToolDefinition
import app.rho.core.protocol.connectors.web.WebToolClient
import app.rho.core.protocol.workspace.WorkspaceFs
import app.rho.ui.components.ToolCallCompactRow
import app.rho.platform.AndroidDeviceDriver
import app.rho.platform.AndroidImageToolDriver
import app.rho.platform.AndroidPdfToolDriver
import app.rho.ui.theme.RhoTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.io.ByteArrayOutputStream
import java.io.File

private const val TAG = "ToolThreadingHarness"

private data class CaseMetrics(
    val title: String,
    val passed: Boolean,
    val durationMs: Long,
    val uiFramesDuringCall: Int,
    val maxFrameGapMs: Long,
    val detail: String,
)

/**
 * Debug-only on-device verification harness measuring UI main-thread responsiveness
 * (live Compose frame gaps + real [ToolCallCompactRow]) while executing real heavy built-in tools
 * (`pdftotext`, `pdf2img`, `timeout pdftotext`, `magick`, `rg`, parallel calls, clipboard) directly
 * from `lifecycleScope` (`Dispatchers.Main.immediate`).
 */
class ToolThreadingHarnessActivity : ComponentActivity() {
    private var statusText by mutableStateOf("正在准备 30 页 PDF 与大图测试数据…")
    private var activeToolBlock by mutableStateOf<ContentBlock.ToolCallBlock?>(null)
    private var results by mutableStateOf<List<CaseMetrics>>(emptyList())
    private var liveFrameCount by mutableIntStateOf(0)
    private var liveMaxFrameGapMs by mutableLongStateOf(0L)

    @Volatile
    private var measuringWindow = false

    @Volatile
    private var windowFrames = 0

    @Volatile
    private var windowMaxGapMs = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            LaunchedEffect(Unit) {
                var prevNanos = 0L
                while (isActive) {
                    withFrameNanos { now ->
                        if (prevNanos != 0L) {
                            val gapMs = (now - prevNanos) / 1_000_000L
                            liveFrameCount++
                            if (gapMs > liveMaxFrameGapMs) liveMaxFrameGapMs = gapMs
                            if (measuringWindow) {
                                windowFrames++
                                if (gapMs > windowMaxGapMs) windowMaxGapMs = gapMs
                            }
                        }
                        prevNanos = now
                    }
                }
            }

            RhoTheme {
                Surface(Modifier.fillMaxSize()) {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxSize()
                            .statusBarsPadding()
                            .navigationBarsPadding()
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        item {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(20.dp),
                                    strokeWidth = 2.2.dp,
                                )
                                Column {
                                    Text(
                                        text = "工具调用主线程流畅度真机验证",
                                        style = MaterialTheme.typography.titleMedium,
                                    )
                                    Text(
                                        text = "UI 帧计数: $liveFrameCount · 窗口最大帧间隔: ${liveMaxFrameGapMs}ms",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                        item {
                            Text(
                                text = statusText,
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                        activeToolBlock?.let { blk ->
                            item {
                                ToolCallCompactRow(
                                    tool = blk,
                                    onClick = {},
                                    liveTimerEnabled = true,
                                )
                            }
                        }
                        if (results.isNotEmpty()) {
                            item { HorizontalDivider() }
                            items(results) { item ->
                                Column(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    Text(
                                        text = "${if (item.passed) "PASS" else "FAIL"} · ${item.title}",
                                        style = MaterialTheme.typography.titleSmall,
                                        color = if (item.passed) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            MaterialTheme.colorScheme.error
                                        },
                                    )
                                    Text(
                                        text = "耗时 ${item.durationMs}ms · 期间UI帧 ${item.uiFramesDuringCall} · 最大帧间隔 ${item.maxFrameGapMs}ms",
                                        style = MaterialTheme.typography.bodySmall,
                                    )
                                    Text(
                                        text = item.detail,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
        runHarness()
    }

    private fun runHarness() {
        // Deliberately launched on lifecycleScope (Dispatchers.Main.immediate), identical to viewModelScope!
        lifecycleScope.launch {
            val wsDir = File(cacheDir, "tool_threading_harness_ws").apply {
                deleteRecursively()
                mkdirs()
            }
            val ws = WorkspaceFs(wsDir)
            withContext(Dispatchers.IO) {
                generateDensePdf(ws.resolve("uploads/dense_30p.pdf"), pageCount = 30)
                generateLargeImage(ws.resolve("uploads/photo_2000.png"), width = 2000, height = 2000)
                ws.writeText(
                    "notes.txt",
                    (1..2000).joinToString("\n") { i -> "Line $i: Rho workspace search payload token_$i" },
                )
            }

            // Let initial Compose frame settle before measuring tool calls.
            delay(250L)
            liveMaxFrameGapMs = 0L

            val router = VirtualCliRouter(
                connectors = emptyList(),
                pdfDriver = AndroidPdfToolDriver(applicationContext),
                imageDriver = AndroidImageToolDriver,
            )
            val executor = BuiltInToolExecutor(
                webToolClient = WebToolClient(OkHttpClient()),
                cliRouter = router,
            )
            val deviceDriver = AndroidDeviceDriver(applicationContext)

            val collected = mutableListOf<CaseMetrics>()

            suspend fun runToolCase(
                title: String,
                command: String,
                verify: (output: String, isError: Boolean) -> Pair<Boolean, String>,
            ) {
                statusText = "正在执行：$title"
                activeToolBlock = ContentBlock.ToolCallBlock(
                    id = title,
                    name = VirtualCliToolDefinition.RUN_COMMAND_NAME,
                    arguments = """{"command":"$command"}""",
                    status = ToolCallStatus.RUNNING,
                    durationMs = 0L,
                )
                windowFrames = 0
                windowMaxGapMs = 0L
                measuringWindow = true
                val t0 = System.currentTimeMillis()
                // Called directly on Main thread — BuiltInToolExecutor/VirtualCliRouter must dispatch off Main!
                val res = executor.execute(
                    ToolExecutionRequest(
                        invocation = ToolCallInvocation(
                            id = title,
                            name = VirtualCliToolDefinition.RUN_COMMAND_NAME,
                            arguments = """{"command":"$command"}""",
                        ),
                        activeWebProvider = null,
                        defaultUserAgent = "RhoHarness/1.0",
                        enabledTools = setOf(BuiltInToolId.WORKSPACE),
                        connectorContextFor = { error("no connector") },
                        workspaceFs = ws,
                    ),
                )
                val elapsed = (System.currentTimeMillis() - t0).coerceAtLeast(1L)
                measuringWindow = false
                val frames = windowFrames
                val maxGap = windowMaxGapMs

                val (ok, detail) = verify(res.protocolResult.output, res.isError)
                val noFreeze = maxGap < 120L
                val passed = ok && noFreeze
                val metric = CaseMetrics(
                    title = title,
                    passed = passed,
                    durationMs = elapsed,
                    uiFramesDuringCall = frames,
                    maxFrameGapMs = maxGap,
                    detail = if (noFreeze) detail else "$detail [UI FREEZE maxGap=${maxGap}ms]",
                )
                collected.add(metric)
                results = collected.toList()
                activeToolBlock = activeToolBlock?.copy(
                    status = if (passed) ToolCallStatus.DONE else ToolCallStatus.ERROR,
                    durationMs = elapsed,
                )
                Log.i(TAG, "${if (passed) "PASS" else "FAIL"} $title | dur=${elapsed}ms frames=$frames maxGap=${maxGap}ms | ${metric.detail}")
                delay(120L)
            }

            runToolCase(
                title = "pdftotext 冷启(1-10页)",
                command = "pdftotext uploads/dense_30p.pdf --pages 1-10 --limit 4000",
            ) { out, err ->
                val ok = !err && out.contains("Page 1 / 30") && out.contains("Benchmark line")
                ok to "len=${out.length}, err=$err"
            }

            runToolCase(
                title = "pdftotext 热启(11-30页)",
                command = "pdftotext uploads/dense_30p.pdf --pages 11-30 --limit 4000",
            ) { out, err ->
                val ok = !err && out.contains("Page 11 / 30") && out.contains("Truncated")
                ok to "len=${out.length}, err=$err"
            }

            runToolCase(
                title = "pdf2img 渲染3页(150dpi)",
                command = "pdf2img uploads/dense_30p.pdf --pages 1-3 --dpi 150",
            ) { out, err ->
                val ok = !err && out.contains("Rendered 3 page(s)") && ws.resolve("pdf_pages/dense_30p_p3.png").isFile
                ok to out.lineSequence().firstOrNull().orEmpty()
            }

            runToolCase(
                title = "timeout 60ms pdftotext 取消测试",
                command = "timeout 60ms pdftotext uploads/dense_30p.pdf --pages 1-30",
            ) { out, err ->
                val timedOutOrFast = (err && out.contains("timed out")) || (!err && out.contains("Page 1 / 30"))
                timedOutOrFast to out.lineSequence().firstOrNull().orEmpty()
            }

            runToolCase(
                title = "magick 2000x2000 缩放转JPG",
                command = "magick uploads/photo_2000.png -resize 600x600 -quality 85 out.jpg",
            ) { out, err ->
                val ok = !err && ws.resolve("out.jpg").isFile
                ok to out.trim()
            }

            runToolCase(
                title = "rg 工作区正则搜索",
                command = "rg token_1999 notes.txt",
            ) { out, err ->
                val ok = !err && out.contains("token_1999")
                ok to out.trim()
            }

            // Parallel multi-tool batch directly from Main thread
            statusText = "正在执行：并发 3 工具（pdftotext + magick + rg）"
            windowFrames = 0
            windowMaxGapMs = 0L
            measuringWindow = true
            val p0 = System.currentTimeMillis()
            val batch = coroutineScope {
                listOf(
                    "pdftotext uploads/dense_30p.pdf --pages 1-15 --limit 2000",
                    "magick uploads/photo_2000.png -resize 800x800 out_par.jpg",
                    "rg token_1500 notes.txt",
                ).mapIndexed { idx, cmd ->
                    async {
                        executor.execute(
                            ToolExecutionRequest(
                                invocation = ToolCallInvocation("par_$idx", VirtualCliToolDefinition.RUN_COMMAND_NAME, """{"command":"$cmd"}"""),
                                activeWebProvider = null,
                                defaultUserAgent = "RhoHarness/1.0",
                                enabledTools = setOf(BuiltInToolId.WORKSPACE),
                                connectorContextFor = { error("no connector") },
                                workspaceFs = ws,
                            ),
                        )
                    }
                }.awaitAll()
            }
            val pDur = (System.currentTimeMillis() - p0).coerceAtLeast(1L)
            measuringWindow = false
            val pOk = batch.all { !it.isError } && windowMaxGapMs < 120L
            collected.add(
                CaseMetrics(
                    title = "并发3工具(pdftotext+magick+rg)",
                    passed = pOk,
                    durationMs = pDur,
                    uiFramesDuringCall = windowFrames,
                    maxFrameGapMs = windowMaxGapMs,
                    detail = "allOk=${batch.all { !it.isError }}, sizes=${batch.map { it.protocolResult.output.length }}",
                )
            )
            results = collected.toList()
            Log.i(TAG, "${if (pOk) "PASS" else "FAIL"} parallel3 | dur=${pDur}ms frames=$windowFrames maxGap=${windowMaxGapMs}ms")

            // Verify clipboard safety from Dispatchers.IO
            val clipStart = System.currentTimeMillis()
            val clipRes = withContext(Dispatchers.IO) {
                deviceDriver.writeClipboard("rho-threading-check").mapCatching {
                    deviceDriver.readClipboard().getOrThrow()
                }
            }
            val clipDur = (System.currentTimeMillis() - clipStart).coerceAtLeast(1L)
            val clipOk = clipRes.isSuccess && clipRes.getOrNull()?.text == "rho-threading-check"
            collected.add(
                CaseMetrics(
                    title = "后台线程剪贴板安全调度",
                    passed = clipOk,
                    durationMs = clipDur,
                    uiFramesDuringCall = 0,
                    maxFrameGapMs = 0L,
                    detail = clipRes.fold({ "text=${it.text}" }, { "err=${it.message}" }),
                )
            )
            results = collected.toList()
            Log.i(TAG, "${if (clipOk) "PASS" else "FAIL"} clipboard | dur=${clipDur}ms | ${collected.last().detail}")

            val allPassed = collected.all { it.passed }
            statusText = if (allPassed) {
                "全部 ${collected.size} 项真机验证通过（全局最大帧间隔 ${liveMaxFrameGapMs}ms）"
            } else {
                "部分失败：${collected.count { it.passed }}/${collected.size} 通过（最大帧间隔 ${liveMaxFrameGapMs}ms）"
            }
            Log.i(TAG, "SUMMARY: $statusText")
            withContext(Dispatchers.IO) {
                val report = buildString {
                    appendLine(statusText)
                    for (m in collected) {
                        appendLine("${if (m.passed) "PASS" else "FAIL"} | ${m.title} | dur=${m.durationMs}ms | frames=${m.uiFramesDuringCall} | maxGap=${m.maxFrameGapMs}ms | ${m.detail}")
                    }
                }
                File(cacheDir, "tool_threading_harness_report.txt").writeText(report)
            }
        }
    }

    private fun generateDensePdf(outFile: File, pageCount: Int) {
        outFile.parentFile?.mkdirs()
        val doc = PdfDocument()
        val paint = Paint().apply {
            color = Color.BLACK
            textSize = 11f
            isAntiAlias = true
        }
        try {
            for (p in 1..pageCount) {
                val pageInfo = PdfDocument.PageInfo.Builder(595, 842, p).create()
                val page = doc.startPage(pageInfo)
                val canvas = page.canvas
                canvas.drawColor(Color.WHITE)
                var y = 36f
                canvas.drawText("Rho PDF Threading Benchmark — Page $p / $pageCount", 32f, y, paint)
                y += 18f
                for (line in 1..42) {
                    canvas.drawText(
                        "Benchmark line $line on page $p: verifying AndroidPdfToolDriver runs smoothly off main thread.",
                        32f,
                        y,
                        paint,
                    )
                    y += 18f
                }
                doc.finishPage(page)
            }
            outFile.outputStream().use { doc.writeTo(it) }
        } finally {
            doc.close()
        }
    }

    private fun generateLargeImage(outFile: File, width: Int, height: Int) {
        outFile.parentFile?.mkdirs()
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(bmp)
            canvas.drawColor(Color.rgb(30, 80, 140))
            val paint = Paint().apply {
                color = Color.WHITE
                strokeWidth = 6f
            }
            for (i in 0 until width step 100) {
                canvas.drawLine(i.toFloat(), 0f, i.toFloat(), height.toFloat(), paint)
                canvas.drawLine(0f, i.toFloat(), width.toFloat(), i.toFloat(), paint)
            }
            val bos = ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.PNG, 100, bos)
            outFile.writeBytes(bos.toByteArray())
        } finally {
            bmp.recycle()
        }
    }
}
