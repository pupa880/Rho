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
    CANCELLED,
}

@Serializable
data class Attachment(
    val id: String = UUID.randomUUID().toString(),
    val modality: Modality,
    val displayName: String,
    val mimeType: String,
    /** Local file path or content URI string. */
    val uri: String,
    /** Optional size of the referenced attachment in bytes. */
    val sizeBytes: Long? = null,
    /** Normalized path inside the conversation workspace (e.g. `uploads/report.pdf`). */
    val workspacePath: String? = null,
    /** Optional pixel width for image/video attachments. */
    val width: Int? = null,
    /** Optional pixel height for image/video attachments. */
    val height: Int? = null,
    /** Optional line count for text attachments. */
    val lineCount: Int? = null,
    /** Optional page count for PDF attachments. */
    val pageCount: Int? = null,
    /** Optional duration in milliseconds for video/audio attachments. */
    val durationMs: Long? = null,
)

@Serializable
data class ToolImageRef(
    /** Local file path under app-private storage (keeps Base64 payloads out of conversation JSON). */
    val path: String,
    val mimeType: String,
    val sourceLabel: String = "",
    val detail: String = "auto",
    val width: Int = 0,
    val height: Int = 0,
    val byteSize: Int = 0,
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
        /** Full protocol tool output sent back to the LLM (preserved for retrying an interrupted round). */
        val protocolOutput: String? = null,
        /** Persisted image references returned by tools like `read_image` for preview and retry resume. */
        val images: List<ToolImageRef> = emptyList(),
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
data class RequestTokenUsage(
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
data class TokenUsage(
    val inputTokens: Int? = null,
    val outputTokens: Int? = null,
    val reasoningTokens: Int? = null,
    val totalTokens: Int? = null,
    val cachedInputTokens: Int? = null,
    val cacheMissTokens: Int? = null,
    /** Additional numeric usage fields returned by upstream (e.g. audio_tokens). */
    val extraDetails: Map<String, Int> = emptyMap(),
    /** Number of upstream LLM requests aggregated into this message (e.g. multi-round tool loops). */
    val requestCount: Int = 1,
    /** Usage reported by the final upstream request when [requestCount] > 1. */
    val lastRequest: RequestTokenUsage? = null,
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

    val isMultiRequest: Boolean
        get() = requestCount > 1 && lastRequest != null

    /** Snapshot of the last upstream request (falls back to top-level fields for single-request or legacy messages). */
    val latestRequest: RequestTokenUsage
        get() = lastRequest ?: toRequestSnapshot()

    fun toRequestSnapshot(): RequestTokenUsage = RequestTokenUsage(
        inputTokens = inputTokens,
        outputTokens = outputTokens,
        reasoningTokens = reasoningTokens,
        totalTokens = totalTokens,
        cachedInputTokens = cachedInputTokens,
        cacheMissTokens = cacheMissTokens,
        extraDetails = extraDetails,
    )

    companion object {
        fun merge(base: TokenUsage?, next: TokenUsage): TokenUsage {
            if (base == null) return next
            fun sumOpt(a: Int?, b: Int?): Int? =
                if (a == null && b == null) null else (a ?: 0) + (b ?: 0)
            val extras = LinkedHashMap(base.extraDetails)
            next.extraDetails.forEach { (k, v) -> extras[k] = (extras[k] ?: 0) + v }
            return TokenUsage(
                inputTokens = sumOpt(base.inputTokens, next.inputTokens),
                outputTokens = sumOpt(base.outputTokens, next.outputTokens),
                reasoningTokens = sumOpt(base.reasoningTokens, next.reasoningTokens),
                totalTokens = sumOpt(base.totalTokens, next.totalTokens),
                cachedInputTokens = sumOpt(base.cachedInputTokens, next.cachedInputTokens),
                cacheMissTokens = sumOpt(base.cacheMissTokens, next.cacheMissTokens),
                extraDetails = extras,
                requestCount = base.requestCount.coerceAtLeast(1) + next.requestCount.coerceAtLeast(1),
                lastRequest = next.lastRequest ?: next.toRequestSnapshot(),
            )
        }
    }
}

@Serializable
data class BranchInfo(
    val index: Int,
    val count: Int,
    val prevId: String?,
    val nextId: String?,
)

@Serializable
data class ProactiveMessageMeta(
    /** `"watcher"`, `"scheduled"`, `"once"`, or `"checkin"`. */
    val kind: String,
    val taskId: String? = null,
    val label: String,
)

@Serializable
data class CompactionCheckpointMeta(
    val summary: String,
    val compactedTurnCount: Int = 0,
    val dailyLogPath: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
    /** True when created by lightweight context-only folding (without touching USER.md / MEMORY.md). */
    val contextOnly: Boolean = false,
)

@Serializable
data class ChatMessage(
    val id: String = UUID.randomUUID().toString(),
    val parentId: String? = null,
    val role: MessageRole,
    /** Ordered segments for assistant replies (interleaved thinking, tool calls, text). */
    val blocks: List<ContentBlock> = emptyList(),
    val attachments: List<Attachment> = emptyList(),
    val providerId: String? = null,
    val modelId: String? = null,
    /** Server-assigned response ID for stateful OpenAI Responses API chaining. */
    val responseId: String? = null,
    /** Optional fingerprint of the effective system prompt used when generating this reply. */
    val systemPromptFingerprint: String? = null,
    /** Non-null when this assistant message was proactively sent by rho agent background tasks or check-in. */
    val proactiveMeta: ProactiveMessageMeta? = null,
    /** Non-null on a SYSTEM compaction checkpoint node dividing archived history from the active LLM context window. */
    val compactionMeta: CompactionCheckpointMeta? = null,
    val usage: TokenUsage? = null,
    val durationMs: Long? = null,
    /** Wall-clock duration (ms) per ActivityGroup ID (keyed by the group's first block ID). */
    val activityGroupDurations: Map<String, Long> = emptyMap(),
    val errorMessage: String? = null,
    val isInterrupted: Boolean = false,
    val createdAt: Long = System.currentTimeMillis(),
) {
    val plainText: String
        get() = formatBlocksText(blocks)

    /**
     * Text after the last thinking/tool block for copying clean final assistant replies without
     * folded progress reports; falls back to [plainText] when no trailing reply exists.
     */
    val finalReplyText: String
        get() {
            if (role != MessageRole.ASSISTANT) return plainText
            val lastActivityIndex = blocks.indexOfLast {
                it is ContentBlock.ThinkingBlock || it is ContentBlock.ToolCallBlock
            }
            if (lastActivityIndex < 0) return plainText
            val trailing = formatBlocksText(blocks.subList(lastActivityIndex + 1, blocks.size))
            return trailing.ifBlank { plainText }
        }

    private fun formatBlocksText(source: List<ContentBlock>): String = source.mapNotNull { block ->
        when (block) {
            is ContentBlock.TextBlock -> block.text.takeIf { it.isNotEmpty() }
            is ContentBlock.QuoteBlock -> block.text
                .trim { it.isWhitespace() || it == '\u00A0' || it == '\u3000' }
                .takeIf { it.isNotEmpty() }
                ?.let { q -> "\"$q\"" }
            else -> null
        }
    }.joinToString("\n\n")

    fun hasUnfinishedStreamingBlock(): Boolean = blocks.any { blk ->
        (blk is ContentBlock.ThinkingBlock && blk.isStreaming) ||
            (blk is ContentBlock.ToolCallBlock && blk.status == ToolCallStatus.RUNNING)
    }

    /** Finalizes stale streaming/running blocks left behind if the process was killed mid-turn. */
    fun finalizeStaleStreamingState(): ChatMessage {
        if (role != MessageRole.ASSISTANT || !hasUnfinishedStreamingBlock()) return this
        val fixedBlocks = blocks.map { blk ->
            when (blk) {
                is ContentBlock.ThinkingBlock -> if (blk.isStreaming) blk.copy(isStreaming = false) else blk
                is ContentBlock.ToolCallBlock -> if (blk.status == ToolCallStatus.RUNNING) {
                    blk.copy(
                        status = ToolCallStatus.CANCELLED,
                        result = blk.result ?: "应用中断，已停止",
                    )
                } else {
                    blk
                }
                is ContentBlock.TextBlock,
                is ContentBlock.QuoteBlock,
                -> blk
            }
        }
        return copy(
            blocks = fixedBlocks,
            isInterrupted = true,
        )
    }

    companion object {
        fun user(
            text: String,
            attachments: List<Attachment> = emptyList(),
            parentId: String? = null,
        ): ChatMessage = ChatMessage(
            parentId = parentId,
            role = MessageRole.USER,
            blocks = if (text.isNotEmpty()) listOf(ContentBlock.TextBlock(text = text)) else emptyList(),
            attachments = attachments,
        )

        fun system(text: String, parentId: String? = null): ChatMessage = ChatMessage(
            parentId = parentId,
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
    /** Single source of truth: all message nodes keyed by [ChatMessage.id]. */
    val nodes: Map<String, ChatMessage> = emptyMap(),
    /** Active child ID chosen at each fork point; root fork uses [ROOT_PARENT_KEY]. */
    val selectedChildByParent: Map<String, String> = emptyMap(),
    val selectedProviderId: String? = null,
    val selectedModelId: String? = null,
    val reasoningEffort: ReasoningEffort = ReasoningEffort.AUTO,
    val enabledTools: Set<BuiltInToolId> = emptySet(),
    /** Explicitly enabled virtual CLI connectors for this conversation (default empty). */
    val enabledConnectors: Set<ConnectorId> = emptySet(),
    val systemPrompt: String = "",
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
) {
    val isEmpty: Boolean
        get() = nodes.isEmpty()

    val isRhoAgent: Boolean
        get() = id == RHO_AGENT_ID

    /** Returns sibling messages sharing the same [parentId] in creation order. */
    fun childrenOf(parentId: String?): List<ChatMessage> =
        nodes.values.filter { it.parentId == parentId }

    /** Resolves the active linear path from root down through [selectedChildByParent]. */
    fun activeMessages(): List<ChatMessage> {
        if (nodes.isEmpty()) return emptyList()
        val childrenByParent = nodes.values.groupBy { it.parentId }
        val result = ArrayList<ChatMessage>()
        val visited = HashSet<String>()
        var currentParentId: String? = null

        while (true) {
            val children = childrenByParent[currentParentId]
            if (children.isNullOrEmpty()) break
            val key = parentKey(currentParentId)
            val chosenId = selectedChildByParent[key]
            val next = children.firstOrNull { it.id == chosenId } ?: children.last()
            if (!visited.add(next.id)) break
            result.add(next)
            currentParentId = next.id
        }
        return result
    }

    /** Resolves the linear ancestor path ending at [messageId] (inclusive). */
    fun pathTo(messageId: String?): List<ChatMessage> {
        if (messageId == null || nodes.isEmpty()) return emptyList()
        val reversed = ArrayList<ChatMessage>()
        val visited = HashSet<String>()
        var cur: String? = messageId
        while (cur != null && visited.add(cur)) {
            val node = nodes[cur] ?: break
            reversed.add(node)
            cur = node.parentId
        }
        reversed.reverse()
        return reversed
    }

    /** Returns sibling pagination info only when [messageId] has multiple branches. */
    fun branchInfoFor(messageId: String): BranchInfo? {
        val node = nodes[messageId] ?: return null
        val siblings = childrenOf(node.parentId)
        if (siblings.size <= 1) return null
        val idx = siblings.indexOfFirst { it.id == messageId }
        if (idx < 0) return null
        return BranchInfo(
            index = idx,
            count = siblings.size,
            prevId = siblings.getOrNull(idx - 1)?.id,
            nextId = siblings.getOrNull(idx + 1)?.id,
        )
    }

    /** Computes [BranchInfo] for every message on the given active path that has siblings. */
    fun branchInfoMap(path: List<ChatMessage> = activeMessages()): Map<String, BranchInfo> {
        if (nodes.size <= 1 || path.isEmpty()) return emptyMap()
        val childrenByParent = nodes.values.groupBy { it.parentId }
        val result = HashMap<String, BranchInfo>()
        for (msg in path) {
            val siblings = childrenByParent[msg.parentId] ?: continue
            if (siblings.size <= 1) continue
            val idx = siblings.indexOfFirst { it.id == msg.id }
            if (idx < 0) continue
            result[msg.id] = BranchInfo(
                index = idx,
                count = siblings.size,
                prevId = siblings.getOrNull(idx - 1)?.id,
                nextId = siblings.getOrNull(idx + 1)?.id,
            )
        }
        return result
    }

    /** Inserts [message] into [nodes] and selects it under its parent fork. */
    fun appendMessage(message: ChatMessage): Conversation {
        val nextNodes = LinkedHashMap(nodes).apply { put(message.id, message) }
        val nextSelected = LinkedHashMap(selectedChildByParent).apply {
            put(parentKey(message.parentId), message.id)
        }
        return copy(nodes = nextNodes, selectedChildByParent = nextSelected)
    }

    /** Updates an existing node in place without altering sibling selection. */
    fun updateMessage(messageId: String, transform: (ChatMessage) -> ChatMessage): Conversation {
        val existing = nodes[messageId] ?: return this
        val updated = transform(existing)
        if (updated == existing) return this
        val nextNodes = LinkedHashMap(nodes).apply { put(messageId, updated) }
        return copy(nodes = nextNodes)
    }

    /** Switches the active branch at [targetMessageId]'s fork point to [targetMessageId]. */
    fun switchBranch(targetMessageId: String): Conversation {
        val target = nodes[targetMessageId] ?: return this
        val nextSelected = LinkedHashMap(selectedChildByParent).apply {
            put(parentKey(target.parentId), target.id)
        }
        return copy(selectedChildByParent = nextSelected)
    }

    /**
     * Returns the last usable server response ID only if the previous assistant turn in the
     * active branch came from the exact same provider and model.
     */
    fun lastResponseIdFor(
        providerId: String,
        modelId: String,
        expectedPromptFingerprint: String? = null,
    ): String? =
        lastResponseIdIn(activeMessages(), providerId, modelId, expectedPromptFingerprint)

    companion object {
        const val ROOT_PARENT_KEY: String = "__root__"
        const val RHO_AGENT_ID: String = "__rho_agent__"
        const val RHO_AGENT_TITLE: String = "rho agent"

        fun parentKey(parentId: String?): String = parentId ?: ROOT_PARENT_KEY

        /**
         * Slices [messages] at the latest compaction checkpoint (if any), prepending a compact
         * system summary message so the LLM only receives compacted context + subsequent turns.
         */
        fun contextMessagesForRequest(messages: List<ChatMessage>): List<ChatMessage> {
            val checkpointIdx = messages.indexOfLast { it.compactionMeta != null }
            if (checkpointIdx < 0) return messages
            val checkpoint = messages[checkpointIdx]
            val summary = checkpoint.compactionMeta?.summary?.trim().orEmpty()
            val tail = messages.subList(checkpointIdx + 1, messages.size)
            if (summary.isEmpty()) return tail
            val bridge = ChatMessage.system(
                text = "Summary of earlier conversation archived to memory:\n$summary",
            )
            return listOf(bridge) + tail
        }

        fun lastResponseIdIn(
            messages: List<ChatMessage>,
            providerId: String,
            modelId: String,
            expectedPromptFingerprint: String? = null,
        ): String? {
            val effective = contextMessagesForRequest(messages)
            val lastAssistant = effective.lastOrNull { it.role == MessageRole.ASSISTANT } ?: return null
            if (lastAssistant.isInterrupted || !lastAssistant.errorMessage.isNullOrBlank()) return null
            if (lastAssistant.hasUnfinishedStreamingBlock()) return null
            if (lastAssistant.proactiveMeta != null) return null
            if (expectedPromptFingerprint != null &&
                lastAssistant.systemPromptFingerprint != null &&
                lastAssistant.systemPromptFingerprint != expectedPromptFingerprint
            ) {
                return null
            }
            return if (lastAssistant.providerId == providerId && lastAssistant.modelId == modelId) {
                lastAssistant.responseId?.takeIf { it.isNotBlank() }
            } else {
                null
            }
        }

        /** Convenience builder for creating a single linear conversation (e.g. tests). */
        fun fromLinear(
            messages: List<ChatMessage>,
            id: String = UUID.randomUUID().toString(),
            title: String = "新对话",
            isTitleCustom: Boolean = false,
            selectedProviderId: String? = null,
            selectedModelId: String? = null,
            reasoningEffort: ReasoningEffort = ReasoningEffort.AUTO,
            systemPrompt: String = "",
        ): Conversation {
            var conv = Conversation(
                id = id,
                title = title,
                isTitleCustom = isTitleCustom,
                selectedProviderId = selectedProviderId,
                selectedModelId = selectedModelId,
                reasoningEffort = reasoningEffort,
                systemPrompt = systemPrompt,
            )
            var prevId: String? = null
            for (msg in messages) {
                val linked = msg.copy(parentId = prevId)
                conv = conv.appendMessage(linked)
                prevId = linked.id
            }
            return conv
        }
    }
}

@Serializable
enum class ThemeMode {
    SYSTEM,
    LIGHT,
    DARK,
}

/**
 * Controls whether rendered web components (`rho-widget`, HTML preview, SVG WebView)
 * may load external HTTP(S) resources. Local conversation workspace media is always
 * served safely from the sandboxed workspace directory regardless of this setting.
 */
@Serializable
enum class WebPreviewNetworkPolicy {
    ALLOW,
    ASK,
    BLOCK,
}

@Serializable
data class AppSettings(
    val onboardingCompleted: Boolean = false,
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val defaultUserAgent: String = DEFAULT_FIREFOX_USER_AGENT,
    val lastProviderId: String? = null,
    val lastModelId: String? = null,
    val registryUpdatedAt: Long = 0L,
    /** User-defined global system prompt prepended before host-injected sections. */
    val systemPrompt: String = "",
    /** Whether the LLM is instructed to output inline interactive `rho-widget` blocks. */
    val widgetVisualizationEnabled: Boolean = true,
    /** Network access policy for rendered web components (`rho-widget`, HTML preview, etc.). */
    val webPreviewNetworkPolicy: WebPreviewNetworkPolicy = WebPreviewNetworkPolicy.ASK,
    /** Globally single-selected web search/fetch provider ID. */
    val activeWebProviderId: String? = null,
    /** Default enabled tools inherited by new conversations. */
    val defaultEnabledTools: Set<BuiltInToolId> = setOf(BuiltInToolId.WORKSPACE, BuiltInToolId.READ_IMAGE),
    /** One-time migration flag ensuring upgraded installs inherit [BuiltInToolId.WORKSPACE] by default. */
    val workspaceDefaultMigrated: Boolean = false,
    /** Default enabled virtual CLI connectors inherited by new conversations. */
    val defaultEnabledConnectors: Set<ConnectorId> = emptySet(),
    /** Whether eligible read-only connector command results are cached across restarts. */
    val connectorCacheEnabled: Boolean = true,
    /** Configurable sandbox limits for the QuickJS scripting tool (`run_js`). */
    val quickJsConfig: QuickJsConfig = QuickJsConfig(),
    /** Configurable permission and safety limits for the virtual `curl` tool (`curl`). */
    val curlConfig: CurlConfig = CurlConfig(),
    /** Configurable storage quotas for per-conversation session workspaces. */
    val workspaceConfig: WorkspaceConfig = WorkspaceConfig(),
    /** Whether existing conversations have been backfilled into the usage ledger once. */
    val usageBackfilled: Boolean = false,
    /** When true, displays a combined CNY estimate using [usageUsdToCnyRate]. */
    val usageConvertToCny: Boolean = false,
    /** Editable manual reference exchange rate used only when [usageConvertToCny] is enabled. */
    val usageUsdToCnyRate: Double = 7.2,
    /** Non-destructive device connector approval scopes the user chose to auto-allow in foreground. */
    val autoApprovedDeviceScopes: Set<String> = emptySet(),
    /** Whether to silently check GitHub Releases at startup (throttled to at most once every 24h). */
    val autoCheckUpdatesEnabled: Boolean = true,
    /** Timestamp of the last successful GitHub Release check. */
    val lastUpdateCheckAt: Long = 0L,
    /** Cached latest stable release snapshot from GitHub Releases. */
    val cachedLatestRelease: AppReleaseInfo? = null,
    /** Highest release already shown on this device, independent of the update cache. */
    val lastPromptedUpdateVersion: String? = null,
) {
    companion object {
        const val DEFAULT_FIREFOX_USER_AGENT: String =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:136.0) Gecko/20100101 Firefox/136.0"
    }
}
