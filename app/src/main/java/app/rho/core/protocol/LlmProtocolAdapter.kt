package app.rho.core.protocol

import app.rho.core.model.AppSettings
import app.rho.core.model.Attachment
import app.rho.core.model.ChatMessage
import app.rho.core.model.ModelConfig
import app.rho.core.model.ProviderConfig
import app.rho.core.model.ReasoningEffort
import kotlinx.coroutines.flow.Flow

/**
 * Resolves a local [Attachment] into a data URL (e.g. "data:image/jpeg;base64,...") when sending multimodal requests.
 * Kept as a function type so core/protocol remains free of Android framework dependencies.
 */
typealias AttachmentDataUrlResolver = (Attachment) -> String?

data class LlmChatRequest(
    val provider: ProviderConfig,
    val model: ModelConfig,
    val messages: List<ChatMessage>,
    val systemPrompt: String = "",
    val reasoningEffort: ReasoningEffort = ReasoningEffort.AUTO,
    val previousResponseId: String? = null,
    val defaultUserAgent: String = AppSettings.DEFAULT_FIREFOX_USER_AGENT,
    val attachmentDataUrlResolver: AttachmentDataUrlResolver = { null },
)

interface LlmProtocolAdapter {
    fun streamChat(request: LlmChatRequest): Flow<LlmStreamEvent>
}
