package app.rho.ui.screens.chat

import androidx.compose.runtime.Immutable
import app.rho.core.model.BranchInfo
import app.rho.core.model.ChatMessage
import app.rho.core.model.CompactionCheckpointMeta
import app.rho.core.model.MessageRole
import app.rho.core.model.ModelCapabilities
import app.rho.core.model.ModelPricing
import app.rho.core.model.ProviderConfig
import app.rho.core.model.TokenUsage
import app.rho.core.model.UsageCurrency
import app.rho.core.protocol.agent.extractToolLoopResumeState
import app.rho.ui.components.MessageSegment
import app.rho.ui.components.groupContentBlocks
import app.rho.ui.components.markdown.MarkdownRenderChunk
import app.rho.ui.components.markdown.splitMarkdownIntoRenderChunks
import app.rho.ui.screens.usage.UsageCostFormatter
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Single source of truth for rendered assistant markdown chunks, shared across both normal chat
 * items and Rho Agent IM bubbles. Intentionally carries no `key` field so `ChatListItem.key`
 * remains the sole item identifier for LazyColumn, WebView pooling, and audio source navigation.
 */
@Immutable
internal sealed interface ChatContentChunk {
    val keySuffix: String
    val contentTypeSuffix: String
    val isVisualCard: Boolean get() = true

    data class Prose(
        val markdown: String,
        val isStreaming: Boolean,
    ) : ChatContentChunk {
        override val keySuffix: String = "p"
        override val contentTypeSuffix: String = "prose"
        override val isVisualCard: Boolean = false
    }

    data class Image(
        val url: String,
        val alt: String,
        val referer: String? = null,
        val isStreaming: Boolean = false,
    ) : ChatContentChunk {
        override val keySuffix: String = "i"
        override val contentTypeSuffix: String = "image"
    }

    data class Latex(
        val code: String,
        val languageLabel: String,
        val isStreaming: Boolean,
    ) : ChatContentChunk {
        override val keySuffix: String = "l"
        override val contentTypeSuffix: String = "latex"
    }

    data class Svg(
        val code: String,
        val isStreaming: Boolean,
    ) : ChatContentChunk {
        override val keySuffix: String = "s"
        override val contentTypeSuffix: String = "svg"
    }

    data class Widget(
        val code: String,
        val title: String,
        val heightHintDp: Int?,
        val isStreaming: Boolean,
    ) : ChatContentChunk {
        override val keySuffix: String = "w"
        override val contentTypeSuffix: String = "widget"
    }

    data class Code(
        val language: String,
        val code: String,
        val isStreaming: Boolean,
    ) : ChatContentChunk {
        override val keySuffix: String = "c"
        override val contentTypeSuffix: String = "code"
    }
}

@Immutable
internal sealed interface ChatListItem {
    val key: String
    val messageId: String
    val isMessageStart: Boolean
    val contentType: String

    @Immutable
    data class LoadEarlierBanner(
        val remainingCount: Int,
    ) : ChatListItem {
        override val key: String = KEY
        override val messageId: String = KEY
        override val isMessageStart: Boolean = true
        override val contentType: String = "load_earlier"

        companion object {
            const val KEY: String = "__load_earlier__"
        }
    }

    @Immutable
    data class UserMessage(
        override val key: String,
        override val messageId: String,
        val message: ChatMessage,
        val branchInfo: BranchInfo?,
    ) : ChatListItem {
        override val isMessageStart: Boolean = true
        override val contentType: String = "user"
    }

    @Immutable
    data class CompactionDivider(
        override val key: String,
        override val messageId: String,
        val meta: CompactionCheckpointMeta,
    ) : ChatListItem {
        override val isMessageStart: Boolean = true
        override val contentType: String = "compaction_divider"
    }

    @Immutable
    data class AgentImActivity(
        override val key: String,
        override val messageId: String,
        override val isMessageStart: Boolean,
        val createdAt: Long,
        val proactiveLabel: String?,
        val group: MessageSegment.ActivityGroup,
        val isInterrupted: Boolean,
    ) : ChatListItem {
        override val contentType: String = "agent_im_activity"
    }

    @Immutable
    data class AgentImBubbleChunk(
        override val key: String,
        override val messageId: String,
        override val isMessageStart: Boolean,
        val createdAt: Long,
        val proactiveLabel: String?,
        val bubbleGroupKey: String,
        val isFirstInBubble: Boolean,
        val isLastInBubble: Boolean,
        val isMultiChunkBubble: Boolean,
        val chunk: ChatContentChunk? = null,
        val placeholderText: String? = null,
    ) : ChatListItem {
        override val contentType: String = chunk?.let { "agent_im_${it.contentTypeSuffix}" } ?: "agent_im_placeholder"
    }

