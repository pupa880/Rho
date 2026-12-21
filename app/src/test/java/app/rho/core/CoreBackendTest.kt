package app.rho.core

import app.rho.core.data.JsonStore
import app.rho.core.data.ModelRegistry
import app.rho.core.data.RhoRepository
import app.rho.core.model.AppSettings
import app.rho.core.model.CapabilitySource
import app.rho.core.model.ChatMessage
import app.rho.core.model.ContentBlock
import app.rho.core.model.Conversation
import app.rho.core.model.LlmProtocolType
import app.rho.core.model.MessageRole
import app.rho.core.model.Modality
import app.rho.core.model.ModelCapabilities
import app.rho.core.model.ModelConfig
import app.rho.core.model.ProviderConfig
import app.rho.core.model.ReasoningEffort
import app.rho.core.protocol.HeaderBuilder
import app.rho.core.protocol.LlmChatRequest
import app.rho.core.protocol.LlmStreamEvent
import app.rho.core.protocol.ModelsFetcher
import app.rho.core.protocol.OpenAiChatAdapter
import app.rho.core.protocol.OpenAiResponsesAdapter
import app.rho.core.protocol.UrlNormalizer
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.flow.toList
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

class CoreBackendTest {

    @Test
    fun urlNormalizer_handlesCommonRelayFormats() {
        assertEquals(
            "https://api.deepseek.com/v1/chat/completions",
            UrlNormalizer.buildEndpointUrl("https://api.deepseek.com", "chat/completions"),
        )
        assertEquals(
            "https://api.openai.com/v1/responses",
            UrlNormalizer.buildEndpointUrl("https://api.openai.com/v1/", "responses"),
        )
        assertEquals(
            "https://generativelanguage.googleapis.com/v1beta/openai/chat/completions",
            UrlNormalizer.buildEndpointUrl("https://generativelanguage.googleapis.com/v1beta/openai", "chat/completions"),
        )
        assertEquals(
            "https://open.bigmodel.cn/api/paas/v4/models",
            UrlNormalizer.buildEndpointUrl("https://open.bigmodel.cn/api/paas/v4", "models"),
        )
        assertEquals(
            "https://custom.relay.example/chat/completions",
            UrlNormalizer.buildEndpointUrl("https://custom.relay.example/chat/completions#", "chat/completions"),
        )
    }

    @Test
    fun headerBuilder_injectsFirefoxUa_omitsBlankKey_andRespectsOverrides() {
        val providerNoKey = ProviderConfig(
            name = "Ollama",
            protocol = LlmProtocolType.OPENAI_CHAT,
            baseUrl = "http://localhost:11434/v1",
            apiKey = "",
            customHeaders = mapOf("user-agent" to "MyCustomUA/1.0", "X-Test" to "42"),
        )
        val headers = HeaderBuilder.build(providerNoKey, acceptEventStream = true)
        assertNull(headers["Authorization"])
        assertEquals("MyCustomUA/1.0", headers["User-Agent"])
        assertEquals("42", headers["X-Test"])

        val defaultUaProvider = ProviderConfig(
            name = "DeepSeek",
            protocol = LlmProtocolType.OPENAI_CHAT,
            baseUrl = "https://api.deepseek.com",
            apiKey = "sk-test",
        )
        val headers2 = HeaderBuilder.build(defaultUaProvider, acceptEventStream = true)
        assertEquals(AppSettings.DEFAULT_FIREFOX_USER_AGENT, headers2["User-Agent"])
        assertEquals("Bearer sk-test", headers2["Authorization"])

        val disabledUa = defaultUaProvider.copy(useDefaultUserAgent = false)
        assertNull(HeaderBuilder.build(disabledUa)["User-Agent"])
    }

