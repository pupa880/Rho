package app.rho.core.data
import app.rho.core.model.ModelTestResult

import app.rho.core.model.ChatMessage
import app.rho.core.model.ModelConfig
import app.rho.core.model.ProviderConfig
import app.rho.core.model.TokenUsage
import app.rho.core.protocol.llm.LlmChatRequest
import app.rho.core.protocol.llm.LlmProtocolAdapter
import app.rho.core.protocol.llm.LlmStreamEvent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

private val TEST_WHITESPACE_RE = Regex("""\s+""")

/**
 * Sends a lightweight probe request through the provider's streaming protocol adapter to verify connectivity.
 */
internal class ModelConnectivityTester {
    suspend fun testModel(
        adapter: LlmProtocolAdapter,
        provider: ProviderConfig,
        model: ModelConfig,
        defaultUserAgent: String,
        timeoutMs: Long = 30_000L,
    ): Result<ModelTestResult> {
        val request = LlmChatRequest(
            provider = provider,
            model = model,
            messages = listOf(ChatMessage.user("请只回复 OK")),
            defaultUserAgent = defaultUserAgent,
        )
        val startMs = System.currentTimeMillis()
        val textBuilder = StringBuilder()
        val reasoningBuilder = StringBuilder()
        var usage: TokenUsage? = null
        var fellBack = false
        var completed = false
        var errorMessage: String? = null

        return try {
            val finishedInTime = withContext(Dispatchers.IO) {
                withTimeoutOrNull(timeoutMs) {
                    adapter.streamChat(request).collect { event ->
                        when (event) {
                            is LlmStreamEvent.TextDelta -> {
                                if (textBuilder.length < 400) textBuilder.append(event.text)
                            }
                            is LlmStreamEvent.ReasoningDelta -> {
                                if (reasoningBuilder.length < 400) reasoningBuilder.append(event.text)
                            }
                            is LlmStreamEvent.UsageReported -> usage = event.usage
                            is LlmStreamEvent.FallbackToStateless -> fellBack = true
                            is LlmStreamEvent.Completed -> completed = true
                            is LlmStreamEvent.Error -> errorMessage = event.message
                            is LlmStreamEvent.ResponseStarted,
                            is LlmStreamEvent.ToolCallDelta,
                            -> Unit
                        }
                    }
                    true
                } ?: false
            }

            val elapsed = (System.currentTimeMillis() - startMs).coerceAtLeast(1L)
            errorMessage?.let { return Result.failure(IllegalStateException(it)) }

            val replyText = textBuilder.toString().trim()
            val reasoningText = reasoningBuilder.toString().trim()
            if (!finishedInTime && replyText.isEmpty() && reasoningText.isEmpty()) {
                return Result.failure(IllegalStateException("请求超时（${timeoutMs / 1000}s），未收到回复"))
            }
            if (!completed && replyText.isEmpty() && reasoningText.isEmpty()) {
                return Result.failure(IllegalStateException("未收到模型回复"))
            }

            val preview = when {
                replyText.isNotEmpty() -> {
                    val clipped = replyText.replace(TEST_WHITESPACE_RE, " ").take(120)
                    if (!finishedInTime) "$clipped…（已超时截断）" else clipped
                }
                reasoningText.isNotEmpty() -> {
                    "（仅收到思考内容）${reasoningText.replace(TEST_WHITESPACE_RE, " ").take(100)}"
                }
                else -> "（收到空回复）"
            }

            Result.success(
                ModelTestResult(
                    modelId = model.id,
                    replyPreview = preview,
                    durationMs = elapsed,
                    usage = usage,
                    fellBackToStateless = fellBack,
                )
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
}
