package app.rho.ui.components.markdown

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import app.rho.ui.icons.RhoIcons
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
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
import androidx.compose.ui.unit.dp
import app.rho.ui.components.LoadingFeedback
import app.rho.ui.components.copyPlainText
import app.rho.ui.components.rememberCopyFeedback
import app.rho.ui.motion.RhoIconCrossfade
import app.rho.ui.motion.RhoMotion
import app.rho.ui.motion.RhoToolbarActionReveal
import app.rho.ui.motion.rhoPreviewHeightTransition
import app.rho.ui.components.widget.CachedWidgetSnapshot
import app.rho.ui.components.widget.LiveWidgetHostActions
import app.rho.ui.components.widget.LiveWidgetHostState
import app.rho.ui.components.widget.LiveWidgetWebViewHost
import app.rho.ui.components.widget.LocalWidgetWebViewPool
import app.rho.ui.components.widget.WidgetThemeTokens
import app.rho.ui.components.widget.WidgetWebViewPool
import app.rho.ui.components.widget.buildWidgetSnapshotKey
import app.rho.ui.components.widget.rememberInlineSurfaceColor
import app.rho.ui.components.widget.rememberWidgetThemeTokens
import kotlinx.coroutines.delay

private const val MAX_SVG_WEBVIEW_HEIGHT_DP = MAX_SVG_HEIGHT_DP + 40

private class SvgPreviewSnapshotHolder {
    var lastImage: CachedSvgImage? = null
    var lastEmptyFailure: Boolean = false
}

