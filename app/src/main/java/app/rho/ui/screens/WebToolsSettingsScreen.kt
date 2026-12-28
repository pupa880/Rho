package app.rho.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.rho.core.model.BuiltInWebProviderPresets
import app.rho.core.model.CurlConfig
import app.rho.core.model.ProviderConfig
import app.rho.core.model.QuickJsConfig
import app.rho.core.model.ToolCategory
import app.rho.core.model.WebFetchResponse
import app.rho.core.model.WebProviderConfig
import app.rho.core.model.WebProviderKind
import app.rho.core.model.WebProviderPreset
import app.rho.core.model.WebSearchResponse
import app.rho.core.model.WorkspaceConfig
import app.rho.core.model.findMatchingLlmProviderForWebPreset
import app.rho.ui.components.UnsavedChangesDialog
import app.rho.ui.components.WebProviderIcon
import app.rho.ui.components.scrollableForm
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ToolsSettingsScreen(
    activeWebProviderName: String?,
    configuredWebProviderCount: Int,
    enabledConnectorCount: Int = 0,
    totalConnectorCount: Int = 0,
    quickJsConfig: QuickJsConfig = QuickJsConfig(),
    curlConfig: CurlConfig = CurlConfig(),
    workspaceConfig: WorkspaceConfig = WorkspaceConfig(),
    onOpenCategory: (ToolCategory) -> Unit,
    onBack: () -> Unit,
) {
    val normJs = remember(quickJsConfig) { quickJsConfig.normalized() }
    val normCurl = remember(curlConfig) { curlConfig.normalized() }
    val normWs = remember(workspaceConfig) { workspaceConfig.normalized() }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("工具") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "返回")
                    }
                },
            )
        },
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            items(ToolCategory.entries, key = { it.name }) { category ->
                val supporting = when (category) {
                    ToolCategory.WORKSPACE -> "默认开启 · 单文件 ${normWs.maxSingleFileMb}MB · 总配额 ${normWs.maxTotalMb}MB"
                    ToolCategory.INTERNET -> when {
                        !activeWebProviderName.isNullOrBlank() -> "当前启用：$activeWebProviderName"
                        configuredWebProviderCount > 0 -> "已配置 $configuredWebProviderCount 个提供商（未启用）"
                        else -> "未配置提供商"
                    }
                    ToolCategory.NETWORK -> {
                        val methodPart = if (normCurl.allowWriteMethods) "允许写方法" else "仅 GET/HEAD"
                        val netPart = if (normCurl.allowPrivateNetwork) "允许内网" else "禁内网"
                        "curl · $methodPart · $netPart · 上限 ${normCurl.maxResponseKb}KB"
                    }
                    ToolCategory.CONNECTORS -> when {
                        enabledConnectorCount > 0 -> "已启用 $enabledConnectorCount 个连接器"
                        totalConnectorCount > 0 -> "内置 $totalConnectorCount 个连接器"
                        else -> "暂无可用连接器"
                    }
                    ToolCategory.VISION -> "默认开启 · 支持 URL / Base64 · 仅视觉模型生效"
                    ToolCategory.SCRIPTING -> "QuickJS · 默认超时 ${normJs.defaultTimeoutSeconds}s · 上限 ${normJs.maxExternalCalls} 次调用"
                }
                ListItem(
                    leadingContent = {
                        Icon(
                            imageVector = when (category) {
                                ToolCategory.WORKSPACE -> Icons.Outlined.Folder
                                ToolCategory.INTERNET -> Icons.Outlined.Language
                                ToolCategory.NETWORK -> Icons.Outlined.Terminal
                                ToolCategory.CONNECTORS -> Icons.Outlined.Extension
                                ToolCategory.VISION -> Icons.Outlined.Image
                                ToolCategory.SCRIPTING -> Icons.Outlined.Code
                            },
                            contentDescription = null,
                        )
                    },
                    supportingContent = { Text(supporting) },
                    trailingContent = { Icon(Icons.Outlined.ChevronRight, contentDescription = null) },
                    modifier = Modifier.clickable { onOpenCategory(category) },
                ) { Text(category.label) }
                HorizontalDivider()
            }
        }
    }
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
                title = { Text("互联网工具") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "返回")
                    }
                },
            )
        },
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            item {
                Text(
                    text = "网络搜索与网页抓取共用同一个提供商，同一时刻仅启用一个。点击条目配置 API Key。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                )
                HorizontalDivider()
            }
            items(BuiltInWebProviderPresets.ALL, key = { it.kind.name }) { preset ->
                val cfg = configByKind[preset.kind]
                val isConfigured = cfg?.isConfigured == true
                val isActive = isConfigured && cfg.id == activeWebProviderId
                val capsLabel = buildList {
                    if (preset.supportsSearch) add("搜索")
                    if (preset.supportsImageSearch) add("搜图")
                    if (preset.supportsFetch) add("抓取")
                }.let { caps -> if (caps.size == 1) "仅${caps.first()}" else caps.joinToString(" · ") }
                val statusLabel = when {
                    isActive -> "使用中"
                    isConfigured -> "已配置"
                    else -> "未配置"
                }
                ListItem(
                    leadingContent = {
                        WebProviderIcon(kind = preset.kind, size = 24.dp)
                    },
                    supportingContent = {
                        Text(
                            text = "$statusLabel · $capsLabel",
                            color = if (isActive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    },
                    trailingContent = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (isConfigured) {
                                RadioButton(
                                    selected = isActive,
                                    onClick = {
                                        onSelectActive(if (isActive) null else cfg.id)
                                    },
                                )
                            }
                            Icon(Icons.Outlined.ChevronRight, contentDescription = null)
                        }
                    },
                    modifier = Modifier.clickable { onEditPreset(preset.kind) },
                ) {
                    Text(preset.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                HorizontalDivider()
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun WebProviderEditorScreen(
    preset: WebProviderPreset,
    existing: WebProviderConfig?,
    isCurrentlyActive: Boolean,
    llmProviders: List<ProviderConfig>,
    onTestSearch: suspend (WebProviderConfig) -> Result<WebSearchResponse>,
    onTestFetch: suspend (WebProviderConfig) -> Result<WebFetchResponse>,
    onSave: (WebProviderConfig, setActive: Boolean) -> Unit,
    onDelete: (() -> Unit)? = null,
    onBack: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val matchingLlm = remember(preset, llmProviders) {
        findMatchingLlmProviderForWebPreset(preset, llmProviders)
    }

    val apiKeyState = rememberTextFieldState(existing?.apiKey.orEmpty())
    val apiKeyText = apiKeyState.text.toString()
    var showApiKey by remember { mutableStateOf(false) }
    var baseUrl by remember(existing?.id) { mutableStateOf(existing?.baseUrl ?: preset.baseUrl) }
    var setActive by remember(existing?.id, isCurrentlyActive) {
        mutableStateOf(if (existing == null) true else isCurrentlyActive)
    }
    var searchCount by remember(existing?.id) { mutableIntStateOf(existing?.searchCount ?: 5) }
    var includeContent by remember(existing?.id) { mutableStateOf(existing?.includeContent ?: false) }
    var zhipuEngine by remember(existing?.id) { mutableStateOf(existing?.zhipuSearchEngine ?: "search_std") }
    var useDefaultUa by remember(existing?.id) { mutableStateOf(existing?.useDefaultUserAgent ?: true) }
    var showAdvanced by remember { mutableStateOf(false) }

    val headers = remember(existing?.id) {
        mutableStateListOf<Pair<String, String>>().apply {
            existing?.customHeaders?.forEach { (k, v) -> add(k to v) }
        }
    }

    var testingSearch by remember { mutableStateOf(false) }
    var testingFetch by remember { mutableStateOf(false) }
    var testResultText by remember { mutableStateOf<String?>(null) }
    var testIsError by remember { mutableStateOf(false) }
    var showUnsavedDialog by remember { mutableStateOf(false) }

    val initialApiKey = remember(existing?.id) { existing?.apiKey?.trim().orEmpty() }
    val initialBaseUrl = remember(existing?.id, preset.baseUrl) { (existing?.baseUrl ?: preset.baseUrl).trim() }
    val initialSetActive = remember(existing?.id, isCurrentlyActive) {
        if (existing == null) true else isCurrentlyActive
    }
    val initialSearchCount = remember(existing?.id) { existing?.searchCount ?: 5 }
    val initialIncludeContent = remember(existing?.id) { existing?.includeContent ?: false }
    val initialZhipuEngine = remember(existing?.id) { existing?.zhipuSearchEngine ?: "search_std" }
    val initialUseDefaultUa = remember(existing?.id) { existing?.useDefaultUserAgent ?: true }
    val initialHeaders = remember(existing?.id) {
        existing?.customHeaders
            ?.filter { it.key.isNotBlank() }
            ?.entries
            ?.associate { it.key.trim() to it.value.trim() }
            .orEmpty()
    }
    val currentHeadersMap = headers
        .filter { it.first.isNotBlank() }
        .associate { it.first.trim() to it.second.trim() }
    val hasUnsavedChanges = apiKeyText.trim() != initialApiKey ||
        baseUrl.trim() != initialBaseUrl ||
        setActive != initialSetActive ||
        searchCount != initialSearchCount ||
        includeContent != initialIncludeContent ||
        zhipuEngine != initialZhipuEngine ||
        useDefaultUa != initialUseDefaultUa ||
        currentHeadersMap != initialHeaders

    fun buildDraft(): WebProviderConfig = WebProviderConfig(
        id = existing?.id ?: preset.defaultId,
        kind = preset.kind,
        name = preset.name,
        baseUrl = baseUrl.trim().ifEmpty { preset.baseUrl },
        apiKey = apiKeyText.trim(),
        customHeaders = currentHeadersMap,
        useDefaultUserAgent = useDefaultUa,
        searchCount = searchCount.coerceIn(1, 20),
        includeContent = includeContent,
        zhipuSearchEngine = zhipuEngine,
    )

    fun requestBack() {
        if (hasUnsavedChanges) showUnsavedDialog = true else onBack()
    }

    BackHandler(enabled = hasUnsavedChanges) {
        showUnsavedDialog = true
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(preset.name) },
                navigationIcon = {
                    IconButton(onClick = { requestBack() }) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    if (onDelete != null) {
                        IconButton(onClick = onDelete) {
                            Icon(Icons.Outlined.DeleteOutline, contentDescription = "清除配置")
                        }
                    }
                },
            )
        },
        bottomBar = {
            Surface(tonalElevation = 2.dp) {
                Button(
                    onClick = {
                        val draft = buildDraft()
                        onSave(draft, setActive && draft.isConfigured)
                    },
                    enabled = baseUrl.isNotBlank(),
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(16.dp),
                ) {
                    Text("保存")
                }
            }
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .scrollableForm(innerPadding)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    WebProviderIcon(kind = preset.kind, size = 28.dp)
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = buildList {
                                if (preset.supportsSearch) add("网络搜索")
                                if (preset.supportsImageSearch) add("图片搜索")
                                if (preset.supportsFetch) add("网页抓取")
                            }.let { caps ->
                                if (caps.size == 1) "支持：仅${caps.first()}" else "支持：${caps.joinToString(" + ")}"
                            },
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        if (preset.hint.isNotBlank()) {
                            Text(
                                text = preset.hint,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            OutlinedSecureTextField(
                state = apiKeyState,
                label = { Text("API Key") },
                placeholder = { Text("请输入 ${preset.name} API Key") },
                textObfuscationMode = if (showApiKey) TextObfuscationMode.Visible else TextObfuscationMode.RevealLastTyped,
                trailingIcon = {
                    IconButton(onClick = { showApiKey = !showApiKey }) {
                        Icon(
                            if (showApiKey) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                            contentDescription = if (showApiKey) "隐藏 API Key" else "显示 API Key",
                        )
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            )

            if (matchingLlm != null) {
                AssistChip(
                    onClick = { apiKeyState.setTextAndPlaceCursorAtEnd(matchingLlm.apiKey) },
                    leadingIcon = {
                        Icon(Icons.Outlined.Key, contentDescription = null, modifier = Modifier.size(18.dp))
                    },
                    label = { Text("从模型提供商「${matchingLlm.name}」一键填入 Key") },
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(enabled = apiKeyText.isNotBlank()) { setActive = !setActive }
                    .padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("设为当前使用的提供商", style = MaterialTheme.typography.bodyLarge)
                    Text(
                        text = if (apiKeyText.isBlank()) "填写 API Key 后可启用" else "启用后网络搜索与抓取将使用此提供商",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = setActive && apiKeyText.isNotBlank(),
                    enabled = apiKeyText.isNotBlank(),
                    onCheckedChange = { setActive = it },
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = {
                        val draft = buildDraft()
                        testingSearch = true
                        testResultText = null
                        val start = System.currentTimeMillis()
                        scope.launch {
                            val res = onTestSearch(draft)
                            val elapsed = ((System.currentTimeMillis() - start) / 100L) / 10.0
                            testingSearch = false
                            res.fold(
                                onSuccess = { resp ->
                                    testIsError = false
                                    val preview = resp.results.firstOrNull()?.title?.let { "，首条：「$it」" }.orEmpty()
                                    testResultText = "搜索成功（${resp.results.size} 条，${elapsed}s）$preview"
                                },
                                onFailure = { err ->
                                    testIsError = true
                                    testResultText = "搜索失败（${elapsed}s）：${err.message}"
                                },
                            )
                        }
                    },
                    enabled = apiKeyText.isNotBlank() && !testingSearch && !testingFetch,
                    modifier = Modifier.weight(1f),
                ) {
                    if (testingSearch) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(Icons.Outlined.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                    }
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("测试搜索")
                }
                if (preset.supportsFetch) {
                    OutlinedButton(
                        onClick = {
                            val draft = buildDraft()
                            testingFetch = true
                            testResultText = null
                            val start = System.currentTimeMillis()
                            scope.launch {
                                val res = onTestFetch(draft)
                                val elapsed = ((System.currentTimeMillis() - start) / 100L) / 10.0
                                testingFetch = false
                                res.fold(
                                    onSuccess = { resp ->
                                        testIsError = false
                                        val title = resp.title.ifBlank { resp.url }
                                        testResultText = "抓取成功（${resp.content.length} 字符，${elapsed}s）：$title"
                                    },
                                    onFailure = { err ->
                                        testIsError = true
                                        testResultText = "抓取失败（${elapsed}s）：${err.message}"
                                    },
                                )
                            }
                        },
                        enabled = apiKeyText.isNotBlank() && !testingSearch && !testingFetch,
                        modifier = Modifier.weight(1f),
                    ) {
                        if (testingFetch) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        } else {
                            Icon(Icons.Outlined.Language, contentDescription = null, modifier = Modifier.size(18.dp))
                        }
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("测试抓取")
                    }
                }
            }

            if (testResultText != null) {
                Surface(
                    color = if (testIsError) {
                        MaterialTheme.colorScheme.errorContainer
                    } else {
                        MaterialTheme.colorScheme.secondaryContainer
                    },
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = if (testIsError) Icons.Outlined.ErrorOutline else Icons.Outlined.CheckCircle,
                            contentDescription = null,
                            tint = if (testIsError) {
                                MaterialTheme.colorScheme.onErrorContainer
                            } else {
                                MaterialTheme.colorScheme.onSecondaryContainer
                            },
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = testResultText.orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                            color = if (testIsError) {
                                MaterialTheme.colorScheme.onErrorContainer
                            } else {
                                MaterialTheme.colorScheme.onSecondaryContainer
                            },
                        )
                    }
                }
            }

            HorizontalDivider()

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { showAdvanced = !showAdvanced }
                    .padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("高级选项", style = MaterialTheme.typography.titleSmall)
                Icon(
                    imageVector = if (showAdvanced) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                    contentDescription = null,
                )
            }

            AnimatedVisibility(visible = showAdvanced) {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedTextField(
                        value = baseUrl,
                        onValueChange = { baseUrl = it },
                        label = { Text("Base URL") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )

                    Text(
                        text = "默认返回结果数",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        listOf(3, 5, 8, 10).forEach { count ->
                            FilterChip(
                                selected = searchCount == count,
                                onClick = { searchCount = count },
                                label = { Text("$count 条") },
                            )
                        }
                    }

                    if (preset.kind == WebProviderKind.ZHIPU) {
                        Text(
                            text = "智谱搜索引擎",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            BuiltInWebProviderPresets.ZHIPU_ENGINES.forEach { (value, label) ->
                                FilterChip(
                                    selected = zhipuEngine == value,
                                    onClick = { zhipuEngine = value },
                                    label = { Text(label) },
                                )
                            }
                        }
                    } else {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { includeContent = !includeContent },
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("搜索时同时返回正文", style = MaterialTheme.typography.bodyMedium)
                                Text(
                                    text = "结果更完整但会消耗更多 Token / 额度",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Switch(checked = includeContent, onCheckedChange = { includeContent = it })
                        }
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { useDefaultUa = !useDefaultUa },
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text("使用默认 Firefox User-Agent", style = MaterialTheme.typography.bodyMedium)
                        Switch(checked = useDefaultUa, onCheckedChange = { useDefaultUa = it })
                    }

                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text("自定义请求头", style = MaterialTheme.typography.labelMedium)
                            TextButton(onClick = { headers.add("" to "") }) {
                                Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("添加")
                            }
                        }
                        headers.forEachIndexed { idx, (k, v) ->
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                OutlinedTextField(
                                    value = k,
                                    onValueChange = { headers[idx] = it to v },
                                    label = { Text("Header") },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f),
                                )
                                OutlinedTextField(
                                    value = v,
                                    onValueChange = { headers[idx] = k to it },
                                    label = { Text("Value") },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f),
                                )
                                IconButton(onClick = { headers.removeAt(idx) }) {
                                    Icon(Icons.Outlined.DeleteOutline, contentDescription = "删除")
                                }
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                }
            }
        }
    }

    if (showUnsavedDialog) {
        UnsavedChangesDialog(
            message = "离开前是否保存对「${preset.name}」配置的更改？",
            canSave = baseUrl.isNotBlank(),
            saveBlockedHint = "请先填写 Base URL 才能保存",
            onSaveAndExit = {
                showUnsavedDialog = false
                val draft = buildDraft()
                onSave(draft, setActive && draft.isConfigured)
            },
            onDiscardAndExit = {
                showUnsavedDialog = false
                onBack()
            },
            onDismiss = { showUnsavedDialog = false },
        )
    }
}
