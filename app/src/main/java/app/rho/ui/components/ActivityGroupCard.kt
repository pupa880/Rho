package app.rho.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material.icons.outlined.StopCircle
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.rho.core.model.ContentBlock
import app.rho.core.model.ToolCallStatus
import app.rho.ui.components.activity.ACTIVITY_WHITESPACE_RE
import app.rho.ui.components.activity.LiveDurationText
import app.rho.ui.components.activity.ProcessNoteDetailBottomSheet
import app.rho.ui.components.activity.ThinkingDetailBottomSheet
import app.rho.ui.components.activity.ToolCallDetailBottomSheet
import app.rho.ui.components.activity.buildActiveSummaryText as buildActiveSummaryInternal
import app.rho.ui.components.activity.buildSummaryText as buildSummaryInternal
import app.rho.ui.components.activity.formatToolCompactLabel
import app.rho.ui.components.activity.rememberLiveDurationMs

@Immutable
sealed interface MessageSegment {
    @Immutable
    data class ActivityGroup(
        val id: String,
        val items: List<ContentBlock>,
        val isActive: Boolean,
        val durationMs: Long? = null,
    ) : MessageSegment

    @Immutable
    data class Text(val block: ContentBlock.TextBlock) : MessageSegment
}

@Immutable
data class LiveSummarySpec(
    val timerKey: String,
    val reportedDurationMs: Long,
    val isCurrentlyThinking: Boolean,
    val runningToolCount: Int,
)

@Immutable
data class StickyThinkingHeader(
    val groupId: String,
    val summaryText: String,
    val isThinking: Boolean,
    val onCollapse: () -> Unit,
    val liveSpec: LiveSummarySpec? = null,
)

@Composable
private fun ActivitySummaryTitleText(
    staticText: String,
    liveSpec: LiveSummarySpec?,
    color: Color,
    modifier: Modifier = Modifier,
) {
    val displayText = if (liveSpec != null) {
        val elapsedMs = rememberLiveDurationMs(
            key = liveSpec.timerKey,
            reportedDurationMs = liveSpec.reportedDurationMs,
            isRunning = true,
        )
        buildActiveSummaryText(
            isCurrentlyThinking = liveSpec.isCurrentlyThinking,
            runningToolCount = liveSpec.runningToolCount,
            elapsedMs = elapsedMs,
        )
    } else {
        staticText
    }
    Text(
        text = displayText,
        style = MaterialTheme.typography.bodyLarge,
        color = color,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier,
    )
}

