package app.rho.ui.screens.chat

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.rho.core.model.Attachment
import app.rho.core.model.ModelCapabilities
import app.rho.core.model.ReasoningEffort
import app.rho.ui.components.AttachmentPanel
import app.rho.ui.components.AttachmentThumbnailImage
import app.rho.ui.components.badgeLabel
import app.rho.ui.components.isImageAttachment
import app.rho.ui.components.menuLabel
import app.rho.ui.icons.RhoIcons
import app.rho.ui.motion.RhoHorizontalBadgeReveal
import app.rho.ui.motion.RhoMotion
import app.rho.ui.motion.RhoReveal
import app.rho.ui.motion.RhoToggleIcon
import app.rho.ui.motion.rhoListItemModifier
import app.rho.ui.theme.RhoIconSize
import app.rho.ui.theme.RhoRadius
import app.rho.ui.theme.RhoThemeTokens

@Composable
internal fun ChatComposerEditingBanner(
    editingPreview: String?,
    onCancelEdit: () -> Unit,
) {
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
}

@Composable
internal fun ChatComposerAttachmentsStrip(
    visible: Boolean,
    attachments: List<Attachment>,
    onRemoveAttachment: (String) -> Unit,
) {
    RhoReveal(
        visible = visible,
        expandFrom = Alignment.Bottom,
        enterDurationMs = 200,
        exitDurationMs = 180,
    ) {
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(bottom = 8.dp),
        ) {
            items(attachments, key = { it.id }) { att ->
                if (att.isImageAttachment()) {
                    ComposerImageAttachmentChip(
                        attachment = att,
                        onRemove = { onRemoveAttachment(att.id) },
                        modifier = rhoListItemModifier(
                            Modifier
                                .size(60.dp)
                                .clip(RoundedCornerShape(12.dp)),
                        ),
                    )
                } else {
                    ComposerFileAttachmentChip(
                        attachment = att,
                        onRemove = { onRemoveAttachment(att.id) },
                        modifier = rhoListItemModifier(),
                    )
                }
            }
        }
    }
}

@Composable
private fun ComposerImageAttachmentChip(
    attachment: Attachment,
    onRemove: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(modifier = modifier) {
        AttachmentThumbnailImage(
            attachment = attachment,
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
                .clickable(onClick = onRemove),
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
}

@Composable
private fun ComposerFileAttachmentChip(
    attachment: Attachment,
    onRemove: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
        shape = RoundedCornerShape(RhoRadius.sm),
        modifier = modifier,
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
                attachment.displayName,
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
                    .clickable(onClick = onRemove),
            )
        }
    }
}

@Composable
internal fun ChatComposerAttachmentButton(
    showAttachmentPanel: Boolean,
    onToggle: () -> Unit,
) {
    val plusRotation = animateFloatAsState(
        targetValue = if (showAttachmentPanel) 45f else 0f,
        animationSpec = tween(durationMillis = RhoMotion.MEDIUM_MS, easing = RhoMotion.StandardEasing),
        label = "attachment_plus_rotation",
    )
    IconButton(
        onClick = onToggle,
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
}

@Composable
internal fun ChatComposerEffortChip(
    activeCaps: ModelCapabilities?,
    currentEffort: ReasoningEffort,
    onSelectEffort: (ReasoningEffort) -> Unit,
) {
    var showEffortMenu by remember { mutableStateOf(false) }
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
                ComposerEffortMenuItem(
                    effort = effort,
                    isSelected = effort == displayEffort,
                    onClick = {
                        onSelectEffort(effort)
                        showEffortMenu = false
                    },
                )
            }
        }
    }
}

@Composable
private fun ComposerEffortMenuItem(
    effort: ReasoningEffort,
    isSelected: Boolean,
    onClick: () -> Unit,
) {
    val trailing: (@Composable () -> Unit)? = if (isSelected) {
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
    }
    DropdownMenuItem(
        text = {
            Text(
                text = effort.menuLabel(),
                color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
            )
        },
        trailingIcon = trailing,
        onClick = onClick,
    )
}

@Composable
internal fun ChatComposerToolsChip(
    supportsTools: Boolean,
    activeToolCount: Int,
    onOpenToolsSheet: () -> Unit,
) {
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
        onClick = onOpenToolsSheet,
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

@Composable
internal fun ChatComposerSendActions(
    canSend: Boolean,
    isStreaming: Boolean,
    isEditing: Boolean,
    importingAttachments: Boolean,
    onStopStreaming: () -> Unit,
    onSendDraft: () -> Unit,
) {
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
                onClick = onStopStreaming,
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
            onClick = if (showOnlyStop) onStopStreaming else onSendDraft,
            enabled = showOnlyStop || (canSend && !importingAttachments),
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

@Composable
internal fun ChatComposerBottomSlot(
    showAttachmentPanel: Boolean,
    bottomWindowInsets: WindowInsets,
    supportsVision: Boolean,
    selectedAttachments: List<Attachment>,
    isRecentPhotoSelected: (String) -> Boolean,
    actions: ChatInputActions,
) {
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
        AnimatedVisibility(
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
                    isRecentPhotoSelected = isRecentPhotoSelected,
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
