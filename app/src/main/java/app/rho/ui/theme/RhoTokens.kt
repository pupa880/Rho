package app.rho.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Semantic color roles that sit on top of Material 3 [ColorScheme] so UI components express
 * clear meaning (success, warning, info, danger, selection, active controls, card surfaces)
 * instead of overloading `secondaryContainer` across unrelated contexts.
 */
@Immutable
data class RhoSemanticColors(
    val success: Color,
    val successContainer: Color,
    val onSuccessContainer: Color,
    val warning: Color,
    val warningContainer: Color,
    val onWarningContainer: Color,
    val info: Color,
    val infoContainer: Color,
    val onInfoContainer: Color,
    val danger: Color,
    val dangerContainer: Color,
    val onDangerContainer: Color,
    val selectedContainer: Color,
    val onSelectedContainer: Color,
    val activeControlContainer: Color,
    val onActiveControlContainer: Color,
    val cardContainer: Color,
    val elevatedContainer: Color,
    val composerContainer: Color,
    val composerBorder: Color,
    val userBubbleContainer: Color,
    val onUserBubbleContainer: Color,
    val userBubbleBorder: Color?,
    val quoteContainer: Color,
    val onQuoteContainer: Color,
    val agentBubbleContainer: Color,
    val agentBubbleBorder: Color? = null,
    val inlineCodeContainer: Color,
    val inlineCodeContent: Color,
    val tableHeaderContainer: Color,
    val tableBodyContainer: Color,
    val tableBorder: Color,
    val subtleContainer: Color,
    val subtleDivider: Color,
    val subtleBorder: Color,
    val mutedContent: Color,
    val disabledContent: Color,
)

internal fun buildRhoSemanticColors(
    colorScheme: ColorScheme,
    isDark: Boolean,
): RhoSemanticColors = if (isDark) {
    RhoSemanticColors(
        success = Color(0xFF34D399),
        successContainer = Color(0xFF0D3327),
        onSuccessContainer = Color(0xFFA7F3D0),
        warning = Color(0xFFFBBF24),
        warningContainer = Color(0xFF3B280A),
        onWarningContainer = Color(0xFFFDE68A),
        info = Color(0xFF60A5FA),
        infoContainer = Color(0xFF142842),
        onInfoContainer = Color(0xFFBFDBFE),
        danger = colorScheme.error,
        dangerContainer = colorScheme.errorContainer,
        onDangerContainer = colorScheme.onErrorContainer,
        selectedContainer = colorScheme.secondaryContainer,
        onSelectedContainer = colorScheme.onSecondaryContainer,
        activeControlContainer = colorScheme.primaryContainer,
        onActiveControlContainer = colorScheme.onPrimaryContainer,
        cardContainer = colorScheme.surfaceContainerLow,
        elevatedContainer = colorScheme.surfaceContainerHigh,
        composerContainer = colorScheme.surfaceContainerHigh,
        composerBorder = colorScheme.outline.copy(alpha = 0.45f),
        userBubbleContainer = colorScheme.surfaceContainerHigh,
        onUserBubbleContainer = colorScheme.onSurface,
        userBubbleBorder = colorScheme.outlineVariant.copy(alpha = 0.65f),
        quoteContainer = colorScheme.secondaryContainer,
        onQuoteContainer = colorScheme.onSecondaryContainer,
        agentBubbleContainer = colorScheme.surfaceContainerLow,
        inlineCodeContainer = colorScheme.surfaceContainerHigh,
        inlineCodeContent = colorScheme.onSurface,
        tableHeaderContainer = colorScheme.surfaceContainer,
        tableBodyContainer = colorScheme.surfaceContainerLow,
        tableBorder = colorScheme.outlineVariant,
        subtleContainer = colorScheme.surfaceContainer,
        subtleDivider = colorScheme.outlineVariant.copy(alpha = 0.75f),
        subtleBorder = colorScheme.outlineVariant.copy(alpha = 0.80f),
        mutedContent = colorScheme.onSurfaceVariant,
        disabledContent = colorScheme.onSurfaceVariant.copy(alpha = 0.42f),
    )
} else {
    RhoSemanticColors(
        success = Color(0xFF059669),
        successContainer = Color(0xFFDCFCE7),
        onSuccessContainer = Color(0xFF065F46),
        warning = Color(0xFFD97706),
        warningContainer = Color(0xFFFEF3C7),
        onWarningContainer = Color(0xFF92400E),
        info = Color(0xFF0284C7),
        infoContainer = Color(0xFFE0F2FE),
        onInfoContainer = Color(0xFF075985),
        danger = colorScheme.error,
        dangerContainer = colorScheme.errorContainer,
        onDangerContainer = colorScheme.onErrorContainer,
        selectedContainer = colorScheme.secondaryContainer,
        onSelectedContainer = colorScheme.onSecondaryContainer,
        activeControlContainer = colorScheme.primaryContainer,
        onActiveControlContainer = colorScheme.onPrimaryContainer,
        cardContainer = colorScheme.surfaceContainerLow,
        elevatedContainer = colorScheme.surfaceContainerHigh,
        composerContainer = colorScheme.surfaceContainerLowest,
        composerBorder = colorScheme.outlineVariant,
        userBubbleContainer = colorScheme.secondaryContainer.copy(alpha = 0.42f).compositeOver(colorScheme.surface),
        onUserBubbleContainer = colorScheme.onSurface,
        userBubbleBorder = null,
        quoteContainer = colorScheme.primaryContainer,
        onQuoteContainer = colorScheme.onPrimaryContainer,
        agentBubbleContainer = colorScheme.surface,
        agentBubbleBorder = colorScheme.outlineVariant.copy(alpha = 0.68f),
        inlineCodeContainer = colorScheme.surfaceContainerHigh,
        inlineCodeContent = colorScheme.onSurface,
        tableHeaderContainer = colorScheme.surfaceContainer,
        tableBodyContainer = colorScheme.surfaceContainerLowest,
        tableBorder = colorScheme.outlineVariant,
        subtleContainer = colorScheme.surfaceContainer,
        subtleDivider = colorScheme.outlineVariant.copy(alpha = 0.58f),
        subtleBorder = colorScheme.outlineVariant.copy(alpha = 0.85f),
        mutedContent = colorScheme.onSurfaceVariant,
        disabledContent = colorScheme.onSurfaceVariant.copy(alpha = 0.42f),
    )
}

