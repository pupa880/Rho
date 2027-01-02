package app.rho.core

import app.rho.core.data.BuiltInToolExecutor
import app.rho.core.data.ToolExecutionRequest
import app.rho.core.data.ToolImageStorage
import app.rho.core.model.BuiltInToolDefinitions
import app.rho.core.model.BuiltInToolId
import app.rho.core.model.ChatMessage
import app.rho.core.model.ConnectorId
import app.rho.core.model.ContentBlock
import app.rho.core.model.LlmProtocolType
import app.rho.core.model.McpServerConfig
import app.rho.core.model.McpServerSecret
import app.rho.core.model.McpTransport
import app.rho.core.model.MessageRole
import app.rho.core.model.Modality
import app.rho.core.model.ModelCapabilities
import app.rho.core.model.ModelConfig
import app.rho.core.model.ProviderConfig
import app.rho.core.protocol.cli.CliErrorCode
import app.rho.core.protocol.cli.ConnectorExecutionContext
import app.rho.core.protocol.tools.ImageReader
import app.rho.core.protocol.llm.LlmChatRequest
import app.rho.core.protocol.mcp.McpClient
import app.rho.core.protocol.mcp.McpConnector
import app.rho.core.protocol.llm.OpenAiChatAdapter
import app.rho.core.protocol.llm.OpenAiResponsesAdapter
import app.rho.core.protocol.llm.ToolCallExecutionResult
import app.rho.core.protocol.llm.ToolCallInvocation
import app.rho.core.protocol.llm.ToolImageAttachment
import app.rho.core.protocol.llm.ToolLoopExchange
import app.rho.core.protocol.cli.VirtualCliRouter
import app.rho.core.protocol.connectors.web.WebToolClient
import app.rho.core.protocol.workspace.WorkspaceFs
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.Base64

class ImageReaderAndMcpTest {

    private val client = OkHttpClient()

    // Minimal valid 1x1 PNG
    private val onePxPngBytes = Base64.getDecoder().decode(
        "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg=="
    )

    @Test
    fun readImageToolIsGatedBySupportsVision() {
        val noVision = BuiltInToolDefinitions.forEnabledTools(
            enabledTools = setOf(BuiltInToolId.READ_IMAGE),
            activeProvider = null,
            supportsVision = false,
        )
        assertTrue(noVision.isEmpty())

        val withVision = BuiltInToolDefinitions.forEnabledTools(
            enabledTools = setOf(BuiltInToolId.READ_IMAGE),
            activeProvider = null,
            supportsVision = true,
        )
        assertEquals(listOf("read_image"), withVision.map { it.name })
    }

    @Test
    fun imageReaderSupportsHttpAndDataUrlAndSniffsMime() = runTest {
        var seenReferer: String? = null
        withLocalServer({ ex ->
            when (ex.requestURI.path) {
                "/pic.png" -> {
                    seenReferer = ex.requestHeaders.getFirst("Referer")
                    ex.responseHeaders.add("Content-Type", "application/octet-stream")
                    ex.sendResponseHeaders(200, onePxPngBytes.size.toLong())
                    ex.responseBody.use { it.write(onePxPngBytes) }
                }
                "/not-image" -> replyText(ex, "hello world", "text/plain")
                else -> replyText(ex, "not found", "text/plain", 404)
            }
        }) { baseUrl ->
            val reader = ImageReader(client)
            val httpRes = reader.read(
                rawSource = "$baseUrl/pic.png",
                defaultUserAgent = "TestUA",
                referer = "https://example.com/",
                detail = "high",
            ).getOrThrow()
            assertEquals("https://example.com/", seenReferer)
            assertEquals("image/png", httpRes.image.mimeType)
            assertEquals("high", httpRes.image.detail)
            assertTrue(httpRes.image.dataUrl.startsWith("data:image/png;base64,"))

            val b64 = Base64.getEncoder().encodeToString(onePxPngBytes)
            val dataRes = reader.read(
                rawSource = "data:image/png;base64,$b64",
                defaultUserAgent = "TestUA",
            ).getOrThrow()
            assertEquals("image/png", dataRes.image.mimeType)

            val badRes = reader.read("$baseUrl/not-image", "TestUA")
            assertTrue(badRes.isFailure)
        }
    }

