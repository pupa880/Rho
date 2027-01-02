package app.rho.core

import app.rho.core.data.BuiltInToolExecutor
import app.rho.core.data.ToolExecutionRequest
import app.rho.core.data.ToolImageStorage
import app.rho.core.model.BuiltInToolDefinitions
import app.rho.core.model.ChatMessage
import app.rho.core.model.ContentBlock
import app.rho.core.model.LlmProtocolType
import app.rho.core.model.MessageRole
import app.rho.core.model.Modality
import app.rho.core.model.ModelCapabilities
import app.rho.core.model.ModelConfig
import app.rho.core.model.ProviderConfig
import app.rho.core.protocol.cli.CliErrorCode
import app.rho.core.protocol.tools.EncodedImageResult
import app.rho.core.protocol.tools.ImageBounds
import app.rho.core.protocol.tools.ImageOutputFormat
import app.rho.core.protocol.tools.ImageReader
import app.rho.core.protocol.tools.ImageReaderSupport
import app.rho.core.protocol.tools.ImageRect
import app.rho.core.protocol.tools.ImageToolDriver
import app.rho.core.protocol.tools.ImageTransformRequest
import app.rho.core.protocol.llm.LlmChatRequest
import app.rho.core.protocol.llm.OpenAiChatAdapter
import app.rho.core.protocol.llm.OpenAiResponsesAdapter
import app.rho.core.protocol.tools.SliceAxis
import app.rho.core.protocol.llm.ToolCallExecutionResult
import app.rho.core.protocol.llm.ToolCallInvocation
import app.rho.core.protocol.llm.ToolImageAttachment
import app.rho.core.protocol.llm.ToolLoopExchange
import app.rho.core.protocol.cli.VirtualCliRouter
import app.rho.core.protocol.connectors.web.WebToolClient
import app.rho.core.protocol.workspace.WorkspaceFs
import app.rho.core.protocol.tools.formatTileOutputPath
import app.rho.core.protocol.tools.parseCropGeometry
import app.rho.core.protocol.tools.resolveResizeGeometry
import app.rho.shell.core.ImageHeaderSniffer
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

class LongImageAndMagickTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val client = OkHttpClient()

    private inner class FakeImageDriver : ImageToolDriver {
        val requests = ArrayList<ImageTransformRequest>()

        override fun probeBounds(bytes: ByteArray, fallbackMime: String): ImageBounds? {
            val info = ImageHeaderSniffer.probe(bytes) ?: return null
            return ImageBounds(info.width, info.height, info.mimeType, info.formatName)
        }

        override fun probeFileBounds(file: File): ImageBounds? {
            val info = ImageHeaderSniffer.probe(file) ?: return null
            return ImageBounds(info.width, info.height, info.mimeType, info.formatName)
        }

        override fun transform(bytes: ByteArray, request: ImageTransformRequest): EncodedImageResult? {
            requests.add(request)
            val bounds = probeBounds(bytes) ?: return null
            return simulateTransform(bounds, request)
        }

        override fun transformFile(file: File, request: ImageTransformRequest): EncodedImageResult? {
            requests.add(request)
            val bounds = probeFileBounds(file) ?: return null
            return simulateTransform(bounds, request)
        }

        private fun simulateTransform(bounds: ImageBounds, req: ImageTransformRequest): EncodedImageResult {
            var w = req.crop?.width ?: bounds.width
            var h = req.crop?.height ?: bounds.height
            if (req.targetWidth != null && req.targetHeight != null) {
                w = req.targetWidth
                h = req.targetHeight
            } else if (req.maxLongEdgePx != null && max(w, h) > req.maxLongEdgePx) {
                val scale = req.maxLongEdgePx.toDouble() / max(w, h).toDouble()
                w = (w * scale).roundToInt().coerceAtLeast(1)
                h = (h * scale).roundToInt().coerceAtLeast(1)
            }
            if ((req.rotateDegrees % 180f) != 0f) {
                val tmp = w
                w = h
                h = tmp
            }
            val fakeBytes = buildMinimalJpeg(w, h)
            return EncodedImageResult(
                bytes = fakeBytes,
                mimeType = req.outputFormat.mimeType,
                width = w,
                height = h,
            )
        }
    }

    @Test
    fun `shouldAutoSlice triggers only for long or wide images that would lose legibility`() {
        assertTrue(ImageReaderSupport.shouldAutoSlice(750, 7994, 1280))
        assertTrue(ImageReaderSupport.shouldAutoSlice(750, 7994, 2048))
        assertTrue(ImageReaderSupport.shouldAutoSlice(6000, 800, 1280)) // wide panorama
        assertFalse(ImageReaderSupport.shouldAutoSlice(1080, 2400, 1280)) // normal phone screenshot (aspect 2.22)
        assertFalse(ImageReaderSupport.shouldAutoSlice(300, 900, 1280)) // small tall banner fits unscaled
        assertFalse(ImageReaderSupport.shouldAutoSlice(1920, 1080, 1280))
    }

    @Test
    fun `planLongImageSlices covers full 750x7994 KPL schedule with overlap and caps pathological ratios`() {
        val plan = ImageReaderSupport.planLongImageSlices(750, 7994, tileMaxEdge = 1280)
        assertEquals(SliceAxis.VERTICAL, plan.axis)
        assertEquals(8, plan.rects.size)
        assertTrue("Expected >=100px overlap, got ${plan.overlapPx}", plan.overlapPx in 100..200)
        assertEquals(0, plan.rects.first().y)
        assertEquals(7994, plan.rects.last().let { it.y + it.height })
        for (i in 1 until plan.rects.size) {
            val prev = plan.rects[i - 1]
            val cur = plan.rects[i]
            assertTrue("Adjacent slices must overlap", cur.y < prev.y + prev.height)
            assertEquals(750, cur.width)
        }

        // Horizontal panorama
        val horiz = ImageReaderSupport.planLongImageSlices(6400, 800, tileMaxEdge = 1280)
        assertEquals(SliceAxis.HORIZONTAL, horiz.axis)
        assertEquals(0, horiz.rects.first().x)
        assertEquals(6400, horiz.rects.last().let { it.x + it.width })

        // Pathological 100:1 image capped at MAX_TOTAL_SLICES
        val extreme = ImageReaderSupport.planLongImageSlices(200, 40_000, tileMaxEdge = 1280)
        assertTrue(extreme.rects.size <= ImageReader.MAX_TOTAL_SLICES)
        assertEquals(40_000, extreme.rects.last().let { it.y + it.height })
    }

    @Test
    fun `read_image auto-slices HTTP long image with caching pagination and 8-slice hard cap`() = runTest {
        val longJpeg = buildMinimalJpeg(750, 7994)
        val veryLongJpeg = buildMinimalJpeg(750, 15_000)
        val normalJpeg = buildMinimalJpeg(3000, 2000)
        val downloadCount = AtomicInteger(0)

        withLocalServer({ ex ->
            downloadCount.incrementAndGet()
            val payload = when (ex.requestURI.path) {
                "/sched.jpg" -> longJpeg
                "/huge.jpg" -> veryLongJpeg
                "/photo.jpg" -> normalJpeg
                else -> null
            }
            if (payload == null) {
                ex.sendResponseHeaders(404, -1)
            } else {
                ex.responseHeaders.add("Content-Type", "image/jpeg")
                ex.sendResponseHeaders(200, payload.size.toLong())
                ex.responseBody.use { it.write(payload) }
            }
        }) { baseUrl ->
            val driver = FakeImageDriver()
            val reader = ImageReader(client, imageDriver = driver)

            // 1) Initial call on 750x7994 -> returns slices 1-4 of 8, downloads once
            val first = reader.read("$baseUrl/sched.jpg", "TestUA").getOrThrow()
            assertEquals(1, downloadCount.get())
            assertEquals(8, first.totalSlices)
            assertEquals(4, first.items.size)
            assertEquals(750, first.origWidth)
            assertEquals(7994, first.origHeight)
            assertEquals(750, first.items.first().width)
            assertEquals(1200, first.items.first().height)
            assertTrue(first.summary, first.summary.contains("Loaded slices 1-4 of 8"))
            assertTrue(first.summary, first.summary.contains("orig 750x7994"))
            assertTrue(first.summary, first.summary.contains("slices=\"5-8\""))

            // 2) Follow-up call with slices="5-8" -> hits raw cache (still 1 HTTP download!)
            val second = reader.read("$baseUrl/sched.jpg", "TestUA", slices = "5-8").getOrThrow()
            assertEquals(1, downloadCount.get())
            assertEquals(4, second.items.size)
            assertTrue(second.summary, second.summary.contains("Loaded slices 5-8 of 8"))
            assertTrue(second.summary, second.summary.contains("All slices through 8/8 loaded"))

            // 3) detail="low" forces single overview without slicing, still reporting orig dimensions
            val low = reader.read("$baseUrl/sched.jpg", "TestUA", detail = "low").getOrThrow()
            assertEquals(1, downloadCount.get())
            assertEquals(1, low.items.size)
            assertTrue(low.summary, low.summary.contains("orig 750x7994"))

            // 4) Explicit slices cap = 8 per call (2x default auto-batch of 4)
            val hugeReq = reader.read("$baseUrl/huge.jpg", "TestUA", slices = "1-12").getOrThrow()
            assertEquals(8, hugeReq.items.size)
            assertTrue(hugeReq.summary, hugeReq.summary.contains("Truncated request to 8 slices/call"))
            assertTrue(hugeReq.summary, hugeReq.summary.contains("Remaining requested: 9-12"))

            // 5) Normal image with detail="high" uses 2048px cap and reports orig dimensions
            val highPhoto = reader.read("$baseUrl/photo.jpg", "TestUA", detail = "high").getOrThrow()
            assertEquals(1, highPhoto.items.size)
            assertEquals(2048, highPhoto.width)
            assertTrue(highPhoto.summary, highPhoto.summary.contains("orig 3000x2000"))
        }
    }

    @Test
    fun `built-in tool executor persists all slices and adapters emit per-slice labels`() = runTest {
        val ws = WorkspaceFs(tempFolder.newFolder("ws_exec"))
        ws.writeBytes("kpl/sched.jpg", buildMinimalJpeg(750, 7994))
        val storage = ToolImageStorage(tempFolder.newFolder("tool_imgs"))
        val driver = FakeImageDriver()
        val reader = ImageReader(client, imageDriver = driver)
        val executor = BuiltInToolExecutor(
            webToolClient = WebToolClient(client),
            imageReader = reader,
            toolImageStorage = storage,
        )

        val execRes = executor.execute(
            ToolExecutionRequest(
                invocation = ToolCallInvocation("call_1", "read_image", """{"url":"kpl/sched.jpg"}"""),
                activeWebProvider = null,
                defaultUserAgent = "TestUA",
                conversationId = "conv-1",
                workspaceFs = ws,
            ),
        )
        assertFalse(execRes.displayResult, execRes.isError)
        assertEquals(4, execRes.protocolResult.images.size)
        assertEquals(4, execRes.persistedImages.size)
        assertTrue(execRes.persistedImages.all { File(it.path).isFile })

        // Verify both protocol adapters include indexed slice labels for multi-image results
        val provider = ProviderConfig("p1", "Test", LlmProtocolType.OPENAI_CHAT, "https://api.example.com/v1")
        val model = ModelConfig("v1", capabilities = ModelCapabilities(inputModalities = setOf(Modality.TEXT, Modality.IMAGE)))
        val exchange = ToolLoopExchange(
            calls = listOf(ToolCallInvocation("call_1", "read_image", """{"url":"kpl/sched.jpg"}""")),
            results = listOf(execRes.protocolResult),
        )
        val req = LlmChatRequest(
            provider = provider,
            model = model,
            messages = listOf(ChatMessage(role = MessageRole.USER, blocks = listOf(ContentBlock.TextBlock("read")))),
            toolExchanges = listOf(exchange),
        )
        val chatBody = OpenAiChatAdapter(client).buildRequestBody(req, includeUsage = false)
        assertTrue(chatBody.contains("[1/4] kpl/sched.jpg [slice 1/8 y=0..1200]"))
        assertTrue(chatBody.contains("[4/4] kpl/sched.jpg [slice 4/8"))

        val respBody = OpenAiResponsesAdapter(client).buildRequestBody(req, stateful = false)
        assertTrue(respBody.contains("[1/4] kpl/sched.jpg [slice 1/8 y=0..1200]"))
        assertTrue(respBody.contains("[4/4] kpl/sched.jpg [slice 4/8"))

        // Verify schema includes slices and omits region (Route A)
        val def = BuiltInToolDefinitions.readImage(workspaceEnabled = true)
        assertTrue(def.parametersJson.contains("\"slices\""))
        assertFalse(def.parametersJson.contains("\"region\""))
    }

    @Test
    fun `magick identify and convert CLI commands work in virtual shell`() = runTest {
        val ws = WorkspaceFs(tempFolder.newFolder("ws_magick"))
        ws.writeBytes("kpl/sched.jpg", buildMinimalJpeg(750, 7994))
        val driver = FakeImageDriver()
        val router = VirtualCliRouter(connectors = emptyList(), imageDriver = driver)

        // 1) identify default and -format
        val idDefault = router.execute("identify kpl/sched.jpg", emptySet(), ws) { error("none") }
        assertFalse(idDefault.output, idDefault.isError)
        assertTrue(idDefault.output, idDefault.output.contains("kpl/sched.jpg JPEG 750x7994"))

        val idFmt = router.execute("""magick identify -format "%w %h %m\n" kpl/sched.jpg""", emptySet(), ws) { error("none") }
        assertFalse(idFmt.output, idFmt.isError)
        assertEquals("750 7994 JPEG\n", idFmt.output)

        // 2) Single region crop with +repage
        val cropOne = router.execute("magick kpl/sched.jpg -crop 750x1200+0+1000 +repage kpl/part.jpg", emptySet(), ws) { error("none") }
        assertFalse(cropOne.output, cropOne.isError)
        assertTrue(cropOne.output, cropOne.output.contains("Wrote kpl/part.jpg (750x1200, JPEG"))
        assertTrue(ws.resolve("kpl/part.jpg").isFile)

        // 3) Auto-tiling WxH with printf pattern
        val tileRes = router.execute("magick kpl/sched.jpg -crop 750x2000 +repage slices/p_%02d.jpg", emptySet(), ws) { error("none") }
        assertFalse(tileRes.output, tileRes.isError)
        assertTrue(tileRes.output, tileRes.output.contains("Wrote 4 tile(s)"))
        assertTrue(ws.resolve("slices/p_00.jpg").isFile)
        assertTrue(ws.resolve("slices/p_03.jpg").isFile)

        // 4) Equal grid CxR@ with overlap and convert alias + resize + rotate + format conversion
        val gridRes = router.execute("convert kpl/sched.jpg -crop 1x4+0+120@ +repage grid/g.png", emptySet(), ws) { error("none") }
        assertFalse(gridRes.output, gridRes.isError)
        assertTrue(gridRes.output, gridRes.output.contains("Wrote 4 tile(s)"))
        assertTrue(ws.resolve("grid/g-0.png").isFile)
        assertTrue(ws.resolve("grid/g-3.png").isFile)

        val resizeRes = router.execute("convert kpl/part.jpg -resize 50% -rotate 90 -quality 80 kpl/rot.webp", emptySet(), ws) { error("none") }
        assertFalse(resizeRes.output, resizeRes.isError)
        assertTrue(resizeRes.output, resizeRes.output.contains("600x375, WEBP"))

        // 5) Unsupported flag returns clear UNSUPPORTED error with supported list
        val badFlag = router.execute("magick kpl/sched.jpg -blur 0x8 kpl/blur.jpg", emptySet(), ws) { error("none") }
        assertTrue(badFlag.isError)
        assertEquals(CliErrorCode.UNSUPPORTED, badFlag.errorCode)
        assertTrue(badFlag.output, badFlag.output.contains("Supported:"))

        // 6) Excessive tile count rejected cleanly
        val tooMany = router.execute("magick kpl/sched.jpg -crop 100x100 kpl/tiny_%02d.jpg", emptySet(), ws) { error("none") }
        assertTrue(tooMany.isError)
        assertTrue(tooMany.output, tooMany.output.contains("max 40"))

        // 7) System prompt mentions magick/identify concisely
        val prompt = router.buildSystemPromptSection(
            enabledConnectors = emptySet(),
            workspaceEnabled = true,
            contextFor = { error("none") },
        )
        assertTrue(prompt.contains("`magick`/`identify`"))
    }

    @Test
    fun `crop resize and tile path helpers handle edge cases`() {
        val grid = parseCropGeometry("1x4+0+100@", 750, 4000).getOrThrow()
        assertEquals(4, grid.size)
        assertEquals(ImageRect(0, 0, 750, 1050), grid[0])
        assertEquals(ImageRect(0, 950, 750, 1100), grid[1])
        assertEquals(ImageRect(0, 2950, 750, 1050), grid[3])

        val pctCrop = parseCropGeometry("100%x1000", 750, 2500).getOrThrow()
        assertEquals(3, pctCrop.size)
        assertEquals(500, pctCrop.last().height)

        assertEquals(640 to 480, resolveResizeGeometry("640x640>", 1280, 960).getOrThrow())
        assertEquals(400 to 300, resolveResizeGeometry("640x640>", 400, 300).getOrThrow())
        assertEquals(500 to 500, resolveResizeGeometry("500x500!", 1200, 600).getOrThrow())
        assertEquals(600 to 300, resolveResizeGeometry("50%", 1200, 600).getOrThrow())

        assertEquals("out/p_02.jpg", formatTileOutputPath("out/p_%02d.jpg", 2, true))
        assertEquals("out/p-2.jpg", formatTileOutputPath("out/p.jpg", 2, true))
        assertEquals("out/p.jpg", formatTileOutputPath("out/p.jpg", 0, false))
    }

    private fun withLocalServer(handler: (com.sun.net.httpserver.HttpExchange) -> Unit, block: suspend (String) -> Unit) {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { ex ->
            try {
                handler(ex)
            } finally {
                ex.close()
            }
        }
        server.start()
        try {
            val baseUrl = "http://127.0.0.1:${server.address.port}"
            kotlinx.coroutines.runBlocking { block(baseUrl) }
        } finally {
            server.stop(0)
        }
    }

    private fun buildMinimalJpeg(width: Int, height: Int): ByteArray = byteArrayOf(
        0xFF.toByte(), 0xD8.toByte(),
        0xFF.toByte(), 0xE0.toByte(), 0x00, 0x06, 'J'.code.toByte(), 'F'.code.toByte(), 'I'.code.toByte(), 'F'.code.toByte(),
        0xFF.toByte(), 0xC0.toByte(),
        0x00, 0x0B,
        0x08,
        ((height ushr 8) and 0xFF).toByte(), (height and 0xFF).toByte(),
        ((width ushr 8) and 0xFF).toByte(), (width and 0xFF).toByte(),
        0x03,
        0x01, 0x11, 0x00,
        0xFF.toByte(), 0xD9.toByte(),
    )
}
