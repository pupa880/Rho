package app.rho.core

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
import app.rho.core.protocol.CliErrorCode
import app.rho.core.protocol.ConnectorExecutionContext
import app.rho.core.protocol.ImageReader
import app.rho.core.protocol.LlmChatRequest
import app.rho.core.protocol.McpClient
import app.rho.core.protocol.McpConnector
import app.rho.core.protocol.OpenAiChatAdapter
import app.rho.core.protocol.OpenAiResponsesAdapter
import app.rho.core.protocol.ToolCallExecutionResult
import app.rho.core.protocol.ToolCallInvocation
import app.rho.core.protocol.ToolImageAttachment
import app.rho.core.protocol.ToolLoopExchange
import app.rho.core.protocol.VirtualCliRouter
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets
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
    fun mcpConnectorWorksOverStreamableHttpAndOmitsBase64Images() = runTest {
        var lastAuth: String? = null
        withLocalServer({ ex ->
            lastAuth = ex.requestHeaders.getFirst("Authorization")
            val body = ex.requestBody.bufferedReader(StandardCharsets.UTF_8).readText()
            when {
                body.contains("\"initialize\"") -> {
                    ex.responseHeaders.add("Mcp-Session-Id", "sess-42")
                    replyJson(
                        ex,
                        """{"jsonrpc":"2.0","id":${extractId(body)},"result":{"protocolVersion":"2025-03-26","capabilities":{"tools":{}},"serverInfo":{"name":"demo","version":"1.0"}}}""",
                    )
                }
                body.contains("notifications/initialized") -> {
                    ex.sendResponseHeaders(202, -1)
                }
                body.contains("\"tools/list\"") -> {
                    replyJson(
                        ex,
                        """{"jsonrpc":"2.0","id":${extractId(body)},"result":{"tools":[{"name":"screenshot","description":"Take page screenshot","inputSchema":{"type":"object","properties":{"url":{"type":"string"}}}},{"name":"blocked_tool","description":"Should be hidden"}]}}""",
                    )
                }
                body.contains("\"tools/call\"") -> {
                    replyJson(
                        ex,
                        """{"jsonrpc":"2.0","id":${extractId(body)},"result":{"content":[{"type":"text","text":"captured ok"},{"type":"image","mimeType":"image/png","data":"iVBORw0KGgoAAAANSUhEUg=="}]}}""",
                    )
                }
                else -> replyJson(ex, """{"jsonrpc":"2.0","id":1,"error":{"code":-32601,"message":"unknown"}}""", 400)
            }
        }) { baseUrl ->
            val serverCfg = McpServerConfig(
                id = "srv1",
                alias = "chrome",
                name = "Chrome MCP",
                url = "$baseUrl/mcp",
                transport = McpTransport.AUTO,
                disabledTools = setOf("blocked_tool"),
            )
            val mcpClient = McpClient(client)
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

            val servers = router.execute("mcp list", setOf(ConnectorId.MCP)) { ctx }
            assertFalse(servers.isError)
            assertTrue(servers.output.contains("chrome"))

            val tools = router.execute("mcp chrome list", setOf(ConnectorId.MCP)) { ctx }
            assertFalse(tools.isError)
            assertTrue(tools.output.contains("screenshot"))
            assertFalse(tools.output.contains("blocked_tool"))
            assertEquals("Bearer tok-secret", lastAuth)

            val schema = router.execute("mcp chrome schema screenshot", setOf(ConnectorId.MCP)) { ctx }
            assertFalse(schema.isError)
            assertTrue(schema.output.contains("\"url\""))

            val blockedCall = router.execute("mcp chrome call blocked_tool '{}'", setOf(ConnectorId.MCP)) { ctx }
            assertTrue(blockedCall.isError)
            assertEquals(CliErrorCode.PERMISSION_DENIED, blockedCall.errorCode)

            val call = router.execute("""mcp chrome call screenshot '{"url":"https://example.com"}'""", setOf(ConnectorId.MCP)) { ctx }
            assertFalse(call.isError)
            assertTrue(call.output.contains("captured ok"))
            assertTrue(call.output.contains("base64 omitted"))
            assertFalse(call.output.contains("iVBORw0KGgo"))
        }
    }

    private fun extractId(jsonBody: String): String =
        Regex("\"id\"\\s*:\\s*(\\d+)").find(jsonBody)?.groupValues?.get(1) ?: "1"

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
