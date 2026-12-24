package app.rho.ui.screens.chat

import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.imeAnimationTarget
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Dp
import app.rho.ui.components.EditorKeyboardGap
import app.rho.ui.components.widget.WidgetTouchWebView
import app.rho.ui.components.widget.WidgetWebViewPool
import kotlin.coroutines.resume
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.suspendCancellableCoroutine

// Observe unclaimed taps without consuming gestures needed by the list, text selection or widgets.
internal fun Modifier.onChatBackgroundTap(onTap: () -> Unit) = pointerInput(onTap) {
    awaitEachGesture {
        val down = awaitFirstDown()
        val up = waitForUpOrCancellation() ?: return@awaitEachGesture
        if (up.id == down.id && up.uptimeMillis - down.uptimeMillis < viewConfiguration.longPressTimeoutMillis &&
            (up.position - down.position).getDistance() < viewConfiguration.touchSlop
        ) onTap()
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun rememberWidgetImeHeight(
    list: LazyListState,
    pool: WidgetWebViewPool,
    foreground: Boolean,
): Dp {
    val view = LocalView.current
    val density = LocalDensity.current
    val target = WindowInsets.imeAnimationTarget
    var height by remember(list) { mutableIntStateOf(0) }
    LaunchedEffect(list, pool, foreground, view, density, target) {
        if (!foreground) {
            height = 0
            return@LaunchedEffect
        }
        // Reserve scroll range for the last item without recomposing on every IME animation frame.
        snapshotFlow { target.getBottom(density) to pool.editorFocusVersion }.collectLatest { (bottom, _) ->
            val widget = view.findFocus() as? WidgetTouchWebView
            height = if (widget != null) bottom else 0
            if (bottom <= 0 || widget == null) return@collectLatest

            val editorBottom = widget.focusedEditorBottom() ?: return@collectLatest
            if (!widget.isAttachedToWindow || !widget.hasFocus() || list.isScrollInProgress) return@collectLatest
            val location = IntArray(2)
            widget.getLocationInWindow(location)
            val keyboardTop = view.rootView.height - bottom
            val gap = with(density) { EditorKeyboardGap.toPx() }
            val delta = location[1] + editorBottom + gap - keyboardTop
            if (delta > 0f) list.animateScrollBy(delta, tween(200))
        }
    }
    return with(density) { height.toDp() }
}

// Read only geometry. The ratio maps CSS pixels to the live WebView, including page scaling.
private suspend fun WidgetTouchWebView.focusedEditorBottom(): Float? = suspendCancellableCoroutine { result ->
    evaluateJavascript(
        """(function() {
          var el = document.activeElement;
          if (!el || !(el.matches('input, textarea') || el.isContentEditable)) return null;
          return el.getBoundingClientRect().bottom / window.innerHeight;
        })()""",
    ) { value ->
        val fraction = value?.toFloatOrNull()?.takeIf { it in 0f..1f }
        result.resume(fraction?.times(height))
    }
}
