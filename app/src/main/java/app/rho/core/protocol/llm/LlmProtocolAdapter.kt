package app.rho.core.protocol.llm

import app.rho.core.model.AppSettings
import app.rho.core.model.Attachment
import app.rho.core.model.ChatMessage
import app.rho.core.model.ModelConfig
import app.rho.core.model.ProviderConfig
import app.rho.core.model.ReasoningEffort
import app.rho.core.model.ToolDefinition
import app.rho.core.model.ToolImageRef
import kotlinx.coroutines.flow.Flow
/**
 * Resolves a local [Attachment] into a data URL (e.g. "data:image/jpeg;base64,...") when sending multimodal requests.
 * Kept as a function type so core/protocol remains free of Android framework dependencies.
 */
typealias AttachmentDataUrlResolver = (Attachment) -> String?

/**
 * Resolves a local text [Attachment] into UTF-8 text content when sending requests.
 */
typealias AttachmentTextResolver = (Attachment) -> String?

/**
 * Resolves a persisted [ToolImageRef] back into an in-memory [ToolImageAttachment] for vision models.
 */
typealias ToolImageResolver = (ToolImageRef) -> ToolImageAttachment?

data class ToolCallInvocation(
    val id: String,
    val name: String,
    val arguments: String,
)

/**
 * In-memory image returned by a built-in tool call (e.g. `read_image`), attached as a synthetic
 * user message right after the tool response when calling vision-capable models.
 */
data class ToolImageAttachment(
    val dataUrl: String,
    val mimeType: String,
    val sourceLabel: String = "",
    val detail: String = "auto",
)

data class ToolCallExecutionResult(
    val callId: String,
    val name: String,
    val output: String,
    val images: List<ToolImageAttachment> = emptyList(),
)

/**
 * Represents one completed assistant -> tool execution round inside an active multi-step tool loop.
 * Kept out of persisted [ChatMessage] history so the chat tree remains clean.
 */
data class ToolLoopExchange(
    val assistantText: String = "",
    val reasoningContent: String? = null,
    val calls: List<ToolCallInvocation>,
    val results: List<ToolCallExecutionResult>,
)

data class LlmChatRequest(
    val provider: ProviderConfig,
    val model: ModelConfig,
    val messages: List<ChatMessage>,
    val systemPrompt: String = "",
    val reasoningEffort: ReasoningEffort = ReasoningEffort.AUTO,
    val previousResponseId: String? = null,
    val defaultUserAgent: String = AppSettings.DEFAULT_FIREFOX_USER_AGENT,
    val attachmentDataUrlResolver: AttachmentDataUrlResolver = { null },
    val attachmentTextResolver: AttachmentTextResolver = { null },
    val toolImageResolver: ToolImageResolver = { null },
    val tools: List<ToolDefinition> = emptyList(),
    val toolExchanges: List<ToolLoopExchange> = emptyList(),
    /** When true, user attachments with workspace paths are delivered on-demand as metadata manifests. */
    val workspaceEnabled: Boolean = false,
    /** When true alongside [workspaceEnabled], vision models inspect images on-demand instead of inline. */
    val readImageEnabled: Boolean = false,
)

interface LlmProtocolAdapter {
    fun streamChat(request: LlmChatRequest): Flow<LlmStreamEvent>
}