    @Immutable
    data class AgentImFooter(
        override val key: String,
        override val messageId: String,
        override val isMessageStart: Boolean,
        val createdAt: Long,
        val proactiveLabel: String?,
        val message: ChatMessage,
        val isMsgStreaming: Boolean,
        val isLastAssistant: Boolean,
        val hasCompletedToolRounds: Boolean,
        val contextWindow: Int?,
        val estimatedCostText: String?,
        val branchInfo: BranchInfo?,
    ) : ChatListItem {
        override val contentType: String = "agent_im_footer"
    }

    @Immutable
    data class AssistantHeader(
        override val key: String,
        override val messageId: String,
        val modelId: String?,
        val providerName: String?,
        val proactiveLabel: String? = null,
    ) : ChatListItem {
        override val isMessageStart: Boolean = true
        override val contentType: String = "asst_header"
    }

    @Immutable
    data class AssistantActivity(
        override val key: String,
        override val messageId: String,
        val group: MessageSegment.ActivityGroup,
        val isInterrupted: Boolean,
    ) : ChatListItem {
        override val isMessageStart: Boolean = false
        override val contentType: String = "asst_activity"
    }

    @Immutable
    data class AssistantChunk(
        override val key: String,
        override val messageId: String,
        val chunk: ChatContentChunk,
        val leadingKind: ProseBlockKind = ProseBlockKind.PARAGRAPH,
        val trailingKind: ProseBlockKind = ProseBlockKind.PARAGRAPH,
    ) : ChatListItem {
        override val isMessageStart: Boolean = false
        override val contentType: String = "asst_${chunk.contentTypeSuffix}"
    }

    @Immutable
    data class AssistantStatus(
        override val key: String,
        override val messageId: String,
        val text: String,
    ) : ChatListItem {
        override val isMessageStart: Boolean = false
        override val contentType: String = "asst_status"
    }

    @Immutable
    data class AssistantError(
        override val key: String,
        override val messageId: String,
        val errorMessage: String,
        val hasCompletedToolRounds: Boolean = false,
    ) : ChatListItem {
        override val isMessageStart: Boolean = false
        override val contentType: String = "asst_error"
    }

    @Immutable
    data class AssistantResumeHint(
        override val key: String,
        override val messageId: String,
    ) : ChatListItem {
        override val isMessageStart: Boolean = false
        override val contentType: String = "asst_resume"
    }

    @Immutable
    data class AssistantFooter(
        override val key: String,
        override val messageId: String,
        val message: ChatMessage,
        val isLastAssistant: Boolean,
        val contextWindow: Int?,
        val estimatedCostText: String? = null,
        val branchInfo: BranchInfo?,
    ) : ChatListItem {
        override val isMessageStart: Boolean = false
        override val contentType: String = "asst_footer"
    }
}

internal data class ChatListBuildOptions(
    val lookupCapabilities: (String) -> ModelCapabilities?,
    val resolveMessagePricing: (ProviderConfig?, String?) -> ModelPricing? = { _, _ -> null },
    val usageConvertToCny: Boolean = false,
    val usageUsdToCnyRate: Double = 7.2,
    val isRhoAgentImStyle: Boolean = false,
)

