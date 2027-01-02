package app.rho.ui.components.widget

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.rho.ui.components.copyPlainText
import app.rho.ui.components.markdown.CODE_BLOCK_DARK_BG
import app.rho.ui.components.markdown.CODE_BLOCK_DARK_MUTED
import app.rho.ui.components.markdown.CodeBodyOptions
import app.rho.ui.components.markdown.ScrollableCodeBody
import app.rho.ui.components.rememberCopyFeedback
import app.rho.ui.icons.RhoIcons
import app.rho.ui.motion.RhoMotion
import app.rho.ui.motion.RhoReveal
import app.rho.ui.motion.rhoPreviewHeightTransition
import kotlinx.coroutines.delay

private const val DEFAULT_WIDGET_HEIGHT_DP = 240
private const val MIN_WIDGET_HEIGHT_DP = 110
private const val MAX_WIDGET_HEIGHT_DP = 2400

@Immutable
internal data class RhoWidgetCardColors(
    val header: Color,
    val body: Color,
)

@Immutable
internal data class RhoWidgetCardActions(
    val onPreviewFullscreen: ((code: String, title: String) -> Unit)? = null,
    val onOpenCodeFullscreen: ((code: String, title: String) -> Unit)? = null,
)

@Composable
internal fun RhoWidgetCard(
    widgetKey: String,
    code: String,
    colors: RhoWidgetCardColors,
    title: String = "",
    heightHintDp: Int? = null,
    isStreaming: Boolean = false,
    actions: RhoWidgetCardActions = RhoWidgetCardActions(),
) {
    val headerColor = colors.header
    val bodyColor = colors.body
    val onPreviewFullscreen = actions.onPreviewFullscreen
    val onOpenCodeFullscreen = actions.onOpenCodeFullscreen
    val pool = LocalWidgetWebViewPool.current
    val clipboard = LocalClipboard.current
    val chatSurface = rememberInlineSurfaceColor()
    val themeTokens = rememberWidgetThemeTokens(bgOverride = chatSurface)
    val screenWidthDp = LocalConfiguration.current.screenWidthDp
    val snapshotKey = remember(code, themeTokens.isDark, themeTokens.bg, screenWidthDp) {
        buildWidgetSnapshotKey(
            code = code,
            isDark = themeTokens.isDark,
            widthDp = screenWidthDp,
            bgHex = themeTokens.bg,
        )
    }
    val displayTitle = remember(code, title) { extractWidgetTitle(code, fenceTitle = title) }
    val lineCount = remember(code, isStreaming) { if (isStreaming) countLines(code) else 0 }

    val copyFeedback = rememberCopyFeedback()
    var showSource by remember { mutableStateOf(false) }
    var wasStreaming by remember { mutableStateOf(isStreaming) }
    var reloadNonce by remember { mutableIntStateOf(0) }
    var scriptError by remember(code, reloadNonce) { mutableStateOf<String?>(null) }
    var diskSnapshot by remember(snapshotKey) { mutableStateOf<CachedWidgetSnapshot?>(null) }
    var diskLookupDone by remember(snapshotKey) { mutableStateOf(false) }
    var contentHeightDp by remember(widgetKey, heightHintDp, snapshotKey) {
        val initial = pool?.restoredHeightDp(widgetKey, snapshotKey) ?: heightHintDp ?: DEFAULT_WIDGET_HEIGHT_DP
        mutableIntStateOf(initial.coerceIn(MIN_WIDGET_HEIGHT_DP, MAX_WIDGET_HEIGHT_DP))
    }
    var isHeightClipped by remember(widgetKey, reloadNonce) { mutableStateOf(false) }

    val isActive by remember(pool, widgetKey) {
        derivedStateOf { pool == null || pool.isWidgetActive(widgetKey) }
    }
    var keepSnapshotUnderlay by remember(widgetKey) { mutableStateOf(false) }
    val snapshot = pool?.rememberSnapshot(
        snapshotKey = snapshotKey,
        observeUpdates = !isActive || keepSnapshotUnderlay || showSource,
        diskFallback = diskSnapshot,
    ) ?: diskSnapshot
    val reloadWidget: () -> Unit = {
        pool?.clearState(widgetKey)
        pool?.invalidateSnapshot(snapshotKey)
        diskSnapshot = null
        reloadNonce++
    }

    LaunchedEffect(snapshot) {
        val snap = snapshot ?: return@LaunchedEffect
        val clamped = snap.contentHeightDp.coerceIn(MIN_WIDGET_HEIGHT_DP, MAX_WIDGET_HEIGHT_DP)
        if (!isActive) {
            isHeightClipped = snap.contentHeightDp > MAX_WIDGET_HEIGHT_DP
            if (clamped != contentHeightDp) {
                contentHeightDp = clamped
            }
        }
    }

    // Register as an auto-activatable viewport candidate whenever interactive preview is shown.
    DisposableEffect(pool, widgetKey, isStreaming, showSource) {
        if (pool != null && !isStreaming && !showSource) {
            pool.registerCandidate(widgetKey, keepLive = true)
        }
        onDispose {
            pool?.unregisterCandidate(widgetKey)
        }
    }

    // Load persisted WebP snapshot off the main thread for instant zero-jank scroll placeholders;
    // immediately activate when a widget finishes streaming.
    LaunchedEffect(isStreaming, widgetKey, snapshotKey) {
        val finishedNow = wasStreaming && !isStreaming
        wasStreaming = isStreaming
        if (isStreaming || pool == null) return@LaunchedEffect

        if (finishedNow && !showSource) {
            diskLookupDone = true
            pool.requestActivate(widgetKey)
            return@LaunchedEffect
        }

        val cached = pool.loadDiskSnapshotIfMissing(snapshotKey)
        if (cached != null && diskSnapshot == null) {
            diskSnapshot = cached
        }
        diskLookupDone = true
    }

    val modeState = when {
        isStreaming -> "streaming"
        showSource -> "source"
        isActive -> "live"
        snapshot != null -> "snapshot"
        else -> "idle"
    }

    val isNativeFlow = modeState == "live" || modeState == "snapshot" || modeState == "idle"
    val isDarkSource = modeState == "source"
    val targetOuterContainerColor = when {
        isNativeFlow -> Color.Transparent
        isDarkSource -> CODE_BLOCK_DARK_BG
        else -> bodyColor
    }
    val targetToolbarBgColor = if (isNativeFlow || isDarkSource) Color.Transparent else headerColor
    val targetToolbarIconTint = when {
        isDarkSource -> CODE_BLOCK_DARK_MUTED
        isNativeFlow -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.68f)
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val outerContainerColor = animateColorAsState(
        targetValue = targetOuterContainerColor,
        animationSpec = RhoMotion.ColorSpec,
        label = "widget_container_color",
    )
    val toolbarBgColor = animateColorAsState(
        targetValue = targetToolbarBgColor,
        animationSpec = RhoMotion.ColorSpec,
        label = "widget_toolbar_bg_color",
    )
    val toolbarIconTint = animateColorAsState(
        targetValue = targetToolbarIconTint,
        animationSpec = RhoMotion.ColorSpec,
        label = "widget_toolbar_tint",
    )

    // Keep the captured preview snapshot briefly underneath while source overlay fades in,
    // avoiding a blank flash after detaching the live WebView.
    LaunchedEffect(showSource) {
        if (showSource) {
            keepSnapshotUnderlay = true
            delay(RhoMotion.UNDERLAY_HOLD_MS)
            keepSnapshotUnderlay = false
        } else {
            keepSnapshotUnderlay = false
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .drawBehind { drawRect(outerContainerColor.value) },
    ) {
        WidgetToolbarHeader(
            state = WidgetToolbarState(
                displayTitle = displayTitle,
                isStreaming = isStreaming,
                isNativeFlow = isNativeFlow,
                isActive = isActive,
                showSource = showSource,
                copied = copyFeedback.copied,
                lineCount = lineCount,
                hasPreviewFullscreen = onPreviewFullscreen != null,
                toolbarBgColor = toolbarBgColor,
                toolbarIconTint = toolbarIconTint,
            ),
            actions = WidgetToolbarActions(
                onReload = reloadWidget,
                onFullscreen = {
                    if (showSource && onOpenCodeFullscreen != null) {
                        onOpenCodeFullscreen(code, displayTitle)
                    } else {
                        onPreviewFullscreen?.invoke(code, displayTitle)
                    }
                },
                onToggleSource = {
                    val nextShowSource = !showSource
                    if (nextShowSource) {
                        // Enable snapshot underlay synchronously so frame 0 has no blank flash.
                        keepSnapshotUnderlay = true
                    } else {
                        pool?.requestActivate(widgetKey)
                    }
                    showSource = nextShowSource
                },
                onCopy = {
                    clipboard.copyPlainText(code)
                    copyFeedback.markCopied()
                },
            ),
        )

        // Keep AndroidView out of Crossfade/AnimatedContent to avoid Compose "LayoutNode should be attached"
        // crashes when detaching a WebView mid-transition; fade-through the source overlay smoothly instead,
        // and animate container height transitions once streaming has finished.
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .rhoPreviewHeightTransition(enabled = !isStreaming),
        ) {
            when {
                isStreaming -> WidgetPlaceholderBox(
                    heightDp = (heightHintDp ?: 168).coerceIn(132, 320),
                    label = "正在生成交互演示…",
                    loading = true,
                )

                !showSource && isActive && pool != null -> LiveWidgetWebViewHost(
                    state = LiveWidgetHostState(
                        widgetKey = widgetKey,
                        widgetTitle = displayTitle,
                        snapshotKey = snapshotKey,
                        code = code,
                        reloadNonce = reloadNonce,
                        themeTokens = themeTokens,
                        bodyColor = chatSurface,
                        heightDp = contentHeightDp,
                        fallbackSnapshot = snapshot,
                    ),
                    pool = pool,
                    actions = LiveWidgetHostActions(
                        onHeightDpChanged = { nextDp ->
                            isHeightClipped = nextDp > MAX_WIDGET_HEIGHT_DP
                            val clamped = nextDp.coerceIn(MIN_WIDGET_HEIGHT_DP, MAX_WIDGET_HEIGHT_DP)
                            if (clamped != contentHeightDp) {
                                contentHeightDp = clamped
                            }
                        },
                        onScriptError = { err -> scriptError = err },
                    ),
                )

                !showSource && snapshot != null -> {
                    val snap = snapshot
                    val snapHeight = snap.contentHeightDp.coerceIn(MIN_WIDGET_HEIGHT_DP, MAX_WIDGET_HEIGHT_DP)
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(snapHeight.dp)
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                            ) { pool?.requestActivate(widgetKey) },
                    ) {
                        Image(
                            bitmap = snap.imageBitmap,
                            contentDescription = displayTitle,
                            contentScale = ContentScale.FillWidth,
                            alignment = Alignment.TopCenter,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }

                !showSource -> {
                    val idleHeight = (heightHintDp ?: 156).coerceIn(120, 260)
                    WidgetPlaceholderBox(
                        heightDp = idleHeight,
                        label = if (diskLookupDone) "正在准备视图…" else "正在读取缓存…",
                        loading = true,
                        onClick = { pool?.requestActivate(widgetKey) },
                    )
                }

                keepSnapshotUnderlay && snapshot != null -> {
                    Image(
                        bitmap = snapshot.imageBitmap,
                        contentDescription = null,
                        contentScale = ContentScale.FillWidth,
                        alignment = Alignment.TopCenter,
                        modifier = Modifier.matchParentSize(),
                    )
                }
            }

            androidx.compose.animation.AnimatedVisibility(
                visible = !isStreaming && showSource,
                enter = RhoMotion.fadeThroughEnter(),
                exit = RhoMotion.fadeThroughExit(),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(CODE_BLOCK_DARK_BG),
                ) {
                    ScrollableCodeBody(
                        code = code,
                        language = "rho-widget",
                        options = CodeBodyOptions(
                            isDark = true,
                            isStreaming = false,
                            fadeColor = CODE_BLOCK_DARK_BG,
                            topPadding = 4.dp,
                        ),
                    )
                }
            }
        }

        RhoReveal(
            visible = !isStreaming && !showSource && isHeightClipped && onPreviewFullscreen != null,
            enterDurationMs = 200,
            exitDurationMs = 180,
            label = "widget_clipped_hint",
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surfaceContainerLow.copy(alpha = 0.85f))
                    .clickable { onPreviewFullscreen?.invoke(code, displayTitle) }
                    .padding(horizontal = 12.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
            ) {
                Icon(
                    imageVector = RhoIcons.Fullscreen,
                    contentDescription = null,
                    modifier = Modifier.size(15.dp),
                    tint = MaterialTheme.colorScheme.primary,
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = "内容较长，点击全屏查看完整视图",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }

        RhoReveal(
            value = if (!isStreaming && !showSource) scriptError else null,
            resetKey = widgetKey,
            enterDurationMs = 200,
            exitDurationMs = 180,
            label = "widget_script_error",
        ) { displayedScriptError ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.7f))
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "脚本异常：$displayedScriptError",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = reloadWidget) {
                    Text("重试", style = MaterialTheme.typography.labelSmall)
                }
            }
        }
    }
}

private fun countLines(text: String): Int {
    if (text.isEmpty()) return 0
    var count = 1
    for (ch in text) {
        if (ch == '\n') count++
    }
    return count
}
