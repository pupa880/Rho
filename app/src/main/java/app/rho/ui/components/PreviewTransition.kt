package app.rho.ui.components

import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector

internal const val PREVIEW_ENTER_DURATION_MS = 220
internal const val PREVIEW_EXIT_DURATION_MS = 160
internal const val PREVIEW_COLOR_DURATION_MS = 200
internal const val PREVIEW_UNDERLAY_HOLD_MS = 240L

internal val PREVIEW_COLOR_ANIM_SPEC = tween<Color>(
    durationMillis = PREVIEW_COLOR_DURATION_MS,
    easing = FastOutSlowInEasing,
)

/**
 * M3 Fade-Through enter transition for overlay layers (e.g. code overlay above a live WebView).
 */
internal fun previewFadeThroughEnter(): EnterTransition =
    fadeIn(animationSpec = tween(durationMillis = PREVIEW_ENTER_DURATION_MS, easing = FastOutSlowInEasing)) +
        scaleIn(
            initialScale = 0.96f,
            animationSpec = tween(durationMillis = PREVIEW_ENTER_DURATION_MS, easing = FastOutSlowInEasing),
        )

/**
 * M3 Fade-Through exit transition for overlay layers.
 */
internal fun previewFadeThroughExit(): ExitTransition =
    fadeOut(animationSpec = tween(durationMillis = PREVIEW_EXIT_DURATION_MS, easing = FastOutSlowInEasing)) +
        scaleOut(
            targetScale = 0.96f,
            animationSpec = tween(durationMillis = PREVIEW_EXIT_DURATION_MS, easing = FastOutSlowInEasing),
        )

/**
 * M3 Fade-Through transform for non-WebView preview/source cards (static SVG, LaTeX).
 */
internal fun previewFadeThroughContentTransform(): ContentTransform =
    ContentTransform(
        targetContentEnter = fadeIn(
            animationSpec = tween(
                durationMillis = PREVIEW_ENTER_DURATION_MS,
                delayMillis = 40,
                easing = FastOutSlowInEasing,
            ),
        ) + scaleIn(
            initialScale = 0.96f,
            animationSpec = tween(
                durationMillis = PREVIEW_ENTER_DURATION_MS,
                delayMillis = 40,
                easing = FastOutSlowInEasing,
            ),
        ),
        initialContentExit = fadeOut(
            animationSpec = tween(durationMillis = 140, easing = FastOutSlowInEasing),
        ) + scaleOut(
            targetScale = 0.96f,
            animationSpec = tween(durationMillis = 140, easing = FastOutSlowInEasing),
        ),
        sizeTransform = SizeTransform(clip = true) { _, _ ->
            tween(durationMillis = PREVIEW_ENTER_DURATION_MS, easing = FastOutSlowInEasing)
        },
    )

/**
 * Crisp fade + micro-scale transition for toolbar toggle icons.
 */
internal fun previewIconFadeThroughTransform(): ContentTransform =
    ContentTransform(
        targetContentEnter = fadeIn(
            animationSpec = tween(durationMillis = 170, easing = FastOutSlowInEasing),
        ) + scaleIn(
            initialScale = 0.84f,
            animationSpec = tween(durationMillis = 170, easing = FastOutSlowInEasing),
        ),
        initialContentExit = fadeOut(
            animationSpec = tween(durationMillis = 110, easing = FastOutSlowInEasing),
        ) + scaleOut(
            targetScale = 0.84f,
            animationSpec = tween(durationMillis = 110, easing = FastOutSlowInEasing),
        ),
        sizeTransform = SizeTransform(clip = false) { _, _ -> snap() },
    )

internal fun previewToolbarActionEnter(): EnterTransition =
    fadeIn(animationSpec = tween(durationMillis = 160, easing = FastOutSlowInEasing)) +
        scaleIn(
            initialScale = 0.84f,
            animationSpec = tween(durationMillis = 160, easing = FastOutSlowInEasing),
        )

internal fun previewToolbarActionExit(): ExitTransition =
    fadeOut(animationSpec = tween(durationMillis = 120, easing = FastOutSlowInEasing)) +
        scaleOut(
            targetScale = 0.84f,
            animationSpec = tween(durationMillis = 120, easing = FastOutSlowInEasing),
        )

/**
 * Smooth vertical height interpolation for preview/source cards that host an AndroidView/WebView
 * outside Crossfade/AnimatedContent; disable while streaming to avoid per-token layout churn.
 */
internal fun Modifier.previewHeightTransition(enabled: Boolean = true): Modifier =
    clipToBounds().then(
        if (enabled) {
            Modifier.animateContentSize(
                animationSpec = tween(
                    durationMillis = PREVIEW_ENTER_DURATION_MS,
                    easing = FastOutSlowInEasing,
                ),
            )
        } else {
            Modifier
        },
    )

/**
 * Standard vertical expand + fade-in transition for collapsible sections, banners, and activity previews.
 */