internal suspend fun buildChatListItems(
    messages: List<ChatMessage>,
    providers: List<ProviderConfig>,
    branchInfoMap: Map<String, BranchInfo>,
    streamingMessageId: String?,
    lastAssistantIndex: Int,
    options: ChatListBuildOptions,
): List<ChatListItem> {
    val lookupCapabilities = options.lookupCapabilities
    val resolveMessagePricing = options.resolveMessagePricing
    val usageConvertToCny = options.usageConvertToCny
    val usageUsdToCnyRate = options.usageUsdToCnyRate
    val isRhoAgentImStyle = options.isRhoAgentImStyle
    val result = ArrayList<ChatListItem>(messages.size * 3)
    val providersById = providers.associateBy { it.id }

    messages.forEachIndexed { index, msg ->
        currentCoroutineContext().ensureActive()
        when (msg.role) {
            MessageRole.USER -> {
                result.add(
                    ChatListItem.UserMessage(
                        key = "u:${msg.id}",
                        messageId = msg.id,
                        message = msg,
                        branchInfo = branchInfoMap[msg.id],
                    )
                )
            }

            MessageRole.ASSISTANT -> {
                val isMsgStreaming = msg.id == streamingMessageId
                val matchedProvider = msg.providerId?.let { providersById[it] }
                val matchedModel = matchedProvider?.models?.firstOrNull { it.id == msg.modelId }
                val contextWindow = matchedModel?.capabilities?.contextWindow
                    ?: msg.modelId?.let { lookupCapabilities(it)?.contextWindow }
                val segments = groupContentBlocks(msg.blocks, isMsgStreaming, msg.activityGroupDurations)
                val lastActivityIndex = segments.indexOfLast { it is MessageSegment.ActivityGroup }
                val lastTextIndex = segments.indexOfLast { it is MessageSegment.Text }
                val hasCompletedToolRounds = !isMsgStreaming &&
                    extractToolLoopResumeState(msg.blocks).hasCompletedToolRounds
                val estimatedCostText = if (!isMsgStreaming) {
                    val pricing = msg.usage?.takeIf { it.hasAnyValue }?.let {
                        resolveMessagePricing(matchedProvider, msg.modelId)
                    }
                    formatEstimatedMessageCost(
                        usage = msg.usage,
                        pricing = pricing,
                        convertToCny = usageConvertToCny,
                        usdToCnyRate = usageUsdToCnyRate,
                    )
                } else {
                    null
                }

                val renderContext = AssistantItemsRenderContext(
                    msg = msg,
                    providerName = matchedProvider?.name,
                    segments = segments,
                    lastActivityIndex = lastActivityIndex,
                    lastTextIndex = lastTextIndex,
                    isMsgStreaming = isMsgStreaming,
                    isLastAssistant = index == lastAssistantIndex,
                    hasCompletedToolRounds = hasCompletedToolRounds,
                    contextWindow = contextWindow,
                    estimatedCostText = estimatedCostText,
                    branchInfo = branchInfoMap[msg.id],
                )
                if (isRhoAgentImStyle) {
                    appendAgentImAssistantItems(result, renderContext)
                    return@forEachIndexed
                }

                appendStandardAssistantItems(result, renderContext)
            }

            MessageRole.SYSTEM -> {
                val meta = msg.compactionMeta
                if (meta != null) {
                    result.add(
                        ChatListItem.CompactionDivider(
                            key = "c:${msg.id}",
                            messageId = msg.id,
                            meta = meta,
                        )
                    )
                }
            }
        }
    }
    return result
}

@Immutable
private data class AssistantItemsRenderContext(
    val msg: ChatMessage,
    val providerName: String?,
    val segments: List<MessageSegment>,
    val lastActivityIndex: Int,
    val lastTextIndex: Int,
    val isMsgStreaming: Boolean,
    val isLastAssistant: Boolean,
    val hasCompletedToolRounds: Boolean,
    val contextWindow: Int?,
    val estimatedCostText: String?,
    val branchInfo: BranchInfo?,
)

