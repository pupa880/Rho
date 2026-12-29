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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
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
import app.rho.ui.components.PREVIEW_COLOR_ANIM_SPEC
import app.rho.ui.components.PREVIEW_UNDERLAY_HOLD_MS
import app.rho.ui.components.copyPlainText
import app.rho.ui.components.previewFadeThroughContentTransform
import app.rho.ui.components.previewFadeThroughEnter
import app.rho.ui.components.previewFadeThroughExit
import app.rho.ui.components.previewHeightTransition
import app.rho.ui.components.previewIconFadeThroughTransform
import app.rho.ui.components.previewToolbarActionEnter
import app.rho.ui.components.previewToolbarActionExit
import app.rho.ui.components.widget.CachedWidgetSnapshot
import app.rho.ui.components.widget.LiveWidgetWebViewHost
import app.rho.ui.components.widget.LocalWidgetWebViewPool
import app.rho.ui.components.widget.WidgetThemeTokens
import app.rho.ui.components.widget.WidgetWebViewPool
import app.rho.ui.components.widget.buildWidgetSnapshotKey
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
    var copied by remember { mutableStateOf(false) }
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

    LaunchedEffect(copied) {
        if (copied) {
            delay(1500)
            copied = false
        }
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
        animationSpec = PREVIEW_COLOR_ANIM_SPEC,
        label = "svg_container_color",
    )
    val toolbarColor = animateColorAsState(
        targetValue = targetToolbarColor,
        animationSpec = PREVIEW_COLOR_ANIM_SPEC,
        label = "svg_toolbar_color",
    )
    val iconTint = animateColorAsState(
        targetValue = targetIconTint,
        animationSpec = PREVIEW_COLOR_ANIM_SPEC,
        label = "svg_icon_tint",
    )

    val chatSurface = MaterialTheme.colorScheme.surface
    val svgThemeTokens = rememberWidgetThemeTokens(bgOverride = chatSurface)
    val screenWidthDp = LocalConfiguration.current.screenWidthDp
    val svgWrappedHtml = remember(code, webViewFallback != null) {
        if (webViewFallback != null) wrapSvgForWebView(code) else ""
    }
    val svgSnapshotKey = remember(svgWrappedHtml, svgThemeTokens.isDark, screenWidthDp) {
        if (svgWrappedHtml.isNotEmpty()) {
            buildWidgetSnapshotKey(code = svgWrappedHtml, isDark = svgThemeTokens.isDark, widthDp = screenWidthDp)
        } else {
            ""
        }
    }
    val webViewSnapshot = remember(pool?.snapshotVersion, svgSnapshotKey) {
        if (pool != null && svgSnapshotKey.isNotEmpty()) pool.getSnapshot(svgSnapshotKey) else null
    }
    var keepWebViewUnderlay by remember(svgKey) { mutableStateOf(false) }
    LaunchedEffect(showSource, webViewFallback != null) {
        if (showSource && webViewFallback != null) {
            keepWebViewUnderlay = true
            delay(PREVIEW_UNDERLAY_HOLD_MS)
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
            modeState = modeState,
            isStreaming = isStreaming,
            isNativePreview = isNativePreview,
            isDarkSource = isDarkSource,
            showSource = showSource,
            copied = copied,
            lineCount = lineCount,
            canToggleSource = code.isNotBlank(),
            hasOpenCodeViewer = onOpenCodeViewer != null,
            toolbarColor = toolbarColor,
            iconTint = iconTint,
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
                copied = true
            },
        )

            if (webViewFallback != null && pool != null) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .previewHeightTransition(enabled = !isStreaming),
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
                                language = "svg",
                                isDark = true,
                                isStreaming = isStreaming,
                                fadeColor = CODE_BLOCK_DARK_BG,
                                topPadding = CODE_UNIFIED_TOP_PADDING,
                            )
                        }
                    }
                }
            } else {
                AnimatedContent(
                    targetState = modeState,
                    transitionSpec = { previewFadeThroughContentTransform() },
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
                                isDark = true,
                                isStreaming = isStreaming,
                                fadeColor = CODE_BLOCK_DARK_BG,
                                topPadding = CODE_UNIFIED_TOP_PADDING,
                            )
                        }
                    }
                }
            }
        }
    }

