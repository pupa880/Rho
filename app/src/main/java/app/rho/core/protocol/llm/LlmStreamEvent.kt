package app.rho.core.protocol.llm

import app.rho.core.model.TokenUsage
import app.rho.core.model.ToolCallStatus
sealed interface LlmStreamEvent {
    data class ResponseStarted(val responseId: String) : LlmStreamEvent
    data class ReasoningDelta(val text: String) : LlmStreamEvent
    data class TextDelta(val text: String) : LlmStreamEvent
    data class ToolCallDelta(
        val id: String,
        val name: String? = null,
        val argumentsDelta: String = "",
        val status: ToolCallStatus = ToolCallStatus.RUNNING,
    ) : LlmStreamEvent

    data class UsageReported(val usage: TokenUsage) : LlmStreamEvent

    /** Emitted when a stateful Responses request fails and the adapter retries statelessly. */
    data class FallbackToStateless(val reason: String) : LlmStreamEvent

    data class Completed(
        val finishReason: String? = null,
        val responseId: String? = null,
    ) : LlmStreamEvent

    data class Error(
        val message: String,
        val statusCode: Int? = null,
        val rawBody: String? = null,
    ) : LlmStreamEvent
}
