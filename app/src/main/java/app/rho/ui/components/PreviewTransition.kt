package app.rho.ui.components

import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import app.rho.ui.motion.RhoMotion

internal const val PREVIEW_ENTER_DURATION_MS = RhoMotion.EMPHASIS_MS
internal const val PREVIEW_EXIT_DURATION_MS = RhoMotion.EXIT_MS
internal const val PREVIEW_COLOR_DURATION_MS = RhoMotion.MEDIUM_MS
internal const val PREVIEW_UNDERLAY_HOLD_MS = RhoMotion.UNDERLAY_HOLD_MS

internal val PREVIEW_COLOR_ANIM_SPEC = RhoMotion.ColorSpec

/** M3 Fade-Through enter transition for overlay layers (e.g. code overlay above a live WebView). */
internal fun previewFadeThroughEnter(): EnterTransition = RhoMotion.fadeThroughEnter()

/** M3 Fade-Through exit transition for overlay layers. */
internal fun previewFadeThroughExit(): ExitTransition = RhoMotion.fadeThroughExit()

/** M3 Fade-Through transform for non-WebView preview/source cards (static SVG, LaTeX). */
internal fun previewFadeThroughContentTransform(): ContentTransform = RhoMotion.fadeThroughContentTransform()

/** Crisp fade + micro-scale transition for toolbar toggle icons. */
internal fun previewIconFadeThroughTransform(): ContentTransform = RhoMotion.iconFadeThroughTransform()

internal fun previewToolbarActionEnter(): EnterTransition = RhoMotion.toolbarActionEnter()

internal fun previewToolbarActionExit(): ExitTransition = RhoMotion.toolbarActionExit()

/**
 * Smooth vertical height interpolation for preview/source cards that host an AndroidView/WebView
 * outside Crossfade/AnimatedContent; disable while streaming to avoid per-token layout churn.
 */
internal fun Modifier.previewHeightTransition(enabled: Boolean = true): Modifier =
    clipToBounds().then(
        if (enabled) {
            Modifier.animateContentSize(
                animationSpec = tween(
                    durationMillis = RhoMotion.EMPHASIS_MS,
                    easing = RhoMotion.StandardEasing,
                ),
            )
        } else {
            Modifier
        },
    )

/** Standard vertical expand + fade-in transition for collapsible sections, banners, and activity previews. */
internal fun verticalRevealEnter(
    expandFrom: Alignment.Vertical = Alignment.Top,
    durationMs: Int = RhoMotion.EMPHASIS_MS,
): EnterTransition = RhoMotion.verticalEnter(expandFrom = expandFrom, durationMs = durationMs)

/** Standard vertical shrink + fade-out transition for collapsible sections, banners, and activity previews. */
internal fun verticalRevealExit(
    shrinkTowards: Alignment.Vertical = Alignment.Top,
    durationMs: Int = RhoMotion.EMPHASIS_MS,
): ExitTransition = RhoMotion.verticalExit(shrinkTowards = shrinkTowards, durationMs = durationMs)
