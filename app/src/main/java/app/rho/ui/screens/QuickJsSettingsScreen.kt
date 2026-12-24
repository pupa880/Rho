package app.rho.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.rho.core.model.QuickJsConfig
import app.rho.ui.components.UnsavedChangesDialog
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QuickJsSettingsScreen(
    config: QuickJsConfig,
    onSave: (QuickJsConfig) -> Unit,
    onBack: () -> Unit,
) {
    val norm = remember(config) { config.normalized() }
    var defaultTimeoutText by remember(norm) { mutableStateOf(norm.defaultTimeoutSeconds.toString()) }
    var maxTimeoutText by remember(norm) { mutableStateOf(norm.maxTimeoutSeconds.toString()) }
    var maxCallsText by remember(norm) { mutableStateOf(norm.maxExternalCalls.toString()) }
    var callIntervalText by remember(norm) { mutableStateOf(norm.callIntervalMs.toString()) }
    var memoryLimitText by remember(norm) { mutableStateOf(norm.memoryLimitMb.toString()) }
    var maxOutputText by remember(norm) { mutableStateOf(norm.maxOutputKb.toString()) }
    var showHelpDialog by remember { mutableStateOf(false) }
    var showUnsavedDialog by remember { mutableStateOf(false) }

    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    val parsedConfig = remember(
        defaultTimeoutText,
        maxTimeoutText,
        maxCallsText,
        callIntervalText,
        memoryLimitText,
        maxOutputText,
    ) {
        val defTimeout = defaultTimeoutText.trim().toIntOrNull()
        val maxTimeout = maxTimeoutText.trim().toIntOrNull()
        val maxCalls = maxCallsText.trim().toIntOrNull()
        val interval = callIntervalText.trim().toIntOrNull()
        val memMb = memoryLimitText.trim().toIntOrNull()
        val outKb = maxOutputText.trim().toIntOrNull()
        if (defTimeout == null || maxTimeout == null || maxCalls == null || interval == null || memMb == null || outKb == null) {
            null
        } else {
            QuickJsConfig(
                defaultTimeoutSeconds = defTimeout,
                maxTimeoutSeconds = maxTimeout,
                maxExternalCalls = maxCalls,
                callIntervalMs = interval,
                memoryLimitMb = memMb,
                maxOutputKb = outKb,
            ).normalized()
        }
    }

    val isDirty = parsedConfig != null && parsedConfig != norm
    val hasRawChanges = defaultTimeoutText.trim() != norm.defaultTimeoutSeconds.toString() ||
        maxTimeoutText.trim() != norm.maxTimeoutSeconds.toString() ||
        maxCallsText.trim() != norm.maxExternalCalls.toString() ||
        callIntervalText.trim() != norm.callIntervalMs.toString() ||
        memoryLimitText.trim() != norm.memoryLimitMb.toString() ||
        maxOutputText.trim() != norm.maxOutputKb.toString()
    val hasUnsavedChanges = isDirty || (parsedConfig == null && hasRawChanges)

    fun requestBack() {
        if (hasUnsavedChanges) showUnsavedDialog = true else onBack()
    }

    BackHandler(enabled = hasUnsavedChanges) {
        showUnsavedDialog = true
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(Icons.Outlined.Code, contentDescription = null, modifier = Modifier.size(22.dp))
                        Text("脚本执行 (QuickJS)")
                    }
                },
                navigationIcon = {
                    IconButton(onClick = { requestBack() }) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    IconButton(onClick = { showHelpDialog = true }) {
                        Icon(Icons.AutoMirrored.Outlined.HelpOutline, contentDescription = "运行原理")
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = "隔离 JavaScript 沙箱",
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Text(
                        text = "在本地运行 ES2020+ 脚本，可桥接当前会话已启用的虚拟 CLI 连接器（cli / cliJson）与联网工具（web_search / web_fetch），适合批量搜索字幕、聚合筛选与精确计算。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            Text(
                text = "运行限制（超限时自动中止）",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp),
            )

            LimitNumberField(
                label = "默认超时（秒）",
                value = defaultTimeoutText,
                onValueChange = { defaultTimeoutText = it.filter(Char::isDigit) },
                supporting = "模型未指定 timeout_seconds 时生效（范围 ${QuickJsConfig.MIN_TIMEOUT_SECONDS}–${QuickJsConfig.HARD_MAX_TIMEOUT_SECONDS}，默认 ${QuickJsConfig.DEFAULT_TIMEOUT_SECONDS}）",
            )

            LimitNumberField(
                label = "最大允许超时（秒）",
                value = maxTimeoutText,
                onValueChange = { maxTimeoutText = it.filter(Char::isDigit) },
                supporting = "模型自定义 timeout_seconds 的上限（范围 ${QuickJsConfig.MIN_TIMEOUT_SECONDS}–${QuickJsConfig.HARD_MAX_TIMEOUT_SECONDS}，默认 ${QuickJsConfig.DEFAULT_MAX_TIMEOUT_SECONDS}）",
            )

            LimitNumberField(
                label = "单次脚本最大外部调用次数",
                value = maxCallsText,
                onValueChange = { maxCallsText = it.filter(Char::isDigit) },
                supporting = "cli / web_search / web_fetch 合计调用上限（范围 1–1000，默认 ${QuickJsConfig.DEFAULT_MAX_EXTERNAL_CALLS}）",
            )

            LimitNumberField(
                label = "外部调用最小间隔（毫秒）",
                value = callIntervalText,
                onValueChange = { callIntervalText = it.filter(Char::isDigit) },
                supporting = "0 表示不限速；设为 150–300 可降低触发外部站点风控的概率（范围 0–10000）",
            )

            LimitNumberField(
                label = "内存上限（MB）",
                value = memoryLimitText,
                onValueChange = { memoryLimitText = it.filter(Char::isDigit) },
                supporting = "单次 QuickJS 实例可用堆内存（范围 16–512，默认 ${QuickJsConfig.DEFAULT_MEMORY_LIMIT_MB}）",
            )

            LimitNumberField(
                label = "输出长度上限（KB）",
                value = maxOutputText,
                onValueChange = { maxOutputText = it.filter(Char::isDigit) },
                supporting = "console.log 与返回值合并后的截断上限（范围 4–256，默认 ${QuickJsConfig.DEFAULT_MAX_OUTPUT_KB}）",
            )

            Spacer(modifier = Modifier.height(4.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedButton(
                    onClick = {
                        val def = QuickJsConfig()
                        defaultTimeoutText = def.defaultTimeoutSeconds.toString()
                        maxTimeoutText = def.maxTimeoutSeconds.toString()
                        maxCallsText = def.maxExternalCalls.toString()
                        callIntervalText = def.callIntervalMs.toString()
                        memoryLimitText = def.memoryLimitMb.toString()
                        maxOutputText = def.maxOutputKb.toString()
                        onSave(def)
                        scope.launch { snackbarHostState.showSnackbar("已恢复默认限制") }
                    },
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Outlined.RestartAlt, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("恢复默认")
                }

                Button(
                    onClick = {
                        val cfg = parsedConfig ?: return@Button
                        defaultTimeoutText = cfg.defaultTimeoutSeconds.toString()
                        maxTimeoutText = cfg.maxTimeoutSeconds.toString()
                        maxCallsText = cfg.maxExternalCalls.toString()
                        callIntervalText = cfg.callIntervalMs.toString()
                        memoryLimitText = cfg.memoryLimitMb.toString()
                        maxOutputText = cfg.maxOutputKb.toString()
                        onSave(cfg)
                        scope.launch { snackbarHostState.showSnackbar("已保存 QuickJS 配置") }
                    },
                    enabled = parsedConfig != null && isDirty,
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Outlined.Check, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("保存设置")
                }
            }

            Spacer(modifier = Modifier.height(16.dp))
        }
    }

    if (showHelpDialog) {
        AlertDialog(
            onDismissRequest = { showHelpDialog = false },
            title = { Text("脚本执行 · 运行原理") },
            text = {
                Text(
                    text = "启用「脚本执行 (QuickJS)」后，模型可通过 `run_js` 工具在端侧独立沙箱中运行 JavaScript（ES2020+，支持顶层 await）。\n\n" +
                        "沙箱内不提供文件系统、原生网络或系统 shell，仅按当前会话授权桥接以下异步接口：\n" +
                        "• `await cli(cmd)` / `await cliJson(cmd)`：调用当前会话已启用的虚拟 CLI 连接器（如 `bili`），完整继承权限开关与本地加密凭证。\n" +
                        "• `await web_search(query, count?)`：调用当前已启用的网络搜索。\n" +
                        "• `await web_fetch(url)`：调用当前已启用的网页抓取。\n\n" +
                        "每次调用结束后实例立即销毁；点击停止生成也会同步中断正在运行的脚本。",
                    style = MaterialTheme.typography.bodyMedium,
                )
            },
            confirmButton = {
                TextButton(onClick = { showHelpDialog = false }) {
                    Text("知道了")
                }
            },
        )
    }

    if (showUnsavedDialog) {
        UnsavedChangesDialog(
            message = "离开前是否保存对脚本执行 (QuickJS) 配置的更改？",
            canSave = parsedConfig != null,
            saveBlockedHint = "请先填写有效的整数参数才能保存",
            onSaveAndExit = {
                val cfg = parsedConfig ?: return@UnsavedChangesDialog
                showUnsavedDialog = false
                onSave(cfg)
                onBack()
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
private fun LimitNumberField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    supporting: String,
) {
    val isInvalid = value.trim().toIntOrNull() == null
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        supportingText = {
            Text(if (isInvalid) "请输入有效整数" else supporting)
        },
        isError = isInvalid,
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        modifier = Modifier.fillMaxWidth(),
    )
}
