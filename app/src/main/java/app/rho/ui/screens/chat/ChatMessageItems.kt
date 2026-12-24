package app.rho.ui.screens.chat

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.InsertDriveFile
import androidx.compose.material.icons.outlined.ChevronLeft
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import app.rho.ui.components.copyPlainText
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import app.rho.core.model.Attachment
import app.rho.core.model.BranchInfo
import app.rho.core.model.ChatMessage
import app.rho.core.model.ContentBlock
import app.rho.core.model.MessageRole
import app.rho.core.model.ModelCapabilities
import app.rho.core.model.ModelPricing
import app.rho.core.model.ProviderConfig
import app.rho.core.model.TokenUsage
import app.rho.core.model.UsageCurrency
import app.rho.core.protocol.extractToolLoopResumeState
import app.rho.ui.screens.usage.UsageCostFormatter
import app.rho.ui.BrandIcon
import app.rho.ui.RhoMark
import app.rho.ui.components.AttachmentThumbnailImage
import app.rho.ui.components.MessageSegment
import app.rho.ui.components.QuoteComposer
import app.rho.ui.components.UsageFormatter
import app.rho.ui.components.groupContentBlocks
import app.rho.ui.components.isImageAttachment
import app.rho.ui.components.markdown.MarkdownRenderChunk
import app.rho.ui.components.markdown.splitMarkdownIntoRenderChunks
import app.rho.ui.components.quoteHighlights
import java.util.Locale
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

@Immutable
internal sealed interface ChatListItem {
    val key: String
    val messageId: String
    val isMessageStart: Boolean
    val contentType: String

    data class UserMessage(
        override val key: String,
        override val messageId: String,
        val message: ChatMessage,
        val branchInfo: BranchInfo?,
    ) : ChatListItem {
        override val isMessageStart: Boolean = true
        override val contentType: String = "user"
    }

    data class AssistantHeader(
        override val key: String,
        override val messageId: String,
        val modelId: String?,
        val providerName: String?,
    ) : ChatListItem {
        override val isMessageStart: Boolean = true
        override val contentType: String = "asst_header"
    }

    data class AssistantActivity(
        override val key: String,
        override val messageId: String,
        val group: MessageSegment.ActivityGroup,
        val isInterrupted: Boolean,
    ) : ChatListItem {
        override val isMessageStart: Boolean = false
        override val contentType: String = "asst_activity"
    }

    data class AssistantProse(
        override val key: String,
        override val messageId: String,
        val markdown: String,
        val isStreaming: Boolean,
    ) : ChatListItem {
        override val isMessageStart: Boolean = false
        override val contentType: String = "asst_prose"
    }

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

    data class AssistantSvg(
        override val key: String,
        override val messageId: String,
        val code: String,
        val isStreaming: Boolean,
    ) : ChatListItem {
        override val isMessageStart: Boolean = false
        override val contentType: String = "asst_svg"
    }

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

    data class AssistantStatus(
        override val key: String,
        override val messageId: String,
        val text: String,
    ) : ChatListItem {
        override val isMessageStart: Boolean = false
        override val contentType: String = "asst_status"
    }

    data class AssistantError(
        override val key: String,
        override val messageId: String,
        val errorMessage: String,
        val hasCompletedToolRounds: Boolean = false,
    ) : ChatListItem {
        override val isMessageStart: Boolean = false
        override val contentType: String = "asst_error"
    }

    data class AssistantResumeHint(
        override val key: String,
        override val messageId: String,
    ) : ChatListItem {
        override val isMessageStart: Boolean = false
        override val contentType: String = "asst_resume"
    }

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

                result.add(
                    ChatListItem.AssistantHeader(
                        key = "a:${msg.id}:hdr",
                        messageId = msg.id,
                        modelId = msg.modelId,
                        providerName = matchedProvider?.name,
                    )
                )