@Composable
fun StickyThinkingHeaderBar(
    state: StickyThinkingHeader,
    modifier: Modifier = Modifier,
) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = state.onCollapse)
                    .padding(horizontal = 16.dp, vertical = 10.dp),
            ) {
                if (state.isThinking) {
                    Box(
                        modifier = Modifier.size(18.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 1.8.dp,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                } else {
                    Icon(
                        imageVector = Icons.Outlined.Psychology,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                ActivitySummaryTitleText(
                    staticText = state.summaryText,
                    liveSpec = state.liveSpec,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                Icon(
                    imageVector = Icons.Outlined.ExpandMore,
                    contentDescription = "收起",
                    modifier = Modifier.size(18.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                )
            }
            HorizontalDivider(
                thickness = 0.5.dp,
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
            )
        }
    }
}

/**
 * Collapses all process steps (thinking, tool calls, and any intermediate commentary text appearing
 * before the final thinking/tool block) into a single collapsible [MessageSegment.ActivityGroup],
 * leaving only trailing final-reply text blocks in the main message flow.
 */
fun groupContentBlocks(
    blocks: List<ContentBlock>,
    isMessageStreaming: Boolean,
    groupDurations: Map<String, Long> = emptyMap(),
): List<MessageSegment> {
    if (blocks.isEmpty()) return emptyList()
    val lastActivityIndex = blocks.indexOfLast {
        it is ContentBlock.ThinkingBlock || it is ContentBlock.ToolCallBlock
    }
    if (lastActivityIndex < 0) {
        return blocks.mapNotNull { block ->
            (block as? ContentBlock.TextBlock)?.let { MessageSegment.Text(it) }
        }
    }

    val activityItems = blocks.subList(0, lastActivityIndex + 1).toList()
    val primaryId = activityItems.firstNotNullOf { block ->
        when (block) {
            is ContentBlock.ThinkingBlock -> block.id
            is ContentBlock.ToolCallBlock -> block.id
            is ContentBlock.TextBlock,
            is ContentBlock.QuoteBlock,
            -> null
        }
    }

    // Compatible with both unified single-group durations and legacy multi-segment groupDurations maps.
    val durationKeys = LinkedHashSet<String>()
    durationKeys.add(primaryId)
    var inNonTextRun = false
    for (item in activityItems) {
        if (item is ContentBlock.TextBlock || item is ContentBlock.QuoteBlock) {
            inNonTextRun = false
        } else if (!inNonTextRun) {
            val id = when (item) {
                is ContentBlock.ThinkingBlock -> item.id
                is ContentBlock.ToolCallBlock -> item.id
                is ContentBlock.TextBlock,
                is ContentBlock.QuoteBlock,
                -> null
            }
            if (id != null) durationKeys.add(id)
            inNonTextRun = true
        }
    }
    val combinedDurationMs = durationKeys.sumOf { groupDurations[it] ?: 0L }.takeIf { it > 0L }

    val result = ArrayList<MessageSegment>()
    result.add(
        MessageSegment.ActivityGroup(
            id = primaryId,
            items = activityItems,
            isActive = isMessageStreaming && lastActivityIndex == blocks.lastIndex,
            durationMs = combinedDurationMs,
        )
    )
    for (idx in (lastActivityIndex + 1) until blocks.size) {
        val block = blocks[idx]
        if (block is ContentBlock.TextBlock) {
            result.add(MessageSegment.Text(block))
        }
    }
    return result
}

internal fun findLatestActiveCommentary(items: List<ContentBlock>): String? {
    var i = items.lastIndex
    while (i >= 0 && items[i] is ContentBlock.ToolCallBlock) {
        i--
    }
    while (i >= 0) {
        when (val block = items[i]) {
            is ContentBlock.TextBlock -> {
                val trimmed = block.text.trim()
                if (trimmed.isNotEmpty()) return trimmed
                i--
            }
            is ContentBlock.ThinkingBlock,
            is ContentBlock.ToolCallBlock,
            is ContentBlock.QuoteBlock,
            -> return null
        }
    }
    return null
}

internal fun buildActiveSummaryText(
    isCurrentlyThinking: Boolean,
    runningToolCount: Int,
    elapsedMs: Long,
): String = buildActiveSummaryInternal(isCurrentlyThinking, runningToolCount, elapsedMs)

internal fun buildSummaryText(
    hasThinking: Boolean,
    thinkingMs: Long,
    toolCount: Int,
    groupDurationMs: Long? = null,
    errorToolCount: Int = 0,
    cancelledToolCount: Int = 0,
    isInterrupted: Boolean = false,
): String = buildSummaryInternal(
    hasThinking = hasThinking,
    thinkingMs = thinkingMs,
    toolCount = toolCount,
    groupDurationMs = groupDurationMs,
    errorToolCount = errorToolCount,
    cancelledToolCount = cancelledToolCount,
    isInterrupted = isInterrupted,
)

private class StickyMeasureState {
    var headerTopInWindowY: Float = Float.NaN
    var cardHeightPx: Float = 0f
    var headerHeightPx: Float = 0f
    var wasPinned: Boolean = false
    var lastPinnedSummary: String = ""
    var lastPinnedLiveSpec: LiveSummarySpec? = null
    var lastPinnedThinking: Boolean = false
}

private data class ActivePreviewSnapshot(
    val thinkingText: String? = null,
    val tools: List<ContentBlock.ToolCallBlock> = emptyList(),
) {
    val hasContent: Boolean
        get() = !thinkingText.isNullOrBlank() || tools.isNotEmpty()
}

private data class TopHeaderSnapshot(
    val summaryText: String = "",
    val liveSpec: LiveSummarySpec? = null,
    val isActive: Boolean = false,
    val isThinkingIcon: Boolean = false,
    val hasThinking: Boolean = false,
    val errorToolCount: Int = 0,
) {
    val hasContent: Boolean
        get() = summaryText.isNotEmpty() || liveSpec != null
}

private class ActivePreviewCache {
    var snapshot: ActivePreviewSnapshot = ActivePreviewSnapshot()
    var leadingNote: String = ""
    var topHeader: TopHeaderSnapshot = TopHeaderSnapshot()
    var bottomLiveSpec: LiveSummarySpec? = null
    var bottomTools: List<ContentBlock.ToolCallBlock> = emptyList()
}

@Composable
fun ActivityGroupCard(
    group: MessageSegment.ActivityGroup,
    modifier: Modifier = Modifier,
    expanded: Boolean? = null,
    onExpandedChange: ((Boolean) -> Unit)? = null,
    isInterrupted: Boolean = false,
    stickyThresholdInWindowY: Float = Float.NaN,
    stickyThresholdProvider: () -> Float = { stickyThresholdInWindowY },
    onStickyHeaderChange: ((groupId: String, state: StickyThinkingHeader?) -> Unit)? = null,
    onCollapseScrollToHeader: ((headerTopInWindowY: Float) -> Unit)? = null,
) {
    var localExpanded by remember(group.id) { mutableStateOf(false) }
    val isExpanded = expanded ?: localExpanded
    val setExpanded: (Boolean) -> Unit = { next ->
        if (onExpandedChange != null) onExpandedChange(next) else localExpanded = next
    }
    var detailTool by remember { mutableStateOf<ContentBlock.ToolCallBlock?>(null) }
    var detailThinking by remember { mutableStateOf<ContentBlock.ThinkingBlock?>(null) }
    var detailNote by remember { mutableStateOf<ContentBlock.TextBlock?>(null) }
    val measure = remember(group.id) { StickyMeasureState() }
    val previewCache = remember(group.id) { ActivePreviewCache() }
    val chevronRotation by animateFloatAsState(
        targetValue = if (isExpanded) 90f else 0f,
        animationSpec = tween(durationMillis = 200, easing = FastOutSlowInEasing),
        label = "activity_chevron",
    )

    val thinkingBlocks = remember(group.items) {
        group.items.filterIsInstance<ContentBlock.ThinkingBlock>()
    }
    val toolBlocks = remember(group.items) {
        group.items.filterIsInstance<ContentBlock.ToolCallBlock>()
    }
    val hasTools = toolBlocks.isNotEmpty()
    val hasCommentary = remember(group.items) {
        group.items.any { it is ContentBlock.TextBlock && it.text.isNotBlank() }
    }
    val totalThinkingMs = remember(thinkingBlocks) { thinkingBlocks.sumOf { it.durationMs } }
    val activeThinking = if (group.isActive) {
        (group.items.lastOrNull() as? ContentBlock.ThinkingBlock)?.takeIf { it.isStreaming }
    } else {
        null
    }
    val runningTools = remember(group.isActive, toolBlocks) {
        if (group.isActive) toolBlocks.filter { it.status == ToolCallStatus.RUNNING } else emptyList()
    }
    val errorToolCount = remember(toolBlocks) { toolBlocks.count { it.status == ToolCallStatus.ERROR } }
    val cancelledToolCount = remember(toolBlocks) { toolBlocks.count { it.status == ToolCallStatus.CANCELLED } }
    val isActiveNow = group.isActive
    val isCurrentlyThinkingIcon = activeThinking != null || isActiveNow
    val groupTimerKey = "group:${group.id}"
    LaunchedEffect(groupTimerKey, isActiveNow) {
        if (!isActiveNow) {
            app.rho.ui.components.activity.LiveDurationClock.clear(groupTimerKey)
        }
    }
    val liveSummarySpec = if (isActiveNow) {
        LiveSummarySpec(
            timerKey = groupTimerKey,
            reportedDurationMs = group.durationMs ?: 0L,
            isCurrentlyThinking = activeThinking != null,
            runningToolCount = runningTools.size,
        )
    } else {
        null
    }
    val staticSummaryText = if (isActiveNow) {
        ""
    } else {
        remember(
            thinkingBlocks.size,
            toolBlocks.size,
            totalThinkingMs,
            group.durationMs,
            errorToolCount,
            cancelledToolCount,
            isInterrupted,
        ) {
            buildSummaryText(
                hasThinking = thinkingBlocks.isNotEmpty(),
                thinkingMs = totalThinkingMs,
                toolCount = toolBlocks.size,
                groupDurationMs = group.durationMs,
                errorToolCount = errorToolCount,
                cancelledToolCount = cancelledToolCount,
                isInterrupted = isInterrupted,
            )
        }
    }

    val isThinkingOnlyExpanded = !hasTools && !hasCommentary && isExpanded
    val currentOnStickyChange by rememberUpdatedState(onStickyHeaderChange)
    val currentOnCollapseScroll by rememberUpdatedState(onCollapseScrollToHeader)
    val currentStickyThresholdProvider by rememberUpdatedState(stickyThresholdProvider)

    val evaluateSticky = {
        val cb = currentOnStickyChange
        val thresholdY = currentStickyThresholdProvider()
        if (cb != null && isThinkingOnlyExpanded && !thresholdY.isNaN() && !measure.headerTopInWindowY.isNaN() && measure.headerHeightPx > 0f) {
            val shouldPin = measure.headerTopInWindowY < thresholdY &&
                (measure.headerTopInWindowY + measure.cardHeightPx) > (thresholdY + measure.headerHeightPx)
            if (shouldPin) {
                if (!measure.wasPinned ||
                    measure.lastPinnedSummary != staticSummaryText ||
                    measure.lastPinnedLiveSpec != liveSummarySpec ||
                    measure.lastPinnedThinking != isCurrentlyThinkingIcon
                ) {
                    measure.wasPinned = true
                    measure.lastPinnedSummary = staticSummaryText
                    measure.lastPinnedLiveSpec = liveSummarySpec
                    measure.lastPinnedThinking = isCurrentlyThinkingIcon
                    cb(
                        group.id,
                        StickyThinkingHeader(
                            groupId = group.id,
                            summaryText = staticSummaryText,
                            isThinking = isCurrentlyThinkingIcon,
                            onCollapse = {
                                val topY = measure.headerTopInWindowY
                                setExpanded(false)
                                measure.wasPinned = false
                                cb(group.id, null)
                                if (!topY.isNaN()) {
                                    currentOnCollapseScroll?.invoke(topY)
                                }
                            },
                            liveSpec = liveSummarySpec,
                        ),
                    )
                }
            } else if (measure.wasPinned) {
                measure.wasPinned = false
                cb(group.id, null)
            }
        } else if (measure.wasPinned) {
            measure.wasPinned = false
            cb?.invoke(group.id, null)
        }
    }

    LaunchedEffect(isThinkingOnlyExpanded, staticSummaryText, liveSummarySpec, isCurrentlyThinkingIcon, stickyThresholdInWindowY) {
        evaluateSticky()
    }

    DisposableEffect(group.id) {
        onDispose {
            if (measure.wasPinned) {
                measure.wasPinned = false
                currentOnStickyChange?.invoke(group.id, null)
            }
        }
    }

    val liveLeadingNote = if (group.isActive && !isExpanded && activeThinking == null) {
        remember(group.items) { findLatestActiveCommentary(group.items) }
    } else {
        null
    }
    val showNoteWithBottomBar = !liveLeadingNote.isNullOrBlank()
    if (!liveLeadingNote.isNullOrBlank()) {
        previewCache.leadingNote = liveLeadingNote
    }
    val renderedLeadingNote = liveLeadingNote ?: previewCache.leadingNote

    val currentTopHeader = TopHeaderSnapshot(
        summaryText = staticSummaryText,
        liveSpec = liveSummarySpec,
        isActive = isActiveNow,
        isThinkingIcon = isCurrentlyThinkingIcon,
        hasThinking = thinkingBlocks.isNotEmpty(),
        errorToolCount = errorToolCount,
    )
    if (!showNoteWithBottomBar) {
        previewCache.topHeader = currentTopHeader
    }
    val renderedTopHeader = if (!showNoteWithBottomBar) {
        currentTopHeader
    } else {
        previewCache.topHeader.takeIf { it.hasContent } ?: currentTopHeader
    }

    val livePreview = if (group.isActive && !isExpanded) {
        if (activeThinking != null) {
            ActivePreviewSnapshot(thinkingText = activeThinking.text)
        } else {
            val previewTools = if (runningTools.isNotEmpty()) {
                runningTools
            } else {
                listOfNotNull(toolBlocks.lastOrNull())
            }
            ActivePreviewSnapshot(tools = previewTools)
        }
    } else {
        null
    }
    if (livePreview != null && livePreview.hasContent) {
        previewCache.snapshot = livePreview
    }
    val renderedPreview = livePreview ?: previewCache.snapshot
    if (showNoteWithBottomBar && liveSummarySpec != null) {
        previewCache.bottomLiveSpec = liveSummarySpec
        if (renderedPreview.tools.isNotEmpty()) {
            previewCache.bottomTools = renderedPreview.tools
        }
    }
    val renderedBottomLiveSpec = if (showNoteWithBottomBar) liveSummarySpec else previewCache.bottomLiveSpec
    val renderedBottomTools = if (showNoteWithBottomBar && renderedPreview.tools.isNotEmpty()) {
        renderedPreview.tools
    } else {
        previewCache.bottomTools
    }

    val onToggleExpandClick: () -> Unit = {
        val nextExpanded = !isExpanded
        setExpanded(nextExpanded)
        if (!nextExpanded && !measure.headerTopInWindowY.isNaN()) {
            onCollapseScrollToHeader?.invoke(measure.headerTopInWindowY)
        }
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .onGloballyPositioned { coords ->
                measure.headerTopInWindowY = coords.positionInWindow().y
                measure.cardHeightPx = coords.size.height.toFloat()
                evaluateSticky()
            },
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        // Top summary / thinking bar: smoothly collapses upward when an active progress note
        // takes over with its own active work bar directly underneath.
        AnimatedVisibility(
            visible = !showNoteWithBottomBar,
            enter = verticalRevealEnter(durationMs = 240),
            exit = verticalRevealExit(durationMs = 240),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                ActivitySummaryHeaderRow(
                    summaryText = renderedTopHeader.summaryText,
                    liveSpec = renderedTopHeader.liveSpec,
                    isActiveNow = renderedTopHeader.isActive,
                    isCurrentlyThinkingIcon = renderedTopHeader.isThinkingIcon,
                    hasThinking = renderedTopHeader.hasThinking,
                    errorToolCount = renderedTopHeader.errorToolCount,
                    isExpanded = isExpanded,
                    chevronRotation = chevronRotation,
                    onHeaderHeightMeasured = { measure.headerHeightPx = it },
                    onClick = onToggleExpandClick,
                )

                AnimatedVisibility(
                    visible = group.isActive && !isExpanded && !showNoteWithBottomBar && livePreview != null && livePreview.hasContent,
                    enter = verticalRevealEnter(durationMs = 240),
                    exit = verticalRevealExit(durationMs = 240),
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        if (!renderedPreview.thinkingText.isNullOrBlank()) {
                            ThinkingPreviewLines(text = renderedPreview.thinkingText)
                        } else {
                            for (tool in renderedPreview.tools) {
                                ToolCallCompactRow(
                                    tool = tool,
                                    onClick = { detailTool = tool },
                                )
                            }
                        }
                    }
                }

                AnimatedVisibility(
                    visible = isExpanded,
                    enter = verticalRevealEnter(),
                    exit = verticalRevealExit(),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 16.dp, top = 4.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        for (item in group.items) {
                            when (item) {
                                is ContentBlock.ThinkingBlock -> {
                                    if (!hasTools && !hasCommentary) {
                                        Surface(
                                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                                            shape = RoundedCornerShape(10.dp),
                                            modifier = Modifier.fillMaxWidth(),
                                        ) {
                                            Text(
                                                text = item.text.trim().ifEmpty { "（无思考内容）" },
                                                style = MaterialTheme.typography.bodyLarge,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                modifier = Modifier.padding(12.dp),
                                            )
                                        }
                                    } else {
                                        ThinkingCompactRow(
                                            block = item,
                                            onClick = { detailThinking = item },
                                        )
                                    }
                                }

                                is ContentBlock.TextBlock -> {
                                    if (item.text.isNotBlank()) {
                                        ProcessNoteRow(
                                            block = item,
                                            onClick = { detailNote = item },
                                        )
                                    }
                                }

                                is ContentBlock.ToolCallBlock -> {
                                    ToolCallCompactRow(
                                        tool = item,
                                        onClick = { detailTool = item },
                                    )
                                }

                                is ContentBlock.QuoteBlock -> Unit
                            }
                        }
                    }
                }
            }
        }

        // Active progress commentary + work bar underneath: takes over the commentary smoothly while
        // the top bar collapses upward, and collapses upward as one unit once new text arrives.
        var bottomWorkBarVisible by remember(group.id) { mutableStateOf(false) }
        LaunchedEffect(showNoteWithBottomBar) {
            bottomWorkBarVisible = showNoteWithBottomBar
        }
        AnimatedVisibility(
            visible = showNoteWithBottomBar,
            enter = fadeIn(tween(durationMillis = 100)),
            exit = verticalRevealExit(durationMs = 240),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (renderedLeadingNote.isNotBlank()) {
                    Text(
                        text = renderedLeadingNote,
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 4.dp),
                    )
                }
                AnimatedVisibility(
                    visible = bottomWorkBarVisible,
                    enter = verticalRevealEnter(),
                    exit = fadeOut(tween(durationMillis = 120)),
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        ActivitySummaryHeaderRow(
                            summaryText = "",
                            liveSpec = renderedBottomLiveSpec,
                            isActiveNow = true,
                            isCurrentlyThinkingIcon = true,
                            hasThinking = thinkingBlocks.isNotEmpty(),
                            errorToolCount = errorToolCount,
                            isExpanded = false,
                            chevronRotation = 0f,
                            onHeaderHeightMeasured = {},
                            onClick = onToggleExpandClick,
                        )
                        for (tool in renderedBottomTools) {
                            ToolCallCompactRow(
                                tool = tool,
                                onClick = { detailTool = tool },
                            )
                        }
                    }
                }
            }
        }
    }

    detailTool?.let { current ->
        val live = toolBlocks.firstOrNull { it.id == current.id } ?: current
        ToolCallDetailBottomSheet(
            tool = live,
            onDismiss = { detailTool = null },
        )
    }

    detailThinking?.let { current ->
        val live = thinkingBlocks.firstOrNull { it.id == current.id } ?: current
        ThinkingDetailBottomSheet(
            block = live,
            onDismiss = { detailThinking = null },
        )
    }

    detailNote?.let { current ->
        val live = group.items.firstOrNull { it is ContentBlock.TextBlock && it.id == current.id } as? ContentBlock.TextBlock
            ?: current
        ProcessNoteDetailBottomSheet(
            text = live.text,
            onDismiss = { detailNote = null },
        )
    }
}

