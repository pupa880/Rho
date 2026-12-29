package app.rho.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import app.rho.ui.motion.RhoMotion
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import kotlin.math.roundToInt
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

internal val NAV_SLIDE_EASING = RhoMotion.NavEasing
internal const val NAV_PUSH_MS = RhoMotion.NAV_PUSH_MS
internal const val NAV_POP_MS = RhoMotion.NAV_POP_MS
internal const val NAV_PARALLAX_FRACTION = -0.25f
internal const val NAV_SCRIM_ALPHA = 0.14f
internal const val NAV_PREDICTIVE_BACK_MAX_DRAG = 0.55f

/**
 * Emits `true` once the enclosing overlay screen has finished its initial slide-in transition
 * (defaults to `true` when rendered outside [OverlayNavigationHost]).
 * Child screens can defer heavy WebView / syntax-highlight layout on this signal instead of
 * hardcoding a fixed delay, automatically respecting system animation scale settings.
 */
internal val LocalOverlayTransitionSettled = compositionLocalOf { true }

/**
 * Coordinates interactive predictive-back drag progress between [MainActivity] and
 * [OverlayNavigationHost] strictly in graphicsLayer / draw phases with zero recompositions.
 */
@Stable
internal class OverlayPredictiveBackState {
    /** Raw predictive-back gesture progress in `0f..1f`. */
    val progress = Animatable(0f)

    /** Effective horizontal drag fraction applied to the topmost overlay layer (`0f..0.55f`). */
    val dragFraction: Float
        get() = (progress.value * NAV_PREDICTIVE_BACK_MAX_DRAG).coerceIn(0f, 0.85f)

    internal var pendingCommittedDragFraction: Float = 0f
}

@Stable
private class OverlayLayerEntry(
    val id: Long,
    val screen: RhoScreen,
    initialSlideFraction: Float,
) {
    /** 1f = offscreen right, 0f = active foreground, -0.25f = parallax covered underneath. */
    val slideFraction = Animatable(initialSlideFraction)
    val scrimAlpha = Animatable(0f)
    var isSettled by mutableStateOf(initialSlideFraction == 0f)
    var pendingExitDragFraction: Float = 0f
    var pendingRevealDragFraction: Float = 0f
}

private class OverlayStackSyncState {
    private var nextId: Long = 1L
    private var lastSyncedStack: List<RhoScreen> = emptyList()
    var activeEntries: List<OverlayLayerEntry> = emptyList()
        private set
    val uncommittedExits = ArrayList<OverlayLayerEntry>()

    fun sync(targetStack: List<RhoScreen>, committedDragFraction: Float = 0f) {
        if (targetStack == lastSyncedStack) return
        val prev = activeEntries
        var commonPrefix = 0
        val minSize = minOf(prev.size, targetStack.size)
        while (commonPrefix < minSize && prev[commonPrefix].screen == targetStack[commonPrefix]) {
            commonPrefix++
        }

        val removedCount = prev.size - commonPrefix
        if (removedCount > 0) {
            // Only the topmost removed screen is visible during slide-out; drop covered ones immediately.
            val topRemoved = prev.last()
            if (committedDragFraction > 0.001f) {
                topRemoved.pendingExitDragFraction = committedDragFraction
            }
            if (topRemoved !in uncommittedExits) {
                uncommittedExits.add(topRemoved)
            }
        }

        val nextActive = ArrayList<OverlayLayerEntry>(targetStack.size)
        for (i in 0 until commonPrefix) {
            nextActive.add(prev[i])
        }
        if (removedCount > 0 && committedDragFraction > 0.001f && commonPrefix > 0 && commonPrefix == targetStack.size) {
            nextActive.lastOrNull()?.pendingRevealDragFraction = committedDragFraction
        }
        for (i in commonPrefix until targetStack.size) {
            val isTopNew = i == targetStack.lastIndex
            nextActive.add(
                OverlayLayerEntry(
                    id = nextId++,
                    screen = targetStack[i],
                    initialSlideFraction = if (isTopNew) 1f else NAV_PARALLAX_FRACTION,
                )
            )
        }

        activeEntries = nextActive
        lastSyncedStack = targetStack
    }
}

/**
 * Retains every active overlay screen in the navigation back stack so pushing child pages
 * (e.g. Settings -> Tools -> Connectors -> Detail) never destroys parent screens or loses
 * their scroll state, eliminating pop-time full recomposition jank.
 *
 * Slide, parallax, scrim, predictive-back drag, and edge-shadow animations are read strictly in
 * [graphicsLayer] and draw phases so transitions stay on the GPU without recomposing screen subtrees.
 */