    @Test
    fun openAiChatAdapter_streamsReasoningTextToolCalls_andRetriesWithoutStreamOptions() = runTest {
        val seenBodies = CopyOnWriteArrayList<String>()
        val seenUserAgents = CopyOnWriteArrayList<String>()

        withLocalServer(handler = { exchange ->
            val body = exchange.requestBody.bufferedReader().readText()
            seenBodies.add(body)
            seenUserAgents.add(exchange.requestHeaders.getFirst("User-Agent").orEmpty())

            if (body.contains("stream_options")) {
                val err = """{"error":{"message":"Unknown parameter: stream_options"}}""".toByteArray()
                exchange.sendResponseHeaders(400, err.size.toLong())
                exchange.responseBody.use { it.write(err) }
            } else {
                val sse = buildString {
                    appendLine("""data: {"choices":[{"delta":{"reasoning_content":"先想一下"}}]}""")
                    appendLine()
                    appendLine("""data: {"choices":[{"delta":{"tool_calls":[{"index":0,"id":"call_1","function":{"name":"web_search","arguments":"{\"q\":"}}]}}]}""")
                    appendLine()
                    appendLine("""data: {"choices":[{"delta":{"tool_calls":[{"index":0,"function":{"arguments":"\"rho\"}"}}]}}]}""")
                    appendLine()
                    appendLine("""data: {"choices":[{"delta":{"content":"你好"},"finish_reason":null}]}""")
                    appendLine()
                    appendLine("""data: {"choices":[{"delta":{},"finish_reason":"stop"}],"usage":{"prompt_tokens":10,"completion_tokens":20,"total_tokens":30}}""")
                    appendLine()
                    appendLine("data: [DONE]")
                    appendLine()
                }.toByteArray()
                exchange.responseHeaders.add("Content-Type", "text/event-stream")
                exchange.sendResponseHeaders(200, sse.size.toLong())
                exchange.responseBody.use { it.write(sse) }
            }
        }) { baseUrl ->
            val provider = ProviderConfig(
                name = "TestChat",
                protocol = LlmProtocolType.OPENAI_CHAT,
                baseUrl = baseUrl,
                apiKey = "sk-demo",
            )
            val model = ModelConfig(
                id = "deepseek-reasoner",
                capabilities = ModelCapabilities(supportsReasoning = true),
            )
            val adapter = OpenAiChatAdapter(OkHttpClient())
            val events = adapter.streamChat(
                LlmChatRequest(
                    provider = provider,
                    model = model,
                    messages = listOf(ChatMessage.user("hi")),
                    reasoningEffort = ReasoningEffort.HIGH,
                )
            ).toList()

            assertEquals(2, seenBodies.size)
            assertTrue(seenBodies[0].contains("stream_options"))
            assertFalse(seenBodies[1].contains("stream_options"))
            assertTrue(seenBodies[1].contains("\"reasoning_effort\":\"high\""))
            assertEquals(AppSettings.DEFAULT_FIREFOX_USER_AGENT, seenUserAgents[0])

            assertTrue(events.any { it == LlmStreamEvent.ReasoningDelta("先想一下") })
            assertTrue(events.any { it == LlmStreamEvent.TextDelta("你好") })
            assertTrue(events.any { it is LlmStreamEvent.ToolCallDelta && it.id == "call_1" && it.name == "web_search" })
            assertTrue(events.any { it is LlmStreamEvent.UsageReported && it.usage.totalTokens == 30 })
            assertTrue(events.last() is LlmStreamEvent.Completed)
        }
    }