private fun appendAgentImAssistantItems(
    result: MutableList<ChatListItem>,
    context: AssistantItemsRenderContext,
) {
    val msg = context.msg
    val segments = context.segments
    val lastActivityIndex = context.lastActivityIndex
    val lastTextIndex = context.lastTextIndex
    val isMsgStreaming = context.isMsgStreaming
    val proactiveLabel = msg.proactiveMeta?.label
    var emittedFirst = false
    fun claimMessageStart(): Boolean {
        if (!emittedFirst) {
            emittedFirst = true
            return true
        }
        return false
    }

    // Split runs into virtualized LazyColumn items so long IM replies and
    // large tool timelines compose and measure incrementally per visible chunk.
    val pendingBubbleChunks = mutableListOf<Pair<String, ChatContentChunk>>()
    var bubbleGroupIdx = 0
    var hasAnyBubbleRun = false
    fun flushBubbleGroup() {
        if (pendingBubbleChunks.isEmpty()) return
        hasAnyBubbleRun = true
        val groupKey = "im:${msg.id}:bg:$bubbleGroupIdx"
        bubbleGroupIdx++
        val multi = pendingBubbleChunks.size > 1
        pendingBubbleChunks.forEachIndexed { idx, (itemKey, chunk) ->
            result.add(
                ChatListItem.AgentImBubbleChunk(
                    key = itemKey,
                    messageId = msg.id,
                    isMessageStart = claimMessageStart(),
                    createdAt = msg.createdAt,
                    proactiveLabel = proactiveLabel,
                    bubbleGroupKey = groupKey,
                    isFirstInBubble = idx == 0,
                    isLastInBubble = idx == pendingBubbleChunks.lastIndex,
                    isMultiChunkBubble = multi,
                    chunk = chunk,
                )
            )
        }
        pendingBubbleChunks.clear()
    }

    segments.forEachIndexed { segIndex, segment ->
        when (segment) {
            is MessageSegment.ActivityGroup -> {
                flushBubbleGroup()
                result.add(
                    ChatListItem.AgentImActivity(
                        key = "im:a:${msg.id}:act:${segment.id}",
                        messageId = msg.id,
                        isMessageStart = claimMessageStart(),
                        createdAt = msg.createdAt,
                        proactiveLabel = proactiveLabel,
                        group = segment,
                        isInterrupted = msg.isInterrupted && !isMsgStreaming && segIndex == lastActivityIndex,
                    )
                )
            }

            is MessageSegment.Text -> {
                pendingBubbleChunks.addAll(
                    buildTextSegmentChunks(
                        msgId = msg.id,
                        segment = segment,
                        isMsgStreaming = isMsgStreaming,
                        isTrailingTextSegment = isMsgStreaming && segIndex == lastTextIndex,
                        keyPrefix = "im:",
                    )
                )
            }
        }
    }
    flushBubbleGroup()

    val placeholderText = if (!hasAnyBubbleRun && msg.blocks.isEmpty()) {
        when {
            isMsgStreaming -> "正在输入…"
            msg.isInterrupted -> "已停止生成"
            else -> null
        }
    } else {
        null
    }
    if (placeholderText != null) {
        result.add(
            ChatListItem.AgentImBubbleChunk(
                key = "im:${msg.id}:placeholder",
                messageId = msg.id,
                isMessageStart = claimMessageStart(),
                createdAt = msg.createdAt,
                proactiveLabel = proactiveLabel,
                bubbleGroupKey = "im:${msg.id}:bg:placeholder",
                isFirstInBubble = true,
                isLastInBubble = true,
                isMultiChunkBubble = false,
                placeholderText = placeholderText,
            )
        )
    }

    val needsFooterItem = !isMsgStreaming || msg.errorMessage != null || !emittedFirst
    if (needsFooterItem) {
        result.add(
            ChatListItem.AgentImFooter(
                key = "im:${msg.id}:ftr",
                messageId = msg.id,
                isMessageStart = claimMessageStart(),
                createdAt = msg.createdAt,
                proactiveLabel = proactiveLabel,
                message = msg,
                isMsgStreaming = isMsgStreaming,
                isLastAssistant = context.isLastAssistant,
                hasCompletedToolRounds = context.hasCompletedToolRounds,
                contextWindow = context.contextWindow,
                estimatedCostText = context.estimatedCostText,
                branchInfo = context.branchInfo,
            )
        )
    }
}

private fun appendStandardAssistantItems(
    result: MutableList<ChatListItem>,
    context: AssistantItemsRenderContext,
) {
    val msg = context.msg
    val isMsgStreaming = context.isMsgStreaming
    val hasCompletedToolRounds = context.hasCompletedToolRounds
    result.add(
        ChatListItem.AssistantHeader(
            key = "a:${msg.id}:hdr",
            messageId = msg.id,
            modelId = msg.modelId,
            providerName = context.providerName,
            proactiveLabel = msg.proactiveMeta?.label,
        )
    )

    context.segments.forEachIndexed { segIndex, segment ->
        when (segment) {
            is MessageSegment.ActivityGroup -> {
                result.add(
                    ChatListItem.AssistantActivity(
                        key = "a:${msg.id}:act:${segment.id}",
                        messageId = msg.id,
                        group = segment,
                        isInterrupted = msg.isInterrupted && !isMsgStreaming && segIndex == context.lastActivityIndex,
                    )
                )
            }

            is MessageSegment.Text -> {
                val chunks = buildTextSegmentChunks(
                    msgId = msg.id,
                    segment = segment,
                    isMsgStreaming = isMsgStreaming,
                    isTrailingTextSegment = isMsgStreaming && segIndex == context.lastTextIndex,
                )
                chunks.forEach { (itemKey, chunk) ->
                    val (leadingKind, trailingKind) = if (chunk is ChatContentChunk.Prose) {
                        classifyProseEdges(chunk.markdown)
                    } else {
                        ProseBlockKind.PARAGRAPH to ProseBlockKind.PARAGRAPH
                    }
                    result.add(
                        ChatListItem.AssistantChunk(
                            key = itemKey,
                            messageId = msg.id,
                            chunk = chunk,
                            leadingKind = leadingKind,
                            trailingKind = trailingKind,
                        )
                    )
                }
            }
        }
    }

    if (isMsgStreaming && msg.blocks.isEmpty()) {
        result.add(
            ChatListItem.AssistantStatus(
                key = "a:${msg.id}:status",
                messageId = msg.id,
                text = "正在等待响应…",
            )
        )
    } else if (!isMsgStreaming && msg.isInterrupted && msg.blocks.isEmpty()) {
        result.add(
            ChatListItem.AssistantStatus(
                key = "a:${msg.id}:status",
                messageId = msg.id,
                text = "已停止生成",
            )
        )
    }

    val errMsg = msg.errorMessage
    if (errMsg != null) {
        result.add(
            ChatListItem.AssistantError(
                key = "a:${msg.id}:err",
                messageId = msg.id,
                errorMessage = errMsg,
                hasCompletedToolRounds = hasCompletedToolRounds,
            )
        )
    } else if (!isMsgStreaming && msg.isInterrupted && hasCompletedToolRounds) {
        result.add(
            ChatListItem.AssistantResumeHint(
                key = "a:${msg.id}:resume",
                messageId = msg.id,
            )
        )
    }

    if (!isMsgStreaming) {
        result.add(
            ChatListItem.AssistantFooter(
                key = "a:${msg.id}:ftr",
                messageId = msg.id,
                message = msg,
                isLastAssistant = context.isLastAssistant,
                contextWindow = context.contextWindow,
                estimatedCostText = context.estimatedCostText,
                branchInfo = context.branchInfo,
            )
        )
    }
}

