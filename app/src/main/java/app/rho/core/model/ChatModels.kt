package app.rho.core.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.util.UUID

@Serializable
enum class MessageRole {
    SYSTEM,
    USER,
    ASSISTANT,
}

@Serializable
enum class ToolCallStatus {
    RUNNING,
    DONE,
    ERROR,
}

@Serializable
data class Attachment(
    val id: String = UUID.randomUUID().toString(),
    val modality: Modality,
    val displayName: String,
    val mimeType: String,
    /** Local file path or content URI string. */
    val uri: String,
    /** Optional base64 payload used when building outbound API requests (not persisted in history JSON). */
    val sizeBytes: Long? = null,
)

@Serializable
sealed interface ContentBlock {
    @Serializable
    @SerialName("thinking")
    data class ThinkingBlock(
        val id: String = UUID.randomUUID().toString(),
        val text: String = "",
        val durationMs: Long = 0L,
        val isStreaming: Boolean = false,
    ) : ContentBlock

    @Serializable
    @SerialName("tool_call")
    data class ToolCallBlock(
        val id: String = UUID.randomUUID().toString(),
        val name: String,
        val arguments: String = "",
        val result: String? = null,
        val durationMs: Long = 0L,
        val status: ToolCallStatus = ToolCallStatus.RUNNING,
    ) : ContentBlock

    @Serializable
    @SerialName("text")
    data class TextBlock(
        val id: String = UUID.randomUUID().toString(),
        val text: String = "",
    ) : ContentBlock

    @Serializable
    @SerialName("quote")
    data class QuoteBlock(
        val id: String = UUID.randomUUID().toString(),
        val text: String = "",
    ) : ContentBlock
}

@Serializable
data class TokenUsage(
    val inputTokens: Int? = null,
    val outputTokens: Int? = null,
    val reasoningTokens: Int? = null,
    val totalTokens: Int? = null,
    val cachedInputTokens: Int? = null,
    val cacheMissTokens: Int? = null,
    /** Additional numeric usage fields returned by upstream (e.g. audio_tokens). */
    val extraDetails: Map<String, Int> = emptyMap(),
) {
    val hasAnyValue: Boolean
        get() = inputTokens != null || outputTokens != null || reasoningTokens != null ||
            totalTokens != null || cachedInputTokens != null || cacheMissTokens != null ||
            extraDetails.isNotEmpty()

    val effectiveTotalTokens: Int?
        get() = totalTokens ?: if (inputTokens != null || outputTokens != null) {
            (inputTokens ?: 0) + (outputTokens ?: 0)
        } else {
            null
        }
}

@Serializable
data class ChatMessage(
    val id: String = UUID.randomUUID().toString(),
    val role: MessageRole,
    /** Ordered segments for assistant replies (interleaved thinking, tool calls, text). */
    val blocks: List<ContentBlock> = emptyList(),
    val attachments: List<Attachment> = emptyList(),
    val providerId: String? = null,
    val modelId: String? = null,
    /** Server-assigned response ID for stateful OpenAI Responses API chaining. */
    val responseId: String? = null,
    val usage: TokenUsage? = null,
    val durationMs: Long? = null,
    val errorMessage: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
) {
    val plainText: String
        get() = blocks.mapNotNull { block ->
            when (block) {
                is ContentBlock.TextBlock -> block.text.takeIf { it.isNotEmpty() }
                is ContentBlock.QuoteBlock -> block.text
                    .trim { it.isWhitespace() || it == '\u00A0' || it == '\u3000' }
                    .takeIf { it.isNotEmpty() }
                    ?.let { q -> q.lines().joinToString("\n") { "> $it" } }
                else -> null
            }
        }.joinToString("\n\n")

    companion object {
        fun user(
            text: String,
            attachments: List<Attachment> = emptyList(),
        ): ChatMessage = ChatMessage(
            role = MessageRole.USER,
            blocks = if (text.isNotEmpty()) listOf(ContentBlock.TextBlock(text = text)) else emptyList(),
            attachments = attachments,
        )

        fun system(text: String): ChatMessage = ChatMessage(
            role = MessageRole.SYSTEM,
            blocks = listOf(ContentBlock.TextBlock(text = text)),
        )
    }
}

@Serializable
data class Conversation(
    val id: String = UUID.randomUUID().toString(),
    val title: String = "新对话",
    val isTitleCustom: Boolean = false,
    val messages: List<ChatMessage> = emptyList(),
    val selectedProviderId: String? = null,
    val selectedModelId: String? = null,
    val reasoningEffort: ReasoningEffort = ReasoningEffort.AUTO,
    val systemPrompt: String = "",
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
) {
    /**
     * Returns the last usable server response ID only if the previous assistant turn came from
     * the exact same provider and model. Switching provider/model invalidates server-side chaining.
     */
    fun lastResponseIdFor(providerId: String, modelId: String): String? {
        val lastAssistant = messages.lastOrNull { it.role == MessageRole.ASSISTANT } ?: return null
        return if (lastAssistant.providerId == providerId && lastAssistant.modelId == modelId) {
            lastAssistant.responseId?.takeIf { it.isNotBlank() }
        } else {
            null
        }
    }
}

@Serializable
enum class ThemeMode {
    SYSTEM,
    LIGHT,
    DARK,
}

@Serializable
data class AppSettings(
    val onboardingCompleted: Boolean = false,
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val defaultUserAgent: String = DEFAULT_FIREFOX_USER_AGENT,
    val lastProviderId: String? = null,
    val lastModelId: String? = null,
    val registryUpdatedAt: Long = 0L,
) {
    companion object {
        const val DEFAULT_FIREFOX_USER_AGENT: String =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:136.0) Gecko/20100101 Firefox/136.0"
    }
}
