package app.rho.ui.screens.chat

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.rho.core.model.Attachment
import app.rho.ui.components.LoadingFeedback
import app.rho.ui.components.QUOTE_PLACEHOLDER_CHAR
import app.rho.ui.components.QuoteComposer
import app.rho.ui.components.QuoteOutputTransformation
import app.rho.ui.components.quoteHighlights
import app.rho.ui.motion.RhoReveal
import app.rho.ui.theme.RhoElevation
import app.rho.ui.theme.RhoRadius
import app.rho.ui.theme.RhoThemeTokens
import kotlinx.coroutines.flow.first

private class InputExitSnapshotHolder {
    var queuedMessages: List<QueuedChatMessage> = emptyList()
    var attachments: List<Attachment> = emptyList()
}

@Composable
internal fun ChatInputOverlay(
    composerState: ChatComposerState,
    capabilities: ChatInputCapabilities,
    actions: ChatInputActions,
    inputFocusRequester: FocusRequester,
    inputInteractionSource: MutableInteractionSource,
    modifier: Modifier = Modifier,
) {
    val selectedPair = capabilities.selectedPair
    val isStreaming = capabilities.isStreaming
    val queuedMessages = capabilities.queuedMessages

    val inputState = composerState.inputState
    val hasInputText by remember(inputState) { derivedStateOf { inputState.text.isNotBlank() } }
    val composerQuotes = composerState.composerQuotes
    val editingMessage = composerState.editingMessage
    val selectedAttachments = composerState.selectedAttachments
    val showAttachmentPanel = composerState.showAttachmentPanel

    val quoteInputTransformation = remember(composerState) {
        buildQuoteInputTransformation(composerState)
    }
    val onToggleAttachmentPanel = {
        val next = !composerState.showAttachmentPanel
        if (next) actions.onHideKeyboardAndClearFocus()
        composerState.showAttachmentPanel = next
    }
    val onSendDraft = {
        dispatchComposerDraft(
            composerState = composerState,
            isStreaming = isStreaming,
            actions = actions,
        )
    }

    val inputLayoutHolder = remember { arrayOfNulls<() -> TextLayoutResult?>(1) }
    var inputFocused by remember { mutableStateOf(false) }
    // Keep imePadding active while our own composer keyboard is animating down after clearFocus(),
    // releasing it once IME reaches 0 so a WebView widget's own keyboard still opens in front.
    var keepImePaddingUntilClosed by remember { mutableStateOf(false) }
    val imeInsets = WindowInsets.ime
    val density = LocalDensity.current
    LaunchedEffect(inputFocused, keepImePaddingUntilClosed, imeInsets, density) {
        if (!inputFocused && keepImePaddingUntilClosed) {
            snapshotFlow { imeInsets.getBottom(density) }.first { it == 0 }
            keepImePaddingUntilClosed = false
        }
    }

    val exitSnapshots = remember { InputExitSnapshotHolder() }
    val editingPreview = editingMessage?.let {
        QuoteComposer.formatPreviewLine(it.plainText.ifBlank { "（附件消息）" }, maxChars = 48)
    }
    if (queuedMessages.isNotEmpty()) exitSnapshots.queuedMessages = queuedMessages
    if (selectedAttachments.isNotEmpty()) exitSnapshots.attachments = selectedAttachments
    val renderedQueuedMessages = queuedMessages.ifEmpty { exitSnapshots.queuedMessages }
    val renderedAttachments = selectedAttachments.ifEmpty { exitSnapshots.attachments }

    val shouldReserveIme = capabilities.applyImePadding && (inputFocused || keepImePaddingUntilClosed)
    val bottomWindowInsets = if (shouldReserveIme) {
        WindowInsets.ime.union(WindowInsets.navigationBars)
    } else {
        WindowInsets.navigationBars
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .onSizeChanged { actions.onOverlayHeightChanged(it.height) }
            .background(Color.Transparent),
    ) {
        RhoReveal(
            visible = queuedMessages.isNotEmpty(),
            expandFrom = Alignment.Bottom,
            exitDurationMs = 200,
        ) {
            QueuedMessagesPanel(
                items = renderedQueuedMessages,
                onSendNow = {
                    actions.onHideKeyboardAndClearFocus()
                    actions.onSendQueuedMessagesNow()
                },
                onRemoveToComposer = actions.onRemoveQueuedMessage,
                modifier = Modifier.padding(start = 12.dp, end = 12.dp, top = 4.dp),
            )
        }

        Surface(
            shape = RoundedCornerShape(RhoRadius.xl),
            color = RhoThemeTokens.colors.composerContainer,
            border = BorderStroke(0.5.dp, RhoThemeTokens.colors.composerBorder),
            shadowElevation = RhoElevation.composerBar,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
        ) {
            Column(modifier = Modifier.padding(start = 12.dp, end = 12.dp, top = 14.dp, bottom = 8.dp)) {
                ChatComposerEditingBanner(
                    editingPreview = editingPreview,
                    onCancelEdit = composerState::cancelEdit,
                )

                RhoReveal(
                    visible = composerState.importingAttachments,
                    expandFrom = Alignment.Bottom,
                    enterDurationMs = 180,
                    exitDurationMs = 160,
                ) {
                    LoadingFeedback("正在导入附件…", Modifier.padding(start = 6.dp, bottom = 8.dp))
                }

                ChatComposerAttachmentsStrip(
                    visible = selectedAttachments.isNotEmpty(),
                    attachments = renderedAttachments,
                    onRemoveAttachment = composerState::removeAttachmentById,
                )

                ChatInputTextFieldBox(
                    composerState = composerState,
                    quoteInputTransformation = quoteInputTransformation,
                    inputLayoutHolder = inputLayoutHolder,
                    inputFocusRequester = inputFocusRequester,
                    inputInteractionSource = inputInteractionSource,
                    placeholder = if (selectedPair == null) "先配置提供商和模型…" else "输入消息…",
                    onFocusChanged = { focused ->
                        inputFocused = focused
                        if (focused) {
                            keepImePaddingUntilClosed = true
                            actions.onInputFocused()
                        }
                    },
                )

                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        ChatComposerAttachmentButton(
                            showAttachmentPanel = showAttachmentPanel,
                            onToggle = onToggleAttachmentPanel,
                        )
                        if (!capabilities.isRhoAgent && capabilities.supportsReasoning) {
                            ChatComposerEffortChip(
                                activeCaps = selectedPair?.second?.capabilities,
                                currentEffort = capabilities.currentEffort,
                                onSelectEffort = actions.onSelectReasoningEffort,
                            )
                        }
                        if (!capabilities.isRhoAgent) {
                            ChatComposerToolsChip(
                                supportsTools = capabilities.supportsTools,
                                activeToolCount = capabilities.activeToolCount,
                                onOpenToolsSheet = actions.onOpenToolsSheet,
                            )
                        }
                    }

                    ChatComposerSendActions(
                        canSend = hasInputText || composerQuotes.isNotEmpty() || selectedAttachments.isNotEmpty(),
                        isStreaming = isStreaming,
                        isEditing = editingMessage != null,
                        importingAttachments = composerState.importingAttachments,
                        onStopStreaming = actions.onStopStreaming,
                        onSendDraft = onSendDraft,
                    )
                }
            }
        }

        ChatComposerBottomSlot(
            showAttachmentPanel = showAttachmentPanel,
            bottomWindowInsets = bottomWindowInsets,
            supportsVision = capabilities.supportsVision,
            selectedAttachments = selectedAttachments,
            isRecentPhotoSelected = composerState::isRecentPhotoSelected,
            actions = actions,
        )
    }
}

