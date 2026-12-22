package app.rho.ui.screens.chat

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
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
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalTextToolbar
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.rho.core.model.BranchInfo
import app.rho.core.model.ChatMessage
import app.rho.core.model.ContentBlock
import app.rho.ui.BrandIcon
import app.rho.ui.RhoMark
import app.rho.ui.components.ActivityGroupCard
import app.rho.ui.components.AttachmentThumbnailImage
import app.rho.ui.components.MarkdownText
import app.rho.ui.components.MessageSegment
import app.rho.ui.components.QuoteComposer
import app.rho.ui.components.QuoteInterceptingClipboardManager
import app.rho.ui.components.QuoteTextToolbar
import app.rho.ui.components.StickyThinkingHeader
import app.rho.ui.components.UsageFormatter
import app.rho.ui.components.groupContentBlocks
import app.rho.ui.components.isImageAttachment
import app.rho.ui.components.quoteHighlights
import java.util.Locale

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

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun UserBubbleItem(
    message: ChatMessage,
    branchInfo: BranchInfo? = null,
    branchSwitchEnabled: Boolean = true,
    onSwitchBranch: (String) -> Unit = {},
    onClick: () -> Unit,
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

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.End,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (imageAttachments.isNotEmpty()) {
            if (imageAttachments.size == 1) {
                val img = imageAttachments.first()
                Surface(
                    onClick = onClick,
                    shape = RoundedCornerShape(16.dp),
                    border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)),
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
                    imageAttachments.forEach { img ->
                        Surface(
                            onClick = onClick,
                            shape = RoundedCornerShape(14.dp),
                            border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)),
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
                    Surface(
                        onClick = onClick,
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        shape = RoundedCornerShape(10.dp),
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
            Surface(
                onClick = onClick,
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)),
                shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp, bottomStart = 20.dp, bottomEnd = 6.dp),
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
                    val (transformed, quoteVisualSpans) = remember(message.blocks, quoteTextColor) {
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
                                spans = quoteVisualSpans,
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

@Composable
internal fun AssistantReplyItem(
    message: ChatMessage,
    providerName: String?,
    isStreaming: Boolean,
    isLastAssistant: Boolean,
    contextWindow: Int?,
    branchInfo: BranchInfo? = null,
    branchSwitchEnabled: Boolean = true,
    onSwitchBranch: (String) -> Unit = {},
    onQuoteText: (String) -> Unit,
    onRegenerate: () -> Unit,
    expandedActivityGroupIds: Set<String> = emptySet(),
    onActivityGroupExpandedChange: ((groupId: String, expanded: Boolean) -> Unit)? = null,
    stickyThresholdInWindowY: Float = Float.NaN,
    onStickyHeaderChange: ((groupId: String, state: StickyThinkingHeader?) -> Unit)? = null,
    onCollapseScrollToHeader: (headerTopInWindowY: Float) -> Unit,
    onPreviewHtml: (html: String, title: String) -> Unit,
    onOpenCodeViewer: ((code: String, language: String) -> Unit)? = null,
    onDownloadCode: (code: String, language: String, onDone: ((Boolean) -> Unit)?) -> Unit,
) {
    val realClipboard = LocalClipboardManager.current
    val view = LocalView.current
    // Always route through rememberUpdatedState so the remembered clipboard manager never invokes a stale closure.
    val currentOnQuoteText by rememberUpdatedState(onQuoteText)
    val interceptingClipboard = remember(realClipboard) {
        QuoteInterceptingClipboardManager(realClipboard) { quoted ->
            currentOnQuoteText(quoted)
        }
    }
    val quoteToolbar = remember(view, interceptingClipboard) {
        QuoteTextToolbar(view) { onCopyRequested ->
            interceptingClipboard.captureVia(onCopyRequested)
        }
    }
    DisposableEffect(quoteToolbar) {
        onDispose { quoteToolbar.hide() }
    }
    var showUsagePopup by remember(message.id) { mutableStateOf(false) }
    val segments = remember(message.blocks, isStreaming) {
        groupContentBlocks(message.blocks, isStreaming)
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            BrandIcon(modelId = message.modelId, providerName = providerName, size = 18.dp)
            Text(
                text = message.modelId ?: "模型",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        val lastActivityIndex = remember(segments) {
            segments.indexOfLast { it is MessageSegment.ActivityGroup }
        }
        segments.forEachIndexed { segIndex, segment ->
            when (segment) {
                is MessageSegment.ActivityGroup -> ActivityGroupCard(
                    group = segment,
                    expanded = segment.id in expandedActivityGroupIds,
                    onExpandedChange = onActivityGroupExpandedChange?.let { cb ->
                        { next -> cb(segment.id, next) }
                    },
                    isInterrupted = message.isInterrupted && !isStreaming && segIndex == lastActivityIndex,
                    stickyThresholdInWindowY = stickyThresholdInWindowY,
                    onStickyHeaderChange = onStickyHeaderChange,
                    onCollapseScrollToHeader = { headerTopY ->
                        quoteToolbar.hide()
                        onCollapseScrollToHeader(headerTopY)
                    },
                )
                is MessageSegment.Text -> CompositionLocalProvider(
                    LocalClipboardManager provides interceptingClipboard,
                    LocalTextToolbar provides quoteToolbar,
                ) {
                    SelectionContainer {
                        MarkdownText(
                            markdown = segment.block.text,
                            isStreaming = isStreaming,
                            onPreviewHtml = onPreviewHtml,
                            onOpenCodeViewer = onOpenCodeViewer,
                            onDownloadCode = onDownloadCode,
                        )
                    }
                }
            }
        }

        if (isStreaming && message.blocks.isEmpty()) {
            Text(
                text = "正在等待响应…",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else if (!isStreaming && message.isInterrupted && message.blocks.isEmpty()) {
            Text(
                text = "已停止生成",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        message.errorMessage?.let { err ->
            Surface(
                color = MaterialTheme.colorScheme.errorContainer,
                shape = RoundedCornerShape(10.dp),
            ) {
                Text(
                    text = err,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.padding(10.dp),
                )
            }
        }

        if (!isStreaming) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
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
                    Box {
                        Text(
                            text = usageText,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.85f),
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
                            )
                        }
                    }
                    Spacer(modifier = Modifier.width(2.dp))
                }
                IconButton(
                    onClick = { realClipboard.setText(AnnotatedString(message.plainText)) },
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
}

@Composable
private fun UsageDetailsContent(
    message: ChatMessage,
    contextWindow: Int?,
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