@Composable
private fun ActivitySummaryHeaderRow(
    summaryText: String,
    liveSpec: LiveSummarySpec?,
    isActiveNow: Boolean,
    isCurrentlyThinkingIcon: Boolean,
    hasThinking: Boolean,
    errorToolCount: Int,
    isExpanded: Boolean,
    chevronRotation: Float,
    onHeaderHeightMeasured: (Float) -> Unit,
    onClick: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier
            .fillMaxWidth()
            .onGloballyPositioned { coords ->
                onHeaderHeightMeasured(coords.size.height.toFloat())
            }
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 4.dp),
    ) {
        if (!isActiveNow && errorToolCount > 0) {
            Icon(
                imageVector = Icons.Outlined.ErrorOutline,
                contentDescription = "存在工具调用失败",
                modifier = Modifier.size(18.dp),
                tint = MaterialTheme.colorScheme.error,
            )
        } else if (isCurrentlyThinkingIcon) {
            Box(
                modifier = Modifier.size(18.dp),
                contentAlignment = Alignment.Center,
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(16.dp),
                    strokeWidth = 1.8.dp,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        } else {
            Icon(
                imageVector = if (hasThinking) Icons.Outlined.Psychology else Icons.Outlined.Build,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        ActivitySummaryTitleText(
            staticText = summaryText,
            liveSpec = liveSpec,
            color = if (!isActiveNow && errorToolCount > 0) {
                MaterialTheme.colorScheme.error
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
            modifier = Modifier.weight(1f),
        )
        Icon(
            imageVector = Icons.Outlined.ChevronRight,
            contentDescription = if (isExpanded) "收起" else "展开",
            modifier = Modifier
                .size(18.dp)
                .graphicsLayer { rotationZ = chevronRotation },
            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
        )
    }
}

@Composable
private fun ProcessNoteRow(
    block: ContentBlock.TextBlock,
    onClick: () -> Unit,
) {
    val trimmed = remember(block.text) { block.text.trim() }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            modifier = Modifier
                .width(2.dp)
                .fillMaxHeight()
                .background(
                    color = MaterialTheme.colorScheme.outlineVariant,
                    shape = RoundedCornerShape(1.dp),
                ),
        )
        Text(
            text = trimmed,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 4,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
    }
}

private const val MAX_THINKING_PREVIEW_TAIL_CHARS = 180

/**
 * Extracts at most the last 3 non-blank lines by scanning backwards in O(tail), trimming overly
 * long single-paragraph lines to their trailing window so streaming thinking always shows live text.
 */
private fun extractTailThinkingPreview(text: String): String {
    if (text.isEmpty()) return ""
    val lines = ArrayList<String>(3)
    var end = text.length
    while (end > 0 && lines.size < 3) {
        var nl = end - 1
        while (nl >= 0 && text[nl] != '\n') {
            nl--
        }
        val lineStart = nl + 1
        var trimmedStart = lineStart
        var trimmedEnd = end
        while (trimmedStart < trimmedEnd && text[trimmedStart].isWhitespace()) trimmedStart++
        while (trimmedEnd > trimmedStart && text[trimmedEnd - 1].isWhitespace()) trimmedEnd--
        if (trimmedEnd > trimmedStart) {
            val len = trimmedEnd - trimmedStart
            val line = if (len > MAX_THINKING_PREVIEW_TAIL_CHARS) {
                "…" + text.substring(trimmedEnd - MAX_THINKING_PREVIEW_TAIL_CHARS, trimmedEnd).trimStart()
            } else {
                text.substring(trimmedStart, trimmedEnd)
            }
            lines.add(line)
        }
        end = nl
    }
    if (lines.isEmpty()) return ""
    lines.reverse()
    return lines.joinToString("\n")
}

@Composable
private fun ThinkingPreviewLines(text: String) {
    val tailLines = remember(text) { extractTailThinkingPreview(text) }
    if (tailLines.isNotBlank()) {
        Text(
            text = tailLines,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.85f),
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(start = 24.dp),
        )
    }
}

@Composable
private fun ThinkingCompactRow(
    block: ContentBlock.ThinkingBlock,
    onClick: () -> Unit,
) {
    val preview = remember(block.text) {
        block.text.replace(ACTIVITY_WHITESPACE_RE, " ").trim().ifEmpty { "思考内容" }
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 4.dp),
    ) {
        if (block.isStreaming) {
            CircularProgressIndicator(
                modifier = Modifier.size(16.dp),
                strokeWidth = 1.8.dp,
                color = MaterialTheme.colorScheme.primary,
            )
        } else {
            Icon(
                imageVector = Icons.Outlined.Psychology,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Text(
            text = preview,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        LiveDurationText(
            key = "thinking:${block.id}",
            reportedDurationMs = block.durationMs,
            isRunning = block.isStreaming,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
        )
        Icon(
            imageVector = Icons.Outlined.ChevronRight,
            contentDescription = "查看思考详情",
            modifier = Modifier.size(18.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
        )
    }
}

@Composable
private fun ToolCallCompactRow(
    tool: ContentBlock.ToolCallBlock,
    onClick: () -> Unit,
) {
    val label = remember(tool.name, tool.arguments) { formatToolCompactLabel(tool) }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 4.dp),
    ) {
        when (tool.status) {
            ToolCallStatus.RUNNING -> CircularProgressIndicator(
                modifier = Modifier.size(16.dp),
                strokeWidth = 1.8.dp,
                color = MaterialTheme.colorScheme.primary,
            )

            ToolCallStatus.DONE -> Icon(
                imageVector = Icons.Outlined.CheckCircle,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            ToolCallStatus.ERROR -> Icon(
                imageVector = Icons.Outlined.ErrorOutline,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
                tint = MaterialTheme.colorScheme.error,
            )

            ToolCallStatus.CANCELLED -> Icon(
                imageVector = Icons.Outlined.StopCircle,
                contentDescription = "已停止",
                modifier = Modifier.size(18.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
            )
        }
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            color = if (tool.status == ToolCallStatus.ERROR) {
                MaterialTheme.colorScheme.error
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        LiveDurationText(
            key = "tool:${tool.id}",
            reportedDurationMs = tool.durationMs,
            isRunning = tool.status == ToolCallStatus.RUNNING,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
        )
        Icon(
            imageVector = Icons.Outlined.ChevronRight,
            contentDescription = "查看调用详情",
            modifier = Modifier.size(18.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
        )
    }
}