private fun buildTextSegmentChunks(
    msgId: String,
    segment: MessageSegment.Text,
    isMsgStreaming: Boolean,
    isTrailingTextSegment: Boolean,
    keyPrefix: String = "",
): List<Pair<String, ChatContentChunk>> {
    val rawChunks = splitMarkdownIntoRenderChunks(
        raw = segment.block.text,
        useCache = !isTrailingTextSegment,
    )
    return rawChunks.mapIndexed { chunkIdx, rawChunk ->
        val isTrailingChunk = isTrailingTextSegment && chunkIdx == rawChunks.lastIndex
        val contentChunk = when (rawChunk) {
            is MarkdownRenderChunk.Prose -> ChatContentChunk.Prose(
                markdown = rawChunk.markdown,
                isStreaming = isTrailingChunk,
            )

            is MarkdownRenderChunk.ImageBlock -> ChatContentChunk.Image(
                url = rawChunk.url,
                alt = rawChunk.alt,
                referer = rawChunk.referer,
                isStreaming = isTrailingChunk,
            )

            is MarkdownRenderChunk.LatexBlock -> ChatContentChunk.Latex(
                code = rawChunk.code,
                languageLabel = rawChunk.languageLabel,
                isStreaming = isMsgStreaming && !rawChunk.isClosed,
            )

            is MarkdownRenderChunk.SvgBlock -> ChatContentChunk.Svg(
                code = rawChunk.code,
                isStreaming = isMsgStreaming && !rawChunk.isClosed,
            )

            is MarkdownRenderChunk.WidgetBlock -> ChatContentChunk.Widget(
                code = rawChunk.code,
                title = rawChunk.title,
                heightHintDp = rawChunk.heightHintDp,
                isStreaming = isMsgStreaming && !rawChunk.isClosed,
            )

            is MarkdownRenderChunk.CodeBlock -> ChatContentChunk.Code(
                language = rawChunk.language,
                code = rawChunk.code,
                isStreaming = isMsgStreaming && !rawChunk.isClosed,
            )
        }
        val itemKey = "${keyPrefix}a:$msgId:t:${segment.block.id}:$chunkIdx:${contentChunk.keySuffix}"
        itemKey to contentChunk
    }
}

private fun formatEstimatedMessageCost(
    usage: TokenUsage?,
    pricing: ModelPricing?,
    convertToCny: Boolean,
    usdToCnyRate: Double,
): String? {
    if (usage == null || !usage.hasAnyValue || pricing == null || !pricing.hasAnyRate) return null
    val cost = pricing.estimateCost(usage)
    val nativeText = UsageCostFormatter.formatMoney(cost, pricing.currency)
    if (convertToCny && pricing.currency == UsageCurrency.USD && usdToCnyRate > 0.0 && cost > 0.0) {
        val cnyText = UsageCostFormatter.formatMoney(cost * usdToCnyRate, UsageCurrency.CNY)
        return "$nativeText (≈ $cnyText)"
    }
    return nativeText
}