    @Test
    fun adaptersInjectSyntheticUserImageMessageOnlyForVisionModels() {
        val provider = ProviderConfig(
            id = "p1",
            name = "Test",
            protocol = LlmProtocolType.OPENAI_CHAT,
            baseUrl = "https://api.example.com/v1",
        )
        val visionModel = ModelConfig(
            id = "gpt-vision",
            capabilities = ModelCapabilities(inputModalities = setOf(Modality.TEXT, Modality.IMAGE)),
        )
        val textModel = ModelConfig(
            id = "gpt-text",
            capabilities = ModelCapabilities(inputModalities = setOf(Modality.TEXT)),
        )
        val exchange = ToolLoopExchange(
            calls = listOf(ToolCallInvocation("c1", "read_image", """{"url":"https://a.com/1.png"}""")),
            results = listOf(
                ToolCallExecutionResult(
                    callId = "c1",
                    name = "read_image",
                    output = "已读取图片",
                    images = listOf(ToolImageAttachment("data:image/png;base64,AAAA", "image/png", "1.png", "low")),
                )
            ),
        )
        val userMsg = ChatMessage(role = MessageRole.USER, blocks = listOf(ContentBlock.TextBlock("看这张图")))

        val chatAdapter = OpenAiChatAdapter(client)
        val chatVisionBody = chatAdapter.buildRequestBody(
            LlmChatRequest(provider, visionModel, listOf(userMsg), toolExchanges = listOf(exchange)),
            includeUsage = false,
        )
        assertTrue(chatVisionBody.contains("\"type\":\"image_url\""))
        assertTrue(chatVisionBody.contains("data:image/png;base64,AAAA"))
        assertTrue(chatVisionBody.contains("\"detail\":\"low\""))

        val chatTextBody = chatAdapter.buildRequestBody(
            LlmChatRequest(provider, textModel, listOf(userMsg), toolExchanges = listOf(exchange)),
            includeUsage = false,
        )
        assertFalse(chatTextBody.contains("data:image/png;base64,AAAA"))

        val respAdapter = OpenAiResponsesAdapter(client)
        val respVisionBody = respAdapter.buildRequestBody(
            LlmChatRequest(provider, visionModel, listOf(userMsg), toolExchanges = listOf(exchange)),
            stateful = false,
        )
        assertTrue(respVisionBody.contains("\"type\":\"input_image\""))
        assertTrue(respVisionBody.contains("data:image/png;base64,AAAA"))
    }

