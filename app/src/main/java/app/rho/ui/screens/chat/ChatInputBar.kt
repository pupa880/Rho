package app.rho.ui.screens.chat

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import app.rho.ui.icons.RhoIcons
import app.rho.ui.theme.RhoElevation
import app.rho.ui.theme.RhoIconSize
import app.rho.ui.theme.RhoRadius
import app.rho.ui.theme.RhoThemeTokens
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.rho.core.model.Attachment
import app.rho.core.model.ReasoningEffort
import app.rho.ui.components.AttachmentPanel
import app.rho.ui.components.AttachmentThumbnailImage
import app.rho.ui.components.LoadingFeedback
import app.rho.ui.components.QUOTE_PLACEHOLDER_CHAR
import app.rho.ui.components.QuoteComposer
import app.rho.ui.components.QuoteOutputTransformation
import app.rho.ui.components.badgeLabel
import app.rho.ui.components.isImageAttachment
import app.rho.ui.components.menuLabel
import app.rho.ui.components.quoteHighlights
import app.rho.ui.motion.RhoHorizontalBadgeReveal
import app.rho.ui.motion.RhoMotion
import app.rho.ui.motion.RhoReveal
import app.rho.ui.motion.RhoToggleIcon
import app.rho.ui.motion.rhoListItemModifier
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
    val supportsVision = capabilities.supportsVision
    val supportsReasoning = capabilities.supportsReasoning
    val currentEffort = capabilities.currentEffort
    val supportsTools = capabilities.supportsTools
    val activeToolCount = capabilities.activeToolCount
    val isStreaming = capabilities.isStreaming
    val queuedMessages = capabilities.queuedMessages

    val inputState = composerState.inputState
    val hasInputText by remember(inputState) { derivedStateOf { inputState.text.isNotBlank() } }
    val composerQuotes = composerState.composerQuotes
    val editingMessage = composerState.editingMessage
    val selectedAttachments = composerState.selectedAttachments
    val showAttachmentPanel = composerState.showAttachmentPanel

    val quoteInputTransformation = remember(composerState) {
        InputTransformation {
            val oldText = originalText.toString()
            val newText = asCharSequence().toString()
            if (oldText != newText) {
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
        }
    }
    val onCancelEdit = composerState::cancelEdit
    val onRemoveAttachment: (String) -> Unit = composerState::removeAttachmentById
    val onToggleAttachmentPanel = {
        val next = !composerState.showAttachmentPanel
        if (next) {
            actions.onHideKeyboardAndClearFocus()
        }
        composerState.showAttachmentPanel = next
    }
    val onSendDraft = {
        if (!composerState.importingAttachments) {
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
    }

    val inputLayoutHolder = remember { arrayOfNulls<() -> TextLayoutResult?>(1) }
    var showEffortMenu by remember { mutableStateOf(false) }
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
        QuoteComposer.formatPreviewLine(
            it.plainText.ifBlank { "（附件消息）" },
            maxChars = 48,
        )
    }
    if (queuedMessages.isNotEmpty()) {
        exitSnapshots.queuedMessages = queuedMessages
    }
    if (selectedAttachments.isNotEmpty()) {
        exitSnapshots.attachments = selectedAttachments
    }
    val renderedQueuedMessages = if (queuedMessages.isNotEmpty()) queuedMessages else exitSnapshots.queuedMessages
    val renderedAttachments = if (selectedAttachments.isNotEmpty()) selectedAttachments else exitSnapshots.attachments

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
            color = RhoThemeTokens.colors.elevatedContainer,
            border = BorderStroke(0.5.dp, RhoThemeTokens.colors.subtleBorder),
            shadowElevation = RhoElevation.composerBar,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
        ) {
            Column(modifier = Modifier.padding(start = 12.dp, end = 12.dp, top = 14.dp, bottom = 8.dp)) {
                RhoReveal(
                    value = editingPreview,
                    expandFrom = Alignment.Bottom,
                    enterDurationMs = 200,
                    exitDurationMs = 180,
                ) { previewText ->
                    Surface(
                        color = RhoThemeTokens.colors.infoContainer,
                        shape = RoundedCornerShape(RhoRadius.md),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 8.dp),
                    ) {
                        Row(
                            modifier = Modifier.padding(start = 10.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                imageVector = RhoIcons.Edit,
                                contentDescription = "编辑消息",
                                modifier = Modifier.size(RhoIconSize.sm),
                                tint = RhoThemeTokens.colors.info,
                            )
                            Text(
                                text = previewText,
                                style = MaterialTheme.typography.bodySmall,
                                color = RhoThemeTokens.colors.onInfoContainer,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            IconButton(
                                onClick = onCancelEdit,
                                modifier = Modifier.size(28.dp),
                            ) {
                                Icon(
                                    imageVector = RhoIcons.Close,
                                    contentDescription = "取消编辑",
                                    modifier = Modifier.size(RhoIconSize.sm),
                                    tint = RhoThemeTokens.colors.onInfoContainer,
                                )
                            }
                        }
                    }
                }

                RhoReveal(
                    visible = composerState.importingAttachments,
                    expandFrom = Alignment.Bottom,
                    enterDurationMs = 180,
                    exitDurationMs = 160,
                ) {
                    LoadingFeedback("正在导入附件…", Modifier.padding(start = 6.dp, bottom = 8.dp))
                }

                RhoReveal(
                    visible = selectedAttachments.isNotEmpty(),
                    expandFrom = Alignment.Bottom,
                    enterDurationMs = 200,
                    exitDurationMs = 180,
                ) {
                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(bottom = 8.dp),
                    ) {
                        items(renderedAttachments, key = { it.id }) { att ->
                            if (att.isImageAttachment()) {
                                Box(
                                    modifier = rhoListItemModifier(
                                        Modifier
                                            .size(60.dp)
                                            .clip(RoundedCornerShape(12.dp)),
                                    ),
                                ) {
                                    AttachmentThumbnailImage(
                                        attachment = att,
                                        maxSizePx = 220,
                                        modifier = Modifier.size(60.dp),
                                    )
                                    Box(
                                        modifier = Modifier
                                            .align(Alignment.TopEnd)
                                            .padding(4.dp)
                                            .size(18.dp)
                                            .clip(CircleShape)
                                            .background(Color.Black.copy(alpha = 0.55f))
                                            .clickable { onRemoveAttachment(att.id) },
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Icon(
                                            imageVector = RhoIcons.Close,
                                            contentDescription = "移除图片",
                                            tint = Color.White,
                                            modifier = Modifier.size(RhoIconSize.xs),
                                        )
                                    }
                                }
                            } else {
                                Surface(
                                    color = MaterialTheme.colorScheme.surfaceContainerHighest,
                                    shape = RoundedCornerShape(RhoRadius.sm),
                                    modifier = rhoListItemModifier(),
                                ) {
                                    Row(
                                        modifier = Modifier.padding(start = 8.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        Icon(
                                            RhoIcons.File,
                                            contentDescription = null,
                                            modifier = Modifier.size(RhoIconSize.xs),
                                        )
                                        Text(
                                            att.displayName,
                                            style = MaterialTheme.typography.labelSmall,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.widthIn(max = 110.dp),
                                        )
                                        Icon(
                                            RhoIcons.Close,
                                            contentDescription = "移除",
                                            modifier = Modifier
                                                .size(RhoIconSize.sm)
                                                .clickable { onRemoveAttachment(att.id) },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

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
                        val plusRotation = animateFloatAsState(
                            targetValue = if (showAttachmentPanel) 45f else 0f,
                            animationSpec = tween(durationMillis = RhoMotion.MEDIUM_MS, easing = RhoMotion.StandardEasing),
                            label = "attachment_plus_rotation",
                        )
                        IconButton(
                            onClick = onToggleAttachmentPanel,
                            modifier = Modifier.size(36.dp),
                        ) {
                            Icon(
                                imageVector = RhoIcons.Add,
                                contentDescription = if (showAttachmentPanel) "关闭附件面板" else "附件",
                                modifier = Modifier
                                    .size(RhoIconSize.md)
                                    .graphicsLayer { rotationZ = plusRotation.value },
                            )
                        }

                        if (!capabilities.isRhoAgent && supportsReasoning) {
                            val activeCaps = selectedPair?.second?.capabilities
                            val effortOptions = remember(activeCaps) {
                                activeCaps?.effectiveEffortOptions() ?: listOf(ReasoningEffort.AUTO)
                            }
                            val displayEffort = remember(activeCaps, currentEffort) {
                                activeCaps?.effectiveDisplayEffort(currentEffort) ?: ReasoningEffort.AUTO
                            }
                            val badgeLabel = displayEffort.badgeLabel()
                            val isEffortOff = displayEffort == ReasoningEffort.NONE
                            val isEffortHighlighted = badgeLabel != null && !isEffortOff
                            val effortBg by animateColorAsState(
                                targetValue = if (isEffortHighlighted) {
                                    RhoThemeTokens.colors.activeControlContainer
                                } else {
                                    Color.Transparent
                                },
                                animationSpec = RhoMotion.ColorSpec,
                                label = "effort_chip_bg",
                            )
                            val effortTint by animateColorAsState(
                                targetValue = when {
                                    isEffortHighlighted -> RhoThemeTokens.colors.onActiveControlContainer
                                    isEffortOff -> RhoThemeTokens.colors.disabledContent
                                    else -> RhoThemeTokens.colors.mutedContent
                                },
                                animationSpec = RhoMotion.ColorSpec,
                                label = "effort_chip_tint",
                            )
                            Box {
                                Surface(
                                    onClick = { showEffortMenu = true },
                                    shape = RoundedCornerShape(RhoRadius.full),
                                    color = effortBg,
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Icon(
                                            imageVector = RhoIcons.Thinking,
                                            contentDescription = if (isEffortOff) "思考已关闭" else "思考深度",
                                            modifier = Modifier.size(RhoIconSize.md),
                                            tint = effortTint,
                                        )
                                        RhoHorizontalBadgeReveal(
                                            value = if (isEffortHighlighted) badgeLabel else null,
                                            label = "effort_badge_label",
                                        ) { label ->
                                            Text(
                                                text = label,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = RhoThemeTokens.colors.onActiveControlContainer,
                                                modifier = Modifier.padding(start = 4.dp),
                                            )
                                        }
                                    }
                                }
                                DropdownMenu(
                                    expanded = showEffortMenu,
                                    onDismissRequest = { showEffortMenu = false },
                                ) {
                                    effortOptions.forEach { effort ->
                                        val label = effort.menuLabel()
                                        val isSelected = effort == displayEffort
                                        DropdownMenuItem(
                                            text = {
                                                Text(
                                                    label,
                                                    color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                                )
                                            },
                                            trailingIcon = if (isSelected) {
                                                {
                                                    Icon(
                                                        imageVector = RhoIcons.Check,
                                                        contentDescription = null,
                                                        tint = MaterialTheme.colorScheme.primary,
                                                        modifier = Modifier.size(RhoIconSize.sm),
                                                    )
                                                }
                                            } else {
                                                null
                                            },
                                            onClick = {
                                                actions.onSelectReasoningEffort(effort)
                                                showEffortMenu = false
                                            },
                                        )
                                    }
                                }
                            }
                        }

                        if (!capabilities.isRhoAgent) {
                            val isToolsActive = supportsTools && activeToolCount > 0
                            val toolsBg by animateColorAsState(
                                targetValue = if (isToolsActive) {
                                    RhoThemeTokens.colors.activeControlContainer
                                } else {
                                    Color.Transparent
                                },
                                animationSpec = RhoMotion.ColorSpec,
                                label = "tools_chip_bg",
                            )
                            val toolsTint by animateColorAsState(
                                targetValue = when {
                                    isToolsActive -> RhoThemeTokens.colors.onActiveControlContainer
                                    !supportsTools -> RhoThemeTokens.colors.disabledContent
                                    else -> RhoThemeTokens.colors.mutedContent
                                },
                                animationSpec = RhoMotion.ColorSpec,
                                label = "tools_chip_tint",
                            )
                            Surface(
                                onClick = actions.onOpenToolsSheet,
                                shape = RoundedCornerShape(RhoRadius.full),
                                color = toolsBg,
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(
                                        imageVector = RhoIcons.Tools,
                                        contentDescription = if (supportsTools) "工具" else "工具（当前模型不支持）",
                                        modifier = Modifier.size(RhoIconSize.md),
                                        tint = toolsTint,
                                    )
                                    RhoHorizontalBadgeReveal(
                                        value = if (isToolsActive) activeToolCount.toString() else null,
                                        label = "tools_count_badge",
                                    ) { countLabel ->
                                        Text(
                                            text = countLabel,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = RhoThemeTokens.colors.onActiveControlContainer,
                                            modifier = Modifier.padding(start = 4.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }

                    val canSend = hasInputText || composerQuotes.isNotEmpty() || selectedAttachments.isNotEmpty()
                    val isEditing = editingMessage != null
                    val showOnlyStop = isStreaming && !isEditing && !canSend
                    val showDualStopAndSend = isStreaming && !isEditing && canSend
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        RhoHorizontalBadgeReveal(
                            visible = showDualStopAndSend,
                            expandFrom = Alignment.End,
                            label = "composer_dual_stop",
                        ) {
                            FilledTonalIconButton(
                                onClick = actions.onStopStreaming,
                                colors = IconButtonDefaults.filledTonalIconButtonColors(
                                    containerColor = RhoThemeTokens.colors.dangerContainer,
                                    contentColor = RhoThemeTokens.colors.onDangerContainer,
                                ),
                                modifier = Modifier.size(38.dp),
                            ) {
                                Icon(
                                    imageVector = RhoIcons.Stop,
                                    contentDescription = "停止",
                                    modifier = Modifier.size(RhoIconSize.sm),
                                )
                            }
                        }
                        FilledIconButton(
                            onClick = if (showOnlyStop) actions.onStopStreaming else onSendDraft,
                            enabled = showOnlyStop || (canSend && !composerState.importingAttachments),
                            colors = IconButtonDefaults.filledIconButtonColors(
                                containerColor = MaterialTheme.colorScheme.primary,
                                contentColor = MaterialTheme.colorScheme.onPrimary,
                            ),
                            modifier = Modifier.size(38.dp),
                        ) {
                            RhoToggleIcon(
                                active = showOnlyStop,
                                activeIcon = RhoIcons.Stop,
                                inactiveIcon = RhoIcons.Send,
                                contentDescription = if (showDualStopAndSend) "加入待发送队列" else "发送",
                                activeContentDescription = "停止",
                                modifier = Modifier.size(RhoIconSize.md),
                                label = "composer_primary_action_icon",
                            )
                        }
                    }
                }
            }
        }

        // Coordinate IME inset, navigation bars, and AttachmentPanel inside one shared bottom slot
        // so height is max(ime, panel + navBars), eliminating both keyboard overlap and bounce.
        Box(
            modifier = Modifier.fillMaxWidth(),
            contentAlignment = Alignment.BottomCenter,
        ) {
            Spacer(
                modifier = Modifier
                    .fillMaxWidth()
                    .windowInsetsBottomHeight(bottomWindowInsets),
            )
            androidx.compose.animation.AnimatedVisibility(
                visible = showAttachmentPanel,
                enter = RhoMotion.verticalEnter(expandFrom = Alignment.Bottom),
                exit = RhoMotion.verticalExit(shrinkTowards = Alignment.Bottom),
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    AttachmentPanel(
                        supportsVision = supportsVision,
                        selectedAttachments = selectedAttachments,
                        onToggleRecentPhoto = actions.onToggleRecentPhoto,
                        onTakePhoto = actions.onTakePhoto,
                        onPickFromGallery = actions.onPickFromGallery,
                        onPickFile = actions.onPickFile,
                        isRecentPhotoSelected = composerState::isRecentPhotoSelected,
                    )
                    Spacer(
                        modifier = Modifier
                            .fillMaxWidth()
                            .windowInsetsBottomHeight(WindowInsets.navigationBars),
                    )
                }
            }
        }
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
    val quoteTextColor = MaterialTheme.colorScheme.onSecondaryContainer
    val currentQuoteTextColor by rememberUpdatedState(quoteTextColor)
    val quoteBgColor = MaterialTheme.colorScheme.secondaryContainer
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
