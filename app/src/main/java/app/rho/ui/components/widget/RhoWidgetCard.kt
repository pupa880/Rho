package app.rho.ui.components.widget

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeOut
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Fullscreen
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Widgets
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import app.rho.core.model.WebPreviewNetworkPolicy
import app.rho.ui.components.LoadingFeedback
import app.rho.ui.components.PREVIEW_COLOR_ANIM_SPEC
import app.rho.ui.components.PREVIEW_UNDERLAY_HOLD_MS
import app.rho.ui.components.copyPlainText
import app.rho.ui.components.previewFadeThroughEnter
import app.rho.ui.components.previewFadeThroughExit
import app.rho.ui.components.previewHeightTransition
import app.rho.ui.components.previewIconFadeThroughTransform
import app.rho.ui.components.previewToolbarActionEnter
import app.rho.ui.components.previewToolbarActionExit
import app.rho.ui.components.verticalRevealEnter
import app.rho.ui.components.verticalRevealExit
import app.rho.ui.components.markdown.CODE_BLOCK_DARK_BG
import app.rho.ui.components.markdown.CODE_BLOCK_DARK_MUTED
import app.rho.ui.components.markdown.CodeStreamingBadge
import app.rho.ui.components.markdown.ScrollableCodeBody
import kotlinx.coroutines.delay

private const val DEFAULT_WIDGET_HEIGHT_DP = 240
private const val MIN_WIDGET_HEIGHT_DP = 110
private const val MAX_WIDGET_HEIGHT_DP = 2400

private class BoundWebViewHolder {
    var webView: WidgetTouchWebView? = null
    var slotId: Int = -1
    var bindGeneration: Int = 0
}

