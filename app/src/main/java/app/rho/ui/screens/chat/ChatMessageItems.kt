package app.rho.ui.screens.chat

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import app.rho.ui.icons.RhoIcons
import app.rho.ui.theme.RhoIconSize
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.ui.text.style.TextAlign
import app.rho.core.model.CompactionCheckpointMeta
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.rho.core.model.BranchInfo
import app.rho.core.model.ChatMessage
import app.rho.core.model.MessageRole
import app.rho.core.model.ModelCapabilities
import app.rho.core.model.ModelPricing
import app.rho.core.model.ProviderConfig
import app.rho.core.model.TokenUsage
import app.rho.core.model.UsageCurrency
import app.rho.core.protocol.extractToolLoopResumeState
import app.rho.ui.BrandIcon
import app.rho.ui.RhoMark
import app.rho.ui.components.CopyIconButton
import app.rho.ui.components.MessageSegment
import app.rho.ui.components.UsageFormatter
import app.rho.ui.components.copyPlainText
import app.rho.ui.components.groupContentBlocks
import app.rho.ui.components.markdown.MarkdownRenderChunk
import app.rho.ui.components.markdown.splitMarkdownIntoRenderChunks
import app.rho.ui.screens.usage.UsageCostFormatter
import java.util.Locale
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

