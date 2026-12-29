package app.rho.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

/** Keep the caller's placeholder in place, but don't flash a spinner on cache hits. */
@Composable
internal fun LoadingFeedback(
    label: String,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
    immediate: Boolean = false,
    delayMs: Long = 150L,
) {
    var visible by remember(immediate) { mutableStateOf(immediate) }
    LaunchedEffect(immediate, delayMs) {
        if (immediate) return@LaunchedEffect
        delay(delayMs)
        visible = true
    }
    AnimatedVisibility(visible, modifier = modifier, enter = fadeIn(tween(120))) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CircularProgressIndicator(
                modifier = Modifier.size(18.dp).semantics { if (compact) contentDescription = label },
                strokeWidth = 2.dp,
            )
            if (!compact) {
                Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
internal fun RetryFeedback(label: String, onRetry: () -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(label, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
        IconButton(onClick = onRetry) {
            Icon(Icons.Outlined.Refresh, contentDescription = "重试")
        }
    }
}

@Composable
internal fun RefreshProgress(loading: Boolean, modifier: Modifier = Modifier) {
    var visible by remember(loading) { mutableStateOf(false) }
    LaunchedEffect(loading) {
        if (loading) {
            delay(150)
            visible = true
        }
    }
    AnimatedVisibility(visible, modifier, enter = fadeIn(tween(120)), exit = fadeOut(tween(100))) {
        LinearProgressIndicator(Modifier.fillMaxWidth())
    }
}
