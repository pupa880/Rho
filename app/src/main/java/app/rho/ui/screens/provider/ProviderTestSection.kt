package app.rho.ui.screens.provider

import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowDropDown
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.PlayArrow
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
import app.rho.core.data.ModelTestResult
import app.rho.core.model.ModelConfig
import app.rho.core.model.ProviderConfig
import app.rho.ui.BrandIcon
import app.rho.ui.components.UsageFormatter
import app.rho.ui.components.verticalRevealEnter
import app.rho.ui.components.verticalRevealExit
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.util.Locale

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

            val lastResultHolder = remember { arrayOfNulls<Result<ModelTestResult>>(1) }
            if (testResult != null) lastResultHolder[0] = testResult

            AnimatedVisibility(
                visible = testing,
                enter = verticalRevealEnter(durationMs = 180),
                exit = verticalRevealExit(durationMs = 150),
            ) {
                Text(
                    text = "正在向 ${testModelId.trim()} 发送测试消息…",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            AnimatedVisibility(
                visible = testResult != null,
                enter = verticalRevealEnter(durationMs = 200),
                exit = verticalRevealExit(durationMs = 160),
            ) {
                val result = testResult ?: lastResultHolder[0] ?: return@AnimatedVisibility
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
