package app.rho.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

internal val NAV_SLIDE_EASING = CubicBezierEasing(0.2f, 0f, 0f, 1f)
internal const val NAV_PUSH_MS = 300
internal const val NAV_POP_MS = 280
internal const val NAV_PARALLAX_FRACTION = -0.25f
internal const val NAV_SCRIM_ALPHA = 0.14f

@Stable
private class OverlayLayerEntry(
    val id: Long,
    val screen: RhoScreen,
    initialSlideFraction: Float,
) {
    /** 1f = offscreen right, 0f = active foreground, -0.25f = parallax covered underneath. */
    val slideFraction = Animatable(initialSlideFraction)
    val scrimAlpha = Animatable(0f)
}

private class OverlayStackSyncState {
    private var nextId: Long = 1L
    private var lastSyncedStack: List<RhoScreen> = emptyList()
    var activeEntries: List<OverlayLayerEntry> = emptyList()
        private set
    val uncommittedExits = ArrayList<OverlayLayerEntry>()

    fun sync(targetStack: List<RhoScreen>) {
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
            if (topRemoved !in uncommittedExits) {
                uncommittedExits.add(topRemoved)
            }
        }

        val nextActive = ArrayList<OverlayLayerEntry>(targetStack.size)
        for (i in 0 until commonPrefix) {
            nextActive.add(prev[i])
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
 * Slide, parallax, scrim, and edge-shadow animations are read strictly in [graphicsLayer]
 * and draw phases so transitions stay on the GPU without recomposing screen subtrees.
 */
@Composable
internal fun OverlayNavigationHost(
    overlayStack: List<RhoScreen>,
    modifier: Modifier = Modifier,
    content: @Composable (RhoScreen) -> Unit,
) {
    val syncState = remember { OverlayStackSyncState() }
    val exitingEntries = remember { mutableStateListOf<OverlayLayerEntry>() }

    syncState.sync(overlayStack)
    val activeEntries = syncState.activeEntries
    val pendingExitsSnapshot = if (syncState.uncommittedExits.isNotEmpty()) {
        syncState.uncommittedExits.toList()
    } else {
        emptyList()
    }

    LaunchedEffect(overlayStack) {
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
        val topActiveId = activeEntries.lastOrNull()?.id
        for (entry in visibleEntries) {
            val isExiting = entry.id != topActiveId && activeEntries.none { it.id == entry.id }
            val isCovered = !isExiting && entry.id != topActiveId
            key(entry.id) {
                OverlayLayerContainer(
                    entry = entry,
                    isExiting = isExiting,
                    isCovered = isCovered,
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
    isExiting: Boolean,
    isCovered: Boolean,
    onExitFinished: () -> Unit,
    content: @Composable () -> Unit,
) {
    LaunchedEffect(entry.id, isExiting, isCovered) {
        when {
            isExiting -> {
                entry.slideFraction.animateTo(
                    targetValue = 1f,
                    animationSpec = tween(durationMillis = NAV_POP_MS, easing = NAV_SLIDE_EASING),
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
                val isReturningFromCovered = entry.slideFraction.value < 0f
                val durationMs = if (isReturningFromCovered) NAV_POP_MS else NAV_PUSH_MS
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
            .graphicsLayer {
                translationX = size.width * entry.slideFraction.value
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
                    val fraction = entry.slideFraction.value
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
            content()
        }

        // Sibling scrim drawn in its own layer so animating alpha never re-records the covered screen.
        Spacer(
            modifier = Modifier
                .fillMaxSize()
                .drawBehind {
                    val alpha = entry.scrimAlpha.value
                    if (alpha > 0.001f) {
                        drawRect(Color.Black.copy(alpha = alpha))
                    }
                },
        )
    }
}
