package app.rho.core

import app.rho.core.data.JsonStore
import app.rho.core.data.ModelRegistry
import app.rho.core.data.RhoRepository
import app.rho.core.model.BuiltInToolDefinitions
import app.rho.core.model.BuiltInToolId
import app.rho.core.model.BuiltInWebProviderPresets
import app.rho.core.model.ChatMessage
import app.rho.core.model.Conversation
import app.rho.core.model.LlmProtocolType
import app.rho.core.model.ModelCapabilities
import app.rho.core.model.ModelConfig
import app.rho.core.model.ProviderConfig
import app.rho.core.model.ToolCategory
import app.rho.core.model.WebProviderConfig
import app.rho.core.model.WebProviderKind
import app.rho.core.model.findMatchingLlmProviderForWebPreset
import app.rho.core.model.formatToolCategorySummary
import app.rho.core.protocol.llm.LlmChatRequest
import app.rho.core.protocol.llm.ModelsFetcher
import app.rho.core.protocol.llm.OpenAiChatAdapter
import app.rho.core.protocol.llm.OpenAiResponsesAdapter
import app.rho.core.protocol.llm.ToolCallExecutionResult
import app.rho.core.protocol.llm.ToolCallInvocation
import app.rho.core.protocol.llm.ToolLoopExchange
import app.rho.core.protocol.connectors.web.WebSearchParsers
import app.rho.core.protocol.connectors.web.WebToolClient
import app.rho.ui.components.activity.buildActiveSummaryText
import app.rho.ui.components.activity.buildSummaryText
import app.rho.ui.components.groupContentBlocks
import app.rho.core.model.ContentBlock
import app.rho.core.model.ToolCallStatus
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList

class WebToolsTest {