@Composable
internal fun SvgCodeBlockCard(
    code: String,
    svgKey: String = remember(code) { "svg:${code.hashCode()}" },
    isStreaming: Boolean = false,
    headerColor: Color,
    bodyColor: Color,
    onOpenCodeViewer: ((code: String, language: String) -> Unit)? = null,
) {
    val clipboard = LocalClipboard.current
    val pool = LocalWidgetWebViewPool.current
    val copyFeedback = rememberCopyFeedback()
    var showSource by remember { mutableStateOf(false) }
    val lineCount = remember(code, isStreaming) { if (isStreaming) countCodeLines(code) else 0 }

    val renderResult = rememberSvgRenderState(code, isStreaming, allowWebView = pool != null)
    val renderedImage = (renderResult as? SvgRenderState.Ready)?.image
    val webViewFallback = renderResult as? SvgRenderState.WebViewFallback
    val renderFailed = renderResult is SvgRenderState.Failed || renderResult is SvgRenderState.Empty
    val exitSnapshots = remember(svgKey) { SvgPreviewSnapshotHolder() }
    if (renderedImage != null) {
        exitSnapshots.lastImage = renderedImage
    }
    if (renderFailed) {
        exitSnapshots.lastEmptyFailure = renderResult == SvgRenderState.Empty
    }

    val modeState = when {
        showSource -> "source"
        renderFailed -> "failed"
        webViewFallback != null -> "webview"
        renderedImage != null -> "preview"
        else -> "rendering"
    }

    val isNativePreview = modeState == "preview" || modeState == "webview"
    val isDarkSource = modeState == "source"
    val targetContainerColor = when {
        isNativePreview -> Color.Transparent
        isDarkSource -> CODE_BLOCK_DARK_BG
        else -> bodyColor
    }
    val targetToolbarColor = if (isNativePreview || isDarkSource) Color.Transparent else headerColor
    val targetIconTint = when {
        isDarkSource -> CODE_BLOCK_DARK_MUTED
        isNativePreview -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val containerColor = animateColorAsState(
        targetValue = targetContainerColor,
        animationSpec = RhoMotion.ColorSpec,
        label = "svg_container_color",
    )
    val toolbarColor = animateColorAsState(
        targetValue = targetToolbarColor,
        animationSpec = RhoMotion.ColorSpec,
        label = "svg_toolbar_color",
    )
    val iconTint = animateColorAsState(
        targetValue = targetIconTint,
        animationSpec = RhoMotion.ColorSpec,
        label = "svg_icon_tint",
    )

    val chatSurface = rememberInlineSurfaceColor()
    val svgThemeTokens = rememberWidgetThemeTokens(bgOverride = chatSurface)
    val screenWidthDp = LocalConfiguration.current.screenWidthDp
    val svgWrappedHtml = remember(code, webViewFallback != null) {
        if (webViewFallback != null) wrapSvgForWebView(code) else ""
    }
    val svgSnapshotKey = remember(svgWrappedHtml, svgThemeTokens.isDark, svgThemeTokens.bg, screenWidthDp) {
        if (svgWrappedHtml.isNotEmpty()) {
            buildWidgetSnapshotKey(
                code = svgWrappedHtml,
                isDark = svgThemeTokens.isDark,
                widthDp = screenWidthDp,
                bgHex = svgThemeTokens.bg,
            )
        } else {
            ""
        }
    }
    var keepWebViewUnderlay by remember(svgKey) { mutableStateOf(false) }
    val webViewSnapshot = if (webViewFallback != null && (showSource || keepWebViewUnderlay)) {
        pool?.rememberSnapshot(
            snapshotKey = svgSnapshotKey,
            observeUpdates = true,
        )
    } else {
        null
    }
    LaunchedEffect(showSource, webViewFallback != null) {
        if (showSource && webViewFallback != null) {
            keepWebViewUnderlay = true
            delay(RhoMotion.UNDERLAY_HOLD_MS)
            keepWebViewUnderlay = false
        } else {
            keepWebViewUnderlay = false
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .drawBehind { drawRect(containerColor.value) },
    ) {
        SvgToolbarHeader(
            state = SvgToolbarState(
                modeState = modeState,
                isStreaming = isStreaming,
                isNativePreview = isNativePreview,
                isDarkSource = isDarkSource,
                showSource = showSource,
                copied = copyFeedback.copied,
                lineCount = lineCount,
                canToggleSource = code.isNotBlank(),
                hasOpenCodeViewer = onOpenCodeViewer != null,
                toolbarColor = toolbarColor,
                iconTint = iconTint,
            ),
            actions = SvgToolbarActions(
                onToggleSource = {
                    val nextShowSource = !showSource
                    if (nextShowSource && webViewFallback != null) {
                        // Enable snapshot underlay synchronously so frame 0 has no blank flash.
                        keepWebViewUnderlay = true
                    } else if (!nextShowSource && webViewFallback != null && webViewFallback.animated) {
                        pool?.requestActivate(svgKey)
                    }
                    showSource = nextShowSource
                },
                onOpenCodeViewer = { onOpenCodeViewer?.invoke(code, "svg") },
                onCopy = {
                    clipboard.copyPlainText(code)
                    copyFeedback.markCopied()
                },
            ),
        )

            if (webViewFallback != null && pool != null) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .rhoPreviewHeightTransition(enabled = !isStreaming),
                ) {
                    if (!showSource) {
                        SvgWebViewPreview(
                            svgKey = svgKey,
                            wrappedHtml = svgWrappedHtml,
                            snapshotKey = svgSnapshotKey,
                            themeTokens = svgThemeTokens,
                            chatSurface = chatSurface,
                            animated = webViewFallback.animated,
                            pool = pool,
                            onFallbackToSource = {
                                keepWebViewUnderlay = true
                                showSource = true
                            },
                        )
                    } else if (keepWebViewUnderlay && webViewSnapshot != null) {
                        Image(
                            bitmap = webViewSnapshot.imageBitmap,
                            contentDescription = null,
                            contentScale = ContentScale.FillWidth,
                            alignment = Alignment.TopCenter,
                            modifier = Modifier.matchParentSize(),
                        )
                    }

                    androidx.compose.animation.AnimatedVisibility(
                        visible = showSource,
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
                                language = "svg",
                                options = CodeBodyOptions(
                                    isDark = true,
                                    isStreaming = isStreaming,
                                    fadeColor = CODE_BLOCK_DARK_BG,
                                    topPadding = CODE_UNIFIED_TOP_PADDING,
                                ),
                            )
                        }
                    }
                }
            } else {
                AnimatedContent(
                    targetState = modeState,
                    transitionSpec = { RhoMotion.fadeThroughContentTransform() },
                    label = "svg_block_state",
                ) { state ->
                    when (state) {
                        "preview" -> {
                            val img = renderedImage ?: exitSnapshots.lastImage ?: return@AnimatedContent
                            val aspect = (img.widthPx.toFloat() / img.heightPx.coerceAtLeast(1).toFloat())
                                .coerceIn(0.4f, 3.0f)
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = Color.White,
                                border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(12.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Image(
                                        bitmap = img.imageBitmap,
                                        contentDescription = "SVG 渲染图",
                                        contentScale = ContentScale.Fit,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .aspectRatio(aspect)
                                            .heightIn(max = MAX_SVG_HEIGHT_DP.dp),
                                    )
                                }
                            }
                        }

                        "failed" -> {
                            val isEmpty = if (renderFailed) renderResult == SvgRenderState.Empty else exitSnapshots.lastEmptyFailure
                            Text(
                                text = if (isEmpty) "SVG 没有可绘制的内容" else "无法绘制 SVG，请检查源码",
                                color = if (isEmpty) MaterialTheme.colorScheme.onSurfaceVariant
                                else MaterialTheme.colorScheme.error,
                                modifier = Modifier.padding(16.dp),
                            )
                        }

                        "rendering" -> {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(168.dp)
                                    .padding(16.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                LoadingFeedback(if (isStreaming) "正在生成 SVG…" else "正在绘制 SVG…")
                            }
                        }

                        else -> {
                            ScrollableCodeBody(
                                code = code,
                                language = "svg",
                                options = CodeBodyOptions(
                                    isDark = true,
                                    isStreaming = isStreaming,
                                    fadeColor = CODE_BLOCK_DARK_BG,
                                    topPadding = CODE_UNIFIED_TOP_PADDING,
                                ),
                            )
                        }
                    }
                }
            }
        }
    }

