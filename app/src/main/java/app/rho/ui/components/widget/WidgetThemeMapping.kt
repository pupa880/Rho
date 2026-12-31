package app.rho.ui.components.widget

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import app.rho.ui.theme.LocalRhoColors
import app.rho.ui.theme.LocalRhoIsDark
import app.rho.ui.theme.RhoSemanticColors
import java.util.Locale

/**
 * Immediate host surface color behind inline renderers (such as `rho-widget` and animated SVG
 * WebViews). Defaults to [Color.Unspecified], falling back to `MaterialTheme.colorScheme.surface`.
 */
val LocalInlineSurfaceColor = staticCompositionLocalOf { Color.Unspecified }

/** Resolves the effective inline host surface color, falling back to `MaterialTheme.colorScheme.surface`. */
@Composable
fun rememberInlineSurfaceColor(): Color {
    val inlineSurface = LocalInlineSurfaceColor.current
    return if (inlineSurface != Color.Unspecified) inlineSurface else MaterialTheme.colorScheme.surface
}

@Composable
fun rememberWidgetThemeTokens(
    bgOverride: Color? = null,
): WidgetThemeTokens {
    val scheme = MaterialTheme.colorScheme
    val isDark = LocalRhoIsDark.current
    val semantic = LocalRhoColors.current
    val effectiveBg = bgOverride ?: rememberInlineSurfaceColor()
    return remember(scheme, isDark, semantic, effectiveBg) {
        scheme.toWidgetThemeTokens(isDark = isDark, semantic = semantic, bgOverride = effectiveBg)
    }
}

fun ColorScheme.toWidgetThemeTokens(
    isDark: Boolean,
    semantic: RhoSemanticColors? = null,
    bgOverride: Color? = null,
): WidgetThemeTokens {
    val effectiveBg = bgOverride ?: surface
    val cardSurface = if (isDark && effectiveBg == surfaceContainerLow) surfaceContainer else surfaceContainerLow
    return WidgetThemeTokens(
        isDark = isDark,
        bg = effectiveBg.toCssHex(),
        surface = cardSurface.toCssHex(),
        surface2 = surfaceContainerHigh.toCssHex(),
        text = onSurface.toCssHex(),
        textMuted = onSurfaceVariant.toCssHex(),
        primary = primary.toCssHex(),
        onPrimary = onPrimary.toCssHex(),
        primaryContainer = primaryContainer.toCssHex(),
        onPrimaryContainer = onPrimaryContainer.toCssHex(),
        secondaryContainer = secondaryContainer.toCssHex(),
        onSecondaryContainer = onSecondaryContainer.toCssHex(),
        border = outlineVariant.toCssHex(),
        ok = (semantic?.success ?: if (isDark) Color(0xFF34D399) else Color(0xFF059669)).toCssHex(),
        warn = (semantic?.warning ?: if (isDark) Color(0xFFFBBF24) else Color(0xFFD97706)).toCssHex(),
        error = error.toCssHex(),
    )
}

private fun Color.toCssHex(): String {
    val rgb = toArgb() and 0x00FFFFFF
    return String.format(Locale.US, "#%06X", rgb)
}
