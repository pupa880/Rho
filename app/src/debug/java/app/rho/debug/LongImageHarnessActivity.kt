package app.rho.debug

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Bundle
import android.util.Base64
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import app.rho.core.protocol.tools.ImageReader
import app.rho.core.protocol.cli.VirtualCliRouter
import app.rho.core.protocol.workspace.WorkspaceFs
import app.rho.platform.AndroidImageCompressor
import app.rho.platform.AndroidImageToolDriver
import app.rho.ui.theme.RhoTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.io.File

/**
 * Debug-only on-device verification harness exercising real Android [BitmapRegionDecoder] via
 * [AndroidImageToolDriver], [ImageReader] auto-slicing/pagination, and `file`/`identify`/`magick`/`convert`.
 */
class LongImageHarnessActivity : ComponentActivity() {
    private var reportText by mutableStateOf("正在运行长图与 magick 真机自测…")
    private var previewSlices by mutableStateOf<List<Pair<String, ImageBitmap>>>(emptyList())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            RhoTheme {
                Surface(Modifier.fillMaxSize()) {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxSize()
                            .statusBarsPadding()
                            .navigationBarsPadding()
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        item {
                            Text(
                                text = "长图切片 & ImageMagick 真机验证",
                                style = MaterialTheme.typography.titleMedium,
                            )
                        }
                        item {
                            Text(
                                text = reportText,
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        if (previewSlices.isNotEmpty()) {
                            item { HorizontalDivider() }
                            itemsIndexed(previewSlices) { _, (label, bmp) ->
                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(label, style = MaterialTheme.typography.labelMedium)
                                    Row(Modifier.fillMaxWidth()) {
                                        Image(
                                            bitmap = bmp,
                                            contentDescription = label,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .height(260.dp),
                                            contentScale = ContentScale.Fit,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        runChecks()
    }

    private fun runChecks() {
        lifecycleScope.launch {
            val (report, previews) = withContext(Dispatchers.IO) {
                executeVerification()
            }
            reportText = report
            previewSlices = previews
            withContext(Dispatchers.IO) {
                File(cacheDir, "long_image_harness_report.txt").writeText(report)
            }
        }
    }

    private suspend fun executeVerification(): Pair<String, List<Pair<String, ImageBitmap>>> {
        val wsDir = File(cacheDir, "long_img_harness_ws").apply {
            deleteRecursively()
            mkdirs()
        }
        val ws = WorkspaceFs(wsDir)
        val pushed = File(cacheDir, "kpl_sched.jpg")
        val sourceLabel: String
        if (pushed.isFile && pushed.length() > 1000L) {
            ws.writeBytes("sched.jpg", pushed.readBytes())
            sourceLabel = "real pushed kpl_sched.jpg (${pushed.length()}B)"
        } else {
            ws.writeBytes("sched.jpg", generateSyntheticLongJpeg())
            sourceLabel = "synthetic 750x7994 jpeg"
        }

        val reader = ImageReader(
            httpClient = OkHttpClient(),
            compressor = AndroidImageCompressor,
            imageDriver = AndroidImageToolDriver,
        )
        val router = VirtualCliRouter(
            connectors = emptyList(),
            imageDriver = AndroidImageToolDriver,
        )

        val log = StringBuilder()
        log.appendLine("Source: $sourceLabel")

        val batch1 = reader.read("sched.jpg", "HarnessUA", workspaceFs = ws).getOrThrow()
        log.appendLine("[1] read_image(auto): items=${batch1.items.size}, total=${batch1.totalSlices}, orig=${batch1.origWidth}x${batch1.origHeight}")
        log.appendLine(batch1.summary.lineSequence().first())

        val batch2 = reader.read("sched.jpg", "HarnessUA", workspaceFs = ws, slices = "5-8").getOrThrow()
        log.appendLine("[2] read_image(5-8): items=${batch2.items.size}, last=${batch2.items.last().width}x${batch2.items.last().height}")

        val low = reader.read("sched.jpg", "HarnessUA", detail = "low", workspaceFs = ws).getOrThrow()
        log.appendLine("[3] read_image(low): items=${low.items.size}, ${low.summary}")

        val fileRes = router.execute("file sched.jpg", emptySet(), ws) { error("none") }
        log.appendLine("[4] file: ${fileRes.output.trim()}")

        val idRes = router.execute("identify sched.jpg", emptySet(), ws) { error("none") }
        log.appendLine("[5] identify: ${idRes.output.trim()}")

        val cropRes = router.execute("magick sched.jpg -crop 750x1200+0+1000 +repage crop1.jpg", emptySet(), ws) { error("none") }
        log.appendLine("[6] magick crop: err=${cropRes.isError} ${cropRes.output.trim()}")

        val gridRes = router.execute("magick sched.jpg -crop 1x4+0+120@ +repage grid/g_%02d.jpg", emptySet(), ws) { error("none") }
        log.appendLine("[7] magick grid: err=${gridRes.isError} ${gridRes.output.lineSequence().first()}")

        val convRes = router.execute("convert crop1.jpg -resize 50% -rotate 90 -quality 82 rot.webp", emptySet(), ws) { error("none") }
        log.appendLine("[8] convert resize+rotate: err=${convRes.isError} ${convRes.output.trim()}")

        val ok = batch1.items.size == 4 &&
            batch1.totalSlices == 8 &&
            batch2.items.size == 4 &&
            low.items.size == 1 &&
            !fileRes.isError &&
            fileRes.output.contains("750x7994") &&
            !idRes.isError &&
            !cropRes.isError &&
            !gridRes.isError &&
            !convRes.isError
        log.appendLine("RESULT: ${if (ok) "ALL_PASS" else "FAILED"}")

        val previews = ArrayList<Pair<String, ImageBitmap>>()
        listOf(batch1.items[0], batch1.items[1], batch2.items.last()).forEach { item ->
            decodeDataUrlToImageBitmap(item.image.dataUrl)?.let { img ->
                previews.add("${item.image.sourceLabel} (${item.width}x${item.height}, ${item.byteSize / 1024}KB)" to img)
            }
        }
        return log.toString() to previews
    }

    private fun decodeDataUrlToImageBitmap(dataUrl: String): ImageBitmap? {
        val comma = dataUrl.indexOf(',')
        if (comma < 0) return null
        val bytes = Base64.decode(dataUrl.substring(comma + 1), Base64.DEFAULT)
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
    }

    private fun generateSyntheticLongJpeg(): ByteArray {
        val bmp = Bitmap.createBitmap(750, 7994, Bitmap.Config.ARGB_8888)
        return try {
            val canvas = Canvas(bmp)
            canvas.drawColor(Color.WHITE)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.BLACK
                textSize = 42f
            }
            for (y in 80 until 7960 step 160) {
                canvas.drawText("ROW y=$y  AG vs TES.A  17:00", 40f, y.toFloat(), paint)
            }
            val out = java.io.ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.JPEG, 85, out)
            out.toByteArray()
        } finally {
            bmp.recycle()
        }
    }
}