private fun buildQuoteInputTransformation(composerState: ChatComposerState): InputTransformation =
    InputTransformation {
        val oldText = originalText.toString()
        val newText = asCharSequence().toString()
        if (oldText == newText) return@InputTransformation
        val reconciled = QuoteComposer.applyChange(
            oldValue = TextFieldValue(oldText),
            newValue = TextFieldValue(newText, selection),
            oldQuotes = composerState.composerQuotes,
        )
        if (reconciled.quotes != composerState.composerQuotes) {
            composerState.composerQuotes = reconciled.quotes
        }
        if (reconciled.value.text != newText) {
            replace(0, length, reconciled.value.text)
            val safeStart = reconciled.value.selection.start.coerceIn(0, length)
            val safeEnd = reconciled.value.selection.end.coerceIn(0, length)
            selection = TextRange(safeStart, safeEnd)
        }
    }

private fun dispatchComposerDraft(
    composerState: ChatComposerState,
    isStreaming: Boolean,
    actions: ChatInputActions,
) {
    if (composerState.importingAttachments) return
    val blocks = QuoteComposer.toContentBlocks(
        composerState.inputState.text.toString(),
        composerState.composerQuotes,
    )
    val atts = composerState.selectedAttachments.toList()
    val editTarget = composerState.editingMessage
    val enqueueWhileStreaming = isStreaming && editTarget == null
    composerState.resetDraft()
    if (!enqueueWhileStreaming) {
        actions.onHideKeyboardAndClearFocus()
    }
    if (editTarget != null) {
        actions.onEditAndResendMessage(editTarget.id, blocks, atts)
    } else {
        actions.onSendMessage(blocks, atts)
    }
}

