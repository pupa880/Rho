package app.rho.ui.screens

import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.rho.core.model.BuiltInWebProviderPresets
import app.rho.core.model.ProviderConfig
import app.rho.core.model.WebFetchResponse
import app.rho.core.model.WebProviderConfig
import app.rho.core.model.WebProviderKind
import app.rho.core.model.WebProviderPreset
import app.rho.core.model.WebSearchResponse
import app.rho.core.model.findMatchingLlmProviderForWebPreset
import app.rho.ui.components.RhoInfoBanner
import app.rho.ui.components.SecretOutlinedTextField
import app.rho.ui.components.UnsavedChangesDialog
import app.rho.ui.components.WebProviderIcon
import app.rho.ui.components.scrollableForm
import app.rho.ui.icons.RhoIcons
import app.rho.ui.motion.RhoCollapsibleSection
import app.rho.ui.motion.RhoReveal
import app.rho.ui.theme.RhoIconSize
import app.rho.ui.theme.RhoTone
import kotlinx.coroutines.launch

@Immutable
data class WebProviderEditorUiState(
    val preset: WebProviderPreset,
    val existing: WebProviderConfig?,
    val isCurrentlyActive: Boolean,
    val llmProviders: List<ProviderConfig>,
)

@Immutable
data class WebProviderEditorActions(
    val onTestSearch: suspend (WebProviderConfig) -> Result<WebSearchResponse>,
    val onTestFetch: suspend (WebProviderConfig) -> Result<WebFetchResponse>,
    val onSave: (WebProviderConfig, setActive: Boolean) -> Unit,
    val onDelete: (() -> Unit)? = null,
    val onBack: () -> Unit,
)

private data class WebProviderAdvancedState(
    val presetKind: WebProviderKind,
    val baseUrl: String,
    val searchCount: Int,
    val includeContent: Boolean,
    val zhipuEngine: String,
    val useDefaultUa: Boolean,
    val headers: SnapshotStateList<Pair<String, String>>,
)

