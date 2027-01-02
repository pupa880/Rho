package app.rho.ui.components

import androidx.compose.foundation.layout.size
import app.rho.ui.icons.RhoIcons
import app.rho.ui.theme.RhoThemeTokens
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.rho.ui.motion.RhoToggleIcon
import app.rho.ui.motion.RhoToggleIconColors
import kotlinx.coroutines.delay

internal const val COPY_FEEDBACK_DURATION_MS = 1500L

@Stable
internal class CopyFeedbackState {
    private var trigger by mutableIntStateOf(0)

    val copied: Boolean
        get() = trigger > 0

    internal val resetTrigger: Int
        get() = trigger

    fun markCopied() {
        trigger += 1
    }

    fun reset() {
        trigger = 0
    }
}

/**
 * Tracks temporary "copied" checkmark feedback for copy actions and resets it after
 * [COPY_FEEDBACK_DURATION_MS], restarting the timer when tapped repeatedly.
 */
@Composable
internal fun rememberCopyFeedback(key: Any? = Unit): CopyFeedbackState {
    val state = remember(key) { CopyFeedbackState() }
    val trigger = state.resetTrigger
    LaunchedEffect(state, trigger) {
        if (trigger > 0) {
            delay(COPY_FEEDBACK_DURATION_MS)
            state.reset()
        }
    }
    return state
}

@androidx.compose.runtime.Immutable
internal data class CopyIconStyle(
    val iconSize: Dp = 24.dp,
    val tint: Color = Color.Unspecified,
    val activeTint: Color = Color.Unspecified,
    val label: String = "copy_icon",
)

@Composable
internal fun CopyIconButton(
    onCopy: () -> Unit,
    contentDescription: String,
    modifier: Modifier = Modifier,
    key: Any? = Unit,
    enabled: Boolean = true,
    style: CopyIconStyle = CopyIconStyle(),
) {
    val feedback = rememberCopyFeedback(key)
    val resolvedTint = if (style.tint != Color.Unspecified) style.tint else LocalContentColor.current
    val resolvedActiveTint = if (style.activeTint != Color.Unspecified) style.activeTint else RhoThemeTokens.colors.success
    IconButton(
        onClick = {
            onCopy()
            feedback.markCopied()
        },
        enabled = enabled,
        modifier = modifier,
    ) {
        RhoToggleIcon(
            active = feedback.copied,
            activeIcon = RhoIcons.Check,
            inactiveIcon = RhoIcons.Copy,
            contentDescription = contentDescription,
            activeContentDescription = "已复制",
            colors = RhoToggleIconColors(
                tint = resolvedTint,
                activeTint = resolvedActiveTint,
            ),
            modifier = Modifier.size(style.iconSize),
            label = style.label,
        )
    }
}
