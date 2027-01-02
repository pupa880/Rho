package app.rho.ui.components.markdown

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.changedToDownIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.rho.ui.components.RefreshProgress
import app.rho.ui.components.SyntaxHighlighter
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val CODE_FONT_SIZE_SP = 13
private const val CODE_LINE_HEIGHT_SP = 19
internal const val CODE_MAX_VISIBLE_LINES = 10
private val CODE_BODY_PADDING = 12.dp
internal val CODE_UNIFIED_TOP_PADDING = 4.dp

// Unified Atom One Dark surface for all inline fenced code blocks regardless of app theme.
internal val CODE_BLOCK_DARK_BG = Color(0xFF282C34)
internal val CODE_BLOCK_DARK_TEXT = Color(0xFFABB2BF)
internal val CODE_BLOCK_DARK_MUTED = Color(0xFF8E95A4)
internal val CODE_BLOCK_DARK_SCROLLBAR = Color(0x4DABB2BF)

/**
 * Tracks whether the active touch gesture has already scrolled the code block vertically.
 * When locked, hitting either top or bottom boundary within the same drag/fling consumes
 * remaining vertical delta/velocity instead of spilling into the outer chat list.
 * Starting a new gesture when already at the boundary passes through normally.
 */
private class CodeScrollGestureLock {
    var currentGestureId: Int = 0
    var lockedGestureId: Int = -1
    var gestureStartScrollValue: Int = 0
}

internal fun countCodeLines(code: String): Int {
    if (code.isEmpty()) return 0
    var count = 1
    for (ch in code) {
        if (ch == '\n') count++
    }
    return count
}

private fun Modifier.verticalScrollbar(
    scrollState: ScrollState,
    color: Color,
): Modifier = drawWithContent {
    drawContent()
    val maxScroll = scrollState.maxValue
    if (maxScroll <= 0) return@drawWithContent
    val viewportHeight = size.height
    val inset = 6.dp.toPx()
    val trackHeight = (viewportHeight - inset * 2).coerceAtLeast(1f)
    val contentHeight = viewportHeight + maxScroll.toFloat()
    val thumbHeight = (trackHeight * (viewportHeight / contentHeight)).coerceIn(20.dp.toPx(), trackHeight)
    val fraction = scrollState.value.toFloat() / maxScroll.toFloat()
    val thumbTop = inset + (trackHeight - thumbHeight) * fraction
    val barWidth = 3.dp.toPx()
    drawRoundRect(
        color = color,
        topLeft = Offset(size.width - barWidth - 3.dp.toPx(), thumbTop),
        size = Size(barWidth, thumbHeight),
        cornerRadius = CornerRadius(barWidth / 2f, barWidth / 2f),
    )
}

@Composable
internal fun CodeStreamingBadge(
    lineCount: Int,
    tint: Color = MaterialTheme.colorScheme.onSurfaceVariant,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier.padding(end = 8.dp),
    ) {
        CircularProgressIndicator(
            modifier = Modifier.size(12.dp),
            strokeWidth = 1.6.dp,
            color = tint,
        )
        Text(
            text = "生成中 · $lineCount 行",
            style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
            color = tint,
            maxLines = 1,
        )
    }
}

@Immutable
internal data class CodeBodyOptions(
    val isDark: Boolean = true,
    val isStreaming: Boolean = false,
    val textColor: Color = CODE_BLOCK_DARK_TEXT,
    val scrollbarColor: Color = CODE_BLOCK_DARK_SCROLLBAR,
    val fadeColor: Color? = null,
    val topPadding: Dp = CODE_BODY_PADDING,
)

