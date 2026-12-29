package app.rho.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.ArrowDropDown
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import app.rho.ui.components.SecretOutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.rho.core.data.ModelTestResult
import app.rho.core.model.BuiltInProviderPresets
import app.rho.core.model.CapabilitySource
import app.rho.core.model.LlmProtocolType
import app.rho.core.model.Modality
import app.rho.core.model.ModelCapabilities
import app.rho.core.model.ModelConfig
import app.rho.core.model.ProviderConfig
import app.rho.core.model.ReasoningEffort
import app.rho.core.protocol.DiscoveredModel
import app.rho.ui.BrandIcon
import app.rho.ui.components.LoadingFeedback
import app.rho.ui.components.UnsavedChangesDialog
import app.rho.ui.components.UsageFormatter
import app.rho.ui.components.imeAwareContent
import app.rho.ui.motion.RhoCollapsibleSection
import app.rho.ui.motion.RhoReveal
import app.rho.ui.motion.rememberOverlayTransitionSettled
import app.rho.ui.screens.provider.EditModelCapabilitiesDialog
import app.rho.ui.screens.provider.ManualAddModelDialog
import app.rho.ui.screens.provider.ModelCapabilityListItem
import app.rho.ui.screens.provider.ModelPickerSheet
import app.rho.ui.screens.provider.ProviderTestSection
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ProviderEditorScreen(
    existing: ProviderConfig?,
    lookupCapabilities: (modelId: String, providerBaseUrl: String?, providerName: String?) -> ModelCapabilities?,
    onFetchModels: suspend (ProviderConfig) -> Result<List<DiscoveredModel>>,
    onTestModel: suspend (ProviderConfig, String) -> Result<ModelTestResult>,
    onSave: (ProviderConfig) -> Unit,
    onDelete: (() -> Unit)? = null,
    onBack: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var name by remember(existing?.id) { mutableStateOf(existing?.name.orEmpty()) }
    var protocol by remember(existing?.id) { mutableStateOf(existing?.protocol ?: LlmProtocolType.OPENAI_CHAT) }
    var baseUrl by remember(existing?.id) { mutableStateOf(existing?.baseUrl.orEmpty()) }
    val apiKeyState = rememberTextFieldState(existing?.apiKey.orEmpty())
    var showApiKey by remember { mutableStateOf(false) }
    var useDefaultUa by remember(existing?.id) { mutableStateOf(existing?.useDefaultUserAgent ?: true) }
    var statefulResponses by remember(existing?.id) { mutableStateOf(existing?.statefulResponses ?: true) }
    var enabled by remember(existing?.id) { mutableStateOf(existing?.enabled ?: true) }
    var showAdvanced by remember { mutableStateOf(false) }

    val headers = remember(existing?.id) {
        mutableStateListOf<Pair<String, String>>().apply {
            existing?.customHeaders?.forEach { (k, v) -> add(k to v) }
        }
    }
    val models = remember(existing?.id) {
        mutableStateListOf<ModelConfig>().apply {
            existing?.models?.let { addAll(it) }
        }
    }

    val initialName = remember(existing?.id) { existing?.name?.trim().orEmpty() }
    val initialProtocol = remember(existing?.id) { existing?.protocol ?: LlmProtocolType.OPENAI_CHAT }
    val initialBaseUrl = remember(existing?.id) { existing?.baseUrl?.trim().orEmpty() }
    val initialApiKey = remember(existing?.id) { existing?.apiKey?.trim().orEmpty() }
    val initialUseDefaultUa = remember(existing?.id) { existing?.useDefaultUserAgent ?: true }
    val initialStatefulResponses = remember(existing?.id) { existing?.statefulResponses ?: true }
    val initialEnabled = remember(existing?.id) { existing?.enabled ?: true }
    val initialHeaders = remember(existing?.id) {
        existing?.customHeaders
            ?.filter { it.key.isNotBlank() }
            ?.entries
            ?.associate { it.key.trim() to it.value.trim() }
            .orEmpty()
    }
    val initialModels = remember(existing?.id) { existing?.models.orEmpty() }

    val currentHeadersMap = headers
        .filter { it.first.isNotBlank() }
        .associate { it.first.trim() to it.second.trim() }
    val hasUnsavedChanges = name.trim() != initialName ||
        protocol != initialProtocol ||
        baseUrl.trim() != initialBaseUrl ||
        apiKeyState.text.toString().trim() != initialApiKey ||
        useDefaultUa != initialUseDefaultUa ||
        statefulResponses != initialStatefulResponses ||
        enabled != initialEnabled ||
        currentHeadersMap != initialHeaders ||
        models.toList() != initialModels

    var showUnsavedDialog by remember { mutableStateOf(false) }
    var fetching by remember { mutableStateOf(false) }
    var fetchError by remember { mutableStateOf<String?>(null) }
    var discoveredModels by remember { mutableStateOf<List<DiscoveredModel>?>(null) }
    var showManualModelDialog by remember { mutableStateOf(false) }
    var editingModel by remember { mutableStateOf<ModelConfig?>(null) }

    val transitionSettled = rememberOverlayTransitionSettled()
    val mountModelsList = transitionSettled || models.size <= 6

    fun buildDraft(): ProviderConfig = ProviderConfig(
        id = existing?.id ?: java.util.UUID.randomUUID().toString(),
        name = name.trim().ifEmpty { "自定义提供商" },
        protocol = protocol,
        baseUrl = baseUrl.trim(),
        apiKey = apiKeyState.text.toString().trim(),
        customHeaders = currentHeadersMap,
        useDefaultUserAgent = useDefaultUa,
        enabled = enabled,
        statefulResponses = statefulResponses,
        models = models.toList(),
        createdAt = existing?.createdAt ?: System.currentTimeMillis(),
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
                title = { Text(if (existing == null) "添加提供商" else "编辑提供商") },
                navigationIcon = {
                    IconButton(onClick = { requestBack() }) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    if (onDelete != null) {
                        IconButton(onClick = onDelete) {
                            Icon(Icons.Outlined.DeleteOutline, contentDescription = "删除提供商")
                        }
                    }
                },
            )
        },
        bottomBar = {
            Surface(tonalElevation = 2.dp) {
                Button(
                    onClick = { onSave(buildDraft()) },
                    enabled = baseUrl.isNotBlank(),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                ) {
                    Text("保存提供商")
                }
            }
        },
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .imeAwareContent(innerPadding),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (existing == null) {
                item(key = "presets") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = "常用官方预设（点击快速填入）",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            for (preset in BuiltInProviderPresets.ALL) {
                                AssistChip(
                                    onClick = {
                                        name = preset.name
                                        protocol = preset.protocol
                                        baseUrl = preset.baseUrl
                                        statefulResponses = preset.protocol == LlmProtocolType.OPENAI_RESPONSES
                                    },
                                    label = { Text(preset.name) },
                                    leadingIcon = { BrandIcon(modelId = null, providerName = preset.name, size = 18.dp) },
                                )
                            }
                        }
                    }
                }
            }

            item(key = "basic_fields") {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it },
                        label = { Text("名称") },
                        placeholder = { Text("例如 DeepSeek / 公司中转") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )

                    Text(
                        text = "请求协议",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                        SegmentedButton(
                            selected = protocol == LlmProtocolType.OPENAI_CHAT,
                            onClick = { protocol = LlmProtocolType.OPENAI_CHAT },
                            shape = SegmentedButtonDefaults.itemShape(0, 2),
                        ) {
                            Text("OpenAI Chat")
                        }
                        SegmentedButton(
                            selected = protocol == LlmProtocolType.OPENAI_RESPONSES,
                            onClick = { protocol = LlmProtocolType.OPENAI_RESPONSES },
                            shape = SegmentedButtonDefaults.itemShape(1, 2),
                        ) {
                            Text("OpenAI Responses")
                        }
                    }

                    OutlinedTextField(
                        value = baseUrl,
                        onValueChange = { baseUrl = it },
                        label = { Text("Base URL") },
                        placeholder = { Text("https://api.example.com/v1") },
                        supportingText = { Text("自动补全 /v1；末尾加 # 可保留原样路径") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )

                    SecretOutlinedTextField(
                        state = apiKeyState,
                        visible = showApiKey,
                        onToggleVisible = { showApiKey = !showApiKey },
                        label = { Text("API Key（可留空）") },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            // Model management section
            item(key = "models_header") {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = "模型列表（${models.size}）",
                            style = MaterialTheme.typography.titleSmall,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(
                                onClick = {
                                    fetching = true
                                    fetchError = null
                                    scope.launch {
                                        val res = onFetchModels(buildDraft())
                                        fetching = false
                                        res.fold(
                                            onSuccess = { discoveredModels = it },
                                            onFailure = { fetchError = it.message ?: "拉取失败" },
                                        )
                                    }
                                },
                                enabled = baseUrl.isNotBlank() && !fetching,
                            ) {
                                if (fetching) {
                                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                } else {
                                    Icon(Icons.Outlined.CloudDownload, contentDescription = null, modifier = Modifier.size(18.dp))
                                }
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("拉取")
                            }
                            OutlinedButton(onClick = { showManualModelDialog = true }) {
                                Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("添加")
                            }
                        }
                    }

                    RhoReveal(
                        value = fetchError,
                        enterDurationMs = 180,
                        exitDurationMs = 160,
                    ) { err ->
                        Text(
                            text = err,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }

            if (models.isEmpty()) {
                item(key = "models_empty") {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = "暂无模型，可点「拉取」后勾选需要的模型，或「添加」手动输入模型 ID。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(14.dp),
                        )
                    }
                }
            } else if (!mountModelsList) {
                item(key = "models_loading") {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 20.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        LoadingFeedback("正在加载模型列表…", immediate = true)
                    }
                }
            } else {
                items(items = models, key = { it.id }, contentType = { "provider_model_row" }) { model ->
                    ModelCapabilityListItem(
                        model = model,
                        providerName = name,
                        onEdit = { editingModel = model },
                        onRemove = { models.removeAll { it.id == model.id } },
                    )
                }
            }

            item(key = "provider_test") {
                ProviderTestSection(
                    baseUrl = baseUrl,
                    models = models,
                    providerName = name,
                    onBuildDraft = { buildDraft() },
                    onTestModel = onTestModel,
                )
            }

            // Advanced section
            item(key = "advanced_section") {
                RhoCollapsibleSection(
                    title = "高级选项（UA、有状态、自定义请求头）",
                    expanded = showAdvanced,
                    onToggle = { showAdvanced = !showAdvanced },
                    titleColor = MaterialTheme.colorScheme.onSurfaceVariant,
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        SwitchRow(
                            title = "默认 Firefox User-Agent",
                            subtitle = "防止 Cloudflare 拦截无 UA 请求",
                            checked = useDefaultUa,
                            onCheckedChange = { useDefaultUa = it },
                        )
                        RhoReveal(
                            visible = protocol == LlmProtocolType.OPENAI_RESPONSES,
                            enterDurationMs = 180,
                            exitDurationMs = 160,
                        ) {
                            SwitchRow(
                                title = "默认有状态对话",
                                subtitle = "优先使用 previous_response_id，失败自动回退无状态",
                                checked = statefulResponses,
                                onCheckedChange = { statefulResponses = it },
                            )
                        }
                        SwitchRow(
                            title = "启用此提供商",
                            subtitle = "停用后不会出现在模型切换列表中",
                            checked = enabled,
                            onCheckedChange = { enabled = it },
                        )

                        Text(
                            text = "自定义请求头",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        headers.forEachIndexed { idx, pair ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                OutlinedTextField(
                                    value = pair.first,
                                    onValueChange = { headers[idx] = it to pair.second },
                                    label = { Text("Header") },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f),
                                )
                                OutlinedTextField(
                                    value = pair.second,
                                    onValueChange = { headers[idx] = pair.first to it },
                                    label = { Text("Value") },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f),
                                )
                                IconButton(onClick = { headers.removeAt(idx) }) {
                                    Icon(Icons.Outlined.DeleteOutline, contentDescription = "删除请求头")
                                }
                            }
                        }
                        OutlinedButton(onClick = { headers.add("" to "") }) {
                            Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("添加请求头")
                        }
                    }
                }
            }

            item(key = "bottom_spacer") {
                Spacer(modifier = Modifier.height(16.dp))
            }
        }
    }

    val scopedLookup: (String) -> ModelCapabilities? = remember(baseUrl, name, lookupCapabilities) {
        { modelId -> lookupCapabilities(modelId, baseUrl, name) }
    }

    // Fetched models picker sheet (user manually selects which ones to add!)
    discoveredModels?.let { fetched ->
        ModelPickerSheet(
            fetched = fetched,
            alreadyAddedIds = models.map { it.id }.toSet(),
            providerName = name,
            lookupCapabilities = scopedLookup,
            onDismiss = { discoveredModels = null },
            onConfirm = { picked ->
                val existingIds = models.map { it.id }.toSet()
                picked.forEach { m ->
                    if (m.id !in existingIds) models.add(m)
                }
                discoveredModels = null
            },
        )
    }

    if (showManualModelDialog) {
        ManualAddModelDialog(
            lookupCapabilities = scopedLookup,
            onDismiss = { showManualModelDialog = false },
            onAdd = { model ->
                if (models.none { it.id == model.id }) models.add(model)
                showManualModelDialog = false
            },
        )
    }

    editingModel?.let { target ->
        EditModelCapabilitiesDialog(
            model = target,
            onDismiss = { editingModel = null },
            onSave = { updated ->
                val idx = models.indexOfFirst { it.id == target.id }
                if (idx >= 0) models[idx] = updated
                editingModel = null
            },
        )
    }

    if (showUnsavedDialog) {
        UnsavedChangesDialog(
            message = "离开前是否保存对提供商配置的更改？",
            canSave = baseUrl.isNotBlank(),
            saveBlockedHint = "请先填写 Base URL 才能保存",
            onSaveAndExit = {
                showUnsavedDialog = false
                onSave(buildDraft())
            },
            onDiscardAndExit = {
                showUnsavedDialog = false
                onBack()
            },
            onDismiss = { showUnsavedDialog = false },
        )
    }
}

@Composable
private fun SwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
