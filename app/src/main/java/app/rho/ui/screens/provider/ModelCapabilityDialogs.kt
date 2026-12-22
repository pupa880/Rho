package app.rho.ui.screens.provider

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.rho.core.model.CapabilitySource
import app.rho.core.model.Modality
import app.rho.core.model.ModelCapabilities
import app.rho.core.model.ModelConfig
import app.rho.core.model.ReasoningEffort
import app.rho.ui.BrandIcon
import app.rho.ui.components.badgeLabel
import app.rho.ui.components.menuLabel

@Composable
internal fun ManualAddModelDialog(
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
                        if (matched.effectiveSupportsTools) add("工具")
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
                    if (model.capabilities.effectiveSupportsTools) add("工具")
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
    var displayName by remember(model.id) { mutableStateOf(model.displayName.orEmpty()) }
    var vision by remember(model.id) { mutableStateOf(model.capabilities.supportsVision) }
    var reasoning by remember(model.id) { mutableStateOf(model.capabilities.supportsReasoning) }
    var tools by remember(model.id) { mutableStateOf(model.capabilities.effectiveSupportsTools) }
    var effortControl by remember(model.id) { mutableStateOf(model.capabilities.supportsEffortControl) }
    val selectedEfforts = remember(model.id) {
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
    var contextText by remember(model.id) { mutableStateOf(model.capabilities.contextWindow?.toString().orEmpty()) }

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
                        selected = tools,
                        onClick = { tools = !tools },
                        label = { Text("支持工具调用") },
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
                                supportsTools = tools,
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
