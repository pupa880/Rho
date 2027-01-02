package app.rho.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import app.rho.core.model.BuiltInToolId
import app.rho.core.model.BuiltInWebProviderPresets
import app.rho.core.model.CurlConfig
import app.rho.core.model.QuickJsConfig
import app.rho.core.model.ToolCategory
import app.rho.core.model.WebProviderConfig
import app.rho.core.model.WebProviderKind
import app.rho.core.model.WorkspaceConfig
import app.rho.ui.components.RhoGroupDivider
import app.rho.ui.components.RhoInfoBanner
import app.rho.ui.components.RhoSettingsGroup
import app.rho.ui.components.RhoSettingsRow
import app.rho.ui.components.RhoSettingsRowSlots
import app.rho.ui.components.RhoSettingsRowStyle
import app.rho.ui.components.RhoStatusPill
import app.rho.ui.components.WebProviderIcon
import app.rho.ui.icons.RhoIcons
import app.rho.ui.theme.RhoIconSize
import app.rho.ui.theme.RhoSpacing
import app.rho.ui.theme.RhoThemeTokens
import app.rho.ui.theme.RhoTone
import kotlinx.coroutines.launch

@Immutable
data class ToolsSettingsUiState(
    val activeWebProviderName: String? = null,
    val configuredWebProviderCount: Int = 0,
    val enabledConnectorCount: Int = 0,
    val totalConnectorCount: Int = 0,
    val mcpServerCount: Int = 0,
    val enabledMcpServerCount: Int = 0,
    val defaultEnabledTools: Set<BuiltInToolId> = setOf(BuiltInToolId.WORKSPACE, BuiltInToolId.READ_IMAGE),
    val quickJsConfig: QuickJsConfig = QuickJsConfig(),
    val curlConfig: CurlConfig = CurlConfig(),
    val workspaceConfig: WorkspaceConfig = WorkspaceConfig(),
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ToolsSettingsScreen(
    state: ToolsSettingsUiState,
    onOpenCategory: (ToolCategory) -> Unit,
    onOpenMcp: () -> Unit,
    onBack: () -> Unit,
) {
    val normJs = remember(state.quickJsConfig) { state.quickJsConfig.normalized() }
    val normCurl = remember(state.curlConfig) { state.curlConfig.normalized() }
    val normWs = remember(state.workspaceConfig) { state.workspaceConfig.normalized() }
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    val externalCategories = remember {
        listOf(ToolCategory.INTERNET, ToolCategory.CONNECTORS)
    }
    val sandboxCategories = remember {
        listOf(ToolCategory.WORKSPACE, ToolCategory.NETWORK, ToolCategory.SCRIPTING, ToolCategory.VISION)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("工具与连接器") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(RhoIcons.Back, contentDescription = "返回")
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(
                horizontal = RhoSpacing.lg,
                vertical = RhoSpacing.md,
            ),
            verticalArrangement = Arrangement.spacedBy(RhoSpacing.lg),
        ) {
            item(key = "group_external") {
                val mcpSupporting = if (state.mcpServerCount == 0) {
                    "未添加自定义远程服务器"
                } else {
                    "已启用 ${state.enabledMcpServerCount}/${state.mcpServerCount} 个远程服务器"
                }
                RhoSettingsGroup(title = "外部服务") {
                    externalCategories.forEach { category ->
                        val supporting = when (category) {
                            ToolCategory.INTERNET -> when {
                                !state.activeWebProviderName.isNullOrBlank() -> "当前启用：${state.activeWebProviderName}"
                                state.configuredWebProviderCount > 0 -> "已配置 ${state.configuredWebProviderCount} 个提供商（未启用）"
                                else -> "未配置提供商"
                            }
                            ToolCategory.CONNECTORS -> when {
                                state.enabledConnectorCount > 0 -> "已默认启用 ${state.enabledConnectorCount} 项 · 内置 ${state.totalConnectorCount} 项（含 MCP）"
                                state.totalConnectorCount > 0 -> "内置 ${state.totalConnectorCount} 项（含 MCP）· 在对话工具栏按需启用"
                                else -> "暂无可用连接器"
                            }
                            else -> ""
                        }
                        ToolCategoryRow(
                            category = category,
                            supporting = supporting,
                            showChevron = true,
                            onClick = { onOpenCategory(category) },
                        )
                        RhoGroupDivider()
                    }
                    RhoSettingsRow(
                        title = "MCP 服务器",
                        subtitle = mcpSupporting,
                        leadingIcon = RhoIcons.Mcp,
                        style = RhoSettingsRowStyle(showChevron = true),
                        onClick = onOpenMcp,
                    )
                }
            }

            item(key = "group_sandbox") {
                RhoSettingsGroup(title = "本地沙箱与运行限制") {
                    sandboxCategories.forEachIndexed { index, category ->
                        val isVision = category == ToolCategory.VISION
                        val supporting = when (category) {
                            ToolCategory.WORKSPACE -> {
                                val defaultState = if (BuiltInToolId.WORKSPACE in state.defaultEnabledTools) "默认开启" else "默认关闭"
                                "$defaultState · 单文件 ${normWs.maxSingleFileMb}MB · 总配额 ${normWs.maxTotalMb}MB"
                            }
                            ToolCategory.NETWORK -> {
                                val defaultState = if (BuiltInToolId.CURL in state.defaultEnabledTools) "默认开启" else "默认关闭"
                                val methodPart = if (normCurl.allowWriteMethods) "允许写方法" else "仅 GET/HEAD"
                                "$defaultState · $methodPart · 上限 ${normCurl.maxResponseKb}KB"
                            }
                            ToolCategory.SCRIPTING -> {
                                val defaultState = if (BuiltInToolId.RUN_JS in state.defaultEnabledTools) "默认开启" else "默认关闭"
                                "$defaultState · 超时 ${normJs.defaultTimeoutSeconds}s · 上限 ${normJs.maxExternalCalls} 次调用"
                            }
                            ToolCategory.VISION -> {
                                val defaultState = if (BuiltInToolId.READ_IMAGE in state.defaultEnabledTools) "默认开启" else "默认关闭"
                                "$defaultState · 仅视觉模型生效 · 在对话工具栏切换"
                            }
                            else -> ""
                        }
                        ToolCategoryRow(
                            category = category,
                            supporting = supporting,
                            showChevron = !isVision,
                            onClick = {
                                if (isVision) {
                                    scope.launch {
                                        snackbarHostState.currentSnackbarData?.dismiss()
                                        snackbarHostState.showSnackbar("「读取图片」仅对支持视觉的模型生效，可在对话工具面板随时开关")
                                    }
                                } else {
                                    onOpenCategory(category)
                                }
                            },
                        )
                        if (index < sandboxCategories.lastIndex) {
                            RhoGroupDivider()
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ToolCategoryRow(
    category: ToolCategory,
    supporting: String,
    showChevron: Boolean,
    onClick: () -> Unit,
) {
    val label = when (category) {
        ToolCategory.NETWORK -> "网络请求 (xh)"
        ToolCategory.SCRIPTING -> "脚本执行 (QuickJS)"
        else -> category.label
    }
    RhoSettingsRow(
        title = label,
        subtitle = supporting,
        leadingIcon = when (category) {
            ToolCategory.WORKSPACE -> RhoIcons.Workspace
            ToolCategory.INTERNET -> RhoIcons.Web
            ToolCategory.NETWORK -> RhoIcons.Terminal
            ToolCategory.CONNECTORS -> RhoIcons.Connectors
            ToolCategory.VISION -> RhoIcons.Image
            ToolCategory.SCRIPTING -> RhoIcons.Code
        },
        style = RhoSettingsRowStyle(showChevron = showChevron),
        onClick = onClick,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WebToolsSettingsScreen(
    webProviders: List<WebProviderConfig>,
    activeWebProviderId: String?,
    onSelectActive: (String?) -> Unit,
    onEditPreset: (WebProviderKind) -> Unit,
    onBack: () -> Unit,
) {
    val configByKind = remember(webProviders) { webProviders.associateBy { it.kind } }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("联网搜索与网页抓取") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(RhoIcons.Back, contentDescription = "返回")
                    }
                },
            )
        },
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(
                horizontal = RhoSpacing.lg,
                vertical = RhoSpacing.md,
            ),
            verticalArrangement = Arrangement.spacedBy(RhoSpacing.md),
        ) {
            item(key = "web_tools_intro") {
                RhoInfoBanner(
                    text = "网络搜索与网页抓取共用同一个提供商，同一时刻仅启用一个。点击条目配置 API Key。",
                    tone = RhoTone.INFO,
                )
            }
            item(key = "web_providers_group") {
                RhoSettingsGroup(title = "提供商列表") {
                    BuiltInWebProviderPresets.ALL.forEachIndexed { idx, preset ->
                        val cfg = configByKind[preset.kind]
                        val isConfigured = cfg?.isConfigured == true
                        val isActive = isConfigured && cfg.id == activeWebProviderId
                        val capsLabel = buildList {
                            if (preset.supportsSearch) add("搜索")
                            if (preset.supportsImageSearch) add("搜图")
                            if (preset.supportsFetch) add("抓取")
                        }.let { caps -> if (caps.size == 1) "仅${caps.first()}" else caps.joinToString(" · ") }
                        RhoSettingsRow(
                            title = preset.name,
                            subtitle = capsLabel,
                            slots = RhoSettingsRowSlots(
                                leading = {
                                    WebProviderIcon(kind = preset.kind, size = RhoIconSize.lg)
                                },
                                badge = when {
                                    isActive -> { { RhoStatusPill("使用中", tone = RhoTone.SUCCESS) } }
                                    isConfigured -> { { RhoStatusPill("已配置", tone = RhoTone.NEUTRAL) } }
                                    else -> null
                                },
                                trailing = {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        if (isConfigured) {
                                            RadioButton(
                                                selected = isActive,
                                                onClick = {
                                                    onSelectActive(if (isActive) null else cfg.id)
                                                },
                                            )
                                        }
                                        Icon(
                                            RhoIcons.ChevronRight,
                                            contentDescription = null,
                                            tint = RhoThemeTokens.colors.mutedContent,
                                            modifier = Modifier.size(RhoIconSize.md),
                                        )
                                    }
                                },
                            ),
                            onClick = { onEditPreset(preset.kind) },
                        )
                        if (idx < BuiltInWebProviderPresets.ALL.lastIndex) {
                            RhoGroupDivider()
                        }
                    }
                }
            }
        }
    }
}