val LocalRhoColors = staticCompositionLocalOf<RhoSemanticColors> {
    error("LocalRhoColors is not provided; wrap content in RhoTheme.")
}

/** Unified corner radius scale across all cards, chips, banners, and pills. */
object RhoRadius {
    val xs: Dp = 6.dp
    val sm: Dp = 10.dp
    val md: Dp = 12.dp
    val lg: Dp = 16.dp
    val xl: Dp = 24.dp
    val full: Dp = 999.dp
}

/** Unified elevation shadow scale for floating containers. */
object RhoElevation {
    /** Resting drop shadow for the floating composer input bar. */
    val composerBar: Dp = 6.dp
}

/** Unified icon size scale eliminating ad-hoc dp sizes across screens. */
object RhoIconSize {
    /** Micro inline indicators: dropdown carets, chip icons, compact badges. */
    val xs: Dp = 14.dp
    /** Compact row actions, banner icons, inline menu icons. */
    val sm: Dp = 16.dp
    /** Standard inline icons: buttons, composer toolbar, activity rows. */
    val md: Dp = 18.dp
    /** Leading list/card icons and brand/connector icons. */
    val lg: Dp = 22.dp
    /** Top bar navigation/action icons and FAB icons. */
    val bar: Dp = 24.dp
    /** Empty-state and hero placeholder icons. */
    val hero: Dp = 36.dp
}

/** Standard layout spacing scale. */
object RhoSpacing {
    val xs: Dp = 4.dp
    val sm: Dp = 8.dp
    val md: Dp = 12.dp
    val lg: Dp = 16.dp
    val xl: Dp = 20.dp
    val xxl: Dp = 24.dp
}

/** Semantic tone for status pills, banners, and state indicators. */
enum class RhoTone {
    NEUTRAL,
    INFO,
    SUCCESS,
    WARNING,
    DANGER,
    ACCENT,
}

/** Convenient accessor for Rho design tokens inside Composables. */
object RhoThemeTokens {
    val colors: RhoSemanticColors
        @Composable
        @ReadOnlyComposable
        get() = LocalRhoColors.current

    val isDark: Boolean
        @Composable
        @ReadOnlyComposable
        get() = LocalRhoIsDark.current

    @Composable
    @ReadOnlyComposable
    fun containerColorFor(tone: RhoTone): Color = when (tone) {
        RhoTone.NEUTRAL -> MaterialTheme.colorScheme.surfaceContainerHighest
        RhoTone.INFO -> colors.infoContainer
        RhoTone.SUCCESS -> colors.successContainer
        RhoTone.WARNING -> colors.warningContainer
        RhoTone.DANGER -> colors.dangerContainer
        RhoTone.ACCENT -> colors.activeControlContainer
    }

    @Composable
    @ReadOnlyComposable
    fun contentColorFor(tone: RhoTone): Color = when (tone) {
        RhoTone.NEUTRAL -> colors.mutedContent
        RhoTone.INFO -> colors.onInfoContainer
        RhoTone.SUCCESS -> colors.onSuccessContainer
        RhoTone.WARNING -> colors.onWarningContainer
        RhoTone.DANGER -> colors.onDangerContainer
        RhoTone.ACCENT -> colors.onActiveControlContainer
    }

    @Composable
    @ReadOnlyComposable
    fun accentColorFor(tone: RhoTone): Color = when (tone) {
        RhoTone.NEUTRAL -> colors.mutedContent
        RhoTone.INFO -> colors.info
        RhoTone.SUCCESS -> colors.success
        RhoTone.WARNING -> colors.warning
        RhoTone.DANGER -> colors.danger
        RhoTone.ACCENT -> MaterialTheme.colorScheme.primary
    }
}
