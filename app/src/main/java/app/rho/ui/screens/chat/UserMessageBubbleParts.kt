package app.rho.ui.screens.chat

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import app.rho.ui.components.ComposerQuote
import app.rho.ui.components.QuoteVisualSpan
import app.rho.ui.components.copyPlainText
import app.rho.ui.icons.RhoIcons
import app.rho.ui.theme.RhoIconSize
import kotlin.math.roundToInt

internal class PressPointState {
    var localOffset: Offset = Offset.Zero
}

internal data class ActiveQuotePopup(
    val quoteId: String,
    val quoteText: String,
    val anchorRectInText: Rect,
)

internal class QuoteDismissTracker {
    var lastDismissedQuoteId: String? = null
    var lastDismissedUptimeMs: Long = 0L
}

internal class QuotePopupSnapshotHolder {
    var last: ActiveQuotePopup? = null
}

@Immutable
internal data class UserBubbleSurfaceStyle(
    val shape: Shape,
    val color: Color = Color.Unspecified,
    val border: BorderStroke? = null,
    val showClickIndication: Boolean = false,
)

@Immutable
internal data class UserBubblePressActions(
    val copyText: String,
    val onClick: (() -> Unit)? = null,
    val onEdit: (() -> Unit)? = null,
    val onRetry: (() -> Unit)? = null,
) {
    val hasMenuActions: Boolean
        get() = copyText.isNotBlank() || onEdit != null || onRetry != null
}

internal fun Modifier.trackInitialPressPoint(pressPoint: PressPointState): Modifier =
    pointerInput(pressPoint) {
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

private class QuotePreviewPopupPositionProvider(
    private val anchorRect: Rect,
    private val edgeMarginPx: Int,
    private val gapPx: Int,
) : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize,
    ): IntOffset {
        val centerX = anchorBounds.left + ((anchorRect.left + anchorRect.right) / 2f).roundToInt()
        val desiredX = centerX - popupContentSize.width / 2
        val maxX = (windowSize.width - popupContentSize.width - edgeMarginPx).coerceAtLeast(edgeMarginPx)
        val x = desiredX.coerceIn(edgeMarginPx, maxX)

        val aboveY = anchorBounds.top + anchorRect.top.roundToInt() - popupContentSize.height - gapPx
        val belowY = anchorBounds.top + anchorRect.bottom.roundToInt() + gapPx
        val maxY = (windowSize.height - popupContentSize.height - edgeMarginPx).coerceAtLeast(edgeMarginPx)
        val y = when {
            aboveY >= edgeMarginPx -> aboveY
            belowY <= maxY -> belowY
            else -> aboveY.coerceIn(edgeMarginPx, maxY)
        }
        return IntOffset(x, y)
    }
}

