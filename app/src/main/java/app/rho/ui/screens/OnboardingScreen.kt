package app.rho.ui.screens

import androidx.compose.foundation.Image
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.rho.core.data.ModelTestResult
import app.rho.core.model.BuiltInProviderPresets
import app.rho.core.model.CapabilitySource
import app.rho.core.model.LlmProtocolType
import app.rho.core.model.ModelCapabilities
import app.rho.core.model.ModelConfig
import app.rho.core.model.ProviderConfig
import app.rho.core.protocol.DiscoveredModel
import app.rho.ui.BrandIcon
import app.rho.ui.RhoMark
import app.rho.ui.screens.provider.EditModelCapabilitiesDialog
import app.rho.ui.screens.provider.ModelCapabilityListItem
import app.rho.ui.screens.provider.ModelPickerSheet
import app.rho.ui.screens.provider.ProviderTestSection
import kotlinx.coroutines.launch

@Composable
fun OnboardingScreen(
    lookupCapabilities: (String) -> ModelCapabilities?,
    onFetchModels: suspend (ProviderConfig) -> Result<List<DiscoveredModel>>,
    onTestModel: suspend (ProviderConfig, String) -> Result<ModelTestResult>,
    onCompleteWithProvider: (ProviderConfig) -> Unit,
    onSkip: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf("提供商1") }
    var protocol by remember { mutableStateOf(LlmProtocolType.OPENAI_CHAT) }
    var baseUrl by remember { mutableStateOf("https://api.deepseek.com") }
    val apiKeyState = rememberTextFieldState("")
    var showApiKey by remember { mutableStateOf(false) }
    var manualModelId by remember { mutableStateOf("") }
    val pickedModels = remember { mutableStateListOf<ModelConfig>() }

    var fetching by remember { mutableStateOf(false) }
    var fetchError by remember { mutableStateOf<String?>(null) }
    var discovered by remember { mutableStateOf<List<DiscoveredModel>?>(null) }
    var editingModel by remember { mutableStateOf<ModelConfig?>(null) }

    fun draft(): ProviderConfig = ProviderConfig(
        name = name.trim().ifEmpty { "提供商1" },
        protocol = protocol,
        baseUrl = baseUrl.trim(),
        apiKey = apiKeyState.text.toString().trim(),
        statefulResponses = protocol == LlmProtocolType.OPENAI_RESPONSES,
        models = pickedModels.toList(),
    )

    Scaffold { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    RhoMark(size = 40.dp)
                    Column {
                        Text("欢迎使用 Rho", style = MaterialTheme.typography.titleLarge)
                        Text(
                            "先配置一个模型提供商即可开始对话",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                TextButton(onClick = onSkip) { Text("跳过") }
            }

            Spacer(modifier = Modifier.height(4.dp))
            Text(
                "快速选择预设",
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
                        },
                        label = { Text(preset.name) },
                        leadingIcon = { BrandIcon(modelId = null, providerName = preset.name, size = 18.dp) },
                    )
                }
            }

            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                SegmentedButton(
                    selected = protocol == LlmProtocolType.OPENAI_CHAT,
                    onClick = { protocol = LlmProtocolType.OPENAI_CHAT },
                    shape = SegmentedButtonDefaults.itemShape(0, 2),
                ) { Text("OpenAI Chat") }
                SegmentedButton(
                    selected = protocol == LlmProtocolType.OPENAI_RESPONSES,
                    onClick = { protocol = LlmProtocolType.OPENAI_RESPONSES },
                    shape = SegmentedButtonDefaults.itemShape(1, 2),
                ) { Text("OpenAI Responses") }
            }

            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text("名称") },
                placeholder = { Text("例如 DeepSeek / 公司中转") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )

            OutlinedTextField(
                value = baseUrl,
                onValueChange = { baseUrl = it },
                label = { Text("Base URL") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedSecureTextField(
                state = apiKeyState,
                label = { Text("API Key（可留空）") },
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

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedTextField(
                    value = manualModelId,
                    onValueChange = { manualModelId = it },
                    label = { Text("手填模型 ID") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                OutlinedButton(
                    onClick = {
                        val id = manualModelId.trim()
                        if (id.isNotEmpty() && pickedModels.none { it.id == id }) {
                            val caps = lookupCapabilities(id)
                            pickedModels.add(
                                ModelConfig(
                                    id = id,
                                    capabilities = caps ?: ModelCapabilities(),
                                    capabilitySource = if (caps != null) CapabilitySource.REGISTRY else CapabilitySource.MANUAL,
                                )
                            )
                            manualModelId = ""
                        }
                    },
                    enabled = manualModelId.isNotBlank(),
                ) {
                    Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                }
            }

            OutlinedButton(
                onClick = {
                    fetching = true
                    fetchError = null
                    scope.launch {
                        val res = onFetchModels(draft())
                        fetching = false
                        res.fold(
                            onSuccess = { discovered = it },
                            onFailure = { fetchError = it.message ?: "拉取失败" },
                        )
                    }
                },
                enabled = baseUrl.isNotBlank() && !fetching,
                modifier = Modifier.fillMaxWidth(),
            ) {
                if (fetching) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                } else {
                    Icon(Icons.Outlined.CloudDownload, contentDescription = null, modifier = Modifier.size(18.dp))
                }
                Spacer(modifier = Modifier.width(6.dp))
                Text("拉取 /models 并勾选添加")
            }

            fetchError?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }

            if (pickedModels.isNotEmpty()) {
                Text(
                    "已选模型（点击可配置图片、思考链与上下文能力）",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    pickedModels.forEach { model ->
                        ModelCapabilityListItem(
                            model = model,
                            providerName = name,
                            onEdit = { editingModel = model },
                            onRemove = { pickedModels.removeAll { it.id == model.id } },
                        )
                    }
                }
            }

            ProviderTestSection(
                baseUrl = baseUrl,
                models = pickedModels,
                providerName = name,
                onBuildDraft = { draft() },
                onTestModel = onTestModel,
            )

            Spacer(modifier = Modifier.weight(1f, fill = true))
            Button(
                onClick = { onCompleteWithProvider(draft()) },
                enabled = baseUrl.isNotBlank() && pickedModels.isNotEmpty(),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("开始使用")
            }
        }
    }

    discovered?.let { list ->
        ModelPickerSheet(
            fetched = list,
            alreadyAddedIds = pickedModels.map { it.id }.toSet(),
            providerName = name,
            lookupCapabilities = lookupCapabilities,
            onDismiss = { discovered = null },
            onConfirm = { picked ->
                val exist = pickedModels.map { it.id }.toSet()
                picked.forEach { if (it.id !in exist) pickedModels.add(it) }
                discovered = null
            },
        )
    }

    editingModel?.let { target ->
        EditModelCapabilitiesDialog(
            model = target,
            onDismiss = { editingModel = null },
            onSave = { updated ->
                val idx = pickedModels.indexOfFirst { it.id == target.id }
                if (idx >= 0) pickedModels[idx] = updated
                editingModel = null
            },
        )
    }
}