    @Test
    fun mcpConnectorSupportsMultimodalBridgingPaginationResourcesAndPrompts() = runTest {
        var lastAuth: String? = null
        val pngBase64 = Base64.getEncoder().encodeToString(onePxPngBytes)
        val audioBase64 = Base64.getEncoder().encodeToString("ID3fake-audio-bytes".toByteArray(StandardCharsets.UTF_8))
        val pdfBase64 = Base64.getEncoder().encodeToString("%PDF-1.4\nfake-pdf".toByteArray(StandardCharsets.UTF_8))

        withLocalServer({ ex ->
            if (ex.requestMethod.equals("GET", ignoreCase = true)) {
                ex.sendResponseHeaders(405, -1)
                return@withLocalServer
            }
            if (ex.requestMethod.equals("DELETE", ignoreCase = true)) {
                ex.sendResponseHeaders(200, -1)
                return@withLocalServer
            }
            lastAuth = ex.requestHeaders.getFirst("Authorization")
            val body = ex.requestBody.bufferedReader(StandardCharsets.UTF_8).readText()
            when {
                body.contains("\"initialize\"") -> {
                    ex.responseHeaders.add("Mcp-Session-Id", "sess-42")
                    replyJson(
                        ex,
                        """{"jsonrpc":"2.0","id":${extractIdLiteral(body)},"result":{"protocolVersion":"2025-03-26","capabilities":{"tools":{},"resources":{},"prompts":{}},"serverInfo":{"name":"demo","version":"1.0"}}}""",
                    )
                }
                body.contains("notifications/initialized") -> {
                    ex.sendResponseHeaders(202, -1)
                }
                body.contains("\"tools/list\"") -> {
                    if (body.contains("\"page-2\"")) {
                        replyJson(
                            ex,
                            """{"jsonrpc":"2.0","id":${extractIdLiteral(body)},"result":{"tools":[{"name":"blocked_tool","description":"Should be hidden","inputSchema":{"type":"object"}}]}}""",
                        )
                    } else {
                        replyJson(
                            ex,
                            """{"jsonrpc":"2.0","id":${extractIdLiteral(body)},"result":{"tools":[{"name":"screenshot","description":"Take page screenshot","inputSchema":{"type":"object","properties":{"url":{"type":"string"}}}}],"nextCursor":"page-2"}}""",
                        )
                    }
                }
                body.contains("\"tools/call\"") -> {
                    replyJson(
                        ex,
                        """{"jsonrpc":"2.0","id":${extractIdLiteral(body)},"result":{"content":[{"type":"text","text":"captured ok"},{"type":"image","mimeType":"image/png","data":"$pngBase64"},{"type":"audio","mimeType":"audio/mpeg","data":"$audioBase64"},{"type":"resource","resource":{"uri":"file:///report.pdf","mimeType":"application/pdf","blob":"$pdfBase64"}}]}}""",
                    )
                }
                body.contains("\"resources/list\"") -> {
                    replyJson(
                        ex,
                        """{"jsonrpc":"2.0","id":${extractIdLiteral(body)},"result":{"resources":[{"uri":"mem://guide","name":"Guide","description":"Usage guide","mimeType":"text/plain"}]}}""",
                    )
                }
                body.contains("\"resources/templates/list\"") -> {
                    replyJson(
                        ex,
                        """{"jsonrpc":"2.0","id":${extractIdLiteral(body)},"result":{"resourceTemplates":[{"uriTemplate":"mem://doc/{id}","name":"Doc","mimeType":"text/plain"}]}}""",
                    )
                }
                body.contains("\"resources/read\"") -> {
                    replyJson(
                        ex,
                        """{"jsonrpc":"2.0","id":${extractIdLiteral(body)},"result":{"contents":[{"uri":"mem://guide","mimeType":"text/plain","text":"hello from resource"}]}}""",
                    )
                }
                body.contains("\"prompts/list\"") -> {
                    replyJson(
                        ex,
                        """{"jsonrpc":"2.0","id":${extractIdLiteral(body)},"result":{"prompts":[{"name":"summarize","description":"Summarize page","arguments":[{"name":"topic","required":true}]}]}}""",
                    )
                }
                body.contains("\"prompts/get\"") -> {
                    replyJson(
                        ex,
                        """{"jsonrpc":"2.0","id":${extractIdLiteral(body)},"result":{"description":"Summary prompt","messages":[{"role":"user","content":{"type":"text","text":"Summarize MCP"}}]}}""",
                    )
                }
                else -> replyJson(ex, """{"jsonrpc":"2.0","id":1,"error":{"code":-32601,"message":"unknown"}}""", 400)
            }
        }) { baseUrl ->
            val tempWorkspaceDir = Files.createTempDirectory("rho-mcp-ws").toFile()
            val tempToolImgDir = Files.createTempDirectory("rho-mcp-img").toFile()
            val mcpClient = McpClient(client)
            try {
                val workspaceFs = WorkspaceFs(tempWorkspaceDir)
                val serverCfg = McpServerConfig(
                    id = "srv1",
                    alias = "chrome",
                    name = "Chrome MCP",
                    url = "$baseUrl/mcp",
                    transport = McpTransport.AUTO,
                    disabledTools = setOf("blocked_tool"),
                )
                val connector = McpConnector(
                    mcpClient = mcpClient,
                    serversProvider = { listOf(serverCfg) },
                    secretProvider = { McpServerSecret(bearerToken = "tok-secret") },
                )
                val router = VirtualCliRouter(listOf(connector))
                val ctx = ConnectorExecutionContext(
                    isLoggedIn = true,
                    grantedPermissions = setOf(McpConnector.PERM_LIST, McpConnector.PERM_CALL),
                    defaultUserAgent = "TestUA",
                    cookieProvider = { null },
                )

                val servers = router.execute("mcp list", setOf(ConnectorId.MCP), workspaceFs) { ctx }
                assertFalse(servers.isError)
                assertTrue(servers.output.contains("chrome"))

                // Tools list merges pagination and hides disabled_tool
                val tools = router.execute("mcp chrome list", setOf(ConnectorId.MCP), workspaceFs) { ctx }
                assertFalse(tools.isError)
                assertTrue(tools.output.contains("screenshot"))
                assertFalse(tools.output.contains("blocked_tool"))
                assertEquals("Bearer tok-secret", lastAuth)

                val schema = router.execute("mcp chrome schema screenshot", setOf(ConnectorId.MCP), workspaceFs) { ctx }
                assertFalse(schema.isError)
                assertTrue(schema.output.contains("\"url\""))

                val blockedCall = router.execute("mcp chrome call blocked_tool '{}'", setOf(ConnectorId.MCP), workspaceFs) { ctx }
                assertTrue(blockedCall.isError)
                assertEquals(CliErrorCode.PERMISSION_DENIED, blockedCall.errorCode)

                // End-to-end via BuiltInToolExecutor: bridges image to vision channel + saves audio/pdf to workspace
                val executor = BuiltInToolExecutor(
                    webToolClient = WebToolClient(client),
                    cliRouter = router,
                    imageReader = ImageReader(client),
                    toolImageStorage = ToolImageStorage(tempToolImgDir),
                )
                val executed = executor.execute(
                    ToolExecutionRequest(
                        invocation = ToolCallInvocation(
                            id = "call-1",
                            name = "run_command",
                            arguments = """{"command":"mcp chrome call screenshot '{\"url\":\"https://example.com\"}'"}""",
                        ),
                        activeWebProvider = null,
                        defaultUserAgent = "TestUA",
                        enabledConnectors = setOf(ConnectorId.MCP),
                        connectorContextFor = { ctx },
                        conversationId = "conv-mcp",
                        workspaceFs = workspaceFs,
                    ),
                )
                assertFalse(executed.isError)
                assertTrue(executed.protocolResult.output.contains("captured ok"))
                assertTrue(executed.protocolResult.output.contains("Image attached"))
                assertTrue(executed.protocolResult.output.contains("Audio saved to mcp-artifacts/"))
                assertTrue(executed.protocolResult.output.contains("File saved to mcp-artifacts/"))
                assertEquals(1, executed.protocolResult.images.size)
                assertEquals("image/png", executed.protocolResult.images.first().mimeType)
                assertEquals(1, executed.persistedImages.size)

                val artifactFiles = File(tempWorkspaceDir, "mcp-artifacts").listFiles().orEmpty().map { it.name }
                assertTrue("Expected png artifact, got $artifactFiles", artifactFiles.any { it.endsWith(".png") })
                assertTrue("Expected mp3 artifact, got $artifactFiles", artifactFiles.any { it.endsWith(".mp3") })
                assertTrue("Expected pdf artifact, got $artifactFiles", artifactFiles.any { it.endsWith(".pdf") })

                // Resources & Prompts
                val resources = router.execute("mcp chrome resources", setOf(ConnectorId.MCP), workspaceFs) { ctx }
                assertFalse(resources.isError)
                assertTrue(resources.output.contains("mem://guide"))
                assertTrue(resources.output.contains("mem://doc/{id}"))

                val readRes = router.execute("mcp chrome read mem://guide", setOf(ConnectorId.MCP), workspaceFs) { ctx }
                assertFalse(readRes.isError)
                assertTrue(readRes.output.contains("hello from resource"))

                val prompts = router.execute("mcp chrome prompts", setOf(ConnectorId.MCP), workspaceFs) { ctx }
                assertFalse(prompts.isError)
                assertTrue(prompts.output.contains("summarize"))

                val promptRes = router.execute("""mcp chrome prompt summarize '{"topic":"MCP"}'""", setOf(ConnectorId.MCP), workspaceFs) { ctx }
                assertFalse(promptRes.isError)
                assertTrue(promptRes.output.contains("Summarize MCP"))
            } finally {
                mcpClient.close()
                tempWorkspaceDir.deleteRecursively()
                tempToolImgDir.deleteRecursively()
            }
        }
    }