    @Test
    fun webToolClient_supportsSearchAndFetchAcrossAllSixPresets() = runTest {
        val requests = CopyOnWriteArrayList<Triple<String, String, String>>()
        withLocalServer({ ex ->
            val path = ex.requestURI.path
            val body = ex.requestBody.bufferedReader().readText()
            val auth = ex.requestHeaders.getFirst("Authorization")
                ?: ex.requestHeaders.getFirst("x-api-key").orEmpty()
            requests.add(Triple(path, auth, body))

            val respJson = when {
                path == "/v1/tools/search" -> """
                    {"results":[{"title":"DS Result","url":"https://ds.example","snippet":"short","summary":"long summary","content":"full md"}]}
                """
                path == "/v1/tools/fetch" -> """
                    {"title":"DS Page","content":"# Hello DeepSeek"}
                """
                path == "/v1/web-search" -> """
                    {"code":200,"data":{"webPages":{"value":[{"name":"Bocha Result","url":"https://bocha.example","snippet":"bocha snippet","siteName":"Site","datePublished":"2026-01-01"}]}}}
                """
                path == "/api/paas/v4/web_search" -> """
                    {"search_result":[{"title":"Zhipu Result","link":"https://zhipu.example","content":"zhipu snippet","media":"ZhipuMedia","publish_time":"2026-02-02"}]}
                """
                path == "/api/paas/v4/reader" -> """
                    {"reader_result":{"title":"Zhipu Page","url":"https://zhipu.example","content":"zhipu markdown"}}
                """
                path == "/search" && body.contains("max_results") -> """
                    {"results":[{"title":"Tavily Result","url":"https://tavily.example","content":"tavily snippet","raw_content":"raw"}]}
                """
                path == "/extract" -> """
                    {"results":[{"url":"https://tavily.example","raw_content":"tavily extracted"}]}
                """
                path == "/search" && body.contains("numResults") -> """
                    {"results":[{"title":"Exa Result","url":"https://exa.example","highlights":["hl1","hl2"],"text":"exa full"}]}
                """
                path == "/contents" -> """
                    {"results":[{"title":"Exa Page","url":"https://exa.example","text":"exa page text"}]}
                """
                path == "/v2/search" -> """
                    {"data":{"web":[{"title":"FC Result","url":"https://fc.example","description":"fc desc","markdown":"fc md"}]}}
                """
                path == "/v2/scrape" -> """
                    {"data":{"markdown":"# Firecrawl MD","metadata":{"title":"FC Page","sourceURL":"https://fc.example"}}}
                """
                else -> """{"error":{"message":"unexpected path $path"}}"""
            }.trimIndent().toByteArray()

            ex.responseHeaders.add("Content-Type", "application/json")
            val code = if (String(respJson).contains("unexpected path")) 404 else 200
            ex.sendResponseHeaders(code, respJson.size.toLong())
            ex.responseBody.use { it.write(respJson) }
        }) { base ->
            val client = WebToolClient(OkHttpClient())

            val ds = WebProviderConfig("ds", WebProviderKind.DEEPSEEK, "DeepSeek", base, "k-ds", includeContent = true)
            val dsSearch = client.search(ds, "kotlin").getOrThrow()
            assertEquals("DS Result", dsSearch.results.single().title)
            assertEquals("long summary", dsSearch.results.single().snippet)
            val dsFetch = client.fetch(ds, "https://ds.example").getOrThrow()
            assertEquals("DS Page", dsFetch.title)
            assertEquals("# Hello DeepSeek", dsFetch.content)

            val bocha = WebProviderConfig("bocha", WebProviderKind.BOCHA, "博查", "$base/v1", "k-bocha")
            val bochaSearch = client.search(bocha, "天气").getOrThrow()
            assertEquals("Bocha Result", bochaSearch.results.single().title)
            assertTrue(client.fetch(bocha, "https://bocha.example").isFailure)

            val zhipu = WebProviderConfig("zhipu", WebProviderKind.ZHIPU, "智谱", "$base/api/paas/v4", "k-zp", zhipuSearchEngine = "search_pro")
            val zhipuSearch = client.search(zhipu, "新闻").getOrThrow()
            assertEquals("Zhipu Result", zhipuSearch.results.single().title)
            val zhipuFetch = client.fetch(zhipu, "https://zhipu.example").getOrThrow()
            assertEquals("zhipu markdown", zhipuFetch.content)

            val tavily = WebProviderConfig("tavily", WebProviderKind.TAVILY, "Tavily", base, "k-tv")
            assertEquals("Tavily Result", client.search(tavily, "ai").getOrThrow().results.single().title)
            assertEquals("tavily extracted", client.fetch(tavily, "https://tavily.example").getOrThrow().content)

            val exa = WebProviderConfig("exa", WebProviderKind.EXA, "Exa", base, "k-exa")
            val exaSearch = client.search(exa, "rag").getOrThrow()
            assertEquals("hl1\nhl2", exaSearch.results.single().snippet)
            assertEquals("exa page text", client.fetch(exa, "https://exa.example").getOrThrow().content)
            assertTrue(requests.any { it.first == "/contents" && it.second == "k-exa" })

            val fc = WebProviderConfig("fc", WebProviderKind.FIRECRAWL, "Firecrawl", "$base/v2", "k-fc", includeContent = true)
            assertEquals("FC Result", client.search(fc, "crawl").getOrThrow().results.single().title)
            assertEquals("# Firecrawl MD", client.fetch(fc, "https://fc.example").getOrThrow().content)
        }
    }