@Immutable
internal sealed interface ChatListItem {
    val key: String
    val messageId: String
    val isMessageStart: Boolean
    val contentType: String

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
        val part: AgentBubblePart? = null,
        val placeholderText: String? = null,
    ) : ChatListItem {
        override val contentType: String = when (part) {
            is AgentBubblePart.Prose -> "agent_im_prose"
            is AgentBubblePart.Image -> "agent_im_image"
            is AgentBubblePart.Code -> "agent_im_code"
            is AgentBubblePart.Latex -> "agent_im_latex"
            is AgentBubblePart.Svg -> "agent_im_svg"
            is AgentBubblePart.Widget -> "agent_im_widget"
            else -> "agent_im_placeholder"
        }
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
    data class AssistantProse(
        override val key: String,
        override val messageId: String,
        val markdown: String,
        val isStreaming: Boolean,
        val leadingKind: ProseBlockKind = ProseBlockKind.PARAGRAPH,
        val trailingKind: ProseBlockKind = ProseBlockKind.PARAGRAPH,
    ) : ChatListItem {
        override val isMessageStart: Boolean = false
        override val contentType: String = "asst_prose"
    }

    @Immutable
    data class AssistantImage(
        override val key: String,
        override val messageId: String,
        val url: String,
        val alt: String,
        val referer: String? = null,
        val isStreaming: Boolean = false,
    ) : ChatListItem {
        override val isMessageStart: Boolean = false
        override val contentType: String = "asst_image"
    }

    @Immutable
    data class AssistantLatex(
        override val key: String,
        override val messageId: String,
        val code: String,
        val languageLabel: String,
        val isStreaming: Boolean,
    ) : ChatListItem {
        override val isMessageStart: Boolean = false
        override val contentType: String = "asst_latex"
    }

    @Immutable
    data class AssistantSvg(
        override val key: String,
        override val messageId: String,
        val code: String,
        val isStreaming: Boolean,
    ) : ChatListItem {
        override val isMessageStart: Boolean = false
        override val contentType: String = "asst_svg"
    }

    @Immutable
    data class AssistantWidget(
        override val key: String,
        override val messageId: String,
        val code: String,
        val title: String,
        val heightHintDp: Int?,
        val isStreaming: Boolean,
    ) : ChatListItem {
        override val isMessageStart: Boolean = false
        override val contentType: String = "asst_widget"
    }

    @Immutable
    data class AssistantCode(
        override val key: String,
        override val messageId: String,
        val language: String,
        val code: String,
        val isStreaming: Boolean,
    ) : ChatListItem {
        override val isMessageStart: Boolean = false
        override val contentType: String = "asst_code"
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

internal suspend fun buildChatListItems(
    messages: List<ChatMessage>,
    providers: List<ProviderConfig>,
    branchInfoMap: Map<String, BranchInfo>,
    streamingMessageId: String?,
    lastAssistantIndex: Int,
    lookupCapabilities: (String) -> ModelCapabilities?,
    resolveMessagePricing: (ProviderConfig?, String?) -> ModelPricing? = { _, _ -> null },
    usageConvertToCny: Boolean = false,
    usageUsdToCnyRate: Double = 7.2,
    isRhoAgentImStyle: Boolean = false,
): List<ChatListItem> {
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

                if (isRhoAgentImStyle) {
                    val segments = groupContentBlocks(msg.blocks, isMsgStreaming, msg.activityGroupDurations)
                    val lastActivityIndex = segments.indexOfLast { it is MessageSegment.ActivityGroup }
                    val lastTextIndex = segments.indexOfLast { it is MessageSegment.Text }
                    val parts = buildList<AgentBubblePart> {
                        segments.forEachIndexed { segIndex, segment ->
                            when (segment) {
                                is MessageSegment.ActivityGroup -> add(
                                    AgentBubblePart.Activity(
                                        key = "a:${msg.id}:act:${segment.id}",
                                        group = segment,
                                        isInterrupted = msg.isInterrupted && !isMsgStreaming && segIndex == lastActivityIndex,
                                    )
                                )

                                is MessageSegment.Text -> {
                                    val isTrailingTextSegment = isMsgStreaming && segIndex == lastTextIndex
                                    val chunks = splitMarkdownIntoRenderChunks(
                                        raw = segment.block.text,
                                        useCache = !isTrailingTextSegment,
                                    )
                                    chunks.forEachIndexed { chunkIdx, chunk ->
                                        val baseKey = "a:${msg.id}:t:${segment.block.id}:$chunkIdx"
                                        val isTrailingChunk = isTrailingTextSegment && chunkIdx == chunks.lastIndex
                                        when (chunk) {
                                            is MarkdownRenderChunk.Prose -> add(
                                                AgentBubblePart.Prose(
                                                    key = "$baseKey:p",
                                                    markdown = chunk.markdown,
                                                    isStreaming = isTrailingChunk,
                                                )
                                            )

                                            is MarkdownRenderChunk.ImageBlock -> add(
                                                AgentBubblePart.Image(
                                                    key = "$baseKey:i",
                                                    url = chunk.url,
                                                    alt = chunk.alt,
                                                    referer = chunk.referer,
                                                    isStreaming = isTrailingChunk,
                                                )
                                            )

                                            is MarkdownRenderChunk.LatexBlock -> add(
                                                AgentBubblePart.Latex(
                                                    key = "$baseKey:l",
                                                    code = chunk.code,
                                                    languageLabel = chunk.languageLabel,
                                                    isStreaming = isMsgStreaming && !chunk.isClosed,
                                                )
                                            )

                                            is MarkdownRenderChunk.SvgBlock -> add(
                                                AgentBubblePart.Svg(
                                                    key = "$baseKey:s",
                                                    code = chunk.code,
                                                    isStreaming = isMsgStreaming && !chunk.isClosed,
                                                )
                                            )

                                            is MarkdownRenderChunk.WidgetBlock -> add(
                                                AgentBubblePart.Widget(
                                                    key = "$baseKey:w",
                                                    code = chunk.code,
                                                    title = chunk.title,
                                                    heightHintDp = chunk.heightHintDp,
                                                    isStreaming = isMsgStreaming && !chunk.isClosed,
                                                )
                                            )

                                            is MarkdownRenderChunk.CodeBlock -> add(
                                                AgentBubblePart.Code(
                                                    key = "$baseKey:c",
                                                    language = chunk.language,
                                                    code = chunk.code,
                                                    isStreaming = isMsgStreaming && !chunk.isClosed,
                                                )
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                    val hasCompletedToolRounds = !isMsgStreaming &&
                        extractToolLoopResumeState(msg.blocks).hasCompletedToolRounds
                    val pricing = if (!isMsgStreaming) {
                        msg.usage?.takeIf { it.hasAnyValue }?.let {
                            resolveMessagePricing(matchedProvider, msg.modelId)
                        }
                    } else null
                    val estimatedCostText = if (!isMsgStreaming) {
                        formatEstimatedMessageCost(
                            usage = msg.usage,
                            pricing = pricing,
                            convertToCny = usageConvertToCny,
                            usdToCnyRate = usageUsdToCnyRate,
                        )
                    } else null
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
                    val pendingBubbleParts = mutableListOf<AgentBubblePart>()
                    var bubbleGroupIdx = 0
                    var hasAnyBubbleRun = false
                    fun flushBubbleGroup() {
                        if (pendingBubbleParts.isEmpty()) return
                        hasAnyBubbleRun = true
                        val groupKey = "im:${msg.id}:bg:$bubbleGroupIdx"
                        bubbleGroupIdx++
                        val multi = pendingBubbleParts.size > 1
                        pendingBubbleParts.forEachIndexed { idx, bubblePart ->
                            result.add(
                                ChatListItem.AgentImBubbleChunk(
                                    key = "im:${bubblePart.key}",
                                    messageId = msg.id,
                                    isMessageStart = claimMessageStart(),
                                    createdAt = msg.createdAt,
                                    proactiveLabel = proactiveLabel,
                                    bubbleGroupKey = groupKey,
                                    isFirstInBubble = idx == 0,
                                    isLastInBubble = idx == pendingBubbleParts.lastIndex,
                                    isMultiChunkBubble = multi,
                                    part = bubblePart,
                                )
                            )
                        }
                        pendingBubbleParts.clear()
                    }

                    for (part in parts) {
                        if (part is AgentBubblePart.Activity) {
                            flushBubbleGroup()
                            result.add(
                                ChatListItem.AgentImActivity(
                                    key = "im:${part.key}",
                                    messageId = msg.id,
                                    isMessageStart = claimMessageStart(),
                                    createdAt = msg.createdAt,
                                    proactiveLabel = proactiveLabel,
                                    group = part.group,
                                    isInterrupted = part.isInterrupted,
                                )
                            )
                        } else {
                            pendingBubbleParts.add(part)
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
                                isLastAssistant = index == lastAssistantIndex,
                                hasCompletedToolRounds = hasCompletedToolRounds,
                                contextWindow = contextWindow,
                                estimatedCostText = estimatedCostText,
                                branchInfo = branchInfoMap[msg.id],
                            )
                        )
                    }
                    return@forEachIndexed
                }

                result.add(
                    ChatListItem.AssistantHeader(
                        key = "a:${msg.id}:hdr",
                        messageId = msg.id,
                        modelId = msg.modelId,
                        providerName = matchedProvider?.name,
                        proactiveLabel = msg.proactiveMeta?.label,
                    )
                )

                val segments = groupContentBlocks(msg.blocks, isMsgStreaming, msg.activityGroupDurations)
                val lastActivityIndex = segments.indexOfLast { it is MessageSegment.ActivityGroup }
                val lastTextIndex = segments.indexOfLast { it is MessageSegment.Text }

                segments.forEachIndexed { segIndex, segment ->
                    when (segment) {
                        is MessageSegment.ActivityGroup -> {
                            result.add(
                                ChatListItem.AssistantActivity(
                                    key = "a:${msg.id}:act:${segment.id}",
                                    messageId = msg.id,
                                    group = segment,
                                    isInterrupted = msg.isInterrupted && !isMsgStreaming && segIndex == lastActivityIndex,
                                )
                            )
                        }

                        is MessageSegment.Text -> {
                            val isTrailingTextSegment = isMsgStreaming && segIndex == lastTextIndex
                            val chunks = splitMarkdownIntoRenderChunks(
                                raw = segment.block.text,
                                useCache = !isTrailingTextSegment,
                            )
                            chunks.forEachIndexed { chunkIdx, chunk ->
                                val baseKey = "a:${msg.id}:t:${segment.block.id}:$chunkIdx"
                                val isTrailingChunk = isTrailingTextSegment && chunkIdx == chunks.lastIndex
                                when (chunk) {
                                    is MarkdownRenderChunk.Prose -> {
                                        val (leadingKind, trailingKind) = classifyProseEdges(chunk.markdown)
                                        result.add(
                                            ChatListItem.AssistantProse(
                                                key = "$baseKey:p",
                                                messageId = msg.id,
                                                markdown = chunk.markdown,
                                                isStreaming = isTrailingChunk,
                                                leadingKind = leadingKind,
                                                trailingKind = trailingKind,
                                            )
                                        )
                                    }

                                    is MarkdownRenderChunk.ImageBlock -> result.add(
                                        ChatListItem.AssistantImage(
                                            key = "$baseKey:i",
                                            messageId = msg.id,
                                            url = chunk.url,
                                            alt = chunk.alt,
                                            referer = chunk.referer,
                                            isStreaming = isTrailingChunk,
                                        )
                                    )

                                    is MarkdownRenderChunk.LatexBlock -> result.add(
                                        ChatListItem.AssistantLatex(
                                            key = "$baseKey:l",
                                            messageId = msg.id,
                                            code = chunk.code,
                                            languageLabel = chunk.languageLabel,
                                            isStreaming = isMsgStreaming && !chunk.isClosed,
                                        )
                                    )

                                    is MarkdownRenderChunk.SvgBlock -> result.add(
                                        ChatListItem.AssistantSvg(
                                            key = "$baseKey:s",
                                            messageId = msg.id,
                                            code = chunk.code,
                                            isStreaming = isMsgStreaming && !chunk.isClosed,
                                        )
                                    )

                                    is MarkdownRenderChunk.WidgetBlock -> result.add(
                                        ChatListItem.AssistantWidget(
                                            key = "$baseKey:w",
                                            messageId = msg.id,
                                            code = chunk.code,
                                            title = chunk.title,
                                            heightHintDp = chunk.heightHintDp,
                                            isStreaming = isMsgStreaming && !chunk.isClosed,
                                        )
                                    )

                                    is MarkdownRenderChunk.CodeBlock -> result.add(
                                        ChatListItem.AssistantCode(
                                            key = "$baseKey:c",
                                            messageId = msg.id,
                                            language = chunk.language,
                                            code = chunk.code,
                                            isStreaming = isMsgStreaming && !chunk.isClosed,
                                        )
                                    )
                                }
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

                val hasCompletedToolRounds = !isMsgStreaming &&
                    extractToolLoopResumeState(msg.blocks).hasCompletedToolRounds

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
                    val pricing = msg.usage?.takeIf { it.hasAnyValue }?.let {
                        resolveMessagePricing(matchedProvider, msg.modelId)
                    }
                    val estimatedCostText = formatEstimatedMessageCost(
                        usage = msg.usage,
                        pricing = pricing,
                        convertToCny = usageConvertToCny,
                        usdToCnyRate = usageUsdToCnyRate,
                    )
                    result.add(
                        ChatListItem.AssistantFooter(
                            key = "a:${msg.id}:ftr",
                            messageId = msg.id,
                            message = msg,
                            isLastAssistant = index == lastAssistantIndex,
                            contextWindow = contextWindow,
                            estimatedCostText = estimatedCostText,
                            branchInfo = branchInfoMap[msg.id],
                        )
                    )
                }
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

@Composable
internal fun AssistantHeaderRow(
    modelId: String?,
    providerName: String?,
    proactiveLabel: String? = null,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        BrandIcon(modelId = modelId, providerName = providerName, size = 18.dp)
        Text(
            text = modelId ?: "模型",
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        if (!proactiveLabel.isNullOrBlank()) {
            Surface(
                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f),
                shape = RoundedCornerShape(999.dp),
            ) {
                Text(
                    text = proactiveLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AssistantFooterRow(
    message: ChatMessage,
    isLastAssistant: Boolean,
    contextWindow: Int?,
    estimatedCostText: String?,
    branchInfo: BranchInfo?,
    branchSwitchEnabled: Boolean,
    onSwitchBranch: (String) -> Unit,
    onRegenerate: () -> Unit,
) {
    val realClipboard = LocalClipboard.current
    var showUsagePopup by remember(message.id) { mutableStateOf(false) }

    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalArrangement = Arrangement.spacedBy(0.dp),
    ) {
        val usageText = remember(message.usage, message.durationMs, message.isInterrupted, isLastAssistant, contextWindow) {
            UsageFormatter.buildFooterLabel(
                message = message,
                isLastAssistant = isLastAssistant,
                contextWindow = contextWindow,
            )
        }
        if (usageText.isNotEmpty()) {
            val hasUsageDetails = message.usage != null || (message.durationMs ?: 0L) > 0L
            Box(modifier = Modifier.align(Alignment.CenterVertically)) {
                Text(
                    text = usageText,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.85f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .then(
                            if (hasUsageDetails) {
                                Modifier.clickable { showUsagePopup = true }
                            } else {
                                Modifier
                            }
                        )
                        .padding(horizontal = 4.dp, vertical = 4.dp),
                )
                DropdownMenu(
                    expanded = showUsagePopup,
                    onDismissRequest = { showUsagePopup = false },
                ) {
                    UsageDetailsContent(
                        message = message,
                        contextWindow = contextWindow,
                        estimatedCostText = estimatedCostText,
                    )
                }
            }
        }
        Row(
            modifier = Modifier.align(Alignment.CenterVertically),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            CopyIconButton(
                onCopy = { realClipboard.copyPlainText(message.finalReplyText) },
                contentDescription = "复制",
                key = message.id,
                modifier = Modifier.size(30.dp),
                iconSize = 16.dp,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                label = "assistant_copy_icon",
            )
            IconButton(
                onClick = onRegenerate,
                modifier = Modifier.size(30.dp),
            ) {
                Icon(
                    imageVector = RhoIcons.Refresh,
                    contentDescription = "重新生成",
                    modifier = Modifier.size(RhoIconSize.sm),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (branchInfo != null) {
                Spacer(modifier = Modifier.width(2.dp))
                BranchSwitcherRow(
                    info = branchInfo,
                    enabled = branchSwitchEnabled,
                    onSwitchBranch = onSwitchBranch,
                )
            }
        }
    }
}

@Composable
internal fun EmptyChatPlaceholder(
    hasProviders: Boolean,
    onOpenProviders: () -> Unit,
    isRhoAgent: Boolean = false,
    onOpenRhoAgentHub: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        RhoMark(size = 56.dp)
        Spacer(modifier = Modifier.height(14.dp))
        Text(
            text = if (isRhoAgent) "rho agent" else "Rho",
            style = MaterialTheme.typography.headlineSmall,
        )
        Spacer(modifier = Modifier.height(6.dp))
        if (!hasProviders) {
            Text(
                "还没有可用的模型提供商",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(modifier = Modifier.height(12.dp))
            Button(onClick = onOpenProviders) { Text("去配置提供商") }
        } else if (isRhoAgent) {
            Text(
                "拥有专属长期记忆、定时任务与主动提醒能力。\n你可以直接交代监控或跟进事项，例如：\n「某 UP 主在 B 站更新了提醒我并总结新视频」",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            Spacer(modifier = Modifier.height(14.dp))
            FilledTonalButton(onClick = onOpenRhoAgentHub) {
                Text("管理记忆与定时任务")
            }
        } else {
            Text(
                "在下方输入消息开始对话",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
internal fun BranchSwitcherRow(
    info: BranchInfo,
    enabled: Boolean,
    onSwitchBranch: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val canPrev = enabled && info.prevId != null
    val canNext = enabled && info.nextId != null
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(0.dp),
    ) {
        IconButton(
            onClick = { info.prevId?.let(onSwitchBranch) },
            enabled = canPrev,
            modifier = Modifier.size(28.dp),
        ) {
            Icon(
                imageVector = RhoIcons.ChevronLeft,
                contentDescription = "上一分支",
                modifier = Modifier.size(RhoIconSize.md),
                tint = if (canPrev) {
                    MaterialTheme.colorScheme.onSurfaceVariant
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f)
                },
            )
        }
        Text(
            text = "${info.index + 1}/${info.count}",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            softWrap = false,
        )
        IconButton(
            onClick = { info.nextId?.let(onSwitchBranch) },
            enabled = canNext,
            modifier = Modifier.size(28.dp),
        ) {
            Icon(
                imageVector = RhoIcons.ChevronRight,
                contentDescription = "下一分支",
                modifier = Modifier.size(RhoIconSize.md),
                tint = if (canNext) {
                    MaterialTheme.colorScheme.onSurfaceVariant
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f)
                },
            )
        }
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

@Composable
private fun UsageDetailsContent(
    message: ChatMessage,
    contextWindow: Int?,
    estimatedCostText: String?,
) {
    val usage = message.usage
    val durationMs = message.durationMs?.takeIf { it > 0 }
    Column(
        modifier = Modifier
            .widthIn(min = 224.dp, max = 300.dp)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = "用量详情",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (message.isInterrupted) {
            UsageDetailRow("状态", "已手动停止")
        }
        if (usage != null) {
            val latest = usage.latestRequest
            val isMultiRequest = usage.isMultiRequest
            if (isMultiRequest) {
                Text(
                    text = "最后一次请求",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            latest.inputTokens?.let { UsageDetailRow("输入 tokens", UsageFormatter.formatExact(it)) }
            latest.cachedInputTokens?.takeIf { it > 0 }?.let { UsageDetailRow("缓存命中", UsageFormatter.formatExact(it)) }
            latest.cacheMissTokens?.takeIf { it > 0 }?.let { UsageDetailRow("缓存未命中", UsageFormatter.formatExact(it)) }
            latest.outputTokens?.let { UsageDetailRow("输出 tokens", UsageFormatter.formatExact(it)) }
            latest.reasoningTokens?.let { UsageDetailRow("思考 tokens", UsageFormatter.formatExact(it)) }
            latest.extraDetails.forEach { (key, value) ->
                UsageDetailRow(UsageFormatter.extraDetailLabel(key), UsageFormatter.formatExact(value))
            }
            latest.effectiveTotalTokens?.let { total ->
                if (!isMultiRequest) {
                    HorizontalDivider(modifier = Modifier.padding(vertical = 2.dp))
                }
                UsageDetailRow(label = "总计 tokens", value = UsageFormatter.formatExact(total), emphasize = true)
            }
            if (!isMultiRequest) {
                estimatedCostText?.let { cost ->
                    UsageDetailRow(label = "预估费用", value = cost, emphasize = true)
                }
            }
            if (contextWindow != null && contextWindow > 0) {
                val occupied = latest.effectiveTotalTokens
                if (occupied != null) {
                    val pct = UsageFormatter.formatContextPercent(occupied, contextWindow)
                    val ctxText = "$pct (${UsageFormatter.formatExact(occupied)} / ${UsageFormatter.formatContextWindow(contextWindow)})"
                    UsageDetailRow("上下文占用", ctxText)
                }
            }
            if (isMultiRequest) {
                HorizontalDivider(modifier = Modifier.padding(vertical = 2.dp))
                Text(
                    text = "本轮累计（${usage.requestCount} 次请求）",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                usage.inputTokens?.let { UsageDetailRow("累计输入", UsageFormatter.formatExact(it)) }
                usage.cachedInputTokens?.takeIf { it > 0 }?.let { UsageDetailRow("累计缓存命中", UsageFormatter.formatExact(it)) }
                usage.cacheMissTokens?.takeIf { it > 0 }?.let { UsageDetailRow("累计缓存未命中", UsageFormatter.formatExact(it)) }
                usage.outputTokens?.let { UsageDetailRow("累计输出", UsageFormatter.formatExact(it)) }
                usage.reasoningTokens?.let { UsageDetailRow("累计思考", UsageFormatter.formatExact(it)) }
                usage.effectiveTotalTokens?.let { total ->
                    UsageDetailRow(label = "累计总计", value = UsageFormatter.formatExact(total), emphasize = true)
                }
                estimatedCostText?.let { cost ->
                    UsageDetailRow(label = "预估费用", value = cost, emphasize = true)
                }
            }
        }
        if (durationMs != null) {
            if (usage?.isMultiRequest == true) {
                HorizontalDivider(modifier = Modifier.padding(vertical = 2.dp))
            }
            UsageDetailRow("耗时", "${String.format(Locale.US, "%.2f", durationMs / 1000.0)}s")
            usage?.outputTokens?.takeIf { it > 0 }?.let { out ->
                val speed = out / (durationMs / 1000.0)
                UsageDetailRow("生成速度", "${String.format(Locale.US, "%.1f", speed)} tok/s")
            }
        }
    }
}

@Composable
private fun UsageDetailRow(
    label: String,
    value: String,
    emphasize: Boolean = false,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = if (emphasize) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
            fontWeight = if (emphasize) FontWeight.Medium else FontWeight.Normal,
        )
        Spacer(modifier = Modifier.width(16.dp))
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface,
            fontWeight = if (emphasize) FontWeight.Medium else FontWeight.Normal,
        )
    }
}
