package app.rho.ui.components

import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.ContentCopy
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

@Composable
internal fun CopyIconButton(
    onCopy: () -> Unit,
    contentDescription: String,
    modifier: Modifier = Modifier,
    key: Any? = Unit,
    enabled: Boolean = true,
    iconSize: Dp = 24.dp,
    tint: Color = LocalContentColor.current,
    activeTint: Color = tint,
    label: String = "copy_icon",
) {
    val feedback = rememberCopyFeedback(key)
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
            activeIcon = Icons.Outlined.Check,
            inactiveIcon = Icons.Outlined.ContentCopy,
            contentDescription = contentDescription,
            activeContentDescription = "已复制",
            tint = tint,
            activeTint = activeTint,
            modifier = Modifier.size(iconSize),
            label = label,
        )
    }
}