    @Test
    fun openAiResponsesAdapter_usesStatefulFirst_andFallsBackToStatelessOnFailure() = runTest {
        val seenBodies = CopyOnWriteArrayList<String>()

        withLocalServer(handler = { exchange ->
            val body = exchange.requestBody.bufferedReader().readText()
            seenBodies.add(body)

            if (body.contains("previous_response_id")) {
                val err = """{"error":{"message":"previous_response_id is not supported"}}""".toByteArray()
                exchange.sendResponseHeaders(400, err.size.toLong())
                exchange.responseBody.use { it.write(err) }
            } else {
                val sse = buildString {
                    appendLine("event: response.created")
                    appendLine("""data: {"type":"response.created","response":{"id":"resp_new"}}""")
                    appendLine()
                    appendLine("event: response.reasoning_summary_text.delta")
                    appendLine("""data: {"type":"response.reasoning_summary_text.delta","delta":"推理中"}""")
                    appendLine()
                    appendLine("event: response.output_text.delta")
                    appendLine("""data: {"type":"response.output_text.delta","delta":"回退成功"}""")
                    appendLine()
                    appendLine("event: response.completed")
                    appendLine("""data: {"type":"response.completed","response":{"id":"resp_new","status":"completed","usage":{"input_tokens":12,"output_tokens":8,"total_tokens":20}}}""")
                    appendLine()
                }.toByteArray()
                exchange.responseHeaders.add("Content-Type", "text/event-stream")
                exchange.sendResponseHeaders(200, sse.size.toLong())
                exchange.responseBody.use { it.write(sse) }
            }
        }) { baseUrl ->
            val provider = ProviderConfig(
                name = "TestResponses",
                protocol = LlmProtocolType.OPENAI_RESPONSES,
                baseUrl = baseUrl,
                statefulResponses = true,
            )
            val model = ModelConfig(
                id = "gpt-5",
                capabilities = ModelCapabilities(supportsReasoning = true, reasoningEfforts = listOf("low", "medium", "high")),
            )
            val history = listOf(
                ChatMessage.user("第一问"),
                ChatMessage(
                    role = MessageRole.ASSISTANT,
                    blocks = listOf(ContentBlock.TextBlock(text = "第一答")),
                    providerId = provider.id,
                    modelId = model.id,
                    responseId = "resp_prev",
                ),
                ChatMessage.user("第二问"),
            )

            val adapter = OpenAiResponsesAdapter(OkHttpClient())
            val events = adapter.streamChat(
                LlmChatRequest(
                    provider = provider,
                    model = model,
                    messages = history,
                    previousResponseId = "resp_prev",
                    reasoningEffort = ReasoningEffort.MEDIUM,
                )
            ).toList()

            assertEquals(2, seenBodies.size)
            // First request should be stateful and only carry the newest user turn.
            assertTrue(seenBodies[0].contains("\"previous_response_id\":\"resp_prev\""))
            assertFalse(seenBodies[0].contains("第一问"))
            assertTrue(seenBodies[0].contains("第二问"))
            // Fallback request should drop previous_response_id and include full history.
            assertFalse(seenBodies[1].contains("previous_response_id"))
            assertTrue(seenBodies[1].contains("第一问"))
            assertTrue(seenBodies[1].contains("第一答"))
            assertTrue(seenBodies[1].contains("第二问"))

            assertTrue(events.any { it is LlmStreamEvent.FallbackToStateless })
            assertTrue(events.any { it == LlmStreamEvent.ResponseStarted("resp_new") })
            assertTrue(events.any { it == LlmStreamEvent.ReasoningDelta("推理中") })
            assertTrue(events.any { it == LlmStreamEvent.TextDelta("回退成功") })
            assertTrue(events.any { it is LlmStreamEvent.UsageReported && it.usage.outputTokens == 8 })
            assertEquals("resp_new", (events.last() as LlmStreamEvent.Completed).responseId)
        }
    }

