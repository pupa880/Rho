package app.rho.ui.screens.chat

import android.os.SystemClock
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
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.InsertDriveFile
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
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
import app.rho.ui.components.AttachmentThumbnailImage
import app.rho.ui.components.ComposerQuote
import app.rho.ui.components.QuoteComposer
import app.rho.ui.components.QuoteVisualSpan
import app.rho.ui.components.copyPlainText
import app.rho.ui.components.isImageAttachment
import app.rho.ui.components.quoteHighlights
import kotlin.math.roundToInt

private class PressPointState {
    var localOffset: Offset = Offset.Zero
}

private data class ActiveQuotePopup(
    val quoteId: String,
    val quoteText: String,
    val anchorRectInText: Rect,
)

private class QuoteDismissTracker {
    var lastDismissedQuoteId: String? = null
    var lastDismissedUptimeMs: Long = 0L
}

private class QuotePopupSnapshotHolder {
    var last: ActiveQuotePopup? = null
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
private fun UserBubblePressSurface(
    shape: Shape,
    color: Color = MaterialTheme.colorScheme.surface,
    border: BorderStroke? = null,
    copyText: String,
    onClick: (() -> Unit)? = null,
    showClickIndication: Boolean = false,
    onEdit: () -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val clipboard = LocalClipboard.current
    val haptics = LocalHapticFeedback.current
    val density = LocalDensity.current
    val edgeMarginPx = remember(density) { with(density) { 10.dp.roundToPx() } }
    val pressPoint = remember { PressPointState() }
    val interactionSource = remember { MutableInteractionSource() }
    var showMenu by remember { mutableStateOf(false) }
    var menuAnchor by remember { mutableStateOf(Offset.Zero) }
    val menuTransitionState = remember { MutableTransitionState(false) }
    menuTransitionState.targetState = showMenu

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
                .then(
                    if (showClickIndication) {
                        Modifier.combinedClickable(
                            onClick = { onClick?.invoke() },
                            onLongClick = {
                                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                menuAnchor = pressPoint.localOffset
                                showMenu = true
                            },
                        )
                    } else {
                        Modifier.combinedClickable(
                            interactionSource = interactionSource,
                            indication = null,
                            onClick = { onClick?.invoke() },
                            onLongClick = {
                                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                menuAnchor = pressPoint.localOffset
                                showMenu = true
                            },
                        )
                    }
                ),
            content = content,
        )
        if (menuTransitionState.currentState || menuTransitionState.targetState) {
            val positionProvider = remember(menuAnchor, edgeMarginPx) {
                PressPointPopupPositionProvider(menuAnchor, edgeMarginPx)
            }
            Popup(
                popupPositionProvider = positionProvider,
                onDismissRequest = { showMenu = false },
                properties = PopupProperties(focusable = true),
            ) {
                AnimatedVisibility(
                    visibleState = menuTransitionState,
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
                            if (copyText.isNotBlank()) {
                                CompactPopupMenuRow(
                                    icon = Icons.Outlined.ContentCopy,
                                    label = "复制",
                                    onClick = {
                                        if (!showMenu) return@CompactPopupMenuRow
                                        clipboard.copyPlainText(copyText)
                                        showMenu = false
                                    },
                                )
                            }
                            CompactPopupMenuRow(
                                icon = Icons.Outlined.Edit,
                                label = "编辑",
                                onClick = {
                                    if (!showMenu) return@CompactPopupMenuRow
                                    showMenu = false
                                    onEdit()
                                },
                            )
                            CompactPopupMenuRow(
                                icon = Icons.Outlined.Refresh,
                                label = "重试",
                                onClick = {
                                    if (!showMenu) return@CompactPopupMenuRow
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
private fun QuotePreviewPopup(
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
                                imageVector = Icons.Outlined.ContentCopy,
                                contentDescription = "复制引用",
                                modifier = Modifier.size(15.dp),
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun UserBubbleItem(
    message: ChatMessage,
    branchInfo: BranchInfo? = null,
    branchSwitchEnabled: Boolean = true,
    onSwitchBranch: (String) -> Unit = {},
    onEdit: () -> Unit,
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
                    showClickIndication = true,
                    onEdit = onEdit,
                    onRetry = onRetry,
                    modifier = Modifier
                        .widthIn(min = 100.dp, max = 220.dp)
                        .heightIn(min = 80.dp, max = 280.dp),
                ) {
                    AttachmentThumbnailImage(
                        attachment = img,
                        maxSizePx = 720,
                        preserveAspectRatio = true,
                        contentScale = ContentScale.Crop,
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
                            showClickIndication = true,
                            onEdit = onEdit,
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
                        onClick = null,
                        onEdit = onEdit,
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
            val hasQuotes = remember(message.blocks) {
                message.blocks.any { it is ContentBlock.QuoteBlock }
            }
            if (!hasQuotes) {
                UserBubblePressSurface(
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)),
                    shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp, bottomStart = 20.dp, bottomEnd = 6.dp),
                    copyText = messageCopyText,
                    onClick = null,
                    onEdit = onEdit,
                    onRetry = onRetry,
                    modifier = Modifier.widthIn(max = 310.dp),
                ) {
                    Text(
                        text = message.plainText,
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    )
                }
            } else {
                val density = LocalDensity.current
                val tapSlopPx = remember(density) { with(density) { 4.dp.toPx() } }
                val quoteTextColor = MaterialTheme.colorScheme.onSecondaryContainer
                val quoteBgColor = MaterialTheme.colorScheme.secondaryContainer
                val restored = remember(message.blocks) {
                    QuoteComposer.fromContentBlocks(message.blocks)
                }
                val quotesById = remember(restored.quotes) {
                    restored.quotes.associateBy { it.id }
                }
                val transformed = remember(restored, quoteTextColor) {
                    QuoteComposer.buildTransformed(
                        original = AnnotatedString(restored.value.text),
                        quotes = restored.quotes,
                        quoteTextColor = quoteTextColor,
                        quoteBackgroundColor = Color.Transparent,
                    )
                }
                val textPressPoint = remember { PressPointState() }
                val dismissTracker = remember(message.id) { QuoteDismissTracker() }
                var bubbleLayoutResult by remember { mutableStateOf<TextLayoutResult?>(null) }
                var activeQuotePopup by remember(message.id) { mutableStateOf<ActiveQuotePopup?>(null) }
                val quotePopupSnapshot = remember(message.id) { QuotePopupSnapshotHolder() }
                val quotePopupState = remember(message.id) { MutableTransitionState(false) }
                if (activeQuotePopup != null) {
                    quotePopupSnapshot.last = activeQuotePopup
                }
                quotePopupState.targetState = activeQuotePopup != null

                Box(modifier = Modifier.widthIn(max = 310.dp)) {
                    UserBubblePressSurface(
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)),
                        shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp, bottomStart = 20.dp, bottomEnd = 6.dp),
                        copyText = messageCopyText,
                        showClickIndication = false,
                        onClick = {
                            val layout = bubbleLayoutResult ?: return@UserBubblePressSurface
                            val hit = findTappedQuote(
                                layoutResult = layout,
                                spans = transformed.spans,
                                quotesById = quotesById,
                                tapOffset = textPressPoint.localOffset,
                                slopPx = tapSlopPx,
                            )
                            if (hit != null) {
                                val (quote, rect) = hit
                                val now = SystemClock.uptimeMillis()
                                val justDismissedSame = dismissTracker.lastDismissedQuoteId == quote.id &&
                                    (now - dismissTracker.lastDismissedUptimeMs) < 350L
                                if (justDismissedSame) {
                                    dismissTracker.lastDismissedQuoteId = null
                                    return@UserBubblePressSurface
                                }
                                val hPadPx = with(density) { 14.dp.toPx() }
                                val vPadPx = with(density) { 10.dp.toPx() }
                                activeQuotePopup = ActiveQuotePopup(
                                    quoteId = quote.id,
                                    quoteText = quote.text,
                                    anchorRectInText = rect.translate(hPadPx, vPadPx),
                                )
                            }
                        },
                        onEdit = onEdit,
                        onRetry = onRetry,
                    ) {
                        Text(
                            text = transformed.text,
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                            onTextLayout = { bubbleLayoutResult = it },
                            modifier = Modifier
                                .padding(horizontal = 14.dp, vertical = 10.dp)
                                .pointerInput(Unit) {
                                    awaitPointerEventScope {
                                        while (true) {
                                            val event = awaitPointerEvent(PointerEventPass.Initial)
                                            val change = event.changes.firstOrNull() ?: continue
                                            if (change.pressed && !change.previousPressed) {
                                                textPressPoint.localOffset = change.position
                                            }
                                        }
                                    }
                                }
                                .quoteHighlights(
                                    layoutResultProvider = { bubbleLayoutResult },
                                    spans = transformed.spans,
                                    backgroundColor = quoteBgColor,
                                ),
                        )
                    }
                    val shownQuotePopup = activeQuotePopup ?: quotePopupSnapshot.last
                    if (shownQuotePopup != null && (quotePopupState.currentState || quotePopupState.targetState)) {
                        QuotePreviewPopup(
                            popup = shownQuotePopup,
                            visibleState = quotePopupState,
                            onDismiss = {
                                dismissTracker.lastDismissedQuoteId = shownQuotePopup.quoteId
                                dismissTracker.lastDismissedUptimeMs = SystemClock.uptimeMillis()
                                activeQuotePopup = null
                            },
                        )
                    }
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