                val segments = groupContentBlocks(msg.blocks, isMsgStreaming, msg.activityGroupDurations)
                val lastActivityIndex = segments.indexOfLast { it is MessageSegment.ActivityGroup }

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
                            val chunks = splitMarkdownIntoRenderChunks(
                                raw = segment.block.text,
                                useCache = !isMsgStreaming,
                            )
                            chunks.forEachIndexed { chunkIdx, chunk ->
                                val baseKey = "a:${msg.id}:t:${segment.block.id}:$chunkIdx"
                                when (chunk) {
                                    is MarkdownRenderChunk.Prose -> result.add(
                                        ChatListItem.AssistantProse(
                                            key = "$baseKey:p",
                                            messageId = msg.id,
                                            markdown = chunk.markdown,
                                            isStreaming = isMsgStreaming,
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

            MessageRole.SYSTEM -> Unit
        }
    }
    return result
}

@Composable
internal fun AssistantHeaderRow(
    modelId: String?,
    providerName: String?,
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
        )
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
            IconButton(
                onClick = { realClipboard.copyPlainText(message.plainText) },
                modifier = Modifier.size(30.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.ContentCopy,
                    contentDescription = "复制",
                    modifier = Modifier.size(16.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            IconButton(
                onClick = onRegenerate,
                modifier = Modifier.size(30.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Refresh,
                    contentDescription = "重新生成",
                    modifier = Modifier.size(16.dp),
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
        Text("Rho", style = MaterialTheme.typography.headlineSmall)
        Spacer(modifier = Modifier.height(6.dp))
        if (!hasProviders) {
            Text(
                "还没有可用的模型提供商",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(modifier = Modifier.height(12.dp))
            Button(onClick = onOpenProviders) { Text("去配置提供商") }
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
                imageVector = Icons.Outlined.ChevronLeft,
                contentDescription = "上一分支",
                modifier = Modifier.size(18.dp),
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
                imageVector = Icons.Outlined.ChevronRight,
                contentDescription = "下一分支",
                modifier = Modifier.size(18.dp),
                tint = if (canNext) {
                    MaterialTheme.colorScheme.onSurfaceVariant
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f)
                },
            )
        }
    }
}

private class PressPointState {
    var localOffset: Offset = Offset.Zero
}

private class PressPointPopupPositionProvider(
    private val localAnchor: Offset,
    private val edgeMarginPx: Int,
) : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize,
    ): IntOffset {
        val desiredX = anchorBounds.left + localAnchor.x.toInt()
        val desiredY = anchorBounds.top + localAnchor.y.toInt()
        val maxX = (windowSize.width - popupContentSize.width - edgeMarginPx).coerceAtLeast(edgeMarginPx)
        val maxY = (windowSize.height - popupContentSize.height - edgeMarginPx).coerceAtLeast(edgeMarginPx)
        val x = desiredX.coerceIn(edgeMarginPx, maxX)
        val y = desiredY.coerceIn(edgeMarginPx, maxY)
        return IntOffset(x, y)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun UserBubblePressSurface(
    shape: Shape,
    color: Color = MaterialTheme.colorScheme.surface,
    border: BorderStroke? = null,
    copyText: String,
    onClick: () -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val clipboard = LocalClipboard.current
    val haptics = LocalHapticFeedback.current
    val density = LocalDensity.current
    val edgeMarginPx = remember(density) { with(density) { 10.dp.roundToPx() } }
    val pressPoint = remember { PressPointState() }
    var showMenu by remember { mutableStateOf(false) }
    var menuAnchor by remember { mutableStateOf(Offset.Zero) }

    Box(modifier = modifier) {
        Surface(
            color = color,
            border = border,
            shape = shape,
            modifier = Modifier
                .clip(shape)
                .pointerInput(Unit) {
                    awaitPointerEventScope {
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            val change = event.changes.firstOrNull() ?: continue
                            if (change.pressed && !change.previousPressed) {
                                pressPoint.localOffset = change.position
                            }
                        }
                    }
                }
                .combinedClickable(
                    onClick = onClick,
                    onLongClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        menuAnchor = pressPoint.localOffset
                        showMenu = true
                    },
                ),
            content = content,
        )
        if (showMenu) {
            val positionProvider = remember(menuAnchor, edgeMarginPx) {
                PressPointPopupPositionProvider(menuAnchor, edgeMarginPx)
            }
            Popup(
                popupPositionProvider = positionProvider,
                onDismissRequest = { showMenu = false },
                properties = PopupProperties(focusable = true),
            ) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    tonalElevation = 2.dp,
                    shadowElevation = 6.dp,
                    border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
                ) {
                    Column(
                        modifier = Modifier
                            .width(IntrinsicSize.Max)
                            .padding(4.dp),
                    ) {
                        if (copyText.isNotBlank()) {
                            CompactPopupMenuRow(
                                icon = Icons.Outlined.ContentCopy,
                                label = "复制",
                                onClick = {
                                    clipboard.copyPlainText(copyText)
                                    showMenu = false
                                },
                            )
                        }
                        CompactPopupMenuRow(
                            icon = Icons.Outlined.Refresh,
                            label = "重试",
                            onClick = {
                                showMenu = false
                                onRetry()
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CompactPopupMenuRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            modifier = Modifier.size(17.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun UserBubbleItem(
    message: ChatMessage,
    branchInfo: BranchInfo? = null,
    branchSwitchEnabled: Boolean = true,
    onSwitchBranch: (String) -> Unit = {},
    onClick: () -> Unit,
    onImageClick: (images: List<Attachment>, initialIndex: Int) -> Unit = { _, _ -> },
    onRetry: () -> Unit = {},
) {
    val imageAttachments = remember(message.attachments) {
        message.attachments.filter { it.isImageAttachment() }
    }
    val fileAttachments = remember(message.attachments) {
        message.attachments.filterNot { it.isImageAttachment() }
    }
    val hasTextContent = remember(message.blocks) {
        message.blocks.any { block ->
            (block is ContentBlock.TextBlock && block.text.isNotBlank()) ||
                (block is ContentBlock.QuoteBlock && block.text.isNotBlank())
        }
    }
    val messageCopyText = message.plainText

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.End,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (imageAttachments.isNotEmpty()) {
            if (imageAttachments.size == 1) {
                val img = imageAttachments.first()
                UserBubblePressSurface(
                    shape = RoundedCornerShape(16.dp),
                    border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)),
                    copyText = messageCopyText,
                    onClick = { onImageClick(imageAttachments, 0) },
                    onRetry = onRetry,
                    modifier = Modifier
                        .widthIn(min = 100.dp, max = 220.dp)
                        .heightIn(min = 80.dp, max = 280.dp),
                ) {
                    AttachmentThumbnailImage(
                        attachment = img,
                        maxSizePx = 720,
                        preserveAspectRatio = true,
                        contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                    )
                }
            } else {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.widthIn(max = 310.dp),
                ) {
                    imageAttachments.forEachIndexed { idx, img ->
                        UserBubblePressSurface(
                            shape = RoundedCornerShape(14.dp),
                            border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)),
                            copyText = messageCopyText,
                            onClick = { onImageClick(imageAttachments, idx) },
                            onRetry = onRetry,
                        ) {
                            AttachmentThumbnailImage(
                                attachment = img,
                                maxSizePx = 420,
                                modifier = Modifier.size(96.dp),
                            )
                        }
                    }
                }
            }
        }
        if (fileAttachments.isNotEmpty()) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.widthIn(max = 310.dp),
            ) {
                fileAttachments.forEach { att ->
                    UserBubblePressSurface(
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        shape = RoundedCornerShape(10.dp),
                        copyText = messageCopyText,
                        onClick = onClick,
                        onRetry = onRetry,
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(
                                Icons.AutoMirrored.Outlined.InsertDriveFile,
                                contentDescription = null,
                                modifier = Modifier.size(14.dp),
                            )
                            Text(
                                text = att.displayName,
                                style = MaterialTheme.typography.labelSmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.widthIn(max = 140.dp),
                            )
                        }
                    }
                }
            }
        }
        if (hasTextContent) {
            UserBubblePressSurface(
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)),
                shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp, bottomStart = 20.dp, bottomEnd = 6.dp),
                copyText = messageCopyText,
                onClick = onClick,
                onRetry = onRetry,
                modifier = Modifier.widthIn(max = 310.dp),
            ) {
                val hasQuotes = message.blocks.any { it is ContentBlock.QuoteBlock }
                if (!hasQuotes) {
                    Text(
                        text = message.plainText,
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    )
                } else {
                    val quoteTextColor = MaterialTheme.colorScheme.onSecondaryContainer
                    val quoteBgColor = MaterialTheme.colorScheme.secondaryContainer
                    val transformed = remember(message.blocks, quoteTextColor) {
                        val restored = QuoteComposer.fromContentBlocks(message.blocks)
                        QuoteComposer.buildTransformed(
                            original = AnnotatedString(restored.value.text),
                            quotes = restored.quotes,
                            quoteTextColor = quoteTextColor,
                            quoteBackgroundColor = Color.Transparent,
                        )
                    }
                    var bubbleLayoutResult by remember { mutableStateOf<TextLayoutResult?>(null) }
                    Text(
                        text = transformed.text,
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                        onTextLayout = { bubbleLayoutResult = it },
                        modifier = Modifier
                            .padding(horizontal = 14.dp, vertical = 10.dp)
                            .quoteHighlights(
                                layoutResultProvider = { bubbleLayoutResult },
                                spans = transformed.spans,
                                backgroundColor = quoteBgColor,
                            ),
                    )
                }
            }
        }
        if (branchInfo != null) {
            BranchSwitcherRow(
                info = branchInfo,
                enabled = branchSwitchEnabled,
                onSwitchBranch = onSwitchBranch,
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
            .widthIn(min = 216.dp, max = 288.dp)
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
            usage.inputTokens?.let { UsageDetailRow("输入 tokens", UsageFormatter.formatExact(it)) }
            usage.cachedInputTokens?.takeIf { it > 0 }?.let { UsageDetailRow("缓存命中", UsageFormatter.formatExact(it)) }
            usage.cacheMissTokens?.takeIf { it > 0 }?.let { UsageDetailRow("缓存未命中", UsageFormatter.formatExact(it)) }
            usage.outputTokens?.let { UsageDetailRow("输出 tokens", UsageFormatter.formatExact(it)) }
            usage.reasoningTokens?.let { UsageDetailRow("思考 tokens", UsageFormatter.formatExact(it)) }
            usage.extraDetails.forEach { (key, value) ->
                UsageDetailRow(UsageFormatter.extraDetailLabel(key), UsageFormatter.formatExact(value))
            }
            usage.effectiveTotalTokens?.let { total ->
                HorizontalDivider(modifier = Modifier.padding(vertical = 2.dp))
                UsageDetailRow(label = "总计 tokens", value = UsageFormatter.formatExact(total), emphasize = true)
            }
            estimatedCostText?.let { cost ->
                UsageDetailRow(label = "预估费用", value = cost, emphasize = true)
            }
            if (contextWindow != null && contextWindow > 0) {
                val occupied = usage.effectiveTotalTokens
                if (occupied != null) {
                    val pct = UsageFormatter.formatContextPercent(occupied, contextWindow)
                    val ctxText = "$pct (${UsageFormatter.formatExact(occupied)} / ${UsageFormatter.formatContextWindow(contextWindow)})"
                    UsageDetailRow("上下文占用", ctxText)
                }
            }
        }
        if (durationMs != null) {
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