    @Test
    fun adapters_serializeToolsAndToolExchangesCorrectly() {
        val chatProvider = ProviderConfig(
            name = "DeepSeek",
            protocol = LlmProtocolType.OPENAI_CHAT,
            baseUrl = "https://api.deepseek.com",
        )
        val model = ModelConfig(id = "deepseek-flash", capabilities = ModelCapabilities(supportsTools = true))
        val activeWeb = WebProviderConfig("ds", WebProviderKind.DEEPSEEK, "DeepSeek", "https://api.deepseek.com", "sk-ds")
        // Web capabilities are converged into run_command; BuiltInToolDefinitions only exposes read_image & run_js.
        assertTrue(BuiltInToolDefinitions.forEnabledTools(setOf(BuiltInToolId.WEB_SEARCH, BuiltInToolId.WEB_FETCH), activeWeb).isEmpty())
        val tools = listOf(app.rho.core.protocol.cli.VirtualCliToolDefinition.runCommand(workspaceEnabled = false, webEnabled = true))

        val exchange = ToolLoopExchange(
            assistantText = "",
            reasoningContent = "我需要搜索一下",
            calls = listOf(ToolCallInvocation("call_1", "run_command", """{"command":"web search rho"}""")),
            results = listOf(ToolCallExecutionResult("call_1", "run_command", "结果1")),
        )
        val chatBody = OpenAiChatAdapter(OkHttpClient()).buildRequestBody(
            LlmChatRequest(
                provider = chatProvider,
                model = model,
                messages = listOf(ChatMessage.user("查一下 rho")),
                tools = tools,
                toolExchanges = listOf(exchange),
            ),
            includeUsage = true,
        )
        assertTrue(chatBody.contains("\"tools\""))
        assertTrue(chatBody.contains("\"reasoning_content\":\"我需要搜索一下\""))
        assertTrue(chatBody.contains("\"role\":\"tool\""))
        assertTrue(chatBody.contains("\"tool_call_id\":\"call_1\""))

        val respProvider = chatProvider.copy(protocol = LlmProtocolType.OPENAI_RESPONSES)
        val respAdapter = OpenAiResponsesAdapter(OkHttpClient())
        val statefulBody = respAdapter.buildRequestBody(
            LlmChatRequest(
                provider = respProvider,
                model = model,
                messages = listOf(ChatMessage.user("查一下 rho")),
                previousResponseId = "resp_round_1",
                tools = tools,
                toolExchanges = listOf(exchange),
            ),
            stateful = true,
        )
        assertTrue(statefulBody.contains("\"previous_response_id\":\"resp_round_1\""))
        assertTrue(statefulBody.contains("\"type\":\"function_call_output\""))
        assertFalse(statefulBody.contains("\"type\":\"function_call\""))

        val statelessBody = respAdapter.buildRequestBody(
            LlmChatRequest(
                provider = respProvider,
                model = model,
                messages = listOf(ChatMessage.user("查一下 rho")),
                tools = tools,
                toolExchanges = listOf(exchange),
            ),
            stateful = false,
        )
        assertTrue(statelessBody.contains("\"type\":\"function_call\""))
        assertTrue(statelessBody.contains("\"type\":\"function_call_output\""))
        assertTrue(statelessBody.contains("查一下 rho"))
    }

    @Test
    fun capabilities_parseToolCallAndLegacyFallbackAndKeyReuse() {
        val registry = ModelRegistry()
        val devJson = """
            {
              "openai": {
                "api": "https://api.openai.com/v1",
                "models": {
                  "gpt-test-tools": { "id": "gpt-test-tools", "tool_call": true },
                  "gpt-no-tools": { "id": "gpt-no-tools", "tool_call": false }
                }
              }
            }
        """.trimIndent()
        val parsed = registry.parseModelsDevData(devJson)
        assertEquals(true, parsed.entries["gpt-test-tools"]?.supportsTools)
        assertEquals(false, parsed.entries["gpt-no-tools"]?.supportsTools)

        val fetcher = ModelsFetcher(OkHttpClient())
        val openRouterJson = """
            {
              "data": [
                {"id": "a/with-tools", "supported_parameters": ["temperature", "tools"]},
                {"id": "b/without-tools", "supported_parameters": ["temperature"]}
              ]
            }
        """.trimIndent()
        val models = fetcher.parseModelsResponse(openRouterJson)
        assertEquals(true, models.first { it.id == "a/with-tools" }.upstreamCapabilities?.supportsTools)
        assertEquals(false, models.first { it.id == "b/without-tools" }.upstreamCapabilities?.supportsTools)

        val llmProviders = listOf(
            ProviderConfig(name = "DeepSeek 官方", protocol = LlmProtocolType.OPENAI_CHAT, baseUrl = "https://api.deepseek.com", apiKey = "sk-ds-123"),
            ProviderConfig(name = "智谱", protocol = LlmProtocolType.OPENAI_CHAT, baseUrl = "https://open.bigmodel.cn/api/paas/v4", apiKey = ""),
        )
        assertEquals(
            "sk-ds-123",
            findMatchingLlmProviderForWebPreset(BuiltInWebProviderPresets.byKind(WebProviderKind.DEEPSEEK), llmProviders)?.apiKey,
        )
        assertNull(
            findMatchingLlmProviderForWebPreset(BuiltInWebProviderPresets.byKind(WebProviderKind.ZHIPU), llmProviders),
        )
    }