@Composable
internal fun OverlayNavigationHost(
    overlayStack: List<RhoScreen>,
    predictiveBackState: OverlayPredictiveBackState = remember { OverlayPredictiveBackState() },
    modifier: Modifier = Modifier,
    content: @Composable (RhoScreen) -> Unit,
) {
    val syncState = remember { OverlayStackSyncState() }
    val exitingEntries = remember { mutableStateListOf<OverlayLayerEntry>() }

    syncState.sync(overlayStack, predictiveBackState.pendingCommittedDragFraction)
    if (predictiveBackState.pendingCommittedDragFraction > 0f && syncState.uncommittedExits.isNotEmpty()) {
        predictiveBackState.pendingCommittedDragFraction = 0f
    }
    val activeEntries = syncState.activeEntries
    val pendingExitsSnapshot = if (syncState.uncommittedExits.isNotEmpty()) {
        syncState.uncommittedExits.toList()
    } else {
        emptyList()
    }

    LaunchedEffect(overlayStack) {
        predictiveBackState.pendingCommittedDragFraction = 0f
        if (syncState.uncommittedExits.isNotEmpty()) {
            for (entry in syncState.uncommittedExits) {
                if (entry !in exitingEntries) {
                    exitingEntries.add(entry)
                }
            }
            syncState.uncommittedExits.clear()
        }
    }

    val visibleEntries = buildList(activeEntries.size + exitingEntries.size + pendingExitsSnapshot.size) {
        addAll(activeEntries)
        for (exiting in exitingEntries) {
            if (exiting !in activeEntries) add(exiting)
        }
        for (pending in pendingExitsSnapshot) {
            if (pending !in activeEntries && pending !in exitingEntries) add(pending)
        }
    }

    Box(modifier = modifier.fillMaxSize()) {
        val topActiveEntry = activeEntries.lastOrNull()
        val topActiveId = topActiveEntry?.id
        val secondTopActiveId = if (activeEntries.size >= 2) activeEntries[activeEntries.lastIndex - 1].id else null
        val hasExiting = exitingEntries.isNotEmpty() || pendingExitsSnapshot.isNotEmpty()
        for (entry in visibleEntries) {
            val isExiting = entry.id != topActiveId && activeEntries.none { it.id == entry.id }
            val isCovered = !isExiting && entry.id != topActiveId
            val isTopActive = !isExiting && entry.id == topActiveId
            val isImmediateUnderlay = !isExiting && entry.id == secondTopActiveId
            key(entry.id) {
                OverlayLayerContainer(
                    entry = entry,
                    topActiveEntry = topActiveEntry,
                    hasExiting = hasExiting,
                    isExiting = isExiting,
                    isCovered = isCovered,
                    isTopActive = isTopActive,
                    isImmediateUnderlay = isImmediateUnderlay,
                    predictiveBackState = predictiveBackState,
                    onExitFinished = { exitingEntries.remove(entry) },
                ) {
                    content(entry.screen)
                }
            }
        }
    }
}

