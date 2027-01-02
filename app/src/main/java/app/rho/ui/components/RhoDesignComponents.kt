package app.rho.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.rho.ui.icons.RhoIcons
import app.rho.ui.theme.RhoIconSize
import app.rho.ui.theme.RhoRadius
import app.rho.ui.theme.RhoSpacing
import app.rho.ui.theme.RhoThemeTokens
import app.rho.ui.theme.RhoTone

/**
 * Grouped rounded card container shared by settings, tools,
 * connectors, permissions, storage, and Agent Hub screens.
 */
@Composable
fun RhoSettingsGroup(
    modifier: Modifier = Modifier,
    title: String? = null,
    actionLabel: String? = null,
    onActionClick: (() -> Unit)? = null,
    footer: String? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(modifier = modifier.fillMaxWidth()) {
        if (title != null) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 4.dp, end = 4.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
                if (actionLabel != null && onActionClick != null) {
                    TextButton(
                        onClick = onActionClick,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                    ) {
                        Text(actionLabel, style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }
        Surface(
            color = if (RhoThemeTokens.isDark) RhoThemeTokens.colors.cardContainer else MaterialTheme.colorScheme.surface,
            border = if (RhoThemeTokens.isDark) null else BorderStroke(0.5.dp, RhoThemeTokens.colors.subtleBorder),
            shape = RoundedCornerShape(RhoRadius.lg),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                content = content,
            )
        }
        if (!footer.isNullOrBlank()) {
            Text(
                text = footer,
                style = MaterialTheme.typography.bodySmall,
                color = RhoThemeTokens.colors.mutedContent,
                modifier = Modifier.padding(start = 6.dp, end = 6.dp, top = 6.dp),
            )
        }
    }
}

/**
 * Subtle hairline divider used between rows inside a [RhoSettingsGroup].
 */
@Composable
fun RhoGroupDivider(
    modifier: Modifier = Modifier,
    insetStart: Dp = 54.dp,
) {
    HorizontalDivider(
        thickness = 0.5.dp,
        color = RhoThemeTokens.colors.subtleDivider,
        modifier = modifier.padding(start = insetStart, end = 16.dp),
    )
}

@androidx.compose.runtime.Immutable
data class RhoSettingsRowStyle(
    val subtitleMaxLines: Int = 2,
    val leadingTint: Color = Color.Unspecified,
    val showChevron: Boolean = false,
    val enabled: Boolean = true,
)

@androidx.compose.runtime.Immutable
data class RhoSettingsRowSlots(
    val leading: (@Composable () -> Unit)? = null,
    val badge: (@Composable () -> Unit)? = null,
    val trailing: (@Composable () -> Unit)? = null,
)

/**
 * Standard row inside a [RhoSettingsGroup] with consistent icon sizing, spacing, and hierarchy.
 */
@Composable
fun RhoSettingsRow(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    leadingIcon: ImageVector? = null,
    slots: RhoSettingsRowSlots = RhoSettingsRowSlots(),
    style: RhoSettingsRowStyle = RhoSettingsRowStyle(),
    onClick: (() -> Unit)? = null,
) {
    val enabled = style.enabled
    val leadingTint = if (style.leadingTint != Color.Unspecified) style.leadingTint else RhoThemeTokens.colors.mutedContent
    val rowModifier = if (onClick != null) {
        modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, onClick = onClick)
    } else {
        modifier.fillMaxWidth()
    }
    Row(
        modifier = rowModifier.padding(horizontal = RhoSpacing.lg, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        if (slots.leading != null) {
            Box(
                modifier = Modifier.size(RhoIconSize.lg),
                contentAlignment = Alignment.Center,
            ) {
                slots.leading()
            }
        } else if (leadingIcon != null) {
            Icon(
                imageVector = leadingIcon,
                contentDescription = null,
                tint = if (enabled) leadingTint else RhoThemeTokens.colors.disabledContent,
                modifier = Modifier.size(RhoIconSize.lg),
            )
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyLarge,
                    color = if (enabled) {
                        MaterialTheme.colorScheme.onSurface
                    } else {
                        RhoThemeTokens.colors.disabledContent
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (slots.badge != null) {
                    slots.badge()
                }
            }
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (enabled) {
                        RhoThemeTokens.colors.mutedContent
                    } else {
                        RhoThemeTokens.colors.disabledContent
                    },
                    maxLines = style.subtitleMaxLines,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (slots.trailing != null) {
            slots.trailing()
        } else if (style.showChevron) {
            Icon(
                imageVector = RhoIcons.ChevronRight,
                contentDescription = null,
                tint = RhoThemeTokens.colors.mutedContent,
                modifier = Modifier.size(RhoIconSize.md),
            )
        }
    }
}

/**
 * Semantic status pill with unified shape, padding, and color tokens.
 */
@Composable
fun RhoStatusPill(
    text: String,
    tone: RhoTone = RhoTone.NEUTRAL,
    modifier: Modifier = Modifier,
    leadingIcon: ImageVector? = null,
) {
    val container = RhoThemeTokens.containerColorFor(tone)
    val content = RhoThemeTokens.contentColorFor(tone)
    Surface(
        color = container,
        shape = RoundedCornerShape(RhoRadius.full),
        modifier = modifier,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (leadingIcon != null) {
                Icon(
                    imageVector = leadingIcon,
                    contentDescription = null,
                    tint = content,
                    modifier = Modifier.size(RhoIconSize.xs),
                )
            }
            Text(
                text = text,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Medium,
                color = content,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * Unified inline banner for informational tips, warnings, errors, or state notices.
 * Replaces ad-hoc `secondaryContainer` / `errorContainer` banner cards across screens.
 */
@Composable
fun RhoInfoBanner(
    text: String,
    tone: RhoTone = RhoTone.INFO,
    modifier: Modifier = Modifier,
    icon: ImageVector? = when (tone) {
        RhoTone.INFO -> RhoIcons.Info
        RhoTone.SUCCESS -> RhoIcons.Success
        RhoTone.WARNING -> RhoIcons.Warning
        RhoTone.DANGER -> RhoIcons.Error
        RhoTone.ACCENT -> RhoIcons.Agent
        RhoTone.NEUTRAL -> RhoIcons.Info
    },
    actionLabel: String? = null,
    onActionClick: (() -> Unit)? = null,
    onDismiss: (() -> Unit)? = null,
) {
    val container = RhoThemeTokens.containerColorFor(tone)
    val contentColor = RhoThemeTokens.contentColorFor(tone)
    val iconTint = RhoThemeTokens.accentColorFor(tone)
    Surface(
        color = container,
        shape = RoundedCornerShape(RhoRadius.md),
        border = BorderStroke(0.5.dp, iconTint.copy(alpha = 0.22f)),
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(
                start = 12.dp,
                end = if (onDismiss != null || actionLabel != null) 6.dp else 12.dp,
                top = 8.dp,
                bottom = 8.dp,
            ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = iconTint,
                    modifier = Modifier.size(RhoIconSize.sm),
                )
            }
            Text(
                text = text,
                style = MaterialTheme.typography.bodySmall,
                color = contentColor,
                modifier = Modifier.weight(1f),
            )
            if (actionLabel != null && onActionClick != null) {
                TextButton(
                    onClick = onActionClick,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                ) {
                    Text(
                        text = actionLabel,
                        style = MaterialTheme.typography.labelMedium,
                        color = iconTint,
                    )
                }
            }
            if (onDismiss != null) {
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.size(28.dp),
                ) {
                    Icon(
                        imageVector = RhoIcons.Close,
                        contentDescription = "关闭",
                        tint = contentColor,
                        modifier = Modifier.size(RhoIconSize.sm),
                    )
                }
            }
        }
    }
}

/**
 * Destructive action item for [androidx.compose.material3.DropdownMenu] with consistent danger semantics.
 */
@Composable
fun RhoDangerMenuItem(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector = RhoIcons.Delete,
    enabled: Boolean = true,
) {
    val danger = if (enabled) RhoThemeTokens.colors.danger else RhoThemeTokens.colors.disabledContent
    DropdownMenuItem(
        text = { Text(text, color = danger) },
        leadingIcon = {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = danger,
                modifier = Modifier.size(RhoIconSize.md),
            )
        },
        enabled = enabled,
        onClick = onClick,
        modifier = modifier,
    )
}

/**
 * Unified empty-state block with standard hero icon sizing and calm centered typography.
 */
@Composable
fun RhoEmptyState(
    icon: ImageVector,
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    action: (@Composable () -> Unit)? = null,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = RhoSpacing.xxl, vertical = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = RhoThemeTokens.colors.mutedContent.copy(alpha = 0.7f),
            modifier = Modifier.size(RhoIconSize.hero),
        )
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            textAlign = TextAlign.Center,
        )
        if (!subtitle.isNullOrBlank()) {
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = RhoThemeTokens.colors.mutedContent,
                textAlign = TextAlign.Center,
            )
        }
        if (action != null) {
            Spacer(modifier = Modifier.height(4.dp))
            action()
        }
    }
}

/**
 * Standardized leading icon wrapper for [DropdownMenuItem] so menu icons share consistent 18dp sizing.
 */
@Composable
fun RhoMenuIcon(
    icon: ImageVector,
    tint: Color = LocalContentColor.current,
) {
    Icon(
        imageVector = icon,
        contentDescription = null,
        tint = tint,
        modifier = Modifier.size(RhoIconSize.md),
    )
}

/**
 * Convenience helper to apply a muted content color context to a small block.
 */
@Composable
fun RhoMutedContent(content: @Composable () -> Unit) {
    CompositionLocalProvider(
        LocalContentColor provides RhoThemeTokens.colors.mutedContent,
        content = content,
    )
}