    @Test
    fun repository_persistsWebProvidersActiveSelectionAndLegacyToolSupport() {
        val dir = Files.createTempDirectory("rho-webtools-test").toFile()
        try {
            val repo = RhoRepository(dir)
            val ds = BuiltInWebProviderPresets.byKind(WebProviderKind.DEEPSEEK).toDefaultConfig().copy(apiKey = "k1")
            val tv = BuiltInWebProviderPresets.byKind(WebProviderKind.TAVILY).toDefaultConfig().copy(apiKey = "k2")
            repo.providerStore.upsertWebProvider(ds) // first configured auto-activates
            assertEquals("deepseek", repo.settings.value.activeWebProviderId)
            repo.providerStore.upsertWebProvider(tv, activate = true)
            assertEquals("tavily", repo.settings.value.activeWebProviderId)

            val conv = Conversation(enabledTools = setOf(BuiltInToolId.WEB_SEARCH, BuiltInToolId.WEB_FETCH))
                .appendMessage(ChatMessage.user("hello"))
            repo.conversationStore.upsertConversation(conv)

            val reloadedStore = JsonStore(dir)
            assertEquals(2, reloadedStore.loadWebProviders().size)
            assertEquals("tavily", reloadedStore.loadSettings().activeWebProviderId)
            assertEquals(
                setOf(BuiltInToolId.WEB_SEARCH, BuiltInToolId.WEB_FETCH),
                reloadedStore.loadConversations().single().enabledTools,
            )

            // Legacy model with supportsTools == null falls back to registry; explicit false is respected.
            val p = ProviderConfig(name = "DeepSeek", protocol = LlmProtocolType.OPENAI_CHAT, baseUrl = "https://api.deepseek.com")
            assertTrue(repo.providerStore.effectiveSupportsTools(p, ModelConfig(id = "deepseek-flash", capabilities = ModelCapabilities(supportsTools = null))))
            assertFalse(repo.providerStore.effectiveSupportsTools(p, ModelConfig(id = "deepseek-flash", capabilities = ModelCapabilities(supportsTools = false))))

            // Level-1 category summary helper accurately reflects provider capabilities and enabled tools.
            assertEquals(
                "未配置提供商",
                formatToolCategorySummary(ToolCategory.INTERNET, setOf(BuiltInToolId.WEB_SEARCH), null, hasAnyConfiguredProvider = false),
            )
            assertEquals(
                "已启用：网络搜索 · 网页抓取（DeepSeek）",
                formatToolCategorySummary(ToolCategory.INTERNET, setOf(BuiltInToolId.WEB_SEARCH, BuiltInToolId.WEB_FETCH), ds, hasAnyConfiguredProvider = true),
            )
            val bocha = BuiltInWebProviderPresets.byKind(WebProviderKind.BOCHA).toDefaultConfig().copy(apiKey = "kb")
            assertEquals(
                "已启用：网络搜索（博查 (Bocha)）",
                formatToolCategorySummary(ToolCategory.INTERNET, setOf(BuiltInToolId.WEB_SEARCH, BuiltInToolId.WEB_FETCH), bocha, hasAnyConfiguredProvider = true),
            )
            assertEquals(
                "未启用（DeepSeek）",
                formatToolCategorySummary(ToolCategory.INTERNET, emptySet(), ds, hasAnyConfiguredProvider = true),
            )

            // Interleaved thinking + tool calls preserve exact chronological order and produce expected summary text.
            val interleaved = listOf(
                ContentBlock.ThinkingBlock(id = "t1", text = "first", durationMs = 1200L),
                ContentBlock.ToolCallBlock(id = "c1", name = "web_search", status = ToolCallStatus.DONE),
                ContentBlock.ThinkingBlock(id = "t2", text = "second", durationMs = 800L),
                ContentBlock.ToolCallBlock(id = "c2", name = "web_fetch", status = ToolCallStatus.RUNNING),
            )
            val segments = groupContentBlocks(
                interleaved,
                isMessageStreaming = true,
                groupDurations = mapOf("t1" to 18_000L),
            )
            val group = segments.single() as app.rho.ui.components.MessageSegment.ActivityGroup
            assertEquals(18_000L, group.durationMs)
            assertEquals(listOf("t1", "c1", "t2", "c2"), group.items.map {
                when (it) {
                    is ContentBlock.ThinkingBlock -> it.id
                    is ContentBlock.ToolCallBlock -> it.id
                    is ContentBlock.TextBlock -> it.id
                    is ContentBlock.QuoteBlock -> it.id
                }
            })
            assertEquals("思考了 2.0 秒", buildSummaryText(hasThinking = true, thinkingMs = 2000L, toolCount = 0))
            assertEquals("思考了 4.2 秒", buildSummaryText(hasThinking = true, thinkingMs = 2000L, toolCount = 0, groupDurationMs = 4200L))
            assertEquals("工作了 18 秒 · 2 个工具", buildSummaryText(hasThinking = true, thinkingMs = 2000L, toolCount = 2, groupDurationMs = 18_000L))
            assertEquals("工作了 12 秒 · 1 个工具", buildSummaryText(hasThinking = false, thinkingMs = 0L, toolCount = 1, groupDurationMs = 12_000L))
            assertEquals("调用了 1 个工具", buildSummaryText(hasThinking = false, thinkingMs = 0L, toolCount = 1))
            assertEquals("工作了 18 秒 · 2 个工具（1 个失败）", buildSummaryText(hasThinking = true, thinkingMs = 2000L, toolCount = 2, groupDurationMs = 18_000L, errorToolCount = 1))
            assertEquals("调用了 1 个工具（1 个失败）", buildSummaryText(hasThinking = false, thinkingMs = 0L, toolCount = 1, errorToolCount = 1))
            assertEquals("思考中…", buildActiveSummaryText(isCurrentlyThinking = true, runningToolCount = 0, elapsedMs = 0L))
            assertEquals("思考中 · 18 秒", buildActiveSummaryText(isCurrentlyThinking = true, runningToolCount = 0, elapsedMs = 18_000L))
            assertEquals("调用工具中 · 21 秒", buildActiveSummaryText(isCurrentlyThinking = false, runningToolCount = 2, elapsedMs = 21_000L))
            assertEquals("等待回复 · 25 秒", buildActiveSummaryText(isCurrentlyThinking = false, runningToolCount = 0, elapsedMs = 25_000L))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun deepSeekImageSearchSupportsTextToImageImageToImageRegionAndGating() = runTest {
        val capturedBodies = mutableListOf<String>()
        withLocalServer({ exchange ->
            val body = exchange.requestBody.readBytes().decodeToString()
            capturedBodies += body
            val resp = """
                {
                  "type": "text_to_image",
                  "results": [
                    {
                      "image": {
                        "originurl": "https://origin.example.com/poster.png",
                        "image_alt": "DeepSeek V4 poster",
                        "url": "https://img.deepseek.com/tmp/full-token",
                        "thumbnail_url": "https://img.deepseek.com/tmp/thumb-token"
                      },
                      "title": "DeepSeek V4 Poster",
                      "url": "https://example.com/posters/v4",
                      "snippet": "Official poster for DeepSeek V4 release.",
                      "summary": "Long summary that should not be preferred over snippet",
                      "site_name": "Example News",
                      "date": "2026-06-01T08:00:00+08:00"
                    }
                  ]
                }
            """.trimIndent()
            val bytes = resp.toByteArray(Charsets.UTF_8)
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }) { baseUrl ->
            val ds = BuiltInWebProviderPresets.byKind(WebProviderKind.DEEPSEEK)
                .toDefaultConfig()
                .copy(baseUrl = baseUrl, apiKey = "ds-key", searchCount = 4)
            val bocha = BuiltInWebProviderPresets.byKind(WebProviderKind.BOCHA)
                .toDefaultConfig()
                .copy(baseUrl = baseUrl, apiKey = "bocha-key")

            // Gating: only DeepSeek enables `web image` subcommand in WebCliRuntime.
            val dsWeb = app.rho.core.protocol.connectors.web.WebCliRuntime(
                webToolClient = WebToolClient(OkHttpClient()),
                activeProvider = ds,
                defaultUserAgent = "TestUA",
                searchEnabled = true,
                fetchEnabled = true,
                imageSearchEnabled = true,
            )
            assertTrue("image" in dsWeb.enabledSubcommands())
            val bochaWeb = app.rho.core.protocol.connectors.web.WebCliRuntime(
                webToolClient = WebToolClient(OkHttpClient()),
                activeProvider = bocha,
                defaultUserAgent = "TestUA",
                searchEnabled = true,
                fetchEnabled = true,
                imageSearchEnabled = true,
            )
            assertFalse("image" in bochaWeb.enabledSubcommands())

            val client = WebToolClient(OkHttpClient())

            // 1. text_to_image
            val t2i = client.imageSearch(config = ds, query = "DeepSeek V4 poster", count = 3).getOrThrow()
            assertEquals(1, t2i.results.size)
            assertEquals("https://img.deepseek.com/tmp/full-token", t2i.results.first().imageUrl)
            assertTrue(capturedBodies[0].contains(""""type":"text_to_image""""))
            assertTrue(capturedBodies[0].contains(""""count":3"""))
            assertFalse(capturedBodies[0].contains(""""image":"""))
            val formatted = WebSearchParsers.formatImageSearchForModel(t2i)
            assertTrue(formatted.contains("Image: https://img.deepseek.com/tmp/full-token"))
            assertTrue(formatted.contains("Thumbnail: https://img.deepseek.com/tmp/thumb-token"))
            assertTrue(formatted.contains("Official poster for DeepSeek V4 release."))

            // 2. image_to_image with HTTP URL + region
            val i2iUrl = client.imageSearch(
                config = ds,
                query = "similar style",
                imageUrl = "https://example.com/query.png",
                region = app.rho.core.model.WebImageSearchRegion(0.1, 0.2, 0.8, 0.9),
            ).getOrThrow()
            assertEquals(1, i2iUrl.results.size)
            assertTrue(capturedBodies[1].contains(""""type":"image_to_image""""))
            assertTrue(capturedBodies[1].contains(""""url":"https://example.com/query.png""""))
            assertTrue(capturedBodies[1].contains(""""x_min":0.1"""))
            assertTrue(capturedBodies[1].contains(""""y_max":0.9"""))

            // 3. image_to_image with data:image URI strips prefix into pure base64
            val i2iB64 = client.imageSearch(
                config = ds,
                imageUrl = "data:image/png;base64,iVBORw0KGgo=",
            ).getOrThrow()
            assertEquals(1, i2iB64.results.size)
            assertTrue(capturedBodies[2].contains(""""type":"image_to_image""""))
            assertTrue(capturedBodies[2].contains(""""base64":"iVBORw0KGgo=""""))
            assertFalse(capturedBodies[2].contains("data:image/png"))

            // 4. Non-DeepSeek provider rejects imageSearch
            val unsupported = client.imageSearch(config = bocha, query = "cat")
            assertTrue(unsupported.isFailure)
        }
    }

    private suspend fun withLocalServer(
        handler: (HttpExchange) -> Unit,
        block: suspend (String) -> Unit,
    ) {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { ex -> handler(ex) }
        server.start()
        try {
            block("http://127.0.0.1:${server.address.port}")
        } finally {
            server.stop(0)
        }
    }
}