    @Test
    fun modelsFetcher_andModelRegistry_parseUpstreamAndModelsDevMetadata() {
        val fetcher = ModelsFetcher(OkHttpClient())
        val raw = """
            {
              "data": [
                {
                  "id": "openai/gpt-4o:free",
                  "name": "GPT-4o Free",
                  "context_length": 128000,
                  "architecture": {"input_modalities": ["text", "image"]},
                  "top_provider": {"max_completion_tokens": 16384}
                },
                {
                  "id": "deepseek-ai/DeepSeek-R1"
                }
              ]
            }
        """.trimIndent()

        val registry = ModelRegistry()
        val parsed = fetcher.parseModelsResponse(raw).map { it.toModelConfig(registry::lookup) }
        val r1 = parsed.first { it.id == "deepseek-ai/DeepSeek-R1" }
        val gpt4o = parsed.first { it.id == "openai/gpt-4o:free" }

        assertEquals(CapabilitySource.UPSTREAM, gpt4o.capabilitySource)
        assertTrue(gpt4o.capabilities.supportsVision)
        assertEquals(128_000, gpt4o.capabilities.contextWindow)
        assertEquals(16_384, gpt4o.capabilities.maxOutputTokens)

        assertEquals(CapabilitySource.REGISTRY, r1.capabilitySource)
        assertTrue(r1.capabilities.supportsReasoning)
        assertFalse(r1.capabilities.supportsVision)

        val devJson = """
            {
              "cortecs": {
                "api": "https://api.cortecs.ai/v1",
                "models": {
                  "deepseek-v4.1-flash": {
                    "id": "deepseek-v4.1-flash",
                    "reasoning": true,
                    "reasoning_options": [
                      {"type": "effort", "values": ["low", "medium", "high"]}
                    ],
                    "modalities": {"input": ["text"]},
                    "limit": {"context": 128000, "output": 32000}
                  }
                }
              },
              "deepseek": {
                "api": "https://api.deepseek.com",
                "models": {
                  "deepseek-v4.1-flash": {
                    "id": "deepseek-v4.1-flash",
                    "reasoning": true,
                    "reasoning_options": [
                      {"type": "toggle"},
                      {"type": "effort", "values": ["default", "low", "high", "max"]}
                    ],
                    "modalities": {"input": ["text", "image"]},
                    "limit": {"context": 1000000, "output": 384000}
                  }
                }
              },
              "custom": {
                "models": {
                  "acme/vision-thinker": {
                    "id": "acme/vision-thinker",
                    "reasoning": true,
                    "reasoning_options": [
                      {"type": "effort", "values": ["minimal", "low", "high", "xhigh", "max"]}
                    ],
                    "modalities": {"input": ["text", "image"]},
                    "limit": {"context": 256000, "output": 32000}
                  }
                }
              }
            }
        """.trimIndent()
        val parsedDev = registry.parseModelsDevData(devJson)
        val caps = parsedDev.entries["vision-thinker"]
        assertNotNull(caps)
        assertTrue(caps!!.supportsVision)
        assertTrue(caps.supportsReasoning)
        assertFalse(caps.supportsReasoningToggle)
        assertEquals(listOf("minimal", "low", "high", "xhigh", "max"), caps.reasoningEfforts)
        assertEquals(256_000, caps.contextWindow)
        assertEquals(32_000, caps.maxOutputTokens)

        // End-to-end refresh & provider-specific lookup
        val dsHostCaps = parsedDev.providerEntries["deepseek"]?.get("deepseek-v4.1-flash")
        val cortecsCaps = parsedDev.providerEntries["cortecs"]?.get("deepseek-v4.1-flash")
        assertNotNull(dsHostCaps)
        assertNotNull(cortecsCaps)
        assertTrue(dsHostCaps!!.supportsReasoningToggle)
        assertEquals(listOf("low", "high", "max"), dsHostCaps.reasoningEfforts)
        assertEquals(
            listOf(
                ReasoningEffort.AUTO,
                ReasoningEffort.NONE,
                ReasoningEffort.LOW,
                ReasoningEffort.HIGH,
                ReasoningEffort.MAX,
            ),
            dsHostCaps.effectiveEffortOptions(),
        )
        assertEquals(ReasoningEffort.AUTO, dsHostCaps.effectiveDisplayEffort(ReasoningEffort.MEDIUM))
        assertFalse(cortecsCaps!!.supportsReasoningToggle)
        assertEquals(listOf("low", "medium", "high"), cortecsCaps.reasoningEfforts)
        assertEquals("deepseek", parsedDev.providerHosts["api.deepseek.com"])
        assertEquals("cortecs", parsedDev.providerHosts["api.cortecs.ai"])
        // Global fallback prefers canonical official deepseek even though cortecs appeared earlier in JSON.
        assertEquals(dsHostCaps, parsedDev.entries["deepseek-v4.1-flash"])
    }

    @Test
    fun modelRegistry_refreshAndLookup_prefersMatchingProviderHostAndPersistsCache() = runTest {
        val devJson = """
            {
              "cortecs": {
                "api": "https://api.cortecs.ai/v1",
                "models": {
                  "deepseek-v4.1-flash": {
                    "id": "deepseek-v4.1-flash",
                    "reasoning": true,
                    "reasoning_options": [
                      {"type": "effort", "values": ["low", "medium", "high"]}
                    ],
                    "limit": {"context": 128000, "output": 32000}
                  }
                }
              },
              "deepseek": {
                "api": "https://api.deepseek.com",
                "models": {
                  "deepseek-v4.1-flash": {
                    "id": "deepseek-v4.1-flash",
                    "reasoning": true,
                    "reasoning_options": [
                      {"type": "toggle"},
                      {"type": "effort", "values": ["low", "high", "max"]}
                    ],
                    "limit": {"context": 1000000, "output": 384000}
                  }
                }
              }
            }
        """.trimIndent()
        val tempFile = Files.createTempFile("rho-registry-", ".json").toFile()
        try {
            withLocalServer(handler = { exchange ->
                val bytes = devJson.toByteArray()
                exchange.responseHeaders.add("Content-Type", "application/json")
                exchange.sendResponseHeaders(200, bytes.size.toLong())
                exchange.responseBody.use { it.write(bytes) }
            }) { baseUrl ->
                val reg = ModelRegistry(cacheFile = tempFile, httpClient = OkHttpClient())
                val res = reg.refreshFromModelsDev("$baseUrl/api.json")
                assertTrue(res.isSuccess)

                // Reload from persisted cache to verify serialization round-trip.
                val reloaded = ModelRegistry(cacheFile = tempFile)
                val official = reloaded.lookup("deepseek-v4.1-flash", "https://api.deepseek.com", "DeepSeek")
                assertEquals(listOf("low", "high", "max"), official?.reasoningEfforts)
                assertTrue(official?.supportsReasoningToggle == true)

                val cortecs = reloaded.lookup("deepseek-v4.1-flash", "https://api.cortecs.ai/v1", "Cortecs")
                assertEquals(listOf("low", "medium", "high"), cortecs?.reasoningEfforts)
                assertFalse(cortecs?.supportsReasoningToggle == true)

                val fallback = reloaded.lookup("deepseek-v4.1-flash", "https://unknown-relay.example/v1", "Relay")
                assertEquals(listOf("low", "high", "max"), fallback?.reasoningEfforts)
            }
        } finally {
            tempFile.delete()
        }
    }

