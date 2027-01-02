package app.rho.ui.motion

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import app.rho.ui.icons.RhoIcons
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.rho.ui.LocalOverlayTransitionSettled
import kotlinx.coroutines.launch

private class SnapshotHolder<T> {
    var last: T? = null
}

/**
 * Vertical reveal/hide for nullable values (banners, error cards, test results, sticky headers).
 * Automatically caches the last non-null value during the exit transition so dismissal never
 * flashes empty content.
 */
@Composable
fun <T : Any> RhoReveal(
    value: T?,
    modifier: Modifier = Modifier,
    resetKey: Any? = Unit,
    expandFrom: Alignment.Vertical = Alignment.Top,
    enterDurationMs: Int = RhoMotion.MEDIUM_MS,
    exitDurationMs: Int = RhoMotion.EXIT_MS,
    label: String = "rho_reveal_value",
    content: @Composable (T) -> Unit,
) {
    val snapshot = remember(resetKey) { SnapshotHolder<T>() }
    if (value != null) {
        snapshot.last = value
    }
    val rendered = value ?: snapshot.last
    AnimatedVisibility(
        visible = value != null,
        enter = RhoMotion.verticalEnter(expandFrom = expandFrom, durationMs = enterDurationMs),
        exit = RhoMotion.verticalExit(shrinkTowards = expandFrom, durationMs = exitDurationMs),
        label = label,
        modifier = modifier,
    ) {
        if (rendered != null) {
            content(rendered)
        }
    }
}

/**
 * Vertical reveal/hide for boolean visibility flags (collapsible panels, conditional form fields).
 */
@Composable
fun RhoReveal(
    visible: Boolean,
    modifier: Modifier = Modifier,
    expandFrom: Alignment.Vertical = Alignment.Top,
    enterDurationMs: Int = RhoMotion.EMPHASIS_MS,
    exitDurationMs: Int = RhoMotion.MEDIUM_MS,
    label: String = "rho_reveal",
    content: @Composable () -> Unit,
) {
    AnimatedVisibility(
        visible = visible,
        enter = RhoMotion.verticalEnter(expandFrom = expandFrom, durationMs = enterDurationMs),
        exit = RhoMotion.verticalExit(shrinkTowards = expandFrom, durationMs = exitDurationMs),
        label = label,
        modifier = modifier,
    ) {
        content()
    }
}

/**
 * Horizontal pill/badge/action reveal for nullable values with automatic exit snapshot caching.
 */
@Composable
fun <T : Any> RhoHorizontalBadgeReveal(
    value: T?,
    modifier: Modifier = Modifier,
    resetKey: Any? = Unit,
    expandFrom: Alignment.Horizontal = Alignment.Start,
    label: String = "rho_badge_value",
    content: @Composable (T) -> Unit,
) {
    val snapshot = remember(resetKey) { SnapshotHolder<T>() }
    if (value != null) {
        snapshot.last = value
    }
    val rendered = value ?: snapshot.last
    AnimatedVisibility(
        visible = value != null,
        enter = RhoMotion.horizontalBadgeEnter(expandFrom = expandFrom),
        exit = RhoMotion.horizontalBadgeExit(shrinkTowards = expandFrom),
        label = label,
        modifier = modifier,
    ) {
        if (rendered != null) {
            content(rendered)
        }
    }
}

/**
 * Horizontal pill/badge/action reveal for boolean visibility flags.
 */
@Composable
fun RhoHorizontalBadgeReveal(
    visible: Boolean,
    modifier: Modifier = Modifier,
    expandFrom: Alignment.Horizontal = Alignment.Start,
    label: String = "rho_badge",
    content: @Composable () -> Unit,
) {
    AnimatedVisibility(
        visible = visible,
        enter = RhoMotion.horizontalBadgeEnter(expandFrom = expandFrom),
        exit = RhoMotion.horizontalBadgeExit(shrinkTowards = expandFrom),
        label = label,
        modifier = modifier,
    ) {
        content()
    }
}

/**
 * Toolbar action button enter/exit transition (fade + micro-scale).
 */
@Composable
fun RhoToolbarActionReveal(
    visible: Boolean,
    modifier: Modifier = Modifier,
    label: String = "rho_toolbar_action",
    content: @Composable () -> Unit,
) {
    AnimatedVisibility(
        visible = visible,
        enter = RhoMotion.toolbarActionEnter(),
        exit = RhoMotion.toolbarActionExit(),
        label = label,
        modifier = modifier,
    ) {
        content()
    }
}

/**
 * Crisp icon crossfade + micro-scale transition for multi-state toolbar/control icons.
 */
@Composable
fun <T> RhoIconCrossfade(
    targetState: T,
    modifier: Modifier = Modifier,
    label: String = "rho_icon_crossfade",
    content: @Composable (T) -> Unit,
) {
    AnimatedContent(
        targetState = targetState,
        transitionSpec = { RhoMotion.iconFadeThroughTransform() },
        label = label,
        modifier = modifier,
    ) { state ->
        content(state)
    }
}

@Immutable
data class RhoToggleIconColors(
    val tint: Color = Color.Unspecified,
    val activeTint: Color = Color.Unspecified,
)

/**
 * Binary toggle icon (e.g. Copy <-> Check, Send <-> Stop, Show <-> Hide) with consistent motion.
 */
