package app.rho.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.ArrowDropDown
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.AlertDialog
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
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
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
import app.rho.ui.components.UsageFormatter
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.util.Locale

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
    var apiKey by remember(existing?.id) { mutableStateOf(existing?.apiKey.orEmpty()) }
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
        apiKey.trim() != initialApiKey ||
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

    fun buildDraft(): ProviderConfig = ProviderConfig(
        id = existing?.id ?: java.util.UUID.randomUUID().toString(),
        name = name.trim().ifEmpty { "自定义提供商" },
        protocol = protocol,
        baseUrl = baseUrl.trim(),
        apiKey = apiKey.trim(),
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
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (existing == null) {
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

            OutlinedTextField(
                value = apiKey,
                onValueChange = { apiKey = it },
                label = { Text("API Key（可留空）") },
                singleLine = true,
                visualTransformation = if (showApiKey) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = {
                    IconButton(onClick = { showApiKey = !showApiKey }) {
                        Icon(
                            if (showApiKey) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                            contentDescription = "显示/隐藏",
                        )
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            )

            // Model management section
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

            fetchError?.let { err ->
                Text(
                    text = err,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }

            if (models.isEmpty()) {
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
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    models.forEach { model ->
                        ModelCapabilityListItem(
                            model = model,
                            providerName = name,
                            onEdit = { editingModel = model },
                            onRemove = { models.removeAll { it.id == model.id } },
                        )
                    }
                }
            }

            ProviderTestSection(
                baseUrl = baseUrl,
                models = models,
                providerName = name,
                onBuildDraft = { buildDraft() },
                onTestModel = onTestModel,
            )

            // Advanced section
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { showAdvanced = !showAdvanced }
                    .padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "高级选项（UA、有状态、自定义请求头）",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Icon(
                    if (showAdvanced) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            if (showAdvanced) {
                SwitchRow(
                    title = "默认 Firefox User-Agent",
                    subtitle = "防止 Cloudflare 拦截无 UA 请求",
                    checked = useDefaultUa,
                    onCheckedChange = { useDefaultUa = it },
                )
                if (protocol == LlmProtocolType.OPENAI_RESPONSES) {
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

            Spacer(modifier = Modifier.height(16.dp))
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
        AlertDialog(
            onDismissRequest = { showUnsavedDialog = false },
            title = { Text("未保存的更改") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("离开前是否保存对提供商配置的更改？")
                    if (baseUrl.isBlank()) {
                        Text(
                            text = "请先填写 Base URL 才能保存",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        showUnsavedDialog = false
                        onSave(buildDraft())
                    },
                    enabled = baseUrl.isNotBlank(),
                ) {
                    Text("保存")
                }
            },
            dismissButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(
                        onClick = {
                            showUnsavedDialog = false
                            onBack()
                        },
                    ) {
                        Text("不保存")
                    }
                    TextButton(onClick = { showUnsavedDialog = false }) {
                        Text("取消")
                    }
                }
            },
        )
    }
}

@Composable
fun ProviderTestSection(
    baseUrl: String,
    models: List<ModelConfig>,
    providerName: String,
    onBuildDraft: () -> ProviderConfig,
    onTestModel: suspend (ProviderConfig, String) -> Result<ModelTestResult>,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    var testModelId by remember { mutableStateOf(models.firstOrNull()?.id.orEmpty()) }
    var showModelMenu by remember { mutableStateOf(false) }
    var testing by remember { mutableStateOf(false) }
    var testResult by remember { mutableStateOf<Result<ModelTestResult>?>(null) }
    var testJob by remember { mutableStateOf<Job?>(null) }

    LaunchedEffect(models.map { it.id }) {
        if (testModelId.isBlank() && models.isNotEmpty()) {
            testModelId = models.first().id
        }
    }

    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(14.dp),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "连接测试",
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Text(
                        text = "实际发送一条消息验证回复",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                OutlinedButton(
                    onClick = {
                        testJob?.cancel()
                        testing = true
                        testResult = null
                        val draft = onBuildDraft()
                        val targetId = testModelId.trim()
                        testJob = scope.launch {
                            val res = onTestModel(draft, targetId)
                            testing = false
                            testResult = res
                        }
                    },
                    enabled = baseUrl.isNotBlank() && testModelId.isNotBlank() && !testing,
                ) {
                    if (testing) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(Icons.Outlined.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                    }
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(if (testing) "测试中" else "测试")
                }
            }

            Box(modifier = Modifier.fillMaxWidth()) {
                OutlinedTextField(
                    value = testModelId,
                    onValueChange = {
                        testModelId = it
                        testResult = null
                    },
                    label = { Text("测试模型") },
                    placeholder = { Text("选择或输入模型 ID") },
                    leadingIcon = if (testModelId.isNotBlank()) {
                        { BrandIcon(modelId = testModelId, providerName = providerName, size = 18.dp) }
                    } else null,
                    trailingIcon = if (models.isNotEmpty()) {
                        {
                            IconButton(onClick = { showModelMenu = true }) {
                                Icon(Icons.Outlined.ArrowDropDown, contentDescription = "选择模型")
                            }
                        }
                    } else null,
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                DropdownMenu(
                    expanded = showModelMenu,
                    onDismissRequest = { showModelMenu = false },
                ) {
                    models.forEach { m ->
                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = m.effectiveName,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            },
                            leadingIcon = { BrandIcon(modelId = m.id, providerName = providerName, size = 18.dp) },
                            onClick = {
                                testModelId = m.id
                                testResult = null
                                showModelMenu = false
                            },
                        )
                    }
                }
            }

            if (testing) {
                Text(
                    text = "正在向 ${testModelId.trim()} 发送测试消息…",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            testResult?.let { result ->
                result.fold(
                    onSuccess = { info ->
                        Surface(
                            color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.65f),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(
                                modifier = Modifier.padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.CheckCircle,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp),
                                        tint = MaterialTheme.colorScheme.primary,
                                    )
                                    val meta = buildList {
                                        add("连接成功")
                                        add("${String.format(Locale.US, "%.1f", info.durationMs / 1000.0)}s")
                                        info.usage?.effectiveTotalTokens?.let {
                                            add("${UsageFormatter.formatCompactCount(it)} tokens")
                                        }
                                        if (info.fellBackToStateless) add("已回退无状态")
                                    }.joinToString(" · ")
                                    Text(
                                        text = meta,
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                                    )
                                }
                                Text(
                                    text = "回复：${info.replyPreview}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                                    maxLines = 3,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    },
                    onFailure = { err ->
                        Surface(
                            color = MaterialTheme.colorScheme.errorContainer,
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                modifier = Modifier.padding(10.dp),
                                verticalAlignment = Alignment.Top,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.ErrorOutline,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                    tint = MaterialTheme.colorScheme.onErrorContainer,
                                )
                                Text(
                                    text = "测试失败：${err.message ?: "未知错误"}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                )
                            }
                        }
                    },
                )
            }
        }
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModelPickerSheet(
    fetched: List<DiscoveredModel>,
    alreadyAddedIds: Set<String>,
    providerName: String,
    lookupCapabilities: (String) -> ModelCapabilities?,
    onDismiss: () -> Unit,
    onConfirm: (List<ModelConfig>) -> Unit,
) {
    var query by remember { mutableStateOf("") }
    val selected = remember { mutableStateListOf<String>() }
    val filtered = remember(fetched, query) {
        if (query.isBlank()) fetched else fetched.filter { it.id.contains(query, ignoreCase = true) }
    }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("选择要添加的模型（${selected.size}）", style = MaterialTheme.typography.titleMedium)
                Button(
                    onClick = {
                        val configs = fetched
                            .filter { it.id in selected }
                            .map { it.toModelConfig(lookupCapabilities) }
                        onConfirm(configs)
                    },
                    enabled = selected.isNotEmpty(),
                ) {
                    Text("添加")
                }
            }
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text("搜索模型 ID…") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(360.dp),
            ) {
                items(filtered, key = { it.id }) { dm ->
                    val already = dm.id in alreadyAddedIds
                    val isChecked = already || dm.id in selected
                    val previewCaps = remember(dm.id, lookupCapabilities) { dm.toModelConfig(lookupCapabilities).capabilities }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(enabled = !already) {
                                if (dm.id in selected) selected.remove(dm.id) else selected.add(dm.id)
                            }
                            .padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(
                            checked = isChecked,
                            enabled = !already,
                            onCheckedChange = { checked ->
                                if (checked) selected.add(dm.id) else selected.remove(dm.id)
                            },
                        )
                        BrandIcon(modelId = dm.id, providerName = providerName, size = 18.dp)
                        Spacer(modifier = Modifier.width(8.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(dm.id, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            val tags = buildList {
                                if (already) add("已添加")
                                if (previewCaps.supportsVision) add("视觉")
                                if (previewCaps.supportsReasoning) add("思考")
                                if (previewCaps.supportsEffortControl) {
                                    val labels = previewCaps.effectiveEffortOptions().drop(1).mapNotNull { it.badgeLabel() }
                                    if (labels.isNotEmpty()) add(labels.joinToString("/"))
                                }
                                previewCaps.contextWindow?.let { add("${it / 1000}K") }
                            }
                            if (tags.isNotEmpty()) {
                                Text(
                                    text = tags.joinToString(" · "),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
            Spacer(modifier = Modifier.height(12.dp))
        }
    }
}

@Composable
private fun ManualAddModelDialog(
    lookupCapabilities: (String) -> ModelCapabilities?,
    onDismiss: () -> Unit,
    onAdd: (ModelConfig) -> Unit,
) {
    var modelId by remember { mutableStateOf("") }
    val matched = remember(modelId, lookupCapabilities) {
        if (modelId.isBlank()) null else lookupCapabilities(modelId.trim())
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("手动添加模型") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = modelId,
                    onValueChange = { modelId = it },
                    label = { Text("模型 ID") },
                    placeholder = { Text("例如 deepseek-reasoner") },
                    singleLine = true,
                )
                if (matched != null) {
                    val info = buildList {
                        if (matched.supportsVision) add("视觉")
                        if (matched.supportsReasoning) add("思考")
                        if (matched.supportsEffortControl) {
                            val labels = matched.effectiveEffortOptions().drop(1).mapNotNull { it.badgeLabel() }
                            if (labels.isNotEmpty()) add("深度:${labels.joinToString("/")}")
                        }
                        matched.contextWindow?.let { add("${it / 1000}K") }
                    }.ifEmpty { listOf("纯文本") }
                    Text(
                        text = "已自动匹配能力：${info.joinToString(" · ")}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val id = modelId.trim()
                    val config = if (matched != null) {
                        ModelConfig(id = id, capabilities = matched, capabilitySource = CapabilitySource.REGISTRY)
                    } else {
                        ModelConfig(id = id, capabilitySource = CapabilitySource.MANUAL)
                    }
                    onAdd(config)
                },
                enabled = modelId.isNotBlank(),
            ) {
                Text("添加")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}

@Composable
fun ModelCapabilityListItem(
    model: ModelConfig,
    providerName: String,
    onEdit: () -> Unit,
    onRemove: () -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onEdit),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BrandIcon(modelId = model.id, providerName = providerName, size = 20.dp)
            Spacer(modifier = Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = model.effectiveName,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val tags = buildList {
                    if (model.capabilities.supportsVision) add("视觉")
                    if (model.capabilities.supportsReasoning) add("思考")
                    if (model.capabilities.supportsEffortControl) {
                        val labels = model.capabilities.effectiveEffortOptions().drop(1).mapNotNull { it.badgeLabel() }
                        add(if (labels.isNotEmpty()) labels.joinToString("/") else "可调深度")
                    }
                    model.capabilities.contextWindow?.let { add("${it / 1000}K") }
                }.ifEmpty { listOf("纯文本") }
                Text(
                    text = tags.joinToString(" · "),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            IconButton(
                onClick = onEdit,
                modifier = Modifier.size(32.dp),
            ) {
                Icon(Icons.Outlined.Edit, contentDescription = "编辑模型能力", modifier = Modifier.size(18.dp))
            }
            IconButton(
                onClick = onRemove,
                modifier = Modifier.size(32.dp),
            ) {
                Icon(Icons.Outlined.DeleteOutline, contentDescription = "移除模型", modifier = Modifier.size(18.dp))
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun EditModelCapabilitiesDialog(
    model: ModelConfig,
    onDismiss: () -> Unit,
    onSave: (ModelConfig) -> Unit,
) {
    var displayName by remember { mutableStateOf(model.displayName.orEmpty()) }
    var vision by remember { mutableStateOf(model.capabilities.supportsVision) }
    var reasoning by remember { mutableStateOf(model.capabilities.supportsReasoning) }
    var effortControl by remember { mutableStateOf(model.capabilities.supportsEffortControl) }
    val selectedEfforts = remember {
        mutableStateListOf<String>().apply {
            val initial = LinkedHashSet<String>()
            model.capabilities.reasoningEfforts.forEach { raw ->
                val v = raw.trim().lowercase()
                if (v.isNotEmpty() && v != "default") initial.add(v)
            }
            if (model.capabilities.supportsReasoningToggle) {
                initial.add(ReasoningEffort.NONE.apiValue!!)
            }
            addAll(initial)
        }
    }
    var contextText by remember { mutableStateOf(model.capabilities.contextWindow?.toString().orEmpty()) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(model.id, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = displayName,
                    onValueChange = { displayName = it },
                    label = { Text("显示名称（可选）") },
                    singleLine = true,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    FilterChip(
                        selected = vision,
                        onClick = { vision = !vision },
                        label = { Text("支持图片") },
                    )
                    FilterChip(
                        selected = reasoning,
                        onClick = { reasoning = !reasoning },
                        label = { Text("支持思考链") },
                    )
                    FilterChip(
                        selected = effortControl,
                        onClick = {
                            val next = !effortControl
                            effortControl = next
                            if (next) {
                                reasoning = true
                                if (selectedEfforts.isEmpty()) {
                                    selectedEfforts.addAll(listOf("none", "low", "medium", "high", "max"))
                                }
                            }
                        },
                        label = { Text("思考深度调节") },
                    )
                }
                if (effortControl) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = "自定义可用档位（「默认」始终为第一项，不传该字段）",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            ReasoningEffort.ALL_CONFIGURABLE.forEach { effort ->
                                val apiVal = effort.apiValue ?: return@forEach
                                val checked = apiVal in selectedEfforts
                                FilterChip(
                                    selected = checked,
                                    onClick = {
                                        if (checked) selectedEfforts.remove(apiVal) else selectedEfforts.add(apiVal)
                                    },
                                    label = { Text(effort.menuLabel()) },
                                )
                            }
                        }
                    }
                }
                OutlinedTextField(
                    value = contextText,
                    onValueChange = { if (it.all(Char::isDigit)) contextText = it },
                    label = { Text("上下文大小 (tokens，可选)") },
                    singleLine = true,
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val mods = buildSet {
                        add(Modality.TEXT)
                        if (vision) add(Modality.IMAGE)
                    }
                    val orderedEfforts = if (!effortControl) {
                        emptyList()
                    } else {
                        ReasoningEffort.ALL_CONFIGURABLE.mapNotNull { it.apiValue }.filter { it in selectedEfforts }
                    }
                    onSave(
                        model.copy(
                            displayName = displayName.trim().ifEmpty { null },
                            capabilities = model.capabilities.copy(
                                inputModalities = mods,
                                supportsReasoning = reasoning || orderedEfforts.isNotEmpty(),
                                reasoningEfforts = orderedEfforts,
                                supportsReasoningToggle = false,
                                contextWindow = contextText.toIntOrNull(),
                            ),
                            capabilitySource = CapabilitySource.MANUAL,
                        )
                    )
                }
            ) {
                Text("保存")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}
