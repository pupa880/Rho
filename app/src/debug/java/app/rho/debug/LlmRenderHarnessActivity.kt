package app.rho.debug

import android.os.Bundle
import android.view.View
import android.webkit.WebView
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalTextToolbar
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.rho.core.model.BranchInfo
import app.rho.core.model.MessageRole
import app.rho.core.model.ModelCapabilities
import app.rho.core.model.ThemeMode
import app.rho.platform.installRhoImageLoader
import app.rho.ui.components.ProvideQuoteTextContextMenu
import app.rho.ui.components.ProvideRhoMarkdownEnvironment
import app.rho.ui.components.QuoteInterceptingClipboard
import app.rho.ui.components.QuoteTextToolbar
import app.rho.ui.components.StickyThinkingHeader
import app.rho.ui.components.StickyThinkingHeaderBar
import app.rho.ui.components.widget.LocalWidgetWebViewPool
import app.rho.ui.components.widget.WidgetWebViewPool
import app.rho.ui.icons.RhoIcons
import app.rho.ui.screens.CodeViewerScreen
import app.rho.ui.screens.HtmlPreviewScreen
import app.rho.ui.screens.chat.ChatItemRenderCallbacks
import app.rho.ui.screens.chat.ChatListBuildOptions
import app.rho.ui.screens.chat.ChatListItem
import app.rho.ui.screens.chat.ChatListItemContent
import app.rho.ui.screens.chat.buildChatListItems
import app.rho.ui.screens.chat.computeChatItemTopSpacing
import app.rho.ui.theme.RhoTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/**
 * Standalone debug harness for inspecting LLM output rendering & spacing across
 * Markdown prose and placeholder Rho blocks using the exact production chat pipeline.
 */
class LlmRenderHarnessActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        installRhoImageLoader()
        WebView.setWebContentsDebuggingEnabled(true)
        enableEdgeToEdge()
        findViewById<View>(android.R.id.content).isFocusableInTouchMode = true
        val initialMode = intent?.getStringExtra("mode").orEmpty()
        val initialDark = intent?.getBooleanExtra("dark", false) == true
        val initialAgent = intent?.getBooleanExtra("agent", initialMode == "widget_repro") == true
        setContent {
            var themeMode by remember { mutableStateOf(if (initialDark) ThemeMode.DARK else ThemeMode.LIGHT) }
            RhoTheme(themeMode = themeMode) {
                LlmRenderHarnessScreen(
                    themeMode = themeMode,
                    initialMode = initialMode,
                    initialAgentStyle = initialAgent,
                    onToggleTheme = {
                        themeMode = if (themeMode == ThemeMode.DARK) ThemeMode.LIGHT else ThemeMode.DARK
                    },
                )
            }
        }
    }
}

private sealed interface HarnessOverlay {
    data class HtmlPreview(
        val html: String,
        val title: String,
        val isWidget: Boolean,
        val startInCode: Boolean,
    ) : HarnessOverlay