    @Test
    fun modelsFetcher_parsesOpenRouterReasoningMetadata() {
        val fetcher = ModelsFetcher(OkHttpClient())
        val raw = """
            {
              "data": [
                {
                  "id": "anthropic/claude-test",
                  "supported_parameters": ["temperature", "reasoning", "tools"],
                  "reasoning": {
                    "default_effort": "medium",
                    "mandatory": false,
                    "supported_efforts": ["high", "medium", "low", "xhigh", "default"]
                  },
                  "context_length": 200000
                },
                {
                  "id": "openai/forced-thinker",
                  "reasoning": {
                    "mandatory": true,
                    "supported_efforts": ["low", "high", "max"]
                  }
                }
              ]
            }
        """.trimIndent()
        val parsed = fetcher.parseModelsResponse(raw)
        val claude = parsed.first { it.id == "anthropic/claude-test" }.toModelConfig {
            // Even if registry had a different toggle flag, upstream explicit efforts must win.
            ModelCapabilities(supportsReasoning = true, reasoningEfforts = listOf("low"), supportsReasoningToggle = false)
        }
        assertTrue(claude.capabilities.supportsReasoning)
        assertTrue(claude.capabilities.supportsReasoningToggle)
        assertEquals(listOf("high", "medium", "low", "xhigh"), claude.capabilities.reasoningEfforts)
        assertEquals(
            listOf(
                ReasoningEffort.AUTO,
                ReasoningEffort.NONE,
                ReasoningEffort.LOW,
                ReasoningEffort.MEDIUM,
                ReasoningEffort.HIGH,
                ReasoningEffort.XHIGH,
            ),
            claude.capabilities.effectiveEffortOptions(),
        )

        val forced = parsed.first { it.id == "openai/forced-thinker" }.toModelConfig {
            ModelCapabilities(supportsReasoning = true, reasoningEfforts = listOf("low", "high"), supportsReasoningToggle = true)
        }
        assertFalse(forced.capabilities.supportsReasoningToggle)
        assertEquals(
            listOf(
                ReasoningEffort.AUTO,
                ReasoningEffort.LOW,
                ReasoningEffort.HIGH,
                ReasoningEffort.MAX,
            ),
            forced.capabilities.effectiveEffortOptions(),
        )
    }

    @Test
    fun resolveEffortValue_omitsDefaultAndUnsupportedTiersAndSeparatesXhighMax() {
        val dsCaps = ModelCapabilities(
            supportsReasoning = true,
            reasoningEfforts = listOf("low", "high", "max"),
            supportsReasoningToggle = true,
        )
        assertNull(OpenAiChatAdapter.resolveEffortValue(ReasoningEffort.AUTO, dsCaps))
        assertEquals("none", OpenAiChatAdapter.resolveEffortValue(ReasoningEffort.NONE, dsCaps))
        assertEquals("low", OpenAiChatAdapter.resolveEffortValue(ReasoningEffort.LOW, dsCaps))
        assertNull(OpenAiChatAdapter.resolveEffortValue(ReasoningEffort.MEDIUM, dsCaps))
        assertEquals("high", OpenAiChatAdapter.resolveEffortValue(ReasoningEffort.HIGH, dsCaps))
        assertNull(OpenAiChatAdapter.resolveEffortValue(ReasoningEffort.XHIGH, dsCaps))
        assertEquals("max", OpenAiChatAdapter.resolveEffortValue(ReasoningEffort.MAX, dsCaps))

        val xhighOnlyCaps = ModelCapabilities(
            supportsReasoning = true,
            reasoningEfforts = listOf("low", "xhigh"),
        )
        assertEquals("xhigh", OpenAiChatAdapter.resolveEffortValue(ReasoningEffort.XHIGH, xhighOnlyCaps))
        assertNull(OpenAiChatAdapter.resolveEffortValue(ReasoningEffort.MAX, xhighOnlyCaps))
        assertNull(OpenAiChatAdapter.resolveEffortValue(ReasoningEffort.NONE, xhighOnlyCaps))
    }