    @Test
    fun mcpClientReusesSessionAndRecoversWhenSessionExpires() = runTest {
        val activeSessions = LinkedHashSet<String>()
        var nextSessionNum = 1
        var initCount = 0

        withLocalServer({ ex ->
            if (ex.requestMethod.equals("GET", ignoreCase = true)) {
                ex.sendResponseHeaders(405, -1)
                return@withLocalServer
            }
            if (ex.requestMethod.equals("DELETE", ignoreCase = true)) {
                ex.requestHeaders.getFirst("Mcp-Session-Id")?.let { activeSessions.remove(it) }
                ex.sendResponseHeaders(200, -1)
                return@withLocalServer
            }
            val sessionHeader = ex.requestHeaders.getFirst("Mcp-Session-Id")
            val body = ex.requestBody.bufferedReader(StandardCharsets.UTF_8).readText()
            when {
                body.contains("\"initialize\"") -> {
                    if (sessionHeader != null && sessionHeader in activeSessions) {
                        replyJson(
                            ex,
                            """{"jsonrpc":"2.0","error":{"code":-32600,"message":"Invalid Request: Server already initialized"},"id":null}""",
                            status = 400,
                        )
                        return@withLocalServer
                    }
                    initCount++
                    val sid = "sess-${nextSessionNum++}"
                    activeSessions.add(sid)
                    ex.responseHeaders.add("Mcp-Session-Id", sid)
                    replyText(
                        ex,
                        "event: message\ndata: {\"jsonrpc\":\"2.0\",\"id\":${extractIdLiteral(body)},\"result\":{\"protocolVersion\":\"2025-03-26\",\"capabilities\":{\"tools\":{}},\"serverInfo\":{\"name\":\"Playwright\",\"version\":\"1.0\"}}}\n\n",
                        "text/event-stream",
                    )
                }
                body.contains("notifications/initialized") -> {
                    if (sessionHeader == null || sessionHeader !in activeSessions) {
                        replyText(ex, "Session not found", "text/plain", status = 404)
                    } else {
                        ex.sendResponseHeaders(202, -1)
                    }
                }
                body.contains("\"tools/list\"") -> {
                    if (sessionHeader == null || sessionHeader !in activeSessions) {
                        replyText(ex, "Session not found", "text/plain", status = 404)
                        return@withLocalServer
                    }
                    replyText(
                        ex,
                        "event: message\ndata: {\"jsonrpc\":\"2.0\",\"id\":${extractIdLiteral(body)},\"result\":{\"tools\":[{\"name\":\"browser_navigate\",\"description\":\"Navigate\",\"inputSchema\":{\"type\":\"object\"}}]}}\n\n",
                        "text/event-stream",
                    )
                }
                body.contains("\"tools/call\"") -> {
                    if (sessionHeader == null || sessionHeader !in activeSessions) {
                        replyText(ex, "Session not found", "text/plain", status = 404)
                        return@withLocalServer
                    }
                    if (body.contains("\"transient_502\"")) {
                        replyText(ex, "Bad Gateway", "text/plain", status = 502)
                        return@withLocalServer
                    }
                    if (body.contains("\"transient_io\"")) {
                        ex.close()
                        return@withLocalServer
                    }
                    replyJson(
                        ex,
                        """{"jsonrpc":"2.0","id":${extractIdLiteral(body)},"result":{"content":[{"type":"text","text":"session=$sessionHeader"}]}}""",
                    )
                }
                else -> replyJson(ex, """{"jsonrpc":"2.0","id":1,"error":{"code":-32601,"message":"unknown"}}""", 400)
            }
        }) { baseUrl ->
            val serverCfg = McpServerConfig(
                id = "pw1",
                alias = "playwright",
                name = "Playwright MCP",
                url = "$baseUrl/mcp",
                transport = McpTransport.AUTO,
            )
            val mcpClient = McpClient(client)
            try {
                // 1. First listTools initializes session sess-1
                val firstTools = mcpClient.listTools(serverCfg, null, forceRefresh = true).getOrThrow()
                assertEquals(listOf("browser_navigate"), firstTools.map { it.name })
                assertEquals(1, initCount)

                // 2. Repeated forceRefresh listTools reuses sess-1 without re-initializing
                val secondTools = mcpClient.listTools(serverCfg, null, forceRefresh = true).getOrThrow()
                assertEquals(listOf("browser_navigate"), secondTools.map { it.name })
                assertEquals(1, initCount)

                // 3. callTool also reuses sess-1
                val firstCall = mcpClient.callTool(serverCfg, null, "browser_navigate", buildJsonObject {}).getOrThrow()
                assertEquals(listOf("session=sess-1"), firstCall.textParts)
                assertEquals(1, initCount)

                // 4. Simulate transient HTTP 502 and abrupt I/O drop -> must NOT terminate or reset live session sess-1
                assertTrue(mcpClient.callTool(serverCfg, null, "transient_502", buildJsonObject {}).isFailure)
                assertTrue(mcpClient.callTool(serverCfg, null, "transient_io", buildJsonObject {}).isFailure)
                assertEquals(1, initCount)
                val afterTransient = mcpClient.callTool(serverCfg, null, "browser_navigate", buildJsonObject {}).getOrThrow()
                assertEquals(listOf("session=sess-1"), afterTransient.textParts)
                assertEquals(1, initCount)

                // 5. Simulate server restart / session expiration -> client re-initializes cleanly and retries
                activeSessions.clear()
                val recoveredCall = mcpClient.callTool(serverCfg, null, "browser_navigate", buildJsonObject {}).getOrThrow()
                assertEquals(listOf("session=sess-2"), recoveredCall.textParts)
                assertEquals(2, initCount)
            } finally {
                mcpClient.close()
            }
        }
    }

    private fun extractIdLiteral(jsonBody: String): String =
        Regex("\"id\"\\s*:\\s*(\"[^\"]+\"|\\d+)").find(jsonBody)?.groupValues?.get(1) ?: "1"

    private suspend fun withLocalServer(handler: (HttpExchange) -> Unit, block: suspend (String) -> Unit) {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { ex -> handler(ex) }
        server.start()
        try {
            block("http://127.0.0.1:${server.address.port}")
        } finally {
            server.stop(0)
        }
    }

    private fun replyJson(ex: HttpExchange, json: String, status: Int = 200) =
        replyText(ex, json, "application/json; charset=utf-8", status)

    private fun replyText(ex: HttpExchange, body: String, contentType: String, status: Int = 200) {
        val bytes = body.toByteArray(StandardCharsets.UTF_8)
        ex.responseHeaders.add("Content-Type", contentType)
        ex.sendResponseHeaders(status, bytes.size.toLong())
        ex.responseBody.use { it.write(bytes) }
    }
}
