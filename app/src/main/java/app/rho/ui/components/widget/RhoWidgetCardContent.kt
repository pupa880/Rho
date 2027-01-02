package app.rho.ui.components.widget

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import app.rho.core.model.WebPreviewNetworkPolicy
import app.rho.ui.components.LoadingFeedback
import app.rho.ui.components.markdown.CodeStreamingBadge
import app.rho.ui.icons.RhoIcons
import app.rho.ui.motion.RhoIconCrossfade
import app.rho.ui.motion.RhoToolbarActionReveal

private class BoundWebViewHolder {
    var webView: WidgetTouchWebView? = null
    var slotId: Int = -1
    var bindGeneration: Int = 0
}

@Composable
internal fun WidgetToolbarHeader(
    state: WidgetToolbarState,
    actions: WidgetToolbarActions,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = if (state.isNativeFlow) 28.dp else 36.dp)
            .drawBehind { drawRect(state.toolbarBgColor.value) }
            .padding(
                start = if (state.isNativeFlow) 2.dp else 12.dp,
                end = if (state.isNativeFlow) 0.dp else 4.dp,
                top = if (state.isNativeFlow) 0.dp else 2.dp,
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
                imageVector = RhoIcons.Widget,
                contentDescription = null,
                size = 13.dp,
                tintState = state.toolbarIconTint,
            )
            WidgetTintedTitle(
                text = state.displayTitle,
                tintState = state.toolbarIconTint,
            )
        }

        if (state.isStreaming) {
            CodeStreamingBadge(lineCount = state.lineCount)
        } else {
            val btnSize = if (state.isNativeFlow) 28.dp else 32.dp
            val iconSize = if (state.isNativeFlow) 15.dp else 16.dp
            Row(verticalAlignment = Alignment.CenterVertically) {
                RhoToolbarActionReveal(
                    visible = state.isActive && !state.showSource,
                    label = "widget_reload_action",
                ) {
                    IconButton(
                        onClick = actions.onReload,
                        modifier = Modifier.size(btnSize),
                    ) {
                        WidgetTintedIcon(
                            imageVector = RhoIcons.Refresh,
                            contentDescription = "重新加载",
                            size = iconSize,
                            tintState = state.toolbarIconTint,
                        )
                    }
                }
                if (state.hasPreviewFullscreen) {
                    IconButton(
                        onClick = actions.onFullscreen,
                        modifier = Modifier.size(btnSize),
                    ) {
                        WidgetTintedIcon(
                            imageVector = RhoIcons.Fullscreen,
                            contentDescription = if (state.showSource) "全屏查看源码" else "全屏交互",
                            size = iconSize + 1.dp,
                            tintState = state.toolbarIconTint,
                        )
                    }
                }
                IconButton(
                    onClick = actions.onToggleSource,
                    modifier = Modifier.size(btnSize),
                ) {
                    RhoIconCrossfade(
                        targetState = state.showSource,
                        label = "widget_toggle_icon",
                    ) { inSource ->
                        WidgetTintedIcon(
                            imageVector = if (inSource) RhoIcons.Widget else RhoIcons.Code,
                            contentDescription = if (inSource) "返回视图" else "查看源码",
                            size = iconSize,
                            tintState = state.toolbarIconTint,
                        )
                    }
                }
                RhoToolbarActionReveal(
                    visible = state.showSource,
                    label = "widget_copy_action",
                ) {
                    IconButton(
                        onClick = actions.onCopy,
                        modifier = Modifier.size(btnSize),
                    ) {
                        RhoIconCrossfade(
                            targetState = state.copied,
                            label = "widget_copy_icon",
                        ) { isCopied ->
                            WidgetTintedIcon(
                                imageVector = if (isCopied) RhoIcons.Check else RhoIcons.Copy,
                                contentDescription = if (isCopied) "已复制" else "复制源码",
                                size = iconSize,
                                tintState = state.toolbarIconTint,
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

@Composable
internal fun LiveWidgetWebViewHost(
    state: LiveWidgetHostState,
    pool: WidgetWebViewPool,
    actions: LiveWidgetHostActions,
) {
    val networkPolicy = pool.networkPolicy
    val networkDecisionVer = pool.networkDecisionVersion
    val networkDecision = remember(state.widgetKey, networkPolicy, networkDecisionVer) {
        pool.networkDecisionFor(state.widgetKey)
    }
    val allowExternalInCsp = networkPolicy != WebPreviewNetworkPolicy.BLOCK
    val page = remember(state.widgetKey, state.code, state.reloadNonce, state.themeTokens, allowExternalInCsp) {
        WidgetPage(
            code = state.code,
            theme = state.themeTokens,
            state = if (state.reloadNonce == 0) pool.getState(state.widgetKey) else null,
            allowExternalNetworkInCsp = allowExternalInCsp,
        )
    }
    val loadKey = "${state.reloadNonce}|${state.code.hashCode()}|${networkPolicy.name}|${networkDecision == true}"
    val surfaceArgb = state.bodyColor.toArgb()
    val currentOnHeightDpChanged by rememberUpdatedState(actions.onHeightDpChanged)
    val currentOnScriptError by rememberUpdatedState(actions.onScriptError)
    val currentWidgetKey by rememberUpdatedState(state.widgetKey)
    val holder = remember(state.widgetKey) { BoundWebViewHolder() }
    var pageReady by remember(state.widgetKey) { mutableStateOf(false) }

    val callbacks = remember(state.widgetKey, pool) {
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
    LaunchedEffect(state.themeTokens, pageReady) {
        if (!pageReady) return@LaunchedEffect
        val wv = holder.webView ?: return@LaunchedEffect
        wv.setBackgroundColor(surfaceArgb)
        wv.evaluateJavascript(buildThemeUpdateScript(state.themeTokens), null)
    }

    DisposableEffect(state.widgetKey) {
        onDispose {
            holder.webView?.let { wv ->
                pool.detachWebView(holder.slotId, holder.bindGeneration, wv)
            }
            holder.webView = null
            holder.slotId = -1
            holder.bindGeneration = 0
        }
    }

    val bindSpec = WidgetWebViewBindSpec(
        widgetKey = state.widgetKey,
        widgetTitle = state.widgetTitle,
        snapshotKey = state.snapshotKey,
        heightDp = state.heightDp,
        surfaceArgb = surfaceArgb,
        page = page,
        loadKey = loadKey,
        callbacks = callbacks,
    )

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(state.heightDp.dp),
    ) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                val acquired = pool.acquireWebView(
                    context = ctx,
                    spec = bindSpec.copy(warmThemeScript = buildThemeUpdateScript(state.themeTokens)),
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
                    spec = bindSpec,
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
            val fallbackSnapshot = state.fallbackSnapshot
            if (state.reloadNonce == 0 && fallbackSnapshot != null) {
                Image(
                    bitmap = fallbackSnapshot.imageBitmap,
                    contentDescription = null,
                    contentScale = ContentScale.FillWidth,
                    alignment = Alignment.TopCenter,
                    modifier = Modifier.fillMaxSize().background(state.bodyColor),
                )
            } else {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(state.bodyColor),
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
internal fun WidgetPlaceholderBox(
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
