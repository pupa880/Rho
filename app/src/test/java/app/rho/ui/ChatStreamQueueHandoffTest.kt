package app.rho.ui

import app.rho.core.data.InMemoryConnectorCredentialStore
import app.rho.core.data.RhoRepository
import app.rho.core.model.BuiltInToolId
import app.rho.core.model.ChatMessage
import app.rho.core.model.ContentBlock
import app.rho.core.model.Conversation
import app.rho.core.model.LlmProtocolType
import app.rho.core.model.MessageRole
import app.rho.core.model.ModelCapabilities
import app.rho.core.model.ModelConfig
import app.rho.core.model.ProviderConfig
import app.rho.core.model.StreamFinishReason
import app.rho.core.model.ToolCallStatus
import app.rho.core.withLocalServer
import app.rho.ui.vm.ChatStreamController
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class ChatStreamQueueHandoffTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun newRepository(): RhoRepository = RhoRepository(
        dataDir = tempFolder.newFolder("rho_queue_handoff"),
        credentialStore = InMemoryConnectorCredentialStore(),
    )

    private fun sseChunk(deltaJson: String, finishReason: String? = null): String {
        val finish = if (finishReason == null) "null" else "\"$finishReason\""
        return "data: {\"id\":\"chatcmpl_1\",\"choices\":[{\"index\":0,\"delta\":$deltaJson,\"finish_reason\":$finish}]}\n\n"
    }

    @Test
    fun handsOffImmediatelyAfterCurrentToolCompletesWithoutSecondLlmRound() = runBlocking {
        val requestCount = AtomicInteger(0)
        val hasQueued = AtomicBoolean(true)

        withLocalServer(
            handler = { exchange ->
                requestCount.incrementAndGet()
                exchange.responseHeaders.add("Content-Type", "text/event-stream; charset=utf-8")
                exchange.sendResponseHeaders(200, 0)
                exchange.responseBody.use { out ->
                    // Thinking -> Tool call (no text): must NOT abort thinking; must execute the tool
                    // and then hand off right after the tool finishes instead of calling LLM round 2.
                    val body = buildString {
                        append(sseChunk("""{"reasoning_content":"Let me run JS first."}"""))
                        append(sseChunk("""{"tool_calls":[{"index":0,"id":"call_1","type":"function","function":{"name":"run_js","arguments":"{\"code\":\"return 6 * 7;\"}"}}]}"""))
                        append(sseChunk("""{}""", finishReason = "tool_calls"))
                        append("data: [DONE]\n\n")
                    }
                    out.write(body.toByteArray(Charsets.UTF_8))
                }
            },
        ) { baseUrl ->
            val repo = newRepository()
            val provider = ProviderConfig(
                id = "p1",
                name = "Mock",
                protocol = LlmProtocolType.OPENAI_CHAT,
                baseUrl = "$baseUrl/v1",
                apiKey = "test",
            )
            val model = ModelConfig(
                id = "mock-model",
                capabilities = ModelCapabilities(supportsReasoning = true, supportsTools = true),
            )
            val userMsg = ChatMessage(
                id = "u1",
                role = MessageRole.USER,
                blocks = listOf(ContentBlock.TextBlock(text = "计算 6 * 7")),
            )
            val conv = Conversation.fromLinear(
                messages = listOf(userMsg),
                id = "c1",
                selectedProviderId = provider.id,
                selectedModelId = model.id,
            ).copy(enabledTools = setOf(BuiltInToolId.RUN_JS))
            repo.conversationStore.upsertConversation(conv)

            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val finished = CompletableDeferred<StreamFinishReason>()
            try {
                val controller = ChatStreamController(
                    repository = repo,
                    scope = scope,
                    encodeAttachmentToDataUrl = { null },
                    hasQueuedMessages = { hasQueued.get() },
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

                val reason = withTimeout(10_000L) { finished.await() }
                assertEquals(StreamFinishReason.COMPLETED, reason)
                assertEquals(1, requestCount.get())

                val savedConv = repo.conversations.value.first { it.id == conv.id }
                val assistant = savedConv.activeMessages().last { it.role == MessageRole.ASSISTANT }
                assertFalse(assistant.isInterrupted)
                assertNull(assistant.responseId)
                val tool = assistant.blocks.filterIsInstance<ContentBlock.ToolCallBlock>().single()
                assertEquals(ToolCallStatus.DONE, tool.status)
                assertTrue(tool.protocolOutput.orEmpty().contains("42"))
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun handsOffImmediatelyAfterVisibleTextBeforeStartingNextToolCall() = runBlocking {
        val requestCount = AtomicInteger(0)
        val hasQueued = AtomicBoolean(true)

        withLocalServer(
            handler = { exchange ->
                requestCount.incrementAndGet()
                exchange.responseHeaders.add("Content-Type", "text/event-stream; charset=utf-8")
                exchange.sendResponseHeaders(200, 0)
                exchange.responseBody.use { out ->
                    // Thinking -> visible text -> tool call: once visible text finishes and the model
                    // attempts to start a tool call, preempt before running the tool and hand off.
                    val body = buildString {
                        append(sseChunk("""{"reasoning_content":"Plan first."}"""))
                        append(sseChunk("""{"content":"我先给出初步说明。"}"""))
                        append(sseChunk("""{"tool_calls":[{"index":0,"id":"call_should_not_run","type":"function","function":{"name":"run_js","arguments":"{\"code\":\"return 99;\"}"}}]}"""))
                        append(sseChunk("""{}""", finishReason = "tool_calls"))
                        append("data: [DONE]\n\n")
                    }
                    out.write(body.toByteArray(Charsets.UTF_8))
                }
            },
        ) { baseUrl ->
            val repo = newRepository()
            val provider = ProviderConfig(
                id = "p1",
                name = "Mock",
                protocol = LlmProtocolType.OPENAI_CHAT,
                baseUrl = "$baseUrl/v1",
                apiKey = "test",
            )
            val model = ModelConfig(
                id = "mock-model",
                capabilities = ModelCapabilities(supportsReasoning = true, supportsTools = true),
            )
            val userMsg = ChatMessage(
                id = "u1",
                role = MessageRole.USER,
                blocks = listOf(ContentBlock.TextBlock(text = "先解释再算")),
            )
            val conv = Conversation.fromLinear(
                messages = listOf(userMsg),
                id = "c2",
                selectedProviderId = provider.id,
                selectedModelId = model.id,
            ).copy(enabledTools = setOf(BuiltInToolId.RUN_JS))
            repo.conversationStore.upsertConversation(conv)

            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val finished = CompletableDeferred<StreamFinishReason>()
            try {
                val controller = ChatStreamController(
                    repository = repo,
                    scope = scope,
                    encodeAttachmentToDataUrl = { null },
                    hasQueuedMessages = { hasQueued.get() },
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

                val reason = withTimeout(10_000L) { finished.await() }
                assertEquals(StreamFinishReason.COMPLETED, reason)
                assertEquals(1, requestCount.get())

                val savedConv = repo.conversations.value.first { it.id == conv.id }
                val assistant = savedConv.activeMessages().last { it.role == MessageRole.ASSISTANT }
                assertFalse(assistant.isInterrupted)
                assertNull(assistant.responseId)
                assertEquals("我先给出初步说明。", assistant.plainText)
                assertTrue(assistant.blocks.filterIsInstance<ContentBlock.ToolCallBlock>().isEmpty())
            } finally {
                scope.cancel()
            }
        }
    }
}
