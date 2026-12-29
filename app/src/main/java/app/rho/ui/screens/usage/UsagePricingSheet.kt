package app.rho.ui.screens.usage

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.rho.core.model.BuiltInWebPricing
import app.rho.core.model.CapabilitySource
import app.rho.core.model.ModelConfig
import app.rho.core.model.ModelPricing
import app.rho.core.model.ProviderConfig
import app.rho.core.model.UsageCurrency
import app.rho.core.model.WebProviderConfig
import app.rho.core.model.WebProviderPricing
import app.rho.ui.BrandIcon
import app.rho.ui.components.FormDialog
import app.rho.ui.components.WebProviderIcon
import app.rho.ui.components.rememberFormSheetState

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun UsagePricingBottomSheet(
    providers: List<ProviderConfig>,
    webProviders: List<WebProviderConfig>,
    usdToCnyRate: Double,
    resolveModelPricing: (ProviderConfig, ModelConfig) -> ModelPricing?,
    resolveWebPricing: (WebProviderConfig) -> WebProviderPricing?,
    onSaveModelPricing: (providerId: String, modelId: String, pricing: ModelPricing?) -> Unit,
    onSaveWebPricing: (webProviderId: String, pricing: WebProviderPricing?) -> Unit,
    onSaveExchangeRate: (Double) -> Unit,
    onOpenProviders: () -> Unit = {},
    onOpenWebToolsSettings: () -> Unit = {},
    onDismiss: () -> Unit,
) {
    var rateText by remember(usdToCnyRate) { mutableStateOf(UsageCostFormatter.formatRateNumber(usdToCnyRate)) }
    var editingModelTarget by remember { mutableStateOf<Pair<ProviderConfig, ModelConfig>?>(null) }
    var editingWebTarget by remember { mutableStateOf<WebProviderConfig?>(null) }

    val modelPairs = remember(providers) {
        providers.flatMap { p -> p.models.map { m -> p to m } }
    }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberFormSheetState()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text("单价与汇率配置", style = MaterialTheme.typography.titleMedium)
            Text(
                text = "仅对后续新产生的请求生效，历史记录保持记账当时的单价快照。手动修改不会被 models.dev 刷新覆盖。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = rateText,
                    onValueChange = { rateText = it },
                    label = { Text("参考汇率（1 USD = ? CNY）") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    onClick = {
                        rateText.trim().toDoubleOrNull()?.takeIf { it > 0.0 }?.let(onSaveExchangeRate)
                    },
                ) { Text("保存") }
            }

            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 380.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                item {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = "LLM 模型（每百万 tokens）",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        TextButton(
                            onClick = onOpenProviders,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                            modifier = Modifier.heightIn(min = 32.dp),
                        ) {
                            Icon(Icons.Outlined.Settings, contentDescription = null, modifier = Modifier.size(15.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("管理提供商", style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
                if (modelPairs.isEmpty()) {
                    item {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                text = "尚未配置 LLM 模型",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            FilledTonalButton(onClick = onOpenProviders) {
                                Icon(Icons.Outlined.Settings, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("去配置提供商")
                            }
                        }
                    }
                } else {
                    items(modelPairs, key = { "${it.first.id}|${it.second.id}" }) { (prov, model) ->
                        val resolved = remember(prov, model, resolveModelPricing) {
                            resolveModelPricing(prov, model)
                        }
                        val isManual = model.pricing?.source == CapabilitySource.MANUAL
                        val rateSummary = if (resolved == null) {
                            "未定价"
                        } else {
                            val s = resolved.currency.symbol
                            val cachePart = resolved.cacheReadPerMillion?.let { " · 缓存 $s${UsageCostFormatter.formatRateNumber(it)}" }.orEmpty()
                            "入 $s${UsageCostFormatter.formatRateNumber(resolved.inputPerMillion)} · 出 $s${UsageCostFormatter.formatRateNumber(resolved.outputPerMillion)}$cachePart"
                        }
                        Surface(
                            onClick = { editingModelTarget = prov to model },
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                BrandIcon(modelId = model.id, providerName = prov.name, size = 20.dp)
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "${model.effectiveName} · ${prov.name}",
                                        style = MaterialTheme.typography.bodyMedium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = rateSummary,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                Text(
                                    text = if (isManual) "手动" else if (resolved != null) "自动" else "设置",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (isManual) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }

                item {
                    HorizontalDivider(modifier = Modifier.padding(vertical = 6.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = "搜索与抓取（每千次成功请求）",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        TextButton(
                            onClick = onOpenWebToolsSettings,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                            modifier = Modifier.heightIn(min = 32.dp),
                        ) {
                            Icon(Icons.Outlined.Settings, contentDescription = null, modifier = Modifier.size(15.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("管理搜索源", style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
                if (webProviders.isEmpty()) {
                    item {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                text = "尚未配置搜索提供商",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            FilledTonalButton(onClick = onOpenWebToolsSettings) {
                                Icon(Icons.Outlined.Settings, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("去配置搜索提供商")
                            }
                        }
                    }
                } else {
                    items(webProviders, key = { it.id }) { wp ->
                        val resolved = resolveWebPricing(wp)
                        val isManual = wp.pricing?.isManual == true
                        val summary = if (resolved == null) {
                            "未定价"
                        } else {
                            val s = resolved.currency.symbol
                            buildList {
                                add("搜索 $s${UsageCostFormatter.formatRateNumber(resolved.searchPerThousand)}")
                                if (wp.supportsImageSearch) {
                                    add("搜图 $s${UsageCostFormatter.formatRateNumber(resolved.effectiveImageSearchPerThousand)}")
                                }
                                if (wp.supportsFetch) {
                                    add("抓取 $s${UsageCostFormatter.formatRateNumber(resolved.fetchPerThousand)}")
                                }
                            }.joinToString(" · ")
                        }
                        Surface(
                            onClick = { editingWebTarget = wp },
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                WebProviderIcon(kind = wp.kind, size = 20.dp)
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = wp.name,
                                        style = MaterialTheme.typography.bodyMedium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = summary,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                Text(
                                    text = if (isManual) "手动" else if (resolved != null) "默认" else "设置",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (isManual) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
            Spacer(modifier = Modifier.height(8.dp))
        }
    }

    editingModelTarget?.let { (prov, model) ->
        EditModelPricingDialog(
            title = model.effectiveName,
            current = resolveModelPricing(prov, model),
            hasManualOverride = model.pricing?.source == CapabilitySource.MANUAL,
            onSave = { pricing ->
                onSaveModelPricing(prov.id, model.id, pricing)
                editingModelTarget = null
            },
            onResetAuto = {
                onSaveModelPricing(prov.id, model.id, null)
                editingModelTarget = null
            },
            onDismiss = { editingModelTarget = null },
        )
    }

    editingWebTarget?.let { wp ->
        EditWebPricingDialog(
            provider = wp,
            current = resolveWebPricing(wp),
            hasManualOverride = wp.pricing?.isManual == true,
            onSave = { pricing ->
                onSaveWebPricing(wp.id, pricing)
                editingWebTarget = null
            },
            onResetDefault = {
                onSaveWebPricing(wp.id, null)
                editingWebTarget = null
            },
            onDismiss = { editingWebTarget = null },
        )
    }
}

@Composable
private fun EditModelPricingDialog(
    title: String,
    current: ModelPricing?,
    hasManualOverride: Boolean,
    onSave: (ModelPricing) -> Unit,
    onResetAuto: () -> Unit,
    onDismiss: () -> Unit,
) {
    var currency by remember { mutableStateOf(current?.currency ?: UsageCurrency.USD) }
    var inputText by remember { mutableStateOf(UsageCostFormatter.formatRateNumber(current?.inputPerMillion)) }
    var outputText by remember { mutableStateOf(UsageCostFormatter.formatRateNumber(current?.outputPerMillion)) }
    var cacheReadText by remember { mutableStateOf(UsageCostFormatter.formatRateNumber(current?.cacheReadPerMillion)) }

    FormDialog(
        onDismissRequest = onDismiss,
        title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    UsageCurrency.entries.forEachIndexed { idx, cur ->
                        SegmentedButton(
                            selected = currency == cur,
                            onClick = { currency = cur },
                            shape = SegmentedButtonDefaults.itemShape(idx, UsageCurrency.entries.size),
                        ) { Text("${cur.symbol} ${cur.code}") }
                    }
                }
                OutlinedTextField(
                    value = inputText,
                    onValueChange = { inputText = it },
                    label = { Text("输入（/百万 tokens）") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = cacheReadText,
                    onValueChange = { cacheReadText = it },
                    label = { Text("缓存命中（可留空）") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = outputText,
                    onValueChange = { outputText = it },
                    label = { Text("输出（/百万 tokens）") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        dismissButton = {
            Row {
                if (hasManualOverride) {
                    TextButton(onClick = onResetAuto) { Text("恢复自动") }
                }
                TextButton(onClick = onDismiss) { Text("取消") }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val input = inputText.trim().toDoubleOrNull()?.coerceAtLeast(0.0) ?: 0.0
                    val output = outputText.trim().toDoubleOrNull()?.coerceAtLeast(0.0) ?: 0.0
                    val cacheRead = cacheReadText.trim().toDoubleOrNull()?.coerceAtLeast(0.0)
                    onSave(
                        ModelPricing(
                            inputPerMillion = input,
                            outputPerMillion = output,
                            cacheReadPerMillion = cacheRead,
                            currency = currency,
                            source = CapabilitySource.MANUAL,
                        )
                    )
                },
            ) { Text("保存") }
        },
    )
}

@Composable
private fun EditWebPricingDialog(
    provider: WebProviderConfig,
    current: WebProviderPricing?,
    hasManualOverride: Boolean,
    onSave: (WebProviderPricing) -> Unit,
    onResetDefault: () -> Unit,
    onDismiss: () -> Unit,
) {
    val fallbackCurrency = remember(provider.kind) { BuiltInWebPricing.defaultCurrencyFor(provider.kind) }
    var currency by remember { mutableStateOf(current?.currency ?: fallbackCurrency) }
    var searchText by remember { mutableStateOf(UsageCostFormatter.formatRateNumber(current?.searchPerThousand)) }
    var imageSearchText by remember { mutableStateOf(UsageCostFormatter.formatRateNumber(current?.effectiveImageSearchPerThousand)) }
    var fetchText by remember { mutableStateOf(UsageCostFormatter.formatRateNumber(current?.fetchPerThousand)) }

    FormDialog(
        onDismissRequest = onDismiss,
        title = { Text(provider.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    UsageCurrency.entries.forEachIndexed { idx, cur ->
                        SegmentedButton(
                            selected = currency == cur,
                            onClick = { currency = cur },
                            shape = SegmentedButtonDefaults.itemShape(idx, UsageCurrency.entries.size),
                        ) { Text("${cur.symbol} ${cur.code}") }
                    }
                }
                OutlinedTextField(
                    value = searchText,
                    onValueChange = { searchText = it },
                    label = { Text("搜索（/千次成功请求）") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.fillMaxWidth(),
                )
                if (provider.supportsImageSearch) {
                    OutlinedTextField(
                        value = imageSearchText,
                        onValueChange = { imageSearchText = it },
                        label = { Text("搜图（/千次成功请求）") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (provider.supportsFetch) {
                    OutlinedTextField(
                        value = fetchText,
                        onValueChange = { fetchText = it },
                        label = { Text("抓取（/千次成功请求）") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        },
        dismissButton = {
            Row {
                if (hasManualOverride) {
                    TextButton(onClick = onResetDefault) { Text("恢复默认") }
                }
                TextButton(onClick = onDismiss) { Text("取消") }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val search = searchText.trim().toDoubleOrNull()?.coerceAtLeast(0.0) ?: 0.0
                    val imageSearch = if (provider.supportsImageSearch) {
                        imageSearchText.trim().toDoubleOrNull()?.coerceAtLeast(0.0) ?: search
                    } else {
                        null
                    }
                    val fetch = if (provider.supportsFetch) {
                        fetchText.trim().toDoubleOrNull()?.coerceAtLeast(0.0) ?: 0.0
                    } else {
                        0.0
                    }
                    onSave(
                        WebProviderPricing(
                            searchPerThousand = search,
                            imageSearchPerThousand = imageSearch,
                            fetchPerThousand = fetch,
                            currency = currency,
                            isManual = true,
                        )
                    )
                },
            ) { Text("保存") }
        },
    )
}
