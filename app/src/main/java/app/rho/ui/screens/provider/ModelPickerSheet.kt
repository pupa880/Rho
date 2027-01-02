package app.rho.ui.screens.provider

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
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
import app.rho.core.model.ModelCapabilities
import app.rho.core.model.ModelConfig
import app.rho.core.protocol.llm.DiscoveredModel
import app.rho.ui.BrandIcon
import app.rho.ui.components.badgeLabel
import app.rho.ui.components.rememberFormSheetState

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

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberFormSheetState()) {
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
                                if (previewCaps.effectiveSupportsTools) add("工具")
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
