package app.rho.ui.screens.provider

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.rho.core.model.ModelConfig
import app.rho.core.model.ModelTestResult
import app.rho.core.model.ProviderConfig
import app.rho.ui.BrandIcon
import app.rho.ui.components.UsageFormatter
import app.rho.ui.icons.RhoIcons
import app.rho.ui.motion.RhoReveal
import app.rho.ui.theme.RhoIconSize
import app.rho.ui.theme.RhoRadius
import app.rho.ui.theme.RhoThemeTokens
import java.util.Locale
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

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
                        Icon(RhoIcons.Play, contentDescription = null, modifier = Modifier.size(RhoIconSize.md))
                    }
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(if (testing) "测试中" else "测试")
                }
            }

            ProviderTestModelPickerField(
                testModelId = testModelId,
                models = models,
                providerName = providerName,
                menuExpanded = showModelMenu,
                onMenuExpandedChange = { showModelMenu = it },
                onModelIdChange = {
                    testModelId = it
                    testResult = null
                },
            )

            RhoReveal(
                visible = testing,
                enterDurationMs = 180,
                exitDurationMs = 150,
            ) {
                Text(
                    text = "正在向 ${testModelId.trim()} 发送测试消息…",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            RhoReveal(value = testResult) { result ->
                ProviderTestResultCard(result = result)
            }
        }
    }
}

@Composable
private fun ProviderTestModelPickerField(
    testModelId: String,
    models: List<ModelConfig>,
    providerName: String,
    menuExpanded: Boolean,
    onMenuExpandedChange: (Boolean) -> Unit,
    onModelIdChange: (String) -> Unit,
) {
    Box(modifier = Modifier.fillMaxWidth()) {
        OutlinedTextField(
            value = testModelId,
            onValueChange = onModelIdChange,
            label = { Text("测试模型") },
            placeholder = { Text("选择或输入模型 ID") },
            leadingIcon = if (testModelId.isNotBlank()) {
                { BrandIcon(modelId = testModelId, providerName = providerName, size = 18.dp) }
            } else {
                null
            },
            trailingIcon = if (models.isNotEmpty()) {
                {
                    IconButton(onClick = { onMenuExpandedChange(true) }) {
                        Icon(RhoIcons.ChevronDown, contentDescription = "选择模型", modifier = Modifier.size(RhoIconSize.md))
                    }
                }
            } else {
                null
            },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        DropdownMenu(
            expanded = menuExpanded,
            onDismissRequest = { onMenuExpandedChange(false) },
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
                        onModelIdChange(m.id)
                        onMenuExpandedChange(false)
                    },
                )
            }
        }
    }
}

@Composable
private fun ProviderTestResultCard(result: Result<ModelTestResult>) {
    result.fold(
        onSuccess = { info -> ProviderTestSuccessCard(info = info) },
        onFailure = { err -> ProviderTestFailureCard(error = err) },
    )
}

@Composable
private fun ProviderTestSuccessCard(info: ModelTestResult) {
    val meta = buildList {
        add("连接成功")
        add("${String.format(Locale.US, "%.1f", info.durationMs / 1000.0)}s")
        info.usage?.effectiveTotalTokens?.let {
            add("${UsageFormatter.formatCompactCount(it)} tokens")
        }
        if (info.fellBackToStateless) add("已回退无状态")
    }.joinToString(" · ")

    Surface(
        color = RhoThemeTokens.colors.successContainer,
        shape = RoundedCornerShape(RhoRadius.sm),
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
                    imageVector = RhoIcons.Success,
                    contentDescription = null,
                    modifier = Modifier.size(RhoIconSize.sm),
                    tint = RhoThemeTokens.colors.success,
                )
                Text(
                    text = meta,
                    style = MaterialTheme.typography.labelMedium,
                    color = RhoThemeTokens.colors.onSuccessContainer,
                )
            }
            Text(
                text = "回复：${info.replyPreview}",
                style = MaterialTheme.typography.bodySmall,
                color = RhoThemeTokens.colors.onSuccessContainer,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun ProviderTestFailureCard(error: Throwable) {
    Surface(
        color = RhoThemeTokens.colors.dangerContainer,
        shape = RoundedCornerShape(RhoRadius.sm),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(10.dp),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(
                imageVector = RhoIcons.Error,
                contentDescription = null,
                modifier = Modifier.size(RhoIconSize.sm),
                tint = RhoThemeTokens.colors.danger,
            )
            Text(
                text = "测试失败：${error.message ?: "未知错误"}",
                style = MaterialTheme.typography.bodySmall,
                color = RhoThemeTokens.colors.onDangerContainer,
            )
        }
    }
}
