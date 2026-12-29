package app.rho.ui.motion

import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.FiniteAnimationSpec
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
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color

/**
 * Single source of truth for Rho's UI motion tokens, timing, easing, and reusable transition specs.
 *
 * Prefer the semantic composables in `RhoMotionComponents.kt` (`RhoReveal`, `RhoCollapsibleSection`,
 * `RhoToggleIcon`, `RhoIconCrossfade`, `RhoTabContent`, `RhoStateContent`, `RhoFullscreenModal`)
 * over hand-wiring raw `AnimatedVisibility`/`AnimatedContent` calls in screens.
 */
object RhoMotion {
    const val SHORT_MS = 150
    const val MEDIUM_MS = 200
    const val EMPHASIS_MS = 220
    const val EXIT_MS = 160
    const val NAV_PUSH_MS = 300
    const val NAV_POP_MS = 280
    const val UNDERLAY_HOLD_MS = 240L

    val StandardEasing: Easing = FastOutSlowInEasing
    val NavEasing: Easing = CubicBezierEasing(0.2f, 0f, 0f, 1f)

    val ColorSpec: FiniteAnimationSpec<Color> = tween(
        durationMillis = MEDIUM_MS,
        easing = StandardEasing,
    )

    fun verticalEnter(
        expandFrom: Alignment.Vertical = Alignment.Top,
        durationMs: Int = EMPHASIS_MS,
    ): EnterTransition =
        expandVertically(
            animationSpec = tween(durationMillis = durationMs, easing = StandardEasing),
            expandFrom = expandFrom,
        ) + fadeIn(
            animationSpec = tween(
                durationMillis = (durationMs * 0.8f).toInt().coerceAtLeast(120),
                easing = StandardEasing,
            ),
        )

    fun verticalExit(
        shrinkTowards: Alignment.Vertical = Alignment.Top,
        durationMs: Int = EMPHASIS_MS,
    ): ExitTransition =
        shrinkVertically(
            animationSpec = tween(durationMillis = durationMs, easing = StandardEasing),
            shrinkTowards = shrinkTowards,
        ) + fadeOut(
            animationSpec = tween(
                durationMillis = (durationMs * 0.68f).toInt().coerceAtLeast(110),
                easing = StandardEasing,
            ),
        )

    fun horizontalBadgeEnter(
        expandFrom: Alignment.Horizontal = Alignment.Start,
        durationMs: Int = 180,
    ): EnterTransition =
        expandHorizontally(
            animationSpec = tween(durationMillis = durationMs, easing = StandardEasing),
            expandFrom = expandFrom,
        ) + fadeIn(
            animationSpec = tween(
                durationMillis = (durationMs * 0.85f).toInt(),
                easing = StandardEasing,
            ),
        ) + scaleIn(
            initialScale = 0.88f,
            animationSpec = tween(durationMillis = durationMs, easing = StandardEasing),
        )

    fun horizontalBadgeExit(
        shrinkTowards: Alignment.Horizontal = Alignment.Start,
        durationMs: Int = SHORT_MS,
    ): ExitTransition =
        shrinkHorizontally(
            animationSpec = tween(durationMillis = durationMs, easing = StandardEasing),
            shrinkTowards = shrinkTowards,
        ) + fadeOut(
            animationSpec = tween(
                durationMillis = (durationMs * 0.75f).toInt(),
                easing = StandardEasing,
            ),
        ) + scaleOut(
            targetScale = 0.88f,
            animationSpec = tween(durationMillis = durationMs, easing = StandardEasing),
        )

    fun fadeThroughEnter(): EnterTransition =
        fadeIn(animationSpec = tween(durationMillis = EMPHASIS_MS, easing = StandardEasing)) +
            scaleIn(
                initialScale = 0.96f,
                animationSpec = tween(durationMillis = EMPHASIS_MS, easing = StandardEasing),
            )

    fun fadeThroughExit(): ExitTransition =
        fadeOut(animationSpec = tween(durationMillis = EXIT_MS, easing = StandardEasing)) +
            scaleOut(
                targetScale = 0.96f,
                animationSpec = tween(durationMillis = EXIT_MS, easing = StandardEasing),
            )

    fun fadeThroughContentTransform(): ContentTransform =
        ContentTransform(
            targetContentEnter = fadeIn(
                animationSpec = tween(
                    durationMillis = EMPHASIS_MS,
                    delayMillis = 40,
                    easing = StandardEasing,
                ),
            ) + scaleIn(
                initialScale = 0.96f,
                animationSpec = tween(
                    durationMillis = EMPHASIS_MS,
                    delayMillis = 40,
                    easing = StandardEasing,
                ),
            ),
            initialContentExit = fadeOut(
                animationSpec = tween(durationMillis = 140, easing = StandardEasing),
            ) + scaleOut(
                targetScale = 0.96f,
                animationSpec = tween(durationMillis = 140, easing = StandardEasing),
            ),
            sizeTransform = SizeTransform(clip = true) { _, _ ->
                tween(durationMillis = EMPHASIS_MS, easing = StandardEasing)
            },
        )

