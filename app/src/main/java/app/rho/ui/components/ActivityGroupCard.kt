package app.rho.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import app.rho.core.model.ContentBlock
import app.rho.core.model.ToolCallStatus
import app.rho.ui.components.activity.ActivityFoldExitSection
import app.rho.ui.components.activity.ActivityFoldSnapshot
import app.rho.ui.components.activity.ActivityFoldTracker
import app.rho.ui.components.activity.LiveDurationClock
import app.rho.ui.components.activity.ProcessNoteDetailBottomSheet
import app.rho.ui.components.activity.ThinkingDetailBottomSheet
import app.rho.ui.components.activity.ToolCallDetailBottomSheet
import app.rho.ui.components.activity.activityBlockId
import app.rho.ui.components.activity.buildSummaryText
import app.rho.ui.components.activity.extractNewlyFoldedBlocks
import app.rho.ui.motion.RhoMotion

private class StickyMeasureState {
    var headerTopInWindowY: Float = Float.NaN
    var cardHeightPx: Float = 0f
    var headerHeightPx: Float = 0f
    var wasPinned: Boolean = false
    var lastPinnedSummary: String = ""
    var lastPinnedLiveSpec: LiveSummarySpec? = null
    var lastPinnedThinking: Boolean = false
    var lastPinnedHasThinking: Boolean = true
    var lastPinnedHasError: Boolean = false
}

private enum class ActivePreviewMode {
    THINKING,
    TOOLS,
}

private data class ActivePreviewSnapshot(
    val mode: ActivePreviewMode = ActivePreviewMode.THINKING,
    val thinkingText: String? = null,
    val tools: List<ContentBlock.ToolCallBlock> = emptyList(),
) {
    val hasContent: Boolean
        get() = !thinkingText.isNullOrBlank() || tools.isNotEmpty()
}

private class ActivePreviewCache {
    var snapshot: ActivePreviewSnapshot = ActivePreviewSnapshot()
    var lastThinkingText: String = ""
    var lastTools: List<ContentBlock.ToolCallBlock> = emptyList()
}

@Immutable
data class ActivityGroupStickyConfig(
    val thresholdInWindowY: Float = Float.NaN,
    val thresholdProvider: () -> Float = { thresholdInWindowY },
    val onStickyHeaderChange: ((groupId: String, state: StickyThinkingHeader?) -> Unit)? = null,
    val onCollapseScrollToHeader: ((headerTopInWindowY: Float) -> Unit)? = null,
)