@Stable
private data class SvgToolbarState(
    val modeState: String,
    val isStreaming: Boolean,
    val isNativePreview: Boolean,
    val isDarkSource: Boolean,
    val showSource: Boolean,
    val copied: Boolean,
    val lineCount: Int,
    val canToggleSource: Boolean,
    val hasOpenCodeViewer: Boolean,
    val toolbarColor: State<Color>,
    val iconTint: State<Color>,
)

@Immutable
private data class SvgToolbarActions(
    val onToggleSource: () -> Unit,
    val onOpenCodeViewer: () -> Unit,
    val onCopy: () -> Unit,
)

@Composable
private fun SvgToolbarHeader(
    state: SvgToolbarState,
    actions: SvgToolbarActions,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = if (state.isNativePreview) 28.dp else 36.dp)
            .drawBehind { drawRect(state.toolbarColor.value) }
            .padding(
                start = if (state.isNativePreview) 2.dp else 12.dp,
                end = if (state.isNativePreview) 0.dp else 4.dp,
                top = if (state.isNativePreview) 0.dp else 2.dp,
                bottom = 2.dp,
            ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        SvgTintedLabel(
            text = if (state.isStreaming) {
                "svg"
            } else {
                when (state.modeState) {
                    "preview", "webview", "failed" -> "SVG"
                    "rendering" -> "svg · 绘制中"
                    else -> "svg · 源码"
                }
            },
            tintState = state.iconTint,
        )
        if (state.isStreaming) {
            CodeStreamingBadge(lineCount = state.lineCount)
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (state.canToggleSource) {
                    IconButton(
                        onClick = actions.onToggleSource,
                        modifier = Modifier.size(if (state.isNativePreview) 28.dp else 32.dp),
                    ) {
                        RhoIconCrossfade(
                            targetState = state.showSource,
                            label = "svg_toggle_icon",
                        ) { inSource ->
                            SvgTintedIcon(
                                imageVector = if (inSource) RhoIcons.Image else RhoIcons.Code,
                                contentDescription = if (inSource) "返回绘图" else "查看源码",
                                size = 15.dp,
                                tintState = state.iconTint,
                            )
                        }
                    }
                }
                RhoToolbarActionReveal(
                    visible = state.showSource && state.hasOpenCodeViewer,
                    label = "svg_open_viewer_action",
                ) {
                    IconButton(
                        onClick = actions.onOpenCodeViewer,
                        modifier = Modifier.size(32.dp),
                    ) {
                        SvgTintedIcon(
                            imageVector = RhoIcons.OpenInNew,
                            contentDescription = "在新页面打开",
                            size = 16.dp,
                            tintState = state.iconTint,
                        )
                    }
                }
                RhoToolbarActionReveal(
                    visible = state.isDarkSource,
                    label = "svg_copy_action",
                ) {
                    IconButton(
                        onClick = actions.onCopy,
                        modifier = Modifier.size(32.dp),
                    ) {
                        RhoIconCrossfade(
                            targetState = state.copied,
                            label = "svg_copy_icon",
                        ) { isCopied ->
                            SvgTintedIcon(
                                imageVector = if (isCopied) RhoIcons.Check else RhoIcons.Copy,
                                contentDescription = if (isCopied) "已复制" else "复制 SVG",
                                size = 15.dp,
                                tintState = state.iconTint,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SvgTintedLabel(text: String, tintState: State<Color>) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall,
        color = tintState.value,
    )
}

@Composable
private fun SvgTintedIcon(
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
private fun SvgWebViewPreview(
    svgKey: String,
    wrappedHtml: String,
    snapshotKey: String,
    themeTokens: WidgetThemeTokens,
    chatSurface: Color,
    animated: Boolean,
    pool: WidgetWebViewPool,
    onFallbackToSource: () -> Unit,
) {
    var diskSnapshot by remember(snapshotKey) { mutableStateOf<CachedWidgetSnapshot?>(null) }
    var diskLookupDone by remember(snapshotKey) { mutableStateOf(false) }
    var contentHeightDp by remember(svgKey, snapshotKey) {
        mutableIntStateOf((pool.restoredHeightDp(svgKey, snapshotKey) ?: 200).coerceIn(80, MAX_SVG_WEBVIEW_HEIGHT_DP))
    }
    var loadFailed by remember(svgKey) { mutableStateOf(false) }

    val isActive by remember(pool, svgKey) {
        derivedStateOf { pool.isWidgetActive(svgKey) }
    }
    val snapshot = pool.rememberSnapshot(
        snapshotKey = snapshotKey,
        observeUpdates = !isActive,
        diskFallback = diskSnapshot,
    )

    LaunchedEffect(snapshot) {
        val snap = snapshot ?: return@LaunchedEffect
        val clamped = snap.contentHeightDp.coerceIn(80, MAX_SVG_WEBVIEW_HEIGHT_DP)
        if (clamped != contentHeightDp && !isActive) {
            contentHeightDp = clamped
        }
    }

    LaunchedEffect(svgKey, snapshotKey) {
        val cached = pool.loadDiskSnapshotIfMissing(snapshotKey)
        if (cached != null && diskSnapshot == null) {
            diskSnapshot = cached
        }
        diskLookupDone = true
    }

    val needsWebViewCandidate = animated || (diskLookupDone && snapshot == null)
    DisposableEffect(pool, svgKey, animated, needsWebViewCandidate) {
        if (needsWebViewCandidate) {
            pool.registerCandidate(svgKey, keepLive = animated)
        }
        onDispose {
            pool.unregisterCandidate(svgKey)
        }
    }

    LaunchedEffect(loadFailed) {
        if (loadFailed) onFallbackToSource()
    }

    Box(modifier = Modifier.fillMaxWidth()) {
        when {
            isActive -> LiveWidgetWebViewHost(
                state = LiveWidgetHostState(
                    widgetKey = svgKey,
                    widgetTitle = "SVG 图像",
                    snapshotKey = snapshotKey,
                    code = wrappedHtml,
                    reloadNonce = 0,
                    themeTokens = themeTokens,
                    bodyColor = chatSurface,
                    heightDp = contentHeightDp,
                    fallbackSnapshot = snapshot,
                ),
                pool = pool,
                actions = LiveWidgetHostActions(
                    onHeightDpChanged = { nextDp ->
                        val clamped = nextDp.coerceIn(80, MAX_SVG_WEBVIEW_HEIGHT_DP)
                        if (clamped != contentHeightDp) contentHeightDp = clamped
                    },
                    onScriptError = { loadFailed = true },
                ),
            )

            snapshot != null -> {
                val snapHeight = snapshot.contentHeightDp.coerceIn(80, MAX_SVG_WEBVIEW_HEIGHT_DP)
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(snapHeight.dp)
                        .then(
                            if (animated) {
                                Modifier.clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                ) { pool.requestActivate(svgKey) }
                            } else {
                                Modifier
                            },
                        ),
                ) {
                    Image(
                        bitmap = snapshot.imageBitmap,
                        contentDescription = "SVG 渲染图",
                        contentScale = ContentScale.FillWidth,
                        alignment = Alignment.TopCenter,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }

            else -> {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(168.dp),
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