    @Test
    fun openAiChatAdapter_emitsChunksIncrementallyBeforeStreamEnds() = runTest {
        val gate = java.util.concurrent.CountDownLatch(1)
        val firstEventReceivedAt = java.util.concurrent.atomic.AtomicLong(0)
        val secondChunkSentAt = java.util.concurrent.atomic.AtomicLong(0)

        withLocalServer(handler = { exchange ->
            exchange.requestBody.bufferedReader().readText()
            exchange.responseHeaders.add("Content-Type", "text/event-stream")
            exchange.sendResponseHeaders(200, 0) // chunked transfer
            exchange.responseBody.bufferedWriter().use { writer ->
                writer.write("""data: {"choices":[{"delta":{"content":"第一段"}}]}""" + "\n\n")
                writer.flush()
                gate.await(3, java.util.concurrent.TimeUnit.SECONDS)
                secondChunkSentAt.set(System.nanoTime())
                writer.write("""data: {"choices":[{"delta":{"content":"第二段"}}]}""" + "\n\n")
                writer.write("data: [DONE]\n\n")
                writer.flush()
            }
        }) { baseUrl ->
            val provider = ProviderConfig(
                name = "StreamTest",
                protocol = LlmProtocolType.OPENAI_CHAT,
                baseUrl = baseUrl,
            )
            val model = ModelConfig(id = "gpt-4o")
            val adapter = OpenAiChatAdapter(OkHttpClient())
            val collected = mutableListOf<String>()
            adapter.streamChat(LlmChatRequest(provider, model, listOf(ChatMessage.user("hi"))))
                .collect { ev ->
                    if (ev is LlmStreamEvent.TextDelta) {
                        collected.add(ev.text)
                        if (collected.size == 1) {
                            firstEventReceivedAt.set(System.nanoTime())
                            gate.countDown()
                        }
                    }
                }
            assertEquals(listOf("第一段", "第二段"), collected)
            assertTrue(firstEventReceivedAt.get() > 0L)
            assertTrue(secondChunkSentAt.get() >= firstEventReceivedAt.get())
        }
    }