@Composable
fun ActivityGroupCard(
    group: MessageSegment.ActivityGroup,
    modifier: Modifier = Modifier,
    expanded: Boolean? = null,
    onExpandedChange: ((Boolean) -> Unit)? = null,
    isInterrupted: Boolean = false,
    animateFoldTransitions: Boolean = false,
    stickyConfig: ActivityGroupStickyConfig = ActivityGroupStickyConfig(),
) {
    val stickyThresholdProvider = stickyConfig.thresholdProvider
    val onStickyHeaderChange = stickyConfig.onStickyHeaderChange
    val onCollapseScrollToHeader = stickyConfig.onCollapseScrollToHeader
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
    val foldTracker = remember(group.id) { ActivityFoldTracker() }
    var dismissedFoldId by remember(group.id) { mutableIntStateOf(0) }
    val density = LocalDensity.current
    val bodyLargeLineHeight = MaterialTheme.typography.bodyLarge.lineHeight
    val livePreviewSlotHeight = remember(density, bodyLargeLineHeight) {
        computeLivePreviewSlotHeightDp(with(density) { bodyLargeLineHeight.toDp() })
    }
    val chevronRotation = animateFloatAsState(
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
            LiveDurationClock.clear(groupTimerKey)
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

    val hasThinking = thinkingBlocks.isNotEmpty()
    val hasHeaderError = !isActiveNow && errorToolCount > 0
    val currentOnStickyChange by rememberUpdatedState(onStickyHeaderChange)
    val currentOnCollapseScroll by rememberUpdatedState(onCollapseScrollToHeader)
    val currentStickyThresholdProvider by rememberUpdatedState(stickyThresholdProvider)

    val evaluateSticky = {
        val cb = currentOnStickyChange
        val thresholdY = currentStickyThresholdProvider()
        if (cb != null && isExpanded && !thresholdY.isNaN() && !measure.headerTopInWindowY.isNaN() && measure.headerHeightPx > 0f) {
            val shouldPin = measure.headerTopInWindowY < thresholdY &&
                (measure.headerTopInWindowY + measure.cardHeightPx) > (thresholdY + measure.headerHeightPx)
            if (shouldPin) {
                if (!measure.wasPinned ||
                    measure.lastPinnedSummary != staticSummaryText ||
                    measure.lastPinnedLiveSpec != liveSummarySpec ||
                    measure.lastPinnedThinking != isCurrentlyThinkingIcon ||
                    measure.lastPinnedHasThinking != hasThinking ||
                    measure.lastPinnedHasError != hasHeaderError
                ) {
                    measure.wasPinned = true
                    measure.lastPinnedSummary = staticSummaryText
                    measure.lastPinnedLiveSpec = liveSummarySpec
                    measure.lastPinnedThinking = isCurrentlyThinkingIcon
                    measure.lastPinnedHasThinking = hasThinking
                    measure.lastPinnedHasError = hasHeaderError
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
                            hasThinking = hasThinking,
                            hasError = hasHeaderError,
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

    LaunchedEffect(isExpanded, staticSummaryText, liveSummarySpec, isCurrentlyThinkingIcon, hasThinking, hasHeaderError, stickyConfig.thresholdInWindowY) {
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

    val livePreview = if (group.isActive && !isExpanded) {
        when {
            activeThinking != null && activeThinking.text.isNotBlank() ->
                ActivePreviewSnapshot(mode = ActivePreviewMode.THINKING, thinkingText = activeThinking.text)
            // Keep the previous preview across blank leading reasoning tokens (e.g. "\n")
            // emitted right after tools so the live preview slot never flickers closed/open.
            activeThinking != null && previewCache.snapshot.hasContent ->
                previewCache.snapshot
            runningTools.isNotEmpty() ->
                ActivePreviewSnapshot(mode = ActivePreviewMode.TOOLS, tools = runningTools)
            toolBlocks.isNotEmpty() ->
                ActivePreviewSnapshot(mode = ActivePreviewMode.TOOLS, tools = listOf(toolBlocks.last()))
            else -> null
        }
    } else {
        null
    }
    if (livePreview != null && livePreview.hasContent) {
        previewCache.snapshot = livePreview
        if (!livePreview.thinkingText.isNullOrBlank()) {
            previewCache.lastThinkingText = livePreview.thinkingText
        }
        if (livePreview.tools.isNotEmpty()) {
            previewCache.lastTools = livePreview.tools
        }
    }
    val renderedPreview = livePreview ?: previewCache.snapshot
    val showLivePreview = group.isActive && !isExpanded && livePreview != null && livePreview.hasContent
    val previewTransition = remember(group.id) { MutableTransitionState(showLivePreview) }
    previewTransition.targetState = showLivePreview

    val foldSnapshot = remember(group.items, group.isActive, isExpanded, animateFoldTransitions) {
        val prevIds = foldTracker.lastIds
        val wasStreaming = foldTracker.wasStreaming
        val nextIds = group.items.mapTo(HashSet(group.items.size)) { it.activityBlockId() }
        val folded = if ((animateFoldTransitions || wasStreaming) && !isExpanded) {
            extractNewlyFoldedBlocks(
                prevBlockIds = prevIds,
                currentItems = group.items,
                isActive = group.isActive,
            )
        } else {
            emptyList()
        }
        foldTracker.lastIds = nextIds
        foldTracker.lastIsActive = group.isActive
        foldTracker.wasStreaming = animateFoldTransitions
        val next = when {
            isExpanded -> null
            folded.isNotEmpty() -> {
                foldTracker.version++
                ActivityFoldSnapshot(id = foldTracker.version, blocks = folded)
            }
            else -> foldTracker.activeSnapshot
        }
        foldTracker.activeSnapshot = next
        next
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
    ) {
        ActivitySummaryHeaderRow(
            state = ActivitySummaryHeaderState(
                summaryText = staticSummaryText,
                liveSpec = liveSummarySpec,
                isActiveNow = isActiveNow,
                isCurrentlyThinkingIcon = isCurrentlyThinkingIcon,
                hasThinking = thinkingBlocks.isNotEmpty(),
                errorToolCount = errorToolCount,
                isExpanded = isExpanded,
                chevronRotation = chevronRotation,
            ),
            onHeaderHeightMeasured = { measure.headerHeightPx = it },
            onClick = onToggleExpandClick,
        )

        AnimatedVisibility(
            visibleState = previewTransition,
            enter = RhoMotion.verticalEnter(durationMs = 240),
            exit = RhoMotion.verticalExit(durationMs = 240),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp)
                    .height(livePreviewSlotHeight),
                contentAlignment = Alignment.TopStart,
            ) {
                AnimatedContent(
                    targetState = renderedPreview.mode,
                    transitionSpec = { RhoMotion.fixedSlotCrossfadeTransform() },
                    label = "activity_live_preview_mode",
                ) { previewMode ->
                    when (previewMode) {
                        ActivePreviewMode.THINKING -> {
                            val text = renderedPreview.thinkingText?.takeIf { it.isNotBlank() }
                                ?: previewCache.lastThinkingText
                            ThinkingPreviewLines(text = text)
                        }

                        ActivePreviewMode.TOOLS -> {
                            val shownTools = renderedPreview.tools.ifEmpty { previewCache.lastTools }
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                if (shownTools.size <= 2) {
                                    for (tool in shownTools) {
                                        ToolCallCompactRow(
                                            tool = tool,
                                            onClick = { detailTool = tool },
                                        )
                                    }
                                } else {
                                    val firstTool = shownTools.first()
                                    ToolCallCompactRow(
                                        tool = firstTool,
                                        onClick = { detailTool = firstTool },
                                    )
                                    ConcurrentToolsOverflowRow(
                                        extraCount = shownTools.size - 1,
                                        onClick = { setExpanded(true) },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        if (foldSnapshot != null && foldSnapshot.id != dismissedFoldId && !isExpanded) {
            ActivityFoldExitSection(
                snapshot = foldSnapshot,
                onFinished = { finishedId ->
                    dismissedFoldId = finishedId
                    if (foldTracker.activeSnapshot?.id == finishedId) {
                        foldTracker.activeSnapshot = null
                    }
                },
            )
        }

        AnimatedVisibility(
            visible = isExpanded,
            enter = RhoMotion.verticalEnter(),
            exit = RhoMotion.verticalExit(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, top = 8.dp),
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