internal fun findTappedQuote(
    layoutResult: TextLayoutResult,
    spans: List<QuoteVisualSpan>,
    quotesById: Map<String, ComposerQuote>,
    tapOffset: Offset,
    slopPx: Float,
): Pair<ComposerQuote, Rect>? {
    val textLen = layoutResult.layoutInput.text.length
    if (textLen == 0) return null
    for (span in spans) {
        val start = span.transformedStart.coerceIn(0, textLen - 1)
        val endExclusive = span.transformedEnd.coerceIn(start + 1, textLen)
        val startLine = layoutResult.getLineForOffset(start)
        val endLine = layoutResult.getLineForOffset(endExclusive - 1)
        var unionRect: Rect? = null
        var hit = false
        for (line in startLine..endLine) {
            val lineStart = maxOf(start, layoutResult.getLineStart(line))
            val lineEnd = minOf(endExclusive, layoutResult.getLineEnd(line, visibleEnd = true))
            if (lineStart >= lineEnd) continue
            val firstBox = layoutResult.getBoundingBox(lineStart)
            val lastBox = layoutResult.getBoundingBox(lineEnd - 1)
            val lineRect = Rect(
                left = minOf(firstBox.left, lastBox.left),
                top = layoutResult.getLineTop(line),
                right = maxOf(firstBox.right, lastBox.right),
                bottom = layoutResult.getLineBottom(line),
            )
            unionRect = if (unionRect == null) {
                lineRect
            } else {
                Rect(
                    left = minOf(unionRect.left, lineRect.left),
                    top = minOf(unionRect.top, lineRect.top),
                    right = maxOf(unionRect.right, lineRect.right),
                    bottom = maxOf(unionRect.bottom, lineRect.bottom),
                )
            }
            if (lineRect.inflate(slopPx).contains(tapOffset)) {
                hit = true
            }
        }
        if (hit && unionRect != null) {
            val quote = quotesById[span.quoteId] ?: continue
            return quote to unionRect
        }
    }
    return null
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun UserBubblePressSurface(
    style: UserBubbleSurfaceStyle,
    actions: UserBubblePressActions,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    val density = LocalDensity.current
    val edgeMarginPx = remember(density) { with(density) { 10.dp.roundToPx() } }
    val pressPoint = remember { PressPointState() }
    val interactionSource = remember { MutableInteractionSource() }
    var showMenu by remember { mutableStateOf(false) }
    var menuAnchor by remember { mutableStateOf(Offset.Zero) }
    val menuTransitionState = remember { MutableTransitionState(false) }
    menuTransitionState.targetState = showMenu && actions.hasMenuActions

    val resolvedColor = if (style.color == Color.Unspecified) {
        MaterialTheme.colorScheme.surface
    } else {
        style.color
    }
    val onLongClick: (() -> Unit)? = if (actions.hasMenuActions) {
        {
            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
            menuAnchor = pressPoint.localOffset
            showMenu = true
        }
    } else {
        null
    }
    val clickModifier = if (style.showClickIndication) {
        Modifier.combinedClickable(
            onClick = { actions.onClick?.invoke() },
            onLongClick = onLongClick,
        )
    } else {
        Modifier.combinedClickable(
            interactionSource = interactionSource,
            indication = null,
            onClick = { actions.onClick?.invoke() },
            onLongClick = onLongClick,
        )
    }

    Box(modifier = modifier) {
        Surface(
            color = resolvedColor,
            border = style.border,
            shape = style.shape,
            modifier = Modifier
                .clip(style.shape)
                .trackInitialPressPoint(pressPoint)
                .then(clickModifier),
            content = content,
        )
        if (menuTransitionState.currentState || menuTransitionState.targetState) {
            UserBubbleContextMenuPopup(
                visibleState = menuTransitionState,
                menuAnchor = menuAnchor,
                edgeMarginPx = edgeMarginPx,
                actions = actions,
                onDismiss = { showMenu = false },
            )
        }
    }
}

@Composable
private fun UserBubbleContextMenuPopup(
    visibleState: MutableTransitionState<Boolean>,
    menuAnchor: Offset,
    edgeMarginPx: Int,
    actions: UserBubblePressActions,
    onDismiss: () -> Unit,
) {
    val clipboard = LocalClipboard.current
    val positionProvider = remember(menuAnchor, edgeMarginPx) {
        PressPointPopupPositionProvider(menuAnchor, edgeMarginPx)
    }
    Popup(
        popupPositionProvider = positionProvider,
        onDismissRequest = onDismiss,
        properties = PopupProperties(focusable = true),
    ) {
        AnimatedVisibility(
            visibleState = visibleState,
            enter = fadeIn(
                animationSpec = tween(durationMillis = 150, easing = FastOutSlowInEasing),
            ) + scaleIn(
                initialScale = 0.9f,
                transformOrigin = TransformOrigin(0.5f, 0f),
                animationSpec = tween(durationMillis = 170, easing = FastOutSlowInEasing),
            ),
            exit = fadeOut(
                animationSpec = tween(durationMillis = 110, easing = FastOutSlowInEasing),
            ) + scaleOut(
                targetScale = 0.92f,
                transformOrigin = TransformOrigin(0.5f, 0f),
                animationSpec = tween(durationMillis = 110, easing = FastOutSlowInEasing),
            ),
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
                    if (actions.copyText.isNotBlank()) {
                        CompactPopupMenuRow(
                            icon = RhoIcons.Copy,
                            label = "复制",
                            onClick = {
                                if (!visibleState.targetState) return@CompactPopupMenuRow
                                clipboard.copyPlainText(actions.copyText)
                                onDismiss()
                            },
                        )
                    }
                    if (actions.onEdit != null) {
                        CompactPopupMenuRow(
                            icon = RhoIcons.Edit,
                            label = "编辑",
                            onClick = {
                                if (!visibleState.targetState) return@CompactPopupMenuRow
                                onDismiss()
                                actions.onEdit.invoke()
                            },
                        )
                    }
                    if (actions.onRetry != null) {
                        CompactPopupMenuRow(
                            icon = RhoIcons.Refresh,
                            label = "重试",
                            onClick = {
                                if (!visibleState.targetState) return@CompactPopupMenuRow
                                onDismiss()
                                actions.onRetry.invoke()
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
    icon: ImageVector,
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

@Composable
internal fun QuotePreviewPopup(
    popup: ActiveQuotePopup,
    visibleState: MutableTransitionState<Boolean>,
    onDismiss: () -> Unit,
) {
    val clipboard = LocalClipboard.current
    val density = LocalDensity.current
    val edgeMarginPx = remember(density) { with(density) { 12.dp.roundToPx() } }
    val gapPx = remember(density) { with(density) { 8.dp.roundToPx() } }
    val positionProvider = remember(popup.anchorRectInText, edgeMarginPx, gapPx) {
        QuotePreviewPopupPositionProvider(
            anchorRect = popup.anchorRectInText,
            edgeMarginPx = edgeMarginPx,
            gapPx = gapPx,
        )
    }

    BackHandler(enabled = visibleState.targetState, onBack = onDismiss)

    Popup(
        popupPositionProvider = positionProvider,
        onDismissRequest = onDismiss,
        properties = PopupProperties(
            focusable = false,
            dismissOnBackPress = true,
            dismissOnClickOutside = true,
        ),
    ) {
        AnimatedVisibility(
            visibleState = visibleState,
            enter = fadeIn(
                animationSpec = tween(durationMillis = 150, easing = FastOutSlowInEasing),
            ) + scaleIn(
                initialScale = 0.92f,
                transformOrigin = TransformOrigin(0.5f, 1f),
                animationSpec = tween(durationMillis = 170, easing = FastOutSlowInEasing),
            ),
            exit = fadeOut(
                animationSpec = tween(durationMillis = 110, easing = FastOutSlowInEasing),
            ) + scaleOut(
                targetScale = 0.94f,
                transformOrigin = TransformOrigin(0.5f, 1f),
                animationSpec = tween(durationMillis = 110, easing = FastOutSlowInEasing),
            ),
        ) {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                tonalElevation = 2.dp,
                shadowElevation = 8.dp,
                border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)),
                modifier = Modifier.widthIn(min = 152.dp, max = 310.dp),
            ) {
                Column(
                    modifier = Modifier
                        .width(IntrinsicSize.Max)
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        Text(
                            text = "引用内容",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                        )
                        IconButton(
                            onClick = {
                                clipboard.copyPlainText(popup.quoteText)
                                onDismiss()
                            },
                            modifier = Modifier.size(28.dp),
                        ) {
                            Icon(
                                imageVector = RhoIcons.Copy,
                                contentDescription = "复制引用",
                                modifier = Modifier.size(RhoIconSize.sm),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    HorizontalDivider(
                        thickness = 0.5.dp,
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
                        modifier = Modifier.padding(vertical = 4.dp),
                    )
                    Box(
                        modifier = Modifier
                            .heightIn(max = 240.dp)
                            .verticalScroll(rememberScrollState()),
                    ) {
                        SelectionContainer {
                            Text(
                                text = popup.quoteText,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.padding(vertical = 4.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}