/**
 * Isolated text input scope so per-keystroke [TextFieldState.text] reads only recompose the editor
 * itself rather than the entire composer overlay (queued panel, attachments, toolbar, and panels).
 */
@Composable
private fun ChatInputTextFieldBox(
    composerState: ChatComposerState,
    quoteInputTransformation: InputTransformation,
    inputLayoutHolder: Array<(() -> TextLayoutResult?)?>,
    inputFocusRequester: FocusRequester,
    inputInteractionSource: MutableInteractionSource,
    placeholder: String,
    onFocusChanged: (Boolean) -> Unit,
) {
    val inputState = composerState.inputState
    val inputText = inputState.text.toString()
    val composerQuotes = composerState.composerQuotes
    val inputScrollState = rememberScrollState()
    val quoteTextColor = RhoThemeTokens.colors.onQuoteContainer
    val currentQuoteTextColor by rememberUpdatedState(quoteTextColor)
    val quoteBgColor = RhoThemeTokens.colors.quoteContainer
    val quoteVisualSpans = remember(inputText, composerQuotes, quoteTextColor) {
        if (composerQuotes.isEmpty() || !inputText.contains(QUOTE_PLACEHOLDER_CHAR)) {
            emptyList()
        } else {
            QuoteComposer.buildTransformed(
                original = AnnotatedString(inputText),
                quotes = composerQuotes,
                quoteTextColor = quoteTextColor,
                quoteBackgroundColor = Color.Transparent,
            ).spans
        }
    }
    // Keep the transformation instance stable across quote changes so BasicTextField does not
    // recreate TransformedTextFieldState or restart the IME session while hiding the keyboard.
    val quoteOutputTransformation = remember(composerState) {
        QuoteOutputTransformation(
            quotesProvider = { composerState.composerQuotes },
            quoteTextColorProvider = { currentQuoteTextColor },
        )
    }
    val baseBodyLarge = MaterialTheme.typography.bodyLarge
    val inputTextColor = MaterialTheme.colorScheme.onSurface
    val inputTextStyle = remember(baseBodyLarge, inputTextColor) {
        baseBodyLarge.copy(
            color = inputTextColor,
            lineHeight = 21.sp,
            letterSpacing = 0.3.sp,
            platformStyle = PlatformTextStyle(includeFontPadding = false),
            lineHeightStyle = LineHeightStyle(
                alignment = LineHeightStyle.Alignment.Center,
                trim = LineHeightStyle.Trim.None,
            ),
        )
    }

    BasicTextField(
        state = inputState,
        inputTransformation = quoteInputTransformation,
        outputTransformation = quoteOutputTransformation,
        lineLimits = TextFieldLineLimits.MultiLine(minHeightInLines = 1, maxHeightInLines = 4),
        scrollState = inputScrollState,
        onTextLayout = { getResult -> inputLayoutHolder[0] = getResult },
        textStyle = inputTextStyle,
        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
        interactionSource = inputInteractionSource,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 6.dp, vertical = 4.dp)
            .focusRequester(inputFocusRequester)
            .onFocusChanged { state -> onFocusChanged(state.hasFocus) },
        decorator = { innerTextField ->
            Box(
                contentAlignment = Alignment.CenterStart,
                modifier = Modifier
                    .fillMaxWidth()
                    .quoteHighlights(
                        layoutResultProvider = { inputLayoutHolder[0]?.invoke() },
                        spans = quoteVisualSpans,
                        backgroundColor = quoteBgColor,
                        scrollOffsetYProvider = { inputScrollState.value.toFloat() },
                    ),
            ) {
                if (inputText.isEmpty()) {
                    Text(
                        text = placeholder,
                        style = inputTextStyle,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 4.dp),
                    )
                }
                innerTextField()
            }
        },
    )
}