@Composable
fun RhoToggleIcon(
    active: Boolean,
    activeIcon: ImageVector,
    inactiveIcon: ImageVector,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    activeContentDescription: String? = contentDescription,
    colors: RhoToggleIconColors = RhoToggleIconColors(),
    label: String = "rho_toggle_icon",
) {
    val defaultTint = LocalContentColor.current
    val resolvedTint = if (colors.tint != Color.Unspecified) colors.tint else defaultTint
    val resolvedActiveTint = if (colors.activeTint != Color.Unspecified) colors.activeTint else resolvedTint
    RhoIconCrossfade(targetState = active, label = label) { isActive ->
        Icon(
            imageVector = if (isActive) activeIcon else inactiveIcon,
            contentDescription = if (isActive) activeContentDescription else contentDescription,
            tint = if (isActive) resolvedActiveTint else resolvedTint,
            modifier = modifier,
        )
    }
}

/**
 * GPU-driven rotating chevron for collapsible sections; reads rotation strictly inside [graphicsLayer].
 */
@Composable
fun RhoExpandChevron(
    expanded: Boolean,
    modifier: Modifier = Modifier,
    contentDescription: String? = if (expanded) "收起" else "展开",
    tint: Color = LocalContentColor.current,
    imageVector: ImageVector = RhoIcons.ChevronDown,
    collapsedDegrees: Float = 0f,
    expandedDegrees: Float = 180f,
) {
    val rotation = animateFloatAsState(
        targetValue = if (expanded) expandedDegrees else collapsedDegrees,
        animationSpec = tween(durationMillis = RhoMotion.MEDIUM_MS, easing = RhoMotion.StandardEasing),
        label = "rho_expand_chevron",
    )
    Icon(
        imageVector = imageVector,
        contentDescription = contentDescription,
        tint = tint,
        modifier = modifier.graphicsLayer { rotationZ = rotation.value },
    )
}

/**
 * Standard collapsible section (clickable title row + rotating chevron + smooth vertical reveal body).
 */
@Composable
fun RhoCollapsibleSection(
    title: String,
    expanded: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
    titleColor: Color = MaterialTheme.colorScheme.onSurface,
    content: @Composable () -> Unit,
) {
    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onToggle)
                .padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = titleColor,
            )
            RhoExpandChevron(
                expanded = expanded,
                contentDescription = if (expanded) "收起$title" else "展开$title",
                tint = titleColor,
            )
        }
        RhoReveal(visible = expanded, label = "rho_collapsible_$title") {
            content()
        }
    }
}

/**
 * Directional horizontal slide + fade container for tabbed/segmented content keyed by an enum.
 */
@Composable
fun <E : Enum<E>> RhoTabContent(
    targetState: E,
    modifier: Modifier = Modifier,
    label: String = "rho_tab_content",
    content: @Composable (E) -> Unit,
) {
    AnimatedContent(
        targetState = targetState,
        transitionSpec = {
            RhoMotion.tabSlideTransform(forward = targetState.ordinal >= initialState.ordinal)
        },
        label = label,
        modifier = modifier,
    ) { tab ->
        content(tab)
    }
}

/**
 * Smooth fade + height transition for multi-stage states (loading / empty / error / content).
 */
@Composable
fun <T> RhoStateContent(
    targetState: T,
    modifier: Modifier = Modifier,
    clip: Boolean = true,
    label: String = "rho_state_content",
    content: @Composable (T) -> Unit,
) {
    AnimatedContent(
        targetState = targetState,
        transitionSpec = { RhoMotion.stateContentTransform(clip = clip) },
        label = label,
        modifier = modifier,
    ) { state ->
        content(state)
    }
}

/**
 * Fullscreen modal shell with synchronized open/close fade + micro-scale animation and back handling.
 * Safe for hosting [androidx.compose.ui.viewinterop.AndroidView] (e.g. ExoPlayer/WebView) because
 * animation values are applied via [graphicsLayer] rather than detaching layout nodes mid-transition.
 */
@Composable
fun RhoFullscreenModal(
    onDismiss: () -> Unit,
    onBeforeClose: () -> Unit = {},
    enterDurationMs: Int = RhoMotion.MEDIUM_MS,
    exitDurationMs: Int = RhoMotion.EXIT_MS,
    content: @Composable (requestClose: () -> Unit, openProgress: State<Float>) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val openProgress = remember { Animatable(0f) }
    var isClosing by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        openProgress.animateTo(
            targetValue = 1f,
            animationSpec = tween(durationMillis = enterDurationMs, easing = RhoMotion.StandardEasing),
        )
    }

    val requestClose: () -> Unit = {
        if (!isClosing) {
            isClosing = true
            onBeforeClose()
            scope.launch {
                openProgress.animateTo(
                    targetValue = 0f,
                    animationSpec = tween(durationMillis = exitDurationMs, easing = RhoMotion.StandardEasing),
                )
                onDismiss()
            }
        }
    }

    Dialog(
        onDismissRequest = requestClose,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
            dismissOnClickOutside = false,
            dismissOnBackPress = true,
        ),
    ) {
        BackHandler(enabled = !isClosing) { requestClose() }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer { alpha = openProgress.value },
        ) {
            content(requestClose, openProgress.asState())
        }
    }
}

/**
 * Returns `true` once the enclosing overlay screen has finished its slide-in animation.
 * Use this instead of hardcoded `delay(310L)` before mounting WebViews or heavy highlighters.
 */
@Composable
fun rememberOverlayTransitionSettled(): Boolean = LocalOverlayTransitionSettled.current