    fun iconFadeThroughTransform(): ContentTransform =
        ContentTransform(
            targetContentEnter = fadeIn(
                animationSpec = tween(durationMillis = 170, easing = StandardEasing),
            ) + scaleIn(
                initialScale = 0.84f,
                animationSpec = tween(durationMillis = 170, easing = StandardEasing),
            ),
            initialContentExit = fadeOut(
                animationSpec = tween(durationMillis = 110, easing = StandardEasing),
            ) + scaleOut(
                targetScale = 0.84f,
                animationSpec = tween(durationMillis = 110, easing = StandardEasing),
            ),
            sizeTransform = SizeTransform(clip = false) { _, _ -> snap() },
        )

    /**
     * Pure crossfade for fixed-height slots (such as the live thinking/tool preview slot) where
     * layout dimensions must never animate or shift across state switches.
     */
    fun fixedSlotCrossfadeTransform(
        enterDurationMs: Int = SHORT_MS,
        exitDurationMs: Int = 110,
    ): ContentTransform =
        ContentTransform(
            targetContentEnter = fadeIn(
                animationSpec = tween(durationMillis = enterDurationMs, easing = StandardEasing),
            ),
            initialContentExit = fadeOut(
                animationSpec = tween(durationMillis = exitDurationMs, easing = StandardEasing),
            ),
            sizeTransform = SizeTransform(clip = false) { _, _ -> snap() },
        )

    fun toolbarActionEnter(): EnterTransition =
        fadeIn(animationSpec = tween(durationMillis = 160, easing = StandardEasing)) +
            scaleIn(
                initialScale = 0.84f,
                animationSpec = tween(durationMillis = 160, easing = StandardEasing),
            )

    fun toolbarActionExit(): ExitTransition =
        fadeOut(animationSpec = tween(durationMillis = 120, easing = StandardEasing)) +
            scaleOut(
                targetScale = 0.84f,
                animationSpec = tween(durationMillis = 120, easing = StandardEasing),
            )

    fun tabSlideTransform(
        forward: Boolean,
        durationMs: Int = MEDIUM_MS,
    ): ContentTransform {
        val enterOffset: (Int) -> Int = { fullWidth -> if (forward) fullWidth / 10 else -fullWidth / 10 }
        val exitOffset: (Int) -> Int = { fullWidth -> if (forward) -fullWidth / 12 else fullWidth / 12 }
        return ContentTransform(
            targetContentEnter = slideInHorizontally(
                animationSpec = tween(durationMillis = durationMs, easing = StandardEasing),
                initialOffsetX = enterOffset,
            ) + fadeIn(
                animationSpec = tween(durationMillis = (durationMs * 0.85f).toInt(), easing = StandardEasing),
            ),
            initialContentExit = slideOutHorizontally(
                animationSpec = tween(durationMillis = (durationMs * 0.8f).toInt(), easing = StandardEasing),
                targetOffsetX = exitOffset,
            ) + fadeOut(
                animationSpec = tween(durationMillis = (durationMs * 0.65f).toInt(), easing = StandardEasing),
            ),
            sizeTransform = SizeTransform(clip = false) { _, _ ->
                tween(durationMillis = durationMs, easing = StandardEasing)
            },
        )
    }

    fun stateContentTransform(
        enterDurationMs: Int = 180,
        exitDurationMs: Int = 140,
        sizeDurationMs: Int = MEDIUM_MS,
        clip: Boolean = true,
    ): ContentTransform =
        ContentTransform(
            targetContentEnter = fadeIn(
                animationSpec = tween(durationMillis = enterDurationMs, easing = StandardEasing),
            ),
            initialContentExit = fadeOut(
                animationSpec = tween(durationMillis = exitDurationMs, easing = StandardEasing),
            ),
            sizeTransform = SizeTransform(clip = clip) { _, _ ->
                tween(durationMillis = sizeDurationMs, easing = StandardEasing)
            },
        )
}

/** Standard list-item placement/fade animation for LazyColumn/LazyRow items. */
fun LazyItemScope.rhoListItemModifier(
    modifier: Modifier = Modifier,
    fadeInDurationMs: Int = 160,
    placementDurationMs: Int = RhoMotion.MEDIUM_MS,
    fadeOutDurationMs: Int = 130,
): Modifier = modifier.animateItem(
    fadeInSpec = tween(durationMillis = fadeInDurationMs, easing = RhoMotion.StandardEasing),
    placementSpec = tween(durationMillis = placementDurationMs, easing = RhoMotion.StandardEasing),
    fadeOutSpec = tween(durationMillis = fadeOutDurationMs, easing = RhoMotion.StandardEasing),
)

/**
 * Smooth vertical height interpolation for preview/source cards that host an AndroidView/WebView
 * outside Crossfade/AnimatedContent; disable while streaming to avoid per-token layout churn.
 */
fun Modifier.rhoPreviewHeightTransition(enabled: Boolean = true): Modifier =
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