internal fun verticalRevealEnter(
    expandFrom: Alignment.Vertical = Alignment.Top,
    durationMs: Int = PREVIEW_ENTER_DURATION_MS,
): EnterTransition =
    expandVertically(
        animationSpec = tween(durationMillis = durationMs, easing = FastOutSlowInEasing),
        expandFrom = expandFrom,
    ) + fadeIn(
        animationSpec = tween(
            durationMillis = (durationMs * 0.8f).toInt().coerceAtLeast(120),
            easing = FastOutSlowInEasing,
        ),
    )

/**
 * Standard vertical shrink + fade-out transition for collapsible sections, banners, and activity previews.
 */
internal fun verticalRevealExit(
    shrinkTowards: Alignment.Vertical = Alignment.Top,
    durationMs: Int = PREVIEW_ENTER_DURATION_MS,
): ExitTransition =
    shrinkVertically(
        animationSpec = tween(durationMillis = durationMs, easing = FastOutSlowInEasing),
        shrinkTowards = shrinkTowards,
    ) + fadeOut(
        animationSpec = tween(
            durationMillis = (durationMs * 0.68f).toInt().coerceAtLeast(110),
            easing = FastOutSlowInEasing,
        ),
    )

/**
 * Horizontal expand + fade + micro-scale transition for toolbar pills, badges, and dual action buttons.
 */
internal fun horizontalBadgeEnter(
    expandFrom: Alignment.Horizontal = Alignment.Start,
    durationMs: Int = 180,
): EnterTransition =
    expandHorizontally(
        animationSpec = tween(durationMillis = durationMs, easing = FastOutSlowInEasing),
        expandFrom = expandFrom,
    ) + fadeIn(
        animationSpec = tween(durationMillis = (durationMs * 0.85f).toInt(), easing = FastOutSlowInEasing),
    ) + scaleIn(
        initialScale = 0.88f,
        animationSpec = tween(durationMillis = durationMs, easing = FastOutSlowInEasing),
    )

internal fun horizontalBadgeExit(
    shrinkTowards: Alignment.Horizontal = Alignment.Start,
    durationMs: Int = 150,
): ExitTransition =
    shrinkHorizontally(
        animationSpec = tween(durationMillis = durationMs, easing = FastOutSlowInEasing),
        shrinkTowards = shrinkTowards,
    ) + fadeOut(
        animationSpec = tween(durationMillis = (durationMs * 0.75f).toInt(), easing = FastOutSlowInEasing),
    ) + scaleOut(
        targetScale = 0.88f,
        animationSpec = tween(durationMillis = durationMs, easing = FastOutSlowInEasing),
    )

/**
 * Subtle directional slide + fade transition for horizontal tab and segmented-control switches.
 */
internal fun tabHorizontalSlideTransform(
    forward: Boolean,
    durationMs: Int = 200,
): ContentTransform {
    val enterOffset: (Int) -> Int = { fullWidth -> if (forward) fullWidth / 10 else -fullWidth / 10 }
    val exitOffset: (Int) -> Int = { fullWidth -> if (forward) -fullWidth / 12 else fullWidth / 12 }
    return ContentTransform(
        targetContentEnter = slideInHorizontally(
            animationSpec = tween(durationMillis = durationMs, easing = FastOutSlowInEasing),
            initialOffsetX = enterOffset,
        ) + fadeIn(
            animationSpec = tween(durationMillis = (durationMs * 0.85f).toInt(), easing = FastOutSlowInEasing),
        ),
        initialContentExit = slideOutHorizontally(
            animationSpec = tween(durationMillis = (durationMs * 0.8f).toInt(), easing = FastOutSlowInEasing),
            targetOffsetX = exitOffset,
        ) + fadeOut(
            animationSpec = tween(durationMillis = (durationMs * 0.65f).toInt(), easing = FastOutSlowInEasing),
        ),
        sizeTransform = SizeTransform(clip = false) { _, _ ->
            tween(durationMillis = durationMs, easing = FastOutSlowInEasing)
        },
    )
}

/**
 * Shared GPU-driven rotating chevron for collapsible sections so expand/collapse indicators
 * rotate smoothly without recomposing parent rows.
 */
@Composable
internal fun RotatingExpandChevron(
    expanded: Boolean,
    modifier: Modifier = Modifier,
    contentDescription: String? = null,
    tint: Color = LocalContentColor.current,
    imageVector: ImageVector = Icons.Outlined.ExpandMore,
    collapsedDegrees: Float = 0f,
    expandedDegrees: Float = 180f,
) {
    val rotation = animateFloatAsState(
        targetValue = if (expanded) expandedDegrees else collapsedDegrees,
        animationSpec = tween(durationMillis = 200, easing = FastOutSlowInEasing),
        label = "expand_chevron_rotation",
    )
    Icon(
        imageVector = imageVector,
        contentDescription = contentDescription,
        tint = tint,
        modifier = modifier.graphicsLayer { rotationZ = rotation.value },
    )
}
