package app.rho.core

import app.rho.core.data.RhoRepository
import app.rho.core.model.AppSettings
import app.rho.core.model.ChatMessage
import app.rho.core.model.ContentBlock
import app.rho.core.model.LlmProtocolType
import app.rho.core.model.MessageRole
import app.rho.core.model.ModelCapabilities
import app.rho.core.model.ModelConfig
import app.rho.core.model.ProviderConfig
import app.rho.core.model.ReasoningEffort
import app.rho.core.protocol.HeaderBuilder
import app.rho.core.protocol.LlmChatRequest
import app.rho.core.protocol.LlmStreamEvent
import app.rho.core.protocol.OpenAiChatAdapter
import app.rho.core.protocol.OpenAiResponsesAdapter
import app.rho.core.protocol.SseEvent
import app.rho.core.protocol.SseReader
import app.rho.core.protocol.UrlNormalizer
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

class ProtocolAdaptersTest {

    @Test
    fun urlNormalizer_handlesCommonRelayFormats_andPreservesQuery() {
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
        assertEquals(
            "https://proxy.example/v1/chat/completions?api-version=2025-01-01",
            UrlNormalizer.buildEndpointUrl("https://proxy.example/v1?api-version=2025-01-01", "chat/completions"),
        )
        assertEquals(
            "https://example.com/v2ray/v1/models",
            UrlNormalizer.buildEndpointUrl("https://example.com/v2ray", "models"),
        )
    }

    @Test
    fun sseReader_stripsAtMostOneLeadingSpacePerSpec() = runTest {
        val raw = "event:  message\ndata:  two spaces\ndata: one space\n\n"
        val events = mutableListOf<SseEvent>()
        SseReader.readEvents(Buffer().writeUtf8(raw)) {
            events.add(it)
            true
        }
        assertEquals(1, events.size)
        assertEquals(" message", events[0].event)
        assertEquals(" two spaces\none space", events[0].data)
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
    fun openAiChatAdapter_stopsOnInStreamErrorWithoutCompleted() = runTest {
        withLocalServer(handler = { exchange ->
            exchange.requestBody.bufferedReader().readText()
            val sse = buildString {
                appendLine("""data: {"choices":[{"delta":{"content":"partial"}}]}""")
                appendLine()
                appendLine("""data: {"error":{"message":"rate limit hit"}}""")
                appendLine()
                appendLine("""data: {"choices":[{"delta":{"content":"should_not_appear"}}]}""")
                appendLine()
                appendLine("data: [DONE]")
                appendLine()
            }.toByteArray()
            exchange.responseHeaders.add("Content-Type", "text/event-stream")
            exchange.sendResponseHeaders(200, sse.size.toLong())
            exchange.responseBody.use { it.write(sse) }
        }) { baseUrl ->
            val provider = ProviderConfig(
                name = "ErrStream",
                protocol = LlmProtocolType.OPENAI_CHAT,
                baseUrl = baseUrl,
            )
            val events = OpenAiChatAdapter(OkHttpClient()).streamChat(
                LlmChatRequest(provider, ModelConfig(id = "gpt-4o"), listOf(ChatMessage.user("hi")))
            ).toList()

            assertEquals(2, events.size)
            assertEquals(LlmStreamEvent.TextDelta("partial"), events[0])
            assertTrue(events[1] is LlmStreamEvent.Error)
            assertTrue(events.none { it is LlmStreamEvent.Completed })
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
            assertTrue(seenBodies[0].contains("\"previous_response_id\":\"resp_prev\""))
            assertFalse(seenBodies[0].contains("第一问"))
            assertTrue(seenBodies[0].contains("第二问"))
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
        val gate = CountDownLatch(1)
        val firstEventReceivedAt = AtomicLong(0)
        val secondChunkSentAt = AtomicLong(0)

        withLocalServer(handler = { exchange ->
            exchange.requestBody.bufferedReader().readText()
            exchange.responseHeaders.add("Content-Type", "text/event-stream")
            exchange.sendResponseHeaders(200, 0)
            exchange.responseBody.bufferedWriter().use { writer ->
                writer.write("""data: {"choices":[{"delta":{"content":"第一段"}}]}""" + "\n\n")
                writer.flush()
                gate.await(3, TimeUnit.SECONDS)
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
}