@Composable
private fun SvgToolbarHeader(
    modeState: String,
    isStreaming: Boolean,
    isNativePreview: Boolean,
    isDarkSource: Boolean,
    showSource: Boolean,
    copied: Boolean,
    lineCount: Int,
    canToggleSource: Boolean,
    hasOpenCodeViewer: Boolean,
    toolbarColor: State<Color>,
    iconTint: State<Color>,
    onToggleSource: () -> Unit,
    onOpenCodeViewer: () -> Unit,
    onCopy: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = if (isNativePreview) 28.dp else 36.dp)
            .drawBehind { drawRect(toolbarColor.value) }
            .padding(
                start = if (isNativePreview) 2.dp else 12.dp,
                end = if (isNativePreview) 0.dp else 4.dp,
                top = if (isNativePreview) 0.dp else 2.dp,
                bottom = 2.dp,
            ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        SvgTintedLabel(
            text = if (isStreaming) {
                "svg"
            } else {
                when (modeState) {
                    "preview", "webview", "failed" -> "SVG"
                    "rendering" -> "svg · 绘制中"
                    else -> "svg · 源码"
                }
            },
            tintState = iconTint,
        )
        if (isStreaming) {
            CodeStreamingBadge(lineCount = lineCount)
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (canToggleSource) {
                    IconButton(
                        onClick = onToggleSource,
                        modifier = Modifier.size(if (isNativePreview) 28.dp else 32.dp),
                    ) {
                        AnimatedContent(
                            targetState = showSource,
                            transitionSpec = { previewIconFadeThroughTransform() },
                            label = "svg_toggle_icon",
                        ) { inSource ->
                            SvgTintedIcon(
                                imageVector = if (inSource) Icons.Outlined.Image else Icons.Outlined.Code,
                                contentDescription = if (inSource) "返回绘图" else "查看源码",
                                size = 15.dp,
                                tintState = iconTint,
                            )
                        }
                    }
                }
                AnimatedVisibility(
                    visible = showSource && hasOpenCodeViewer,
                    enter = previewToolbarActionEnter(),
                    exit = previewToolbarActionExit(),
                ) {
                    IconButton(
                        onClick = onOpenCodeViewer,
                        modifier = Modifier.size(32.dp),
                    ) {
                        SvgTintedIcon(
                            imageVector = Icons.AutoMirrored.Outlined.OpenInNew,
                            contentDescription = "在新页面打开",
                            size = 16.dp,
                            tintState = iconTint,
                        )
                    }
                }
                AnimatedVisibility(
                    visible = isDarkSource,
                    enter = previewToolbarActionEnter(),
                    exit = previewToolbarActionExit(),
                ) {
                    IconButton(
                        onClick = onCopy,
                        modifier = Modifier.size(32.dp),
                    ) {
                        AnimatedContent(
                            targetState = copied,
                            transitionSpec = { previewIconFadeThroughTransform() },
                            label = "svg_copy_icon",
                        ) { isCopied ->
                            SvgTintedIcon(
                                imageVector = if (isCopied) Icons.Outlined.Check else Icons.Outlined.ContentCopy,
                                contentDescription = "复制 SVG",
                                size = 15.dp,
                                tintState = iconTint,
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
    val snapshot = remember(pool.snapshotVersion, snapshotKey, diskSnapshot) {
        pool.getSnapshot(snapshotKey) ?: diskSnapshot
    }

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
                widgetKey = svgKey,
                widgetTitle = "SVG 图像",
                snapshotKey = snapshotKey,
                code = wrappedHtml,
                reloadNonce = 0,
                themeTokens = themeTokens,
                bodyColor = chatSurface,
                heightDp = contentHeightDp,
                fallbackSnapshot = snapshot,
                pool = pool,
                onHeightDpChanged = { nextDp ->
                    val clamped = nextDp.coerceIn(80, MAX_SVG_WEBVIEW_HEIGHT_DP)
                    if (clamped != contentHeightDp) contentHeightDp = clamped
                },
                onScriptError = { loadFailed = true },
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