    data class CodeViewer(
        val code: String,
        val language: String,
    ) : HarnessOverlay
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LlmRenderHarnessScreen(
    themeMode: ThemeMode,
    initialMode: String = "",
    initialAgentStyle: Boolean = false,
    onToggleTheme: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val snackbarHostState = remember { SnackbarHostState() }
    val listState = rememberLazyListState()
    val appContext = LocalContext.current.applicationContext
    val widgetWebViewPool = remember(appContext) { WidgetWebViewPool(appContext) }
    val lifecycleOwner = LocalLifecycleOwner.current
    var activityResumed by remember { mutableStateOf(true) }
    var overlay by remember { mutableStateOf<HarnessOverlay?>(null) }
    var streamingPlaceholders by remember { mutableStateOf(false) }
    var isAgentStyle by remember { mutableStateOf(initialAgentStyle) }
    val isWidgetRepro = initialMode == "widget_repro"

    BackHandler(enabled = overlay != null) {
        overlay = null
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> activityResumed = true
                Lifecycle.Event.ON_PAUSE -> activityResumed = false
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val isForeground = overlay == null
    LaunchedEffect(widgetWebViewPool, activityResumed, isForeground) {
        widgetWebViewPool.setForeground(activityResumed && isForeground)
    }

    LaunchedEffect(listState, widgetWebViewPool, isForeground) {
        if (!isForeground) return@LaunchedEffect
        snapshotFlow {
            widgetWebViewPool.candidateVersion
            if (listState.isScrollInProgress) {
                null
            } else {
                listState.layoutInfo.visibleItemsInfo.mapNotNull { info ->
                    val key = info.key as? String ?: return@mapNotNull null
                    if (widgetWebViewPool.isRegisteredCandidate(key)) key else null
                }
            }
        }
            .distinctUntilChanged()
            .collectLatest { visibleWidgetKeys ->
                widgetWebViewPool.setScrolling(visibleWidgetKeys == null)
                if (visibleWidgetKeys == null) return@collectLatest
                delay(80L)
                widgetWebViewPool.syncVisibleWidgets(visibleWidgetKeys)
            }
    }

    DisposableEffect(widgetWebViewPool) {
        onDispose { widgetWebViewPool.release() }
    }

    val providers = remember { listOf(demoProvider()) }
    val messages = remember(streamingPlaceholders, isWidgetRepro) {
        if (isWidgetRepro) buildWidgetReproMessages() else buildSpacingFixtureMessages(streamingPlaceholders)
    }
    val branchInfoMap = remember {
        mapOf(
            "a1" to BranchInfo(index = 0, count = 2, prevId = null, nextId = "a1_alt"),
        )
    }
    val streamingMessageId = if (streamingPlaceholders && !isWidgetRepro) "a1" else null
    val chatItems by produceState<List<ChatListItem>>(
        initialValue = emptyList(),
        key1 = messages,
        key2 = streamingMessageId,
        key3 = isAgentStyle,
    ) {
        val lastAssistantIdx = messages.indexOfLast { it.role == MessageRole.ASSISTANT }
        value = buildChatListItems(
            messages = messages,
            providers = providers,
            branchInfoMap = branchInfoMap,
            streamingMessageId = streamingMessageId,
            lastAssistantIndex = lastAssistantIdx,
            options = ChatListBuildOptions(
                isRhoAgentImStyle = isAgentStyle,
                lookupCapabilities = {
                    ModelCapabilities(
                        contextWindow = 128_000,
                        supportsReasoning = true,
                        supportsTools = true,
                    )
                },
            ),
        )
    }

    var expandedActivityGroupIds by remember { mutableStateOf(emptySet<String>()) }
    var stickyThinkingHeader by remember { mutableStateOf<StickyThinkingHeader?>(null) }
    var listViewportTopInWindow by remember { mutableFloatStateOf(Float.NaN) }
    val listTopPaddingPx = with(density) { 12.dp.toPx() }

    val realClipboard = LocalClipboard.current
    val view = LocalView.current
    val interceptingClipboard = remember(realClipboard) {
        QuoteInterceptingClipboard(realClipboard) { quoted ->
            scope.launch {
                snackbarHostState.showSnackbar("已引用：${quoted.take(36)}")
            }
        }
    }
    val quoteToolbar = remember(view, interceptingClipboard) {
        QuoteTextToolbar(view) { onCopyRequested ->
            interceptingClipboard.captureVia(onCopyRequested)
        }
    }
    DisposableEffect(quoteToolbar) {
        onDispose { quoteToolbar.hide() }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Scaffold(
            snackbarHost = { SnackbarHost(snackbarHostState) },
            containerColor = MaterialTheme.colorScheme.surface,
            topBar = {
                TopAppBar(
                    title = {
                        Text(
                            text = "渲染间距测试",
                            style = MaterialTheme.typography.titleMedium,
                        )
                    },
                    actions = {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Surface(
                                onClick = {
                                    if (isWidgetRepro) {
                                        isAgentStyle = !isAgentStyle
                                    } else {
                                        streamingPlaceholders = !streamingPlaceholders
                                    }
                                },
                                shape = RoundedCornerShape(16.dp),
                                color = if (if (isWidgetRepro) isAgentStyle else streamingPlaceholders) {
                                    MaterialTheme.colorScheme.primaryContainer
                                } else {
                                    MaterialTheme.colorScheme.surfaceContainerHigh
                                },
                            ) {
                                Text(
                                    text = if (isWidgetRepro) {
                                        if (isAgentStyle) "Agent气泡" else "普通会话"
                                    } else {
                                        if (streamingPlaceholders) "流式占位中" else "静态占位"
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (if (isWidgetRepro) isAgentStyle else streamingPlaceholders) {
                                        MaterialTheme.colorScheme.onPrimaryContainer
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                )
                            }
                            IconButton(onClick = onToggleTheme) {
                                Icon(
                                    imageVector = if (themeMode == ThemeMode.DARK) {
                                        RhoIcons.LightMode
                                    } else {
                                        RhoIcons.DarkMode
                                    },
                                    contentDescription = "切换主题",
                                )
                            }
                        }
                    },
                )
            },
        ) { innerPadding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(top = innerPadding.calculateTopPadding()),
            ) {
                val itemCallbacks = ChatItemRenderCallbacks(
                    codeBg = MaterialTheme.colorScheme.surfaceContainerHighest,
                    codeHeaderBg = MaterialTheme.colorScheme.surfaceContainerHigh,
                    viewportTopInWindowProvider = { listViewportTopInWindow },
                    onToggleActivityGroup = { groupId, nextExpanded ->
                        expandedActivityGroupIds = if (nextExpanded) {
                            expandedActivityGroupIds + groupId
                        } else {
                            expandedActivityGroupIds - groupId
                        }
                    },
                    onStickyHeaderChange = { groupId, sticky ->
                        if (sticky != null) stickyThinkingHeader = sticky
                        else if (stickyThinkingHeader?.groupId == groupId) stickyThinkingHeader = null
                    },
                    onCollapseScrollToHeader = { headerTopY ->
                        quoteToolbar.hide()
                        if (!listViewportTopInWindow.isNaN()) {
                            val delta = headerTopY - (listViewportTopInWindow + listTopPaddingPx)
                            if (delta < 0f) scope.launch { listState.animateScrollBy(delta) }
                        }
                    },
                    onEditUserMessage = {
                        scope.launch { snackbarHostState.showSnackbar("触发：编辑消息") }
                    },
                    onRetryUserMessage = {
                        scope.launch { snackbarHostState.showSnackbar("触发：重试消息") }
                    },
                    onSwitchBranch = {
                        scope.launch { snackbarHostState.showSnackbar("触发：切换分支") }
                    },
                    onRegenerateMessage = {
                        scope.launch { snackbarHostState.showSnackbar("触发：重新生成") }
                    },
                    onRetryCurrentRound = {
                        scope.launch { snackbarHostState.showSnackbar("触发：重试当前轮") }
                    },
                    onPreviewHtml = { html, title ->
                        overlay = HarnessOverlay.HtmlPreview(html, title, isWidget = false, startInCode = false)
                    },
                    onOpenHtmlCode = { html, title ->
                        overlay = HarnessOverlay.HtmlPreview(html, title, isWidget = false, startInCode = true)
                    },
                    onPreviewWidget = { code, title ->
                        overlay = HarnessOverlay.HtmlPreview(code, title, isWidget = true, startInCode = false)
                    },
                    onOpenWidgetCode = { code, title ->
                        overlay = HarnessOverlay.HtmlPreview(code, title, isWidget = true, startInCode = true)
                    },
                    onOpenCodeViewer = { code, language ->
                        overlay = HarnessOverlay.CodeViewer(code, language)
                    },
                )

                ProvideRhoMarkdownEnvironment(
                    onPreviewHtml = itemCallbacks.onPreviewHtml,
                    onOpenHtmlCode = itemCallbacks.onOpenHtmlCode,
                    onOpenCodeViewer = itemCallbacks.onOpenCodeViewer,
                ) {
                    ProvideQuoteTextContextMenu(interceptingClipboard = interceptingClipboard) {
                        CompositionLocalProvider(
                            LocalTextToolbar provides quoteToolbar,
                            LocalWidgetWebViewPool provides widgetWebViewPool,
                        ) {
                            LazyColumn(
                                state = listState,
                                contentPadding = PaddingValues(
                                    start = 16.dp,
                                    end = 16.dp,
                                    top = 12.dp,
                                    bottom = 32.dp,
                                ),
                                verticalArrangement = Arrangement.Top,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .navigationBarsPadding()
                                    .onGloballyPositioned { coords ->
                                        listViewportTopInWindow = coords.positionInWindow().y
                                    },
                            ) {
                                itemsIndexed(
                                    items = chatItems,
                                    key = { _, item -> item.key },
                                    contentType = { _, item -> item.contentType },
                                ) { index, item ->
                                    val topSpacing = computeChatItemTopSpacing(
                                        prev = chatItems.getOrNull(index - 1),
                                        current = item,
                                    )
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(top = topSpacing),
                                    ) {
                                        ChatListItemContent(
                                            item = item,
                                            callbacks = itemCallbacks,
                                            isStreaming = streamingPlaceholders,
                                            isActivityExpanded = item is ChatListItem.AssistantActivity &&
                                                item.group.id in expandedActivityGroupIds,
                                        )
                                    }
                                }
                                item(key = "__bottom_pad__") {
                                    Spacer(modifier = Modifier.height(24.dp))
                                }
                            }
                        }
                    }
                }

                stickyThinkingHeader?.let { pinned ->
                    StickyThinkingHeaderBar(
                        state = pinned,
                        modifier = Modifier.align(Alignment.TopCenter),
                    )
                }
            }
        }

        when (val active = overlay) {
            is HarnessOverlay.HtmlPreview -> Surface(modifier = Modifier.fillMaxSize()) {
                HtmlPreviewScreen(
                    html = active.html,
                    title = active.title,
                    isWidget = active.isWidget,
                    startInCode = active.startInCode,
                    onQuoteText = { quoted ->
                        scope.launch { snackbarHostState.showSnackbar("已引用：${quoted.take(36)}") }
                    },
                    onBack = { overlay = null },
                )
            }

            is HarnessOverlay.CodeViewer -> Surface(modifier = Modifier.fillMaxSize()) {
                CodeViewerScreen(
                    code = active.code,
                    language = active.language,
                    onQuoteText = { quoted ->
                        scope.launch { snackbarHostState.showSnackbar("已引用：${quoted.take(36)}") }
                    },
                    onPreviewHtml = { html, title ->
                        overlay = HarnessOverlay.HtmlPreview(html, title, isWidget = false, startInCode = false)
                    },
                    onPreviewWidget = { code, title ->
                        overlay = HarnessOverlay.HtmlPreview(code, title, isWidget = true, startInCode = false)
                    },
                    onBack = { overlay = null },
                )
            }

            null -> Unit
        }
    }
}