@Composable
internal fun RhoWidgetCard(
    widgetKey: String,
    code: String,
    title: String = "",
    heightHintDp: Int? = null,
    isStreaming: Boolean = false,
    headerColor: Color,
    bodyColor: Color,
    onPreviewFullscreen: ((code: String, title: String) -> Unit)? = null,
    onOpenCodeFullscreen: ((code: String, title: String) -> Unit)? = null,
) {
    val pool = LocalWidgetWebViewPool.current
    val clipboard = LocalClipboard.current
    val chatSurface = MaterialTheme.colorScheme.surface
    val themeTokens = rememberWidgetThemeTokens(bgOverride = chatSurface)
    val screenWidthDp = LocalConfiguration.current.screenWidthDp
    val snapshotKey = remember(code, themeTokens.isDark, screenWidthDp) {
        buildWidgetSnapshotKey(code = code, isDark = themeTokens.isDark, widthDp = screenWidthDp)
    }
    val displayTitle = remember(code, title) { extractWidgetTitle(code, fenceTitle = title) }
    val lineCount = remember(code, isStreaming) { if (isStreaming) countLines(code) else 0 }

    var copied by remember { mutableStateOf(false) }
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
    val snapshot = remember(pool?.snapshotVersion, snapshotKey, diskSnapshot) {
        pool?.getSnapshot(snapshotKey) ?: diskSnapshot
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

    LaunchedEffect(copied) {
        if (copied) {
            delay(1500)
            copied = false
        }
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
        animationSpec = PREVIEW_COLOR_ANIM_SPEC,
        label = "widget_container_color",
    )
    val toolbarBgColor = animateColorAsState(
        targetValue = targetToolbarBgColor,
        animationSpec = PREVIEW_COLOR_ANIM_SPEC,
        label = "widget_toolbar_bg_color",
    )
    val toolbarIconTint = animateColorAsState(
        targetValue = targetToolbarIconTint,
        animationSpec = PREVIEW_COLOR_ANIM_SPEC,
        label = "widget_toolbar_tint",
    )

    // Keep the captured preview snapshot briefly underneath while source overlay fades in,
    // avoiding a blank flash after detaching the live WebView.
    var keepSnapshotUnderlay by remember(widgetKey) { mutableStateOf(false) }
    LaunchedEffect(showSource) {
        if (showSource) {
            keepSnapshotUnderlay = true
            delay(PREVIEW_UNDERLAY_HOLD_MS)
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
            displayTitle = displayTitle,
            isStreaming = isStreaming,
            isNativeFlow = isNativeFlow,
            isActive = isActive,
            showSource = showSource,
            copied = copied,
            lineCount = lineCount,
            hasPreviewFullscreen = onPreviewFullscreen != null,
            toolbarBgColor = toolbarBgColor,
            toolbarIconTint = toolbarIconTint,
            onReload = {
                pool?.clearState(widgetKey)
                pool?.invalidateSnapshot(snapshotKey)
                diskSnapshot = null
                reloadNonce++
            },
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
                copied = true
            },
        )

            // Keep AndroidView out of Crossfade/AnimatedContent to avoid Compose "LayoutNode should be attached"
            // crashes when detaching a WebView mid-transition; fade-through the source overlay smoothly instead,
            // and animate container height transitions once streaming has finished.
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .previewHeightTransition(enabled = !isStreaming),
            ) {
                when {
                    isStreaming -> WidgetPlaceholderBox(
                        heightDp = (heightHintDp ?: 168).coerceIn(132, 320),
                        label = "正在生成交互演示…",
                        loading = true,
                    )

                    !showSource && isActive && pool != null -> LiveWidgetWebViewHost(
                        widgetKey = widgetKey,
                        widgetTitle = displayTitle,
                        snapshotKey = snapshotKey,
                        code = code,
                        reloadNonce = reloadNonce,
                        themeTokens = themeTokens,
                        bodyColor = chatSurface,
                        heightDp = contentHeightDp,
                        fallbackSnapshot = snapshot,
                        pool = pool,
                        onHeightDpChanged = { nextDp ->
                            isHeightClipped = nextDp > MAX_WIDGET_HEIGHT_DP
                            val clamped = nextDp.coerceIn(MIN_WIDGET_HEIGHT_DP, MAX_WIDGET_HEIGHT_DP)
                            if (clamped != contentHeightDp) {
                                contentHeightDp = clamped
                            }
                        },
                        onScriptError = { err -> scriptError = err },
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
                    enter = previewFadeThroughEnter(),
                    exit = previewFadeThroughExit(),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(CODE_BLOCK_DARK_BG),
                    ) {
                        ScrollableCodeBody(
                            code = code,
                            language = "rho-widget",
                            isDark = true,
                            isStreaming = false,
                            fadeColor = CODE_BLOCK_DARK_BG,
                            topPadding = 4.dp,
                        )
                    }
                }
            }

            AnimatedVisibility(
                visible = !isStreaming && !showSource && isHeightClipped && onPreviewFullscreen != null,
                enter = verticalRevealEnter(durationMs = 200),
                exit = verticalRevealExit(durationMs = 180),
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
                        imageVector = Icons.Outlined.Fullscreen,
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

            val lastScriptErrorHolder = remember(widgetKey) { arrayOfNulls<String>(1) }
            if (scriptError != null) {
                lastScriptErrorHolder[0] = scriptError
            }
            val displayedScriptError = scriptError ?: lastScriptErrorHolder[0].orEmpty()
            AnimatedVisibility(
                visible = !isStreaming && !showSource && scriptError != null,
                enter = verticalRevealEnter(durationMs = 200),
                exit = verticalRevealExit(durationMs = 180),
            ) {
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
                    TextButton(onClick = {
                        pool?.invalidateSnapshot(snapshotKey)
                        diskSnapshot = null
                        reloadNonce++
                    }) {
                        Text("重试", style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }
    }

@Composable
private fun WidgetToolbarHeader(
    displayTitle: String,
    isStreaming: Boolean,
    isNativeFlow: Boolean,
    isActive: Boolean,
    showSource: Boolean,
    copied: Boolean,
    lineCount: Int,
    hasPreviewFullscreen: Boolean,
    toolbarBgColor: State<Color>,
    toolbarIconTint: State<Color>,
    onReload: () -> Unit,
    onFullscreen: () -> Unit,
    onToggleSource: () -> Unit,
    onCopy: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = if (isNativeFlow) 28.dp else 36.dp)
            .drawBehind { drawRect(toolbarBgColor.value) }
            .padding(
                start = if (isNativeFlow) 2.dp else 12.dp,
                end = if (isNativeFlow) 0.dp else 4.dp,
                top = if (isNativeFlow) 0.dp else 2.dp,
                bottom = 2.dp,
            ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            modifier = Modifier.weight(1f, fill = false),
        ) {
            WidgetTintedIcon(
                imageVector = Icons.Outlined.Widgets,
                contentDescription = null,
                size = 13.dp,
                tintState = toolbarIconTint,
            )
            WidgetTintedTitle(
                text = displayTitle,
                tintState = toolbarIconTint,
            )
        }

        if (isStreaming) {
            CodeStreamingBadge(lineCount = lineCount)
        } else {
            val btnSize = if (isNativeFlow) 28.dp else 32.dp
            val iconSize = if (isNativeFlow) 15.dp else 16.dp
            Row(verticalAlignment = Alignment.CenterVertically) {
                AnimatedVisibility(
                    visible = isActive && !showSource,
                    enter = previewToolbarActionEnter(),
                    exit = previewToolbarActionExit(),
                ) {
                    IconButton(
                        onClick = onReload,
                        modifier = Modifier.size(btnSize),
                    ) {
                        WidgetTintedIcon(
                            imageVector = Icons.Outlined.Refresh,
                            contentDescription = "重新加载",
                            size = iconSize,
                            tintState = toolbarIconTint,
                        )
                    }
                }
                if (hasPreviewFullscreen) {
                    IconButton(
                        onClick = onFullscreen,
                        modifier = Modifier.size(btnSize),
                    ) {
                        WidgetTintedIcon(
                            imageVector = Icons.Outlined.Fullscreen,
                            contentDescription = if (showSource) "全屏查看源码" else "全屏交互",
                            size = iconSize + 1.dp,
                            tintState = toolbarIconTint,
                        )
                    }
                }
                IconButton(
                    onClick = onToggleSource,
                    modifier = Modifier.size(btnSize),
                ) {
                    AnimatedContent(
                        targetState = showSource,
                        transitionSpec = { previewIconFadeThroughTransform() },
                        label = "widget_toggle_icon",
                    ) { inSource ->
                        WidgetTintedIcon(
                            imageVector = if (inSource) Icons.Outlined.Widgets else Icons.Outlined.Code,
                            contentDescription = if (inSource) "返回视图" else "查看源码",
                            size = iconSize,
                            tintState = toolbarIconTint,
                        )
                    }
                }
                AnimatedVisibility(
                    visible = showSource,
                    enter = previewToolbarActionEnter(),
                    exit = previewToolbarActionExit(),
                ) {
                    IconButton(
                        onClick = onCopy,
                        modifier = Modifier.size(btnSize),
                    ) {
                        AnimatedContent(
                            targetState = copied,
                            transitionSpec = { previewIconFadeThroughTransform() },
                            label = "widget_copy_icon",
                        ) { isCopied ->
                            WidgetTintedIcon(
                                imageVector = if (isCopied) Icons.Outlined.Check else Icons.Outlined.ContentCopy,
                                contentDescription = "复制源码",
                                size = iconSize,
                                tintState = toolbarIconTint,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun WidgetTintedTitle(text: String, tintState: State<Color>) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall,
        color = tintState.value,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
private fun WidgetTintedIcon(
    imageVector: androidx.compose.ui.graphics.vector.ImageVector,
    contentDescription: String?,
    size: androidx.compose.ui.unit.Dp,
    tintState: State<Color>,
) {
    Icon(
        imageVector = imageVector,
        contentDescription = contentDescription,
        modifier = Modifier.size(size),
        tint = tintState.value,
    )
}

@Composable
internal fun LiveWidgetWebViewHost(
    widgetKey: String,
    widgetTitle: String = "",
    snapshotKey: String,
    code: String,
    reloadNonce: Int,
    themeTokens: WidgetThemeTokens,
    bodyColor: Color,
    heightDp: Int,
    fallbackSnapshot: CachedWidgetSnapshot?,
    pool: WidgetWebViewPool,
    onHeightDpChanged: (Int) -> Unit,
    onScriptError: (String) -> Unit,
) {
    val networkPolicy = pool.networkPolicy
    val networkDecisionVer = pool.networkDecisionVersion
    val networkDecision = remember(widgetKey, networkPolicy, networkDecisionVer) {
        pool.networkDecisionFor(widgetKey)
    }
    val allowExternalInCsp = networkPolicy != WebPreviewNetworkPolicy.BLOCK
    val page = remember(widgetKey, code, reloadNonce, themeTokens, allowExternalInCsp) {
        WidgetPage(
            code = code,
            theme = themeTokens,
            state = if (reloadNonce == 0) pool.getState(widgetKey) else null,
            allowExternalNetworkInCsp = allowExternalInCsp,
        )
    }
    val loadKey = "$reloadNonce|${code.hashCode()}|${networkPolicy.name}|${networkDecision == true}"
    val surfaceArgb = bodyColor.toArgb()
    val currentOnHeightDpChanged by rememberUpdatedState(onHeightDpChanged)
    val currentOnScriptError by rememberUpdatedState(onScriptError)
    val currentWidgetKey by rememberUpdatedState(widgetKey)
    val holder = remember(widgetKey) { BoundWebViewHolder() }
    var pageReady by remember(widgetKey) { mutableStateOf(false) }

    val callbacks = remember(widgetKey, pool) {
        object : WidgetWebViewCallbacks {
            override fun onHeightCssPx(heightCssPx: Int) {
                currentOnHeightDpChanged(heightCssPx)
            }

            override fun onScriptError(message: String) {
                currentOnScriptError(message)
            }

            override fun onStateJson(stateJson: String) {
                pool.saveState(currentWidgetKey, stateJson)
            }

            override fun onPageReady() {
                pageReady = true
            }
        }
    }

    // Apply live theme changes in-place without reloading the WebView (including after warm re-attach).
    LaunchedEffect(themeTokens, pageReady) {
        if (!pageReady) return@LaunchedEffect
        val wv = holder.webView ?: return@LaunchedEffect
        wv.setBackgroundColor(surfaceArgb)
        wv.evaluateJavascript(buildThemeUpdateScript(themeTokens), null)
    }

    DisposableEffect(widgetKey) {
        onDispose {
            holder.webView?.let { wv ->
                pool.detachWebView(holder.slotId, holder.bindGeneration, wv)
            }
            holder.webView = null
            holder.slotId = -1
            holder.bindGeneration = 0
        }
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(heightDp.dp),
    ) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                val acquired = pool.acquireWebView(
                    context = ctx,
                    widgetKey = widgetKey,
                    widgetTitle = widgetTitle,
                    snapshotKey = snapshotKey,
                    heightDp = heightDp,
                    surfaceArgb = surfaceArgb,
                    page = page,
                    loadKey = loadKey,
                    callbacks = callbacks,
                    warmThemeScript = buildThemeUpdateScript(themeTokens),
                )
                holder.webView = acquired.webView
                holder.slotId = acquired.slotId
                holder.bindGeneration = acquired.bindGeneration
                acquired.webView
            },
            update = { _ ->
                pool.updateBoundState(
                    slotId = holder.slotId,
                    bindGeneration = holder.bindGeneration,
                    snapshotKey = snapshotKey,
                    heightDp = heightDp,
                    surfaceArgb = surfaceArgb,
                    loadKey = loadKey,
                    widgetKey = widgetKey,
                    page = page,
                    callbacks = callbacks,
                    onReloadStarted = { pageReady = false },
                )
            },
            onRelease = { wv ->
                pool.detachWebView(holder.slotId, holder.bindGeneration, wv)
                if (holder.webView === wv) {
                    holder.webView = null
                    holder.slotId = -1
                    holder.bindGeneration = 0
                }
            },
        )

        AnimatedVisibility(
            visible = !pageReady,
            enter = EnterTransition.None,
            exit = fadeOut(tween(100)),
        ) {
            if (reloadNonce == 0 && fallbackSnapshot != null) {
                Image(
                    bitmap = fallbackSnapshot.imageBitmap,
                    contentDescription = null,
                    contentScale = ContentScale.FillWidth,
                    alignment = Alignment.TopCenter,
                    modifier = Modifier.fillMaxSize().background(bodyColor),
                )
            } else {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(bodyColor),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(22.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        }
    }
}

@Composable
private fun WidgetPlaceholderBox(
    heightDp: Int,
    label: String,
    loading: Boolean,
    onClick: (() -> Unit)? = null,
) {
    val clickableModifier = if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(heightDp.dp)
            .then(clickableModifier)
            .padding(16.dp),
        contentAlignment = Alignment.Center,
    ) {
        if (loading) {
            LoadingFeedback(label)
        } else {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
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