    @Test
    fun jsonStore_andConversationResponseIdInvalidation() {
        val dir = Files.createTempDirectory("rho-store-test").toFile()
        try {
            val store = JsonStore(dir)
            val provider = ProviderConfig(
                name = "OpenAI",
                protocol = LlmProtocolType.OPENAI_RESPONSES,
                baseUrl = "https://api.openai.com/v1",
                apiKey = "",
                models = listOf(ModelConfig(id = "gpt-5")),
            )
            store.saveProviders(listOf(provider))
            assertEquals(provider.name, store.loadProviders().single().name)

            val conv = Conversation.fromLinear(
                messages = listOf(
                    ChatMessage.user("hi"),
                    ChatMessage(
                        role = MessageRole.ASSISTANT,
                        blocks = listOf(ContentBlock.TextBlock(text = "hello")),
                        providerId = provider.id,
                        modelId = "gpt-5",
                        responseId = "resp_123",
                    ),
                )
            )
            store.saveConversations(listOf(conv))
            val loaded = store.loadConversations().single()
            assertEquals("resp_123", loaded.lastResponseIdFor(provider.id, "gpt-5"))
            assertNull(loaded.lastResponseIdFor(provider.id, "other-model"))
            assertNull(loaded.lastResponseIdFor("other-provider", "gpt-5"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun conversationTree_branchesSwitchAndRememberSubBranch() {
        val dir = Files.createTempDirectory("rho-tree-test").toFile()
        try {
            val store = JsonStore(dir)
            val u1 = ChatMessage.user("问题1", parentId = null)
            val a1v1 = ChatMessage(
                parentId = u1.id,
                role = MessageRole.ASSISTANT,
                blocks = listOf(ContentBlock.TextBlock(text = "回答1-v1")),
                providerId = "p1",
                modelId = "m1",
                responseId = "resp_a1_v1",
            )
            val u2 = ChatMessage.user("追问1", parentId = a1v1.id)
            val a2 = ChatMessage(
                parentId = u2.id,
                role = MessageRole.ASSISTANT,
                blocks = listOf(ContentBlock.TextBlock(text = "追答1")),
                providerId = "p1",
                modelId = "m1",
                responseId = "resp_a2",
            )

            var conv = Conversation()
                .appendMessage(u1)
                .appendMessage(a1v1)
                .appendMessage(u2)
                .appendMessage(a2)

            // Single branch initially: no branch info.
            assertTrue(conv.branchInfoMap().isEmpty())
            assertEquals(listOf(u1.id, a1v1.id, u2.id, a2.id), conv.activeMessages().map { it.id })

            // Regenerate first assistant message -> forks under u1.
            val a1v2 = ChatMessage(
                parentId = u1.id,
                role = MessageRole.ASSISTANT,
                blocks = listOf(ContentBlock.TextBlock(text = "回答1-v2")),
                providerId = "p1",
                modelId = "m1",
                responseId = "resp_a1_v2",
            )
            conv = conv.appendMessage(a1v2)
            assertEquals(listOf(u1.id, a1v2.id), conv.activeMessages().map { it.id })
            assertEquals("resp_a1_v2", conv.lastResponseIdFor("p1", "m1"))
            val a1v2Info = conv.branchInfoFor(a1v2.id)
            assertNotNull(a1v2Info)
            assertEquals(1, a1v2Info!!.index)
            assertEquals(2, a1v2Info.count)
            assertEquals(a1v1.id, a1v2Info.prevId)
            assertNull(a1v2Info.nextId)

            // Edit root user message -> forks at root.
            val u1v2 = ChatMessage.user("问题1-改", parentId = null)
            conv = conv.appendMessage(u1v2)
            assertEquals(listOf(u1v2.id), conv.activeMessages().map { it.id })
            assertNull(conv.lastResponseIdFor("p1", "m1"))
            assertEquals(1, conv.branchInfoFor(u1v2.id)!!.index)
            assertEquals(2, conv.branchInfoFor(u1v2.id)!!.count)

            // Switch back to u1 -> remembers we last viewed a1v2 (not a1v1).
            conv = conv.switchBranch(u1.id)
            assertEquals(listOf(u1.id, a1v2.id), conv.activeMessages().map { it.id })

            // Switch assistant back to a1v1 -> restores full sub-branch u2 -> a2.
            conv = conv.switchBranch(a1v1.id)
            assertEquals(listOf(u1.id, a1v1.id, u2.id, a2.id), conv.activeMessages().map { it.id })
            assertEquals("resp_a2", conv.lastResponseIdFor("p1", "m1"))

            // Persistence round-trip keeps nodes and selectedChildByParent intact.
            store.saveConversations(listOf(conv))
            val loaded = store.loadConversations().single()
            assertEquals(conv.activeMessages().map { it.id }, loaded.activeMessages().map { it.id })
            assertEquals(2, loaded.branchInfoFor(u1.id)!!.count)
            assertEquals(2, loaded.branchInfoFor(a1v1.id)!!.count)
            assertEquals(listOf(u1.id, a1v2.id), loaded.switchBranch(a1v2.id).activeMessages().map { it.id })
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun usageParsing_extractsReasoningCacheAndExtraDetails_forBothProtocols() {
        val chatAdapter = OpenAiChatAdapter(OkHttpClient())
        val chatJson = """
            {
              "choices": [],
              "usage": {
                "prompt_tokens": 1200,
                "completion_tokens": 450,
                "total_tokens": 1650,
                "prompt_cache_miss_tokens": 200,
                "prompt_tokens_details": {
                  "cached_tokens": 1000,
                  "audio_tokens": 50
                },
                "completion_tokens_details": {
                  "reasoning_tokens": 300,
                  "accepted_prediction_tokens": 12
                }
              }
            }
        """.trimIndent()
        val chatEvents = chatAdapter.parseChunk(chatJson)
        val chatUsage = (chatEvents.single() as LlmStreamEvent.UsageReported).usage
        assertEquals(1200, chatUsage.inputTokens)
        assertEquals(450, chatUsage.outputTokens)
        assertEquals(300, chatUsage.reasoningTokens)
        assertEquals(1000, chatUsage.cachedInputTokens)
        assertEquals(200, chatUsage.cacheMissTokens)
        assertEquals(50, chatUsage.extraDetails["audio_tokens"])
        assertEquals(12, chatUsage.extraDetails["accepted_prediction_tokens"])

        val responsesAdapter = OpenAiResponsesAdapter(OkHttpClient())
        val responsesJson = """
            {
              "type": "response.completed",
              "response": {
                "id": "resp_u1",
                "status": "completed",
                "usage": {
                  "input_tokens": 2500,
                  "output_tokens": 800,
                  "total_tokens": 3300,
                  "input_tokens_details": {
                    "cached_tokens": 1500
                  },
                  "output_tokens_details": {
                    "reasoning_tokens": 500
                  }
                }
              }
            }
        """.trimIndent()
        val respEvents = responsesAdapter.parseSseEvent("response.completed", responsesJson)
        val respUsage = (respEvents.first { it is LlmStreamEvent.UsageReported } as LlmStreamEvent.UsageReported).usage
        assertEquals(2500, respUsage.inputTokens)
        assertEquals(800, respUsage.outputTokens)
        assertEquals(500, respUsage.reasoningTokens)
        assertEquals(1500, respUsage.cachedInputTokens)
        assertEquals(3300, respUsage.effectiveTotalTokens)
    }

    @Test
    fun modelRegistry_stripsFourDigitSnapshotSuffix() {
        val registry = ModelRegistry()
        val caps = registry.lookup("deepseek-v4.1-flash-1214", "https://api.deepseek.com", "DeepSeek")
        assertNotNull(caps)
        assertEquals(1_000_000, caps!!.contextWindow)
        assertTrue(caps.supportsReasoning)
        assertTrue(caps.supportsReasoningToggle)
        assertEquals(listOf("low", "high", "max"), caps.reasoningEfforts)
    }

    @Test
    fun repository_testModel_returnsReplyPreviewAndFailureOnHttpError() = runTest {
        withLocalServer(handler = { exchange ->
            exchange.requestBody.bufferedReader().readText()
            val auth = exchange.requestHeaders.getFirst("Authorization")
            if (auth == "Bearer bad-key") {
                val err = """{"error":{"message":"Invalid API key"}}""".toByteArray()
                exchange.sendResponseHeaders(401, err.size.toLong())
                exchange.responseBody.use { it.write(err) }
            } else {
                val sse = buildString {
                    appendLine("""data: {"choices":[{"delta":{"content":"OK"}}]}""")
                    appendLine()
                    appendLine("""data: {"choices":[{"delta":{},"finish_reason":"stop"}],"usage":{"prompt_tokens":8,"completion_tokens":2,"total_tokens":10}}""")
                    appendLine()
                    appendLine("data: [DONE]")
                    appendLine()
                }.toByteArray()
                exchange.responseHeaders.add("Content-Type", "text/event-stream")
                exchange.sendResponseHeaders(200, sse.size.toLong())
                exchange.responseBody.use { it.write(sse) }
            }
        }) { baseUrl ->
            val dir = Files.createTempDirectory("rho-test-model").toFile()
            try {
                val repo = RhoRepository(dir)
                val okProvider = ProviderConfig(
                    name = "LocalOk",
                    protocol = LlmProtocolType.OPENAI_CHAT,
                    baseUrl = baseUrl,
                    apiKey = "good-key",
                )
                val model = ModelConfig(id = "demo-model")
                val okRes = repo.testModel(okProvider, model)
                assertTrue("Expected success but got: ${okRes.exceptionOrNull()}", okRes.isSuccess)
                assertEquals("OK", okRes.getOrThrow().replyPreview)
                assertEquals(10, okRes.getOrThrow().usage?.totalTokens)

                val badRes = repo.testModel(okProvider.copy(apiKey = "bad-key"), model)
                assertTrue(badRes.isFailure)
                assertTrue("Unexpected error: ${badRes.exceptionOrNull()}", badRes.exceptionOrNull()?.message?.contains("Invalid API key") == true)
            } finally {
                dir.deleteRecursively()
            }
        }
    }

    private suspend fun withLocalServer(
        handler: (com.sun.net.httpserver.HttpExchange) -> Unit,
        block: suspend (String) -> Unit,
    ) {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange -> handler(exchange) }
        server.start()
        try {
            val port = server.address.port
            block("http://127.0.0.1:$port")
        } finally {
            server.stop(0)
        }
    }
}