@Composable
internal fun ScrollableCodeBody(
    code: String,
    language: String,
    options: CodeBodyOptions = CodeBodyOptions(),
    onOverflowChanged: ((Boolean) -> Unit)? = null,
) {
    val isDark = options.isDark
    val isStreaming = options.isStreaming
    val textColor = options.textColor
    val scrollbarColor = options.scrollbarColor
    val fadeColor = options.fadeColor
    val topPadding = options.topPadding
    val plain = remember(code) { AnnotatedString(code) }
    // Skip syntax highlighting while streaming to avoid spawning non-cancellable O(N^2) highlight
    // jobs per token and polluting the LRU cache; highlight once when the block finishes.
    val highlighted = if (isStreaming) {
        plain
    } else {
        val cachedHighlight = remember(code, language, isDark) {
            SyntaxHighlighter.getCached(code, language, isDark)
        }
        // Reset only the highlight producer. Scroll and text selection stay attached to the body.
        cachedHighlight ?: key(code, language, isDark) {
            val result by produceState<AnnotatedString?>(null) {
                value = withContext(Dispatchers.Default) { SyntaxHighlighter.highlight(code, language, isDark) }
            }
            result
        }
    }
    val density = LocalDensity.current
    val fallbackMaxViewportHeight = remember(density) {
        with(density) { (CODE_LINE_HEIGHT_SP * (CODE_MAX_VISIBLE_LINES + 0.5f)).sp.toDp() }
    }
    var measuredPeekHeightPx by remember { mutableIntStateOf(0) }
    val isOverflowing = measuredPeekHeightPx > 0
    val maxViewportHeight = if (isOverflowing) {
        with(density) { measuredPeekHeightPx.toDp() }
    } else {
        fallbackMaxViewportHeight
    }
    val vScroll = rememberScrollState()
    val hScroll = rememberScrollState()
    val gestureLock = remember { CodeScrollGestureLock() }
    val verticalBoundaryLock = remember(vScroll, gestureLock) {
        object : NestedScrollConnection {
            override fun onPostScroll(
                consumed: Offset,
                available: Offset,
                source: NestedScrollSource,
            ): Offset {
                if (vScroll.maxValue <= 0) return Offset.Zero
                if (vScroll.value != gestureLock.gestureStartScrollValue || abs(consumed.y) >= 1f) {
                    gestureLock.lockedGestureId = gestureLock.currentGestureId
                }
                return if (gestureLock.lockedGestureId == gestureLock.currentGestureId) {
                    Offset(0f, available.y)
                } else {
                    Offset.Zero
                }
            }

            override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
                if (vScroll.maxValue <= 0) return Velocity.Zero
                val isLocked = gestureLock.lockedGestureId == gestureLock.currentGestureId ||
                    abs(consumed.y) >= 1f
                return if (isLocked) Velocity(0f, available.y) else Velocity.Zero
            }
        }
    }
    var followBottom by remember { mutableStateOf(true) }
    var wasStreaming by remember { mutableStateOf(isStreaming) }
    var userScrolledWhileStreaming by remember { mutableStateOf(false) }

    LaunchedEffect(vScroll, isStreaming) {
        if (!isStreaming) return@LaunchedEffect
        snapshotFlow { Triple(vScroll.isScrollInProgress, vScroll.value, vScroll.maxValue) }
            .collect { (inProgress, value, maxVal) ->
                if (inProgress && value < maxVal) {
                    followBottom = false
                    userScrolledWhileStreaming = true
                }
            }
    }

    LaunchedEffect(isStreaming, vScroll.maxValue, followBottom) {
        if (isStreaming && followBottom && !vScroll.isScrollInProgress && vScroll.maxValue > 0 && vScroll.value != vScroll.maxValue) {
            vScroll.scrollTo(vScroll.maxValue)
        }
    }

    LaunchedEffect(isStreaming) {
        val finishedStreaming = wasStreaming && !isStreaming
        wasStreaming = isStreaming
        if (isStreaming) return@LaunchedEffect
        if (finishedStreaming && !userScrolledWhileStreaming && vScroll.value > 0) {
            vScroll.animateScrollTo(0)
        }
        userScrolledWhileStreaming = false
        followBottom = true
    }

    val currentOnOverflowChanged by rememberUpdatedState(onOverflowChanged)
    val updatePeekHeight: (Int) -> Unit = remember {
        { targetPx ->
            if (measuredPeekHeightPx != targetPx) {
                val wasOverflowing = measuredPeekHeightPx > 0
                measuredPeekHeightPx = targetPx
                val nowOverflowing = targetPx > 0
                if (wasOverflowing != nowOverflowing) {
                    currentOnOverflowChanged?.invoke(nowOverflowing)
                }
            }
        }
    }

    val showBottomFade by remember(vScroll, fadeColor) {
        derivedStateOf { fadeColor != null && isOverflowing && vScroll.value < vScroll.maxValue }
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScrollbar(vScroll, scrollbarColor),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = topPadding, bottom = CODE_BODY_PADDING)
                .heightIn(max = maxViewportHeight)
                .pointerInput(gestureLock, vScroll) {
                    awaitPointerEventScope {
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            val isNewTouchGesture = event.changes.any { it.changedToDownIgnoreConsumed() } &&
                                event.changes.all { it.changedToDownIgnoreConsumed() || !it.pressed }
                            if (isNewTouchGesture || event.type == PointerEventType.Scroll) {
                                gestureLock.currentGestureId++
                                gestureLock.gestureStartScrollValue = vScroll.value
                            }
                        }
                    }
                }
                .nestedScroll(verticalBoundaryLock)
                .verticalScroll(vScroll, enabled = isOverflowing)
                .horizontalScroll(hScroll)
                .padding(horizontal = CODE_BODY_PADDING),
        ) {
            if (isStreaming) {
                CodeBodyText(
                    highlighted = plain,
                    textColor = textColor,
                    onMeasuredPeekHeightPx = updatePeekHeight,
                )
            } else {
                SelectionContainer {
                    Crossfade(
                        targetState = highlighted != null,
                        animationSpec = tween(140),
                        label = "code_highlight",
                    ) { ready ->
                        CodeBodyText(
                            highlighted = if (ready) highlighted ?: plain else plain,
                            textColor = textColor,
                            onMeasuredPeekHeightPx = updatePeekHeight,
                        )
                    }
                }
            }
        }
        if (!isStreaming) RefreshProgress(highlighted == null, Modifier.align(Alignment.TopCenter))
        if (fadeColor != null) {
            val bottomFadeAlpha = animateFloatAsState(
                targetValue = if (showBottomFade) 1f else 0f,
                animationSpec = tween(durationMillis = 150, easing = FastOutSlowInEasing),
                label = "code_bottom_fade",
            )
            val fadeBrush = remember(fadeColor) {
                Brush.verticalGradient(colors = listOf(Color.Transparent, fadeColor))
            }
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .height(24.dp)
                    .graphicsLayer { alpha = bottomFadeAlpha.value }
                    .background(fadeBrush),
            )
        }
    }
}