@Composable
private fun OverlayLayerContainer(
    entry: OverlayLayerEntry,
    topActiveEntry: OverlayLayerEntry?,
    hasExiting: Boolean,
    isExiting: Boolean,
    isCovered: Boolean,
    isTopActive: Boolean,
    isImmediateUnderlay: Boolean,
    predictiveBackState: OverlayPredictiveBackState,
    onExitFinished: () -> Unit,
    content: @Composable () -> Unit,
) {
    LaunchedEffect(entry.id, isExiting, isCovered) {
        when {
            isExiting -> {
                val handoff = entry.pendingExitDragFraction
                if (handoff > 0.001f) {
                    entry.pendingExitDragFraction = 0f
                    entry.slideFraction.snapTo(handoff)
                }
                val remaining = (1f - entry.slideFraction.value).coerceIn(0.15f, 1f)
                val durationMs = (NAV_POP_MS * remaining).roundToInt().coerceAtLeast(110)
                entry.slideFraction.animateTo(
                    targetValue = 1f,
                    animationSpec = tween(durationMillis = durationMs, easing = NAV_SLIDE_EASING),
                )
                onExitFinished()
            }
            isCovered -> {
                coroutineScope {
                    launch {
                        entry.slideFraction.animateTo(
                            targetValue = NAV_PARALLAX_FRACTION,
                            animationSpec = tween(durationMillis = NAV_PUSH_MS, easing = NAV_SLIDE_EASING),
                        )
                    }
                    launch {
                        entry.scrimAlpha.animateTo(
                            targetValue = NAV_SCRIM_ALPHA,
                            animationSpec = tween(durationMillis = NAV_PUSH_MS, easing = NAV_SLIDE_EASING),
                        )
                    }
                }
            }
            else -> {
                val revealHandoff = entry.pendingRevealDragFraction
                if (revealHandoff > 0.001f) {
                    entry.pendingRevealDragFraction = 0f
                    entry.slideFraction.snapTo(NAV_PARALLAX_FRACTION * (1f - revealHandoff))
                    entry.scrimAlpha.snapTo(NAV_SCRIM_ALPHA * (1f - revealHandoff))
                }
                val isReturningFromCovered = entry.slideFraction.value < 0f
                val baseDuration = if (isReturningFromCovered) NAV_POP_MS else NAV_PUSH_MS
                val remainingRatio = if (isReturningFromCovered) {
                    (entry.slideFraction.value / NAV_PARALLAX_FRACTION).coerceIn(0.25f, 1f)
                } else {
                    1f
                }
                val durationMs = (baseDuration * remainingRatio).roundToInt().coerceAtLeast(110)
                coroutineScope {
                    launch {
                        entry.slideFraction.animateTo(
                            targetValue = 0f,
                            animationSpec = tween(durationMillis = durationMs, easing = NAV_SLIDE_EASING),
                        )
                    }
                    launch {
                        entry.scrimAlpha.animateTo(
                            targetValue = 0f,
                            animationSpec = tween(durationMillis = durationMs, easing = NAV_SLIDE_EASING),
                        )
                    }
                }
                entry.isSettled = true
            }
        }
    }

    val swallowTouchesModifier = if (isExiting) {
        Modifier.pointerInput(Unit) {
            awaitPointerEventScope {
                while (true) {
                    awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
                }
            }
        }
    } else {
        Modifier
    }

    val edgeShadowBrush = remember {
        Brush.horizontalGradient(
            colors = listOf(Color.Transparent, Color.Black.copy(alpha = 0.14f)),
        )
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .zIndex(entry.id.toFloat())
            .drawWithContent {
                // Skip drawing layers completely occluded by an opaque foreground screen to avoid
                // multi-layer full-screen overdraw while preserving scroll and remembered state.
                val shouldDraw = when {
                    isTopActive || isExiting -> true
                    !isImmediateUnderlay -> false
                    hasExiting -> true
                    predictiveBackState.dragFraction > 0.001f -> true
                    else -> (topActiveEntry?.slideFraction?.value ?: 0f) > 0.001f
                }
                if (shouldDraw) {
                    drawContent()
                }
            }
            .graphicsLayer {
                val drag = predictiveBackState.dragFraction
                val effectiveFraction = when {
                    isTopActive && drag > 0.001f -> (entry.slideFraction.value + drag).coerceIn(0f, 1f)
                    isImmediateUnderlay && drag > 0.001f -> entry.slideFraction.value * (1f - drag)
                    else -> entry.slideFraction.value
                }
                translationX = size.width * effectiveFraction
            }
            .then(swallowTouchesModifier),
    ) {
        // Lightweight sibling edge-shadow strip so sliding never invalidates the screen's draw pass.
        Spacer(
            modifier = Modifier
                .width(14.dp)
                .fillMaxHeight()
                .graphicsLayer {
                    translationX = -size.width
                    val drag = if (isTopActive) predictiveBackState.dragFraction else 0f
                    val fraction = (entry.slideFraction.value + drag).coerceIn(-1f, 1f)
                    alpha = if (fraction > 0.001f && fraction < 0.999f) {
                        (1f - fraction).coerceIn(0f, 1f)
                    } else {
                        0f
                    }
                }
                .drawBehind {
                    drawRect(brush = edgeShadowBrush)
                },
        )

        Surface(
            color = MaterialTheme.colorScheme.background,
            shadowElevation = 0.dp,
            modifier = Modifier
                .fillMaxSize()
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {},
                ),
        ) {
            CompositionLocalProvider(LocalOverlayTransitionSettled provides entry.isSettled) {
                content()
            }
        }

        // Sibling scrim drawn in its own layer so animating alpha never re-records the covered screen.
        Spacer(
            modifier = Modifier
                .fillMaxSize()
                .drawBehind {
                    val drag = if (isImmediateUnderlay) predictiveBackState.dragFraction else 0f
                    val alpha = entry.scrimAlpha.value * (1f - drag)
                    if (alpha > 0.001f) {
                        drawRect(Color.Black.copy(alpha = alpha))
                    }
                },
        )
    }
}
