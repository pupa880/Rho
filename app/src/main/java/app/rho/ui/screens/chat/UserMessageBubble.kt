package app.rho.ui.screens.chat

import android.os.SystemClock
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.rho.core.model.Attachment
import app.rho.core.model.BranchInfo
import app.rho.core.model.ChatMessage
import app.rho.core.model.ContentBlock
import app.rho.ui.components.AttachmentThumbnailImage
import app.rho.ui.components.QuoteComposer
import app.rho.ui.components.isImageAttachment
import app.rho.ui.components.quoteHighlights
import app.rho.ui.icons.RhoIcons
import app.rho.ui.theme.RhoIconSize
import app.rho.ui.theme.RhoThemeTokens

private val USER_BUBBLE_TEXT_SHAPE = RoundedCornerShape(
    topStart = 20.dp,
    topEnd = 20.dp,
    bottomStart = 20.dp,
    bottomEnd = 6.dp,
)

@Composable
internal fun UserBubbleItem(
    message: ChatMessage,
    branchInfo: BranchInfo? = null,
    branchSwitchEnabled: Boolean = true,
    onSwitchBranch: (String) -> Unit = {},
    onEdit: (() -> Unit)?,
    onImageClick: (images: List<Attachment>, initialIndex: Int) -> Unit = { _, _ -> },
    onRetry: (() -> Unit)? = null,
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
    val hasQuotes = remember(message.blocks) {
        message.blocks.any { it is ContentBlock.QuoteBlock }
    }
    val messageCopyText = message.plainText

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.End,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (imageAttachments.isNotEmpty()) {
            UserBubbleImageGrid(
                imageAttachments = imageAttachments,
                copyText = messageCopyText,
                onImageClick = onImageClick,
                onEdit = onEdit,
                onRetry = onRetry,
            )
        }
        if (fileAttachments.isNotEmpty()) {
            UserBubbleFileChips(
                fileAttachments = fileAttachments,
                copyText = messageCopyText,
                onEdit = onEdit,
                onRetry = onRetry,
            )
        }
        if (hasTextContent) {
            if (!hasQuotes) {
                UserBubblePlainText(
                    plainText = messageCopyText,
                    onEdit = onEdit,
                    onRetry = onRetry,
                )
            } else {
                UserBubbleQuotedText(
                    message = message,
                    onEdit = onEdit,
                    onRetry = onRetry,
                )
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun UserBubbleImageGrid(
    imageAttachments: List<Attachment>,
    copyText: String,
    onImageClick: (images: List<Attachment>, initialIndex: Int) -> Unit,
    onEdit: (() -> Unit)?,
    onRetry: (() -> Unit)?,
) {
    val border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End),
        verticalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier.widthIn(max = 310.dp),
    ) {
        imageAttachments.forEachIndexed { idx, img ->
            UserBubblePressSurface(
                style = UserBubbleSurfaceStyle(
                    shape = RoundedCornerShape(14.dp),
                    border = border,
                    showClickIndication = true,
                ),
                actions = UserBubblePressActions(
                    copyText = copyText,
                    onClick = { onImageClick(imageAttachments, idx) },
                    onEdit = onEdit,
                    onRetry = onRetry,
                ),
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun UserBubbleFileChips(
    fileAttachments: List<Attachment>,
    copyText: String,
    onEdit: (() -> Unit)?,
    onRetry: (() -> Unit)?,
) {
    val bubbleBg = RhoThemeTokens.colors.userBubbleContainer
    val bubbleFg = RhoThemeTokens.colors.onUserBubbleContainer
    val bubbleBorder = RhoThemeTokens.colors.userBubbleBorder?.let { BorderStroke(0.5.dp, it) }
    val surfaceStyle = UserBubbleSurfaceStyle(
        shape = RoundedCornerShape(10.dp),
        color = bubbleBg,
        border = bubbleBorder,
    )
    val pressActions = UserBubblePressActions(
        copyText = copyText,
        onEdit = onEdit,
        onRetry = onRetry,
    )

    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End),
        verticalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier.widthIn(max = 310.dp),
    ) {
        fileAttachments.forEach { att ->
            UserBubblePressSurface(style = surfaceStyle, actions = pressActions) {
                Row(
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(
                        RhoIcons.File,
                        contentDescription = null,
                        tint = bubbleFg,
                        modifier = Modifier.size(RhoIconSize.xs),
                    )
                    Text(
                        text = att.displayName,
                        style = MaterialTheme.typography.labelSmall,
                        color = bubbleFg,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.widthIn(max = 140.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun UserBubblePlainText(
    plainText: String,
    onEdit: (() -> Unit)?,
    onRetry: (() -> Unit)?,
) {
    val bubbleBg = RhoThemeTokens.colors.userBubbleContainer
    val bubbleFg = RhoThemeTokens.colors.onUserBubbleContainer
    val bubbleBorder = RhoThemeTokens.colors.userBubbleBorder?.let { BorderStroke(0.5.dp, it) }

    UserBubblePressSurface(
        style = UserBubbleSurfaceStyle(
            shape = USER_BUBBLE_TEXT_SHAPE,
            color = bubbleBg,
            border = bubbleBorder,
        ),
        actions = UserBubblePressActions(
            copyText = plainText,
            onEdit = onEdit,
            onRetry = onRetry,
        ),
        modifier = Modifier.widthIn(max = 310.dp),
    ) {
        Text(
            text = plainText,
            style = MaterialTheme.typography.bodyLarge,
            color = bubbleFg,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
        )
    }
}

@Composable
private fun UserBubbleQuotedText(
    message: ChatMessage,
    onEdit: (() -> Unit)?,
    onRetry: (() -> Unit)?,
) {
    val bubbleBg = RhoThemeTokens.colors.userBubbleContainer
    val bubbleFg = RhoThemeTokens.colors.onUserBubbleContainer
    val bubbleBorder = RhoThemeTokens.colors.userBubbleBorder?.let { BorderStroke(0.5.dp, it) }
    val density = LocalDensity.current
    val tapSlopPx = remember(density) { with(density) { 4.dp.toPx() } }
    val hPadPx = remember(density) { with(density) { 14.dp.toPx() } }
    val vPadPx = remember(density) { with(density) { 10.dp.toPx() } }
    val quoteTextColor = RhoThemeTokens.colors.onQuoteContainer
    val quoteBgColor = RhoThemeTokens.colors.quoteContainer

    val restored = remember(message.blocks) { QuoteComposer.fromContentBlocks(message.blocks) }
    val quotesById = remember(restored.quotes) { restored.quotes.associateBy { it.id } }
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

    val onBubbleClick = {
        val layout = bubbleLayoutResult
        val hit = if (layout != null) {
            findTappedQuote(
                layoutResult = layout,
                spans = transformed.spans,
                quotesById = quotesById,
                tapOffset = textPressPoint.localOffset,
                slopPx = tapSlopPx,
            )
        } else {
            null
        }
        if (hit != null) {
            val (quote, rect) = hit
            val now = SystemClock.uptimeMillis()
            val justDismissedSame = dismissTracker.lastDismissedQuoteId == quote.id &&
                (now - dismissTracker.lastDismissedUptimeMs) < 350L
            if (justDismissedSame) {
                dismissTracker.lastDismissedQuoteId = null
            } else {
                activeQuotePopup = ActiveQuotePopup(
                    quoteId = quote.id,
                    quoteText = quote.text,
                    anchorRectInText = rect.translate(hPadPx, vPadPx),
                )
            }
        }
    }

    Box(modifier = Modifier.widthIn(max = 310.dp)) {
        UserBubblePressSurface(
            style = UserBubbleSurfaceStyle(
                shape = USER_BUBBLE_TEXT_SHAPE,
                color = bubbleBg,
                border = bubbleBorder,
                showClickIndication = false,
            ),
            actions = UserBubblePressActions(
                copyText = message.plainText,
                onClick = onBubbleClick,
                onEdit = onEdit,
                onRetry = onRetry,
            ),
        ) {
            Text(
                text = transformed.text,
                style = MaterialTheme.typography.bodyLarge,
                color = bubbleFg,
                onTextLayout = { bubbleLayoutResult = it },
                modifier = Modifier
                    .padding(horizontal = 14.dp, vertical = 10.dp)
                    .trackInitialPressPoint(textPressPoint)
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