@Composable
private fun CodeBodyText(
    highlighted: AnnotatedString,
    textColor: Color,
    onMeasuredPeekHeightPx: (Int) -> Unit,
) {
    Text(
        text = highlighted,
        style = TextStyle(
            fontFamily = FontFamily.Monospace,
            fontSize = CODE_FONT_SIZE_SP.sp,
            lineHeight = CODE_LINE_HEIGHT_SP.sp,
        ),
        softWrap = false,
        color = textColor,
        onTextLayout = { layout ->
            val targetPx = if (layout.lineCount > CODE_MAX_VISIBLE_LINES) {
                val lineTop = layout.getLineTop(CODE_MAX_VISIBLE_LINES)
                val lineBottom = layout.getLineBottom(CODE_MAX_VISIBLE_LINES)
                ((lineTop + lineBottom) * 0.5f).roundToInt()
            } else {
                0
            }
            onMeasuredPeekHeightPx(targetPx)
        },
    )
}

@Composable
internal fun CodeCardTintedLabel(text: String, tintState: State<Color>) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall,
        color = tintState.value,
    )
}

@Composable
internal fun CodeCardTintedIcon(
    imageVector: ImageVector,
    contentDescription: String?,
    size: Dp,
    tintState: State<Color>,
) {
    Icon(
        imageVector = imageVector,
        contentDescription = contentDescription,
        modifier = Modifier.size(size),
        tint = tintState.value,
    )
}