private data class WebProviderAdvancedCallbacks(
    val onBaseUrlChange: (String) -> Unit,
    val onSearchCountChange: (Int) -> Unit,
    val onIncludeContentChange: (Boolean) -> Unit,
    val onZhipuEngineChange: (String) -> Unit,
    val onUseDefaultUaChange: (Boolean) -> Unit,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WebProviderEditorScreen(
    state: WebProviderEditorUiState,
    actions: WebProviderEditorActions,
) {
    val preset = state.preset
    val existing = state.existing
    val scope = rememberCoroutineScope()
    val matchingLlm = remember(preset, state.llmProviders) {
        findMatchingLlmProviderForWebPreset(preset, state.llmProviders)
    }

    val apiKeyState = rememberTextFieldState(existing?.apiKey.orEmpty())
    val apiKeyText = apiKeyState.text.toString()
    var showApiKey by remember { mutableStateOf(false) }
    var baseUrl by remember(existing?.id) { mutableStateOf(existing?.baseUrl ?: preset.baseUrl) }
    var setActive by remember(existing?.id, state.isCurrentlyActive) {
        mutableStateOf(if (existing == null) true else state.isCurrentlyActive)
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
    val initialSetActive = remember(existing?.id, state.isCurrentlyActive) {
        if (existing == null) true else state.isCurrentlyActive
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

    fun runSearchTest() {
        val draft = buildDraft()
        testingSearch = true
        testResultText = null
        val start = System.currentTimeMillis()
        scope.launch {
            val res = actions.onTestSearch(draft)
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
    }

    fun runFetchTest() {
        val draft = buildDraft()
        testingFetch = true
        testResultText = null
        val start = System.currentTimeMillis()
        scope.launch {
            val res = actions.onTestFetch(draft)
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
    }

    fun requestBack() {
        if (hasUnsavedChanges) showUnsavedDialog = true else actions.onBack()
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
                        Icon(RhoIcons.Back, contentDescription = "返回")
                    }
                },
                actions = {
                    if (actions.onDelete != null) {
                        IconButton(onClick = actions.onDelete) {
                            Icon(RhoIcons.Delete, contentDescription = "清除配置")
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
                        actions.onSave(draft, setActive && draft.isConfigured)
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
            WebProviderPresetHeaderCard(preset = preset)

            SecretOutlinedTextField(
                state = apiKeyState,
                visible = showApiKey,
                onToggleVisible = { showApiKey = !showApiKey },
                label = { Text("API Key") },
                placeholder = { Text("请输入 ${preset.name} API Key") },
                modifier = Modifier.fillMaxWidth(),
            )

            if (matchingLlm != null) {
                AssistChip(
                    onClick = { apiKeyState.setTextAndPlaceCursorAtEnd(matchingLlm.apiKey) },
                    leadingIcon = {
                        Icon(RhoIcons.Key, contentDescription = null, modifier = Modifier.size(RhoIconSize.md))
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

            WebProviderTestButtonsRow(
                supportsFetch = preset.supportsFetch,
                enabled = apiKeyText.isNotBlank() && !testingSearch && !testingFetch,
                testingSearch = testingSearch,
                testingFetch = testingFetch,
                onTestSearch = ::runSearchTest,
                onTestFetch = ::runFetchTest,
            )

            RhoReveal(
                value = testResultText?.let { testIsError to it },
            ) { (shownError, shownText) ->
                RhoInfoBanner(
                    text = shownText,
                    tone = if (shownError) RhoTone.DANGER else RhoTone.SUCCESS,
                )
            }

            HorizontalDivider()

            RhoCollapsibleSection(
                title = "高级选项",
                expanded = showAdvanced,
                onToggle = { showAdvanced = !showAdvanced },
            ) {
                WebProviderAdvancedOptionsContent(
                    state = WebProviderAdvancedState(
                        presetKind = preset.kind,
                        baseUrl = baseUrl,
                        searchCount = searchCount,
                        includeContent = includeContent,
                        zhipuEngine = zhipuEngine,
                        useDefaultUa = useDefaultUa,
                        headers = headers,
                    ),
                    callbacks = WebProviderAdvancedCallbacks(
                        onBaseUrlChange = { baseUrl = it },
                        onSearchCountChange = { searchCount = it },
                        onIncludeContentChange = { includeContent = it },
                        onZhipuEngineChange = { zhipuEngine = it },
                        onUseDefaultUaChange = { useDefaultUa = it },
                    ),
                )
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
                actions.onSave(draft, setActive && draft.isConfigured)
            },
            onDiscardAndExit = {
                showUnsavedDialog = false
                actions.onBack()
            },
            onDismiss = { showUnsavedDialog = false },
        )
    }
}

@Composable
private fun WebProviderPresetHeaderCard(preset: WebProviderPreset) {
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
}

@Composable
private fun WebProviderTestButtonsRow(
    supportsFetch: Boolean,
    enabled: Boolean,
    testingSearch: Boolean,
    testingFetch: Boolean,
    onTestSearch: () -> Unit,
    onTestFetch: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        OutlinedButton(
            onClick = onTestSearch,
            enabled = enabled,
            modifier = Modifier.weight(1f),
        ) {
            if (testingSearch) {
                CircularProgressIndicator(modifier = Modifier.size(RhoIconSize.sm), strokeWidth = 2.dp)
            } else {
                Icon(RhoIcons.Play, contentDescription = null, modifier = Modifier.size(RhoIconSize.md))
            }
            Spacer(modifier = Modifier.width(6.dp))
            Text("测试搜索")
        }
        if (supportsFetch) {
            OutlinedButton(
                onClick = onTestFetch,
                enabled = enabled,
                modifier = Modifier.weight(1f),
            ) {
                if (testingFetch) {
                    CircularProgressIndicator(modifier = Modifier.size(RhoIconSize.sm), strokeWidth = 2.dp)
                } else {
                    Icon(RhoIcons.Web, contentDescription = null, modifier = Modifier.size(RhoIconSize.md))
                }
                Spacer(modifier = Modifier.width(6.dp))
                Text("测试抓取")
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WebProviderAdvancedOptionsContent(
    state: WebProviderAdvancedState,
    callbacks: WebProviderAdvancedCallbacks,
) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        OutlinedTextField(
            value = state.baseUrl,
            onValueChange = callbacks.onBaseUrlChange,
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
                    selected = state.searchCount == count,
                    onClick = { callbacks.onSearchCountChange(count) },
                    label = { Text("$count 条") },
                )
            }
        }

        if (state.presetKind == WebProviderKind.ZHIPU) {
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
                        selected = state.zhipuEngine == value,
                        onClick = { callbacks.onZhipuEngineChange(value) },
                        label = { Text(label) },
                    )
                }
            }
        } else {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { callbacks.onIncludeContentChange(!state.includeContent) },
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
                Switch(checked = state.includeContent, onCheckedChange = callbacks.onIncludeContentChange)
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { callbacks.onUseDefaultUaChange(!state.useDefaultUa) },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text("使用默认 Firefox User-Agent", style = MaterialTheme.typography.bodyMedium)
            Switch(checked = state.useDefaultUa, onCheckedChange = callbacks.onUseDefaultUaChange)
        }

        WebProviderCustomHeadersEditor(headers = state.headers)
        Spacer(modifier = Modifier.height(8.dp))
    }
}

@Composable
private fun WebProviderCustomHeadersEditor(
    headers: SnapshotStateList<Pair<String, String>>,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text("自定义请求头", style = MaterialTheme.typography.labelMedium)
            TextButton(onClick = { headers.add("" to "") }) {
                Icon(RhoIcons.Add, contentDescription = null, modifier = Modifier.size(RhoIconSize.sm))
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
                    Icon(RhoIcons.Delete, contentDescription = "删除")
                }
            }
        }
    }
}
