package app.rho.ui.components.widget

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import app.rho.ui.theme.LocalRhoIsDark
import java.util.Locale

@Composable
fun rememberWidgetThemeTokens(
    bgOverride: Color? = null,
): WidgetThemeTokens {
    val scheme = MaterialTheme.colorScheme
    val isDark = LocalRhoIsDark.current
    return remember(scheme, isDark, bgOverride) {
        scheme.toWidgetThemeTokens(isDark = isDark, bgOverride = bgOverride)
    }
}

fun ColorScheme.toWidgetThemeTokens(
    isDark: Boolean,
    bgOverride: Color? = null,
): WidgetThemeTokens = WidgetThemeTokens(
    isDark = isDark,
    bg = (bgOverride ?: surfaceContainerHighest).toCssHex(),
    surface = surfaceContainerLow.toCssHex(),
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
    ok = if (isDark) "#81C995" else "#1E8E3E",
    warn = if (isDark) "#FDD663" else "#E37400",
    error = error.toCssHex(),
)

private fun Color.toCssHex(): String {
    val rgb = toArgb() and 0x00FFFFFF
    return String.format(Locale.US, "#%06X", rgb)
}
