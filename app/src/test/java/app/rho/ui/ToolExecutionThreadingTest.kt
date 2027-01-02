package app.rho.ui

import app.rho.core.data.InMemoryConnectorCredentialStore
import app.rho.core.data.RhoRepository
import app.rho.core.model.BuiltInToolId
import app.rho.core.model.ChatMessage
import app.rho.core.model.ConnectorId
import app.rho.core.model.ConnectorPermission
import app.rho.core.model.ContentBlock
import app.rho.core.model.Conversation
import app.rho.core.model.LlmProtocolType
import app.rho.core.model.MessageRole
import app.rho.core.model.ModelCapabilities
import app.rho.core.model.ModelConfig
import app.rho.core.model.ProviderConfig
import app.rho.core.model.StreamFinishReason
import app.rho.ui.vm.ChatStreamController
import app.rho.core.protocol.cli.CliExecutionEnv
import app.rho.core.protocol.cli.CliResult
import app.rho.core.protocol.cli.ConnectorExecutionContext
import app.rho.core.protocol.tools.EncodedImageResult
import app.rho.core.protocol.tools.ImageBounds
import app.rho.core.protocol.tools.ImageToolDriver
import app.rho.core.protocol.tools.ImageTransformRequest
import app.rho.core.protocol.tools.PdfInfoResult
import app.rho.core.protocol.tools.PdfRenderBatchResult
import app.rho.core.protocol.tools.PdfRenderedPage
import app.rho.core.protocol.tools.PdfTextExtractionResult
import app.rho.core.protocol.tools.PdfToolDriver
import app.rho.core.protocol.cli.VirtualCliConnector
import app.rho.core.protocol.cli.VirtualCliRouter
import app.rho.core.protocol.workspace.WorkspaceFs
import app.rho.core.withLocalServer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class ToolExecutionThreadingTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun sseChunk(deltaJson: String, finishReason: String? = null): String {
        val finish = if (finishReason == null) "null" else "\"$finishReason\""
        return "data: {\"id\":\"chatcmpl_1\",\"choices\":[{\"index\":0,\"delta\":$deltaJson,\"finish_reason\":$finish}]}\n\n"
    }

    @Test
    fun slowPdftotextRunsOffMainThreadAndDoesNotBlockUiDispatcher() = runBlocking {
        val fakeMainThread = AtomicReference<Thread?>(null)
        val fakeMainExecutor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "fake-ui-main").also { fakeMainThread.set(it) }
        }
        val fakeMainDispatcher = fakeMainExecutor.asCoroutineDispatcher()
        val uiScope = CoroutineScope(SupervisorJob() + fakeMainDispatcher)

        val pdfStarted = CompletableDeferred<Unit>()
        val allowPdfFinish = CompletableDeferred<Unit>()
        val pdfExecutionThread = AtomicReference<Thread?>(null)
        val singleOpenCalls = AtomicInteger(0)
        val legacyGetInfoCalls = AtomicInteger(0)
        val requestCount = AtomicInteger(0)

        val fakePdfDriver = object : PdfToolDriver {
            override fun getInfo(pdfFile: File): PdfInfoResult {
                legacyGetInfoCalls.incrementAndGet()
                return PdfInfoResult(pageCount = 2, fileSizeBytes = pdfFile.length())
            }

            override fun extractText(pdfFile: File, startPage: Int, endPage: Int): List<Pair<Int, String>> =
                error("pdftotext should use single-open extractTextWithRange")

            override fun extractTextWithRange(
                pdfFile: File,
                resolvePageRange: (totalPages: Int) -> Result<Pair<Int, Int>>,
                checkCancelled: () -> Unit,
            ): Result<PdfTextExtractionResult> {
                singleOpenCalls.incrementAndGet()
                pdfExecutionThread.set(Thread.currentThread())
                pdfStarted.complete(Unit)
                runBlocking { allowPdfFinish.await() }
                val (start, end) = resolvePageRange(2).getOrElse { return Result.failure(it) }
                return Result.success(
                    PdfTextExtractionResult(
                        pageCount = 2,
                        startPage = start,
                        endPage = end,
                        pages = (start..end).map { it to "Page $it extracted off-main" },
                    )
                )
            }

            override fun renderPagesToImages(
                pdfFile: File,
                pages: List<Int>,
                dpi: Int,
                workspaceFs: WorkspaceFs,
                outputDirRelative: String,
                filePrefix: String,
            ): List<PdfRenderedPage> = emptyList()
        }

        try {
            withLocalServer(
                handler = { exchange ->
                    val round = requestCount.incrementAndGet()
                    exchange.responseHeaders.add("Content-Type", "text/event-stream; charset=utf-8")
                    exchange.sendResponseHeaders(200, 0)
                    exchange.responseBody.use { out ->
                        val body = if (round == 1) {
                            buildString {
                                append(
                                    sseChunk(
                                        """{"tool_calls":[{"index":0,"id":"call_pdf","type":"function","function":{"name":"run_command","arguments":"{\"command\":\"pdftotext uploads/report.pdf --pages 1-2\"}"}}]}""",
                                    )
                                )
                                append(sseChunk("""{}""", finishReason = "tool_calls"))
                                append("data: [DONE]\n\n")
                            }
                        } else {
                            buildString {
                                append(sseChunk("""{"content":"Done reading PDF."}"""))
                                append(sseChunk("""{}""", finishReason = "stop"))
                                append("data: [DONE]\n\n")
                            }
                        }
                        out.write(body.toByteArray(Charsets.UTF_8))
                    }
                },
            ) { baseUrl ->
                val repo = RhoRepository(
                    dataDir = tempFolder.newFolder("rho_pdf_threading"),
                    credentialStore = InMemoryConnectorCredentialStore(),
                    pdfDriver = fakePdfDriver,
                )
                val convId = "conv_pdf"
                repo.workspaceStorage.workspaceFsFor(convId).writeBytes(
                    "uploads/report.pdf",
                    "%PDF-1.4\nfake".toByteArray(),
                )
                val provider = ProviderConfig(
                    id = "p1",
                    name = "Mock",
                    protocol = LlmProtocolType.OPENAI_CHAT,
                    baseUrl = "$baseUrl/v1",
                    apiKey = "test",
                )
                val model = ModelConfig(
                    id = "mock-model",
                    capabilities = ModelCapabilities(supportsTools = true),
                )
                val userMsg = ChatMessage(
                    id = "u1",
                    role = MessageRole.USER,
                    blocks = listOf(ContentBlock.TextBlock(text = "Read report.pdf")),
                )
                val conv = Conversation.fromLinear(
                    messages = listOf(userMsg),
                    id = convId,
                    selectedProviderId = provider.id,
                    selectedModelId = model.id,
                ).copy(enabledTools = setOf(BuiltInToolId.WORKSPACE))
                repo.conversationStore.upsertConversation(conv)

                val finished = CompletableDeferred<StreamFinishReason>()
                val controller = ChatStreamController(
                    repository = repo,
                    scope = uiScope,
                    encodeAttachmentToDataUrl = { null },
                    onStatusBanner = {},
                    onStreamFinished = { _, reason -> finished.complete(reason) },
                )
                controller.launchStream(
                    requestConv = conv,
                    requestMessages = conv.activeMessages(),
                    replyParentId = userMsg.id,
                    provider = provider,
                    model = model,
                )

                // Wait until pdftotext is actively blocked inside the driver.
                withTimeout(5_000L) { pdfStarted.await() }

                // Prove the fake UI main thread stays responsive while pdftotext is running!
                val uiFrameRan = CompletableDeferred<Thread>()
                uiScope.launch {
                    uiFrameRan.complete(Thread.currentThread())
                }
                val uiThread = withTimeout(500L) { uiFrameRan.await() }
                assertEquals(fakeMainThread.get(), uiThread)
                assertNotEquals(fakeMainThread.get(), pdfExecutionThread.get())

                allowPdfFinish.complete(Unit)
                assertEquals(StreamFinishReason.COMPLETED, withTimeout(10_000L) { finished.await() })
                assertEquals(1, singleOpenCalls.get())
                assertEquals(0, legacyGetInfoCalls.get())
            }
        } finally {
            allowPdfFinish.complete(Unit)
            uiScope.cancel()
            fakeMainDispatcher.close()
            fakeMainExecutor.shutdownNow()
        }
    }

    @Test
    fun virtualCliSkipsUnusedConnectorContextAndUsesSingleOpenForPdf2Img() = runBlocking {
        val callerThread = AtomicReference<Thread?>(null)
        val callerExecutor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "caller-main").also { callerThread.set(it) }
        }
        val callerDispatcher = callerExecutor.asCoroutineDispatcher()
        val ws = WorkspaceFs(tempFolder.newFolder("ws_lazy_ctx"))
        ws.writeBytes("uploads/sample.pdf", "%PDF-1.4\nfake".toByteArray())

        val connectorContextLookups = AtomicInteger(0)
        val renderBatchCalls = AtomicInteger(0)
        val getInfoCalls = AtomicInteger(0)
        val ranOffCallerThread = AtomicBoolean(false)

        val dummyConnector = object : VirtualCliConnector {
            override val id: ConnectorId = ConnectorId.BILIBILI
            override val permissions: List<ConnectorPermission> = emptyList()
            override fun quickPrompt(context: ConnectorExecutionContext): String = "Bilibili connector"
            override suspend fun execute(args: List<String>, context: ConnectorExecutionContext): CliResult =
                CliResult.ok("ok")
        }

        val fakePdfDriver = object : PdfToolDriver {
            override fun getInfo(pdfFile: File): PdfInfoResult {
                getInfoCalls.incrementAndGet()
                return PdfInfoResult(pageCount = 3, fileSizeBytes = pdfFile.length())
            }

            override fun extractText(pdfFile: File, startPage: Int, endPage: Int): List<Pair<Int, String>> = emptyList()

            override fun renderPagesToImages(
                pdfFile: File,
                pages: List<Int>,
                dpi: Int,
                workspaceFs: WorkspaceFs,
                outputDirRelative: String,
                filePrefix: String,
            ): List<PdfRenderedPage> = error("pdf2img should use single-open renderPagesWithSpec")

            override fun renderPagesWithSpec(
                pdfFile: File,
                resolvePages: (totalPages: Int) -> Result<List<Int>>,
                dpi: Int,
                workspaceFs: WorkspaceFs,
                outputDirRelative: String,
                filePrefix: String,
                checkCancelled: () -> Unit,
            ): Result<PdfRenderBatchResult> {
                renderBatchCalls.incrementAndGet()
                ranOffCallerThread.set(Thread.currentThread() !== callerThread.get())
                val pages = resolvePages(3).getOrElse { return Result.failure(it) }
                workspaceFs.mkdir(outputDirRelative, parents = true)
                val rendered = pages.map { p ->
                    val rel = "$outputDirRelative/${filePrefix}_p$p.png"
                    workspaceFs.writeBytes(rel, byteArrayOf(1, 2, 3))
                    PdfRenderedPage(p, rel, 100, 100, 3L)
                }
                return Result.success(PdfRenderBatchResult(totalPages = 3, rendered = rendered))
            }
        }

        val router = VirtualCliRouter(connectors = listOf(dummyConnector), pdfDriver = fakePdfDriver)

        try {
            val result = withContext(callerDispatcher) {
                router.execute(
                    rawCommand = "pdf2img uploads/sample.pdf --pages 1-2",
                    env = CliExecutionEnv(
                        enabledConnectors = setOf(ConnectorId.BILIBILI),
                        contextFor = {
                            connectorContextLookups.incrementAndGet()
                            ConnectorExecutionContext(
                                isLoggedIn = false,
                                grantedPermissions = emptySet(),
                                defaultUserAgent = "test",
                                cookieProvider = { null },
                            )
                        },
                        workspaceFs = ws,
                    ),
                )
            }
            assertFalse(result.output, result.isError)
            assertTrue(result.output.contains("Rendered 2 page(s)"))
            assertTrue("pdf2img must run off caller thread", ranOffCallerThread.get())
            assertEquals("pdf2img must not invoke separate getInfo()", 0, getInfoCalls.get())
            assertEquals(1, renderBatchCalls.get())
            assertEquals(
                "non-connector run_command must not eagerly resolve connector contexts (Keystore decryption)",
                0,
                connectorContextLookups.get(),
            )
        } finally {
            callerDispatcher.close()
            callerExecutor.shutdownNow()
        }
    }

    @Test
    fun parallelSyncToolCallsExecuteConcurrentlyOffMainThread() = runBlocking {
        val fakeMainThread = AtomicReference<Thread?>(null)
        val fakeMainExecutor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "fake-ui-main").also { fakeMainThread.set(it) }
        }
        val fakeMainDispatcher = fakeMainExecutor.asCoroutineDispatcher()
        val uiScope = CoroutineScope(SupervisorJob() + fakeMainDispatcher)

        val bothArrived = CountDownLatch(2)
        val ranConcurrently = AtomicBoolean(false)
        val ranOnMain = AtomicBoolean(false)
        val requestCount = AtomicInteger(0)

        val barrierImageDriver = object : ImageToolDriver {
            override fun probeBounds(bytes: ByteArray, fallbackMime: String): ImageBounds? = null
            override fun probeFileBounds(file: File): ImageBounds {
                if (Thread.currentThread() === fakeMainThread.get()) {
                    ranOnMain.set(true)
                }
                bothArrived.countDown()
                if (bothArrived.await(2, TimeUnit.SECONDS)) {
                    ranConcurrently.set(true)
                }
                return ImageBounds(width = 640, height = 480, mimeType = "image/png", formatName = "PNG")
            }

            override fun transform(bytes: ByteArray, request: ImageTransformRequest): EncodedImageResult? = null
            override fun transformFile(file: File, request: ImageTransformRequest): EncodedImageResult? = null
        }

        try {
            withLocalServer(
                handler = { exchange ->
                    val round = requestCount.incrementAndGet()
                    exchange.responseHeaders.add("Content-Type", "text/event-stream; charset=utf-8")
                    exchange.sendResponseHeaders(200, 0)
                    exchange.responseBody.use { out ->
                        val body = if (round == 1) {
                            buildString {
                                append(
                                    sseChunk(
                                        """{"tool_calls":[""" +
                                            """{"index":0,"id":"c1","type":"function","function":{"name":"run_command","arguments":"{\"command\":\"identify a.png\"}"}},""" +
                                            """{"index":1,"id":"c2","type":"function","function":{"name":"run_command","arguments":"{\"command\":\"identify b.png\"}"}}""" +
                                            """]}""",
                                    )
                                )
                                append(sseChunk("""{}""", finishReason = "tool_calls"))
                                append("data: [DONE]\n\n")
                            }
                        } else {
                            buildString {
                                append(sseChunk("""{"content":"Both finished."}"""))
                                append(sseChunk("""{}""", finishReason = "stop"))
                                append("data: [DONE]\n\n")
                            }
                        }
                        out.write(body.toByteArray(Charsets.UTF_8))
                    }
                },
            ) { baseUrl ->
                val repo = RhoRepository(
                    dataDir = tempFolder.newFolder("rho_parallel_tools"),
                    credentialStore = InMemoryConnectorCredentialStore(),
                    imageDriver = barrierImageDriver,
                )
                val convId = "conv_parallel"
                val ws = repo.workspaceStorage.workspaceFsFor(convId)
                ws.writeBytes("a.png", byteArrayOf(1, 2, 3, 4))
                ws.writeBytes("b.png", byteArrayOf(5, 6, 7, 8))
                val provider = ProviderConfig(
                    id = "p1",
                    name = "Mock",
                    protocol = LlmProtocolType.OPENAI_CHAT,
                    baseUrl = "$baseUrl/v1",
                    apiKey = "test",
                )
                val model = ModelConfig(
                    id = "mock-model",
                    capabilities = ModelCapabilities(supportsTools = true),
                )
                val userMsg = ChatMessage(
                    id = "u1",
                    role = MessageRole.USER,
                    blocks = listOf(ContentBlock.TextBlock(text = "Inspect two images")),
                )
                val conv = Conversation.fromLinear(
                    messages = listOf(userMsg),
                    id = convId,
                    selectedProviderId = provider.id,
                    selectedModelId = model.id,
                ).copy(enabledTools = setOf(BuiltInToolId.WORKSPACE))
                repo.conversationStore.upsertConversation(conv)

                val finished = CompletableDeferred<StreamFinishReason>()
                val controller = ChatStreamController(
                    repository = repo,
                    scope = uiScope,
                    encodeAttachmentToDataUrl = { null },
                    onStatusBanner = {},
                    onStreamFinished = { _, reason -> finished.complete(reason) },
                )
                controller.launchStream(
                    requestConv = conv,
                    requestMessages = conv.activeMessages(),
                    replyParentId = userMsg.id,
                    provider = provider,
                    model = model,
                )

                assertEquals(StreamFinishReason.COMPLETED, withTimeout(10_000L) { finished.await() })
                assertFalse("Tool calls must never execute on main thread", ranOnMain.get())
                assertTrue("Blocking tool calls must execute concurrently", ranConcurrently.get())
            }
        } finally {
            uiScope.cancel()
            fakeMainDispatcher.close()
            fakeMainExecutor.shutdownNow()
        }
    }
}
