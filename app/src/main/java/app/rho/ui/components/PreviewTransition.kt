package app.rho.ui.components

import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.ui.graphics.Color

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
