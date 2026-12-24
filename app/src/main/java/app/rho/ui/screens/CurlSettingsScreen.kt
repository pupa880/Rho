package app.rho.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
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
import app.rho.core.model.CurlConfig
import app.rho.ui.components.UnsavedChangesDialog
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CurlSettingsScreen(
    config: CurlConfig,
    onSave: (CurlConfig) -> Unit,
    onBack: () -> Unit,
) {
    val norm = remember(config) { config.normalized() }
    var allowWriteMethods by remember(norm) { mutableStateOf(norm.allowWriteMethods) }
    var allowPrivateNetwork by remember(norm) { mutableStateOf(norm.allowPrivateNetwork) }
    var useDefaultUserAgent by remember(norm) { mutableStateOf(norm.useDefaultUserAgent) }
    var defaultTimeoutText by remember(norm) { mutableStateOf(norm.defaultTimeoutSeconds.toString()) }
    var maxTimeoutText by remember(norm) { mutableStateOf(norm.maxTimeoutSeconds.toString()) }
    var maxResponseKbText by remember(norm) { mutableStateOf(norm.maxResponseKb.toString()) }
    var maxRedirectsText by remember(norm) { mutableStateOf(norm.maxRedirects.toString()) }
    var showHelpDialog by remember { mutableStateOf(false) }
    var showUnsavedDialog by remember { mutableStateOf(false) }

    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    val parsedConfig = remember(
        allowWriteMethods,
        allowPrivateNetwork,
        useDefaultUserAgent,
        defaultTimeoutText,
        maxTimeoutText,
        maxResponseKbText,
        maxRedirectsText,
    ) {
        val defTimeout = defaultTimeoutText.trim().toIntOrNull()
        val maxTimeout = maxTimeoutText.trim().toIntOrNull()
        val maxKb = maxResponseKbText.trim().toIntOrNull()
        val maxRedir = maxRedirectsText.trim().toIntOrNull()
        if (defTimeout == null || maxTimeout == null || maxKb == null || maxRedir == null) {
            null
        } else {
            CurlConfig(
                allowWriteMethods = allowWriteMethods,
                allowPrivateNetwork = allowPrivateNetwork,
                defaultTimeoutSeconds = defTimeout,
                maxTimeoutSeconds = maxTimeout,
                maxResponseKb = maxKb,
                maxRedirects = maxRedir,
                useDefaultUserAgent = useDefaultUserAgent,
            ).normalized()
        }
    }

    val isDirty = parsedConfig != null && parsedConfig != norm
    val hasRawChanges = allowWriteMethods != norm.allowWriteMethods ||
        allowPrivateNetwork != norm.allowPrivateNetwork ||
        useDefaultUserAgent != norm.useDefaultUserAgent ||
        defaultTimeoutText.trim() != norm.defaultTimeoutSeconds.toString() ||
        maxTimeoutText.trim() != norm.maxTimeoutSeconds.toString() ||
        maxResponseKbText.trim() != norm.maxResponseKb.toString() ||
        maxRedirectsText.trim() != norm.maxRedirects.toString()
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
                        Icon(Icons.Outlined.Terminal, contentDescription = null, modifier = Modifier.size(22.dp))
                        Text("网络请求 (curl)")
                    }
                },
                navigationIcon = {
                    IconButton(onClick = { requestBack() }) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    IconButton(onClick = { showHelpDialog = true }) {
                        Icon(Icons.AutoMirrored.Outlined.HelpOutline, contentDescription = "使用说明")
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
                        text = "纯虚拟 curl（不调用系统 shell）",
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Text(
                        text = "由端侧 OkHttp 直接发起 HTTP/HTTPS 请求，无需搜索提供商或 API Key，适合免费读取 llms.txt、Markdown 文档与公开 JSON API；默认不跟随重定向（需模型显式加 -L）。启用后也可在 QuickJS 中通过 await curl(...) 调用。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            Text(
                text = "权限与安全",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp),
            )

            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp)) {
                    CurlSwitchRow(
                        title = "允许写方法（POST / PUT / PATCH / DELETE / OPTIONS）",
                        subtitle = "关闭时仅允许只读的 GET 与 HEAD 请求",
                        checked = allowWriteMethods,
                        onCheckedChange = { allowWriteMethods = it },
                    )
                    HorizontalDivider(modifier = Modifier.padding(vertical = 2.dp))
                    CurlSwitchRow(
                        title = "允许访问内网 / 本地地址",
                        subtitle = "默认拦截 localhost、127.0.0.1、10.x / 192.168.x 等私有地址（含重定向每一跳）",
                        checked = allowPrivateNetwork,
                        onCheckedChange = { allowPrivateNetwork = it },
                    )
                    HorizontalDivider(modifier = Modifier.padding(vertical = 2.dp))
                    CurlSwitchRow(
                        title = "使用默认 Firefox User-Agent",
                        subtitle = "未通过 -A 或 -H User-Agent 覆盖时自动注入",
                        checked = useDefaultUserAgent,
                        onCheckedChange = { useDefaultUserAgent = it },
                    )
                }
            }

            Text(
                text = "运行限制",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp),
            )

            CurlLimitField(
                label = "默认超时（秒）",
                value = defaultTimeoutText,
                onValueChange = { defaultTimeoutText = it.filter(Char::isDigit) },
                supporting = "未指定 -m/--max-time 时生效（范围 ${CurlConfig.MIN_TIMEOUT_SECONDS}–${CurlConfig.HARD_MAX_TIMEOUT_SECONDS}，默认 ${CurlConfig.DEFAULT_TIMEOUT_SECONDS}）",
            )

            CurlLimitField(
                label = "最大允许超时（秒）",
                value = maxTimeoutText,
                onValueChange = { maxTimeoutText = it.filter(Char::isDigit) },
                supporting = "模型传入 -m/--max-time 的上限（范围 ${CurlConfig.MIN_TIMEOUT_SECONDS}–${CurlConfig.HARD_MAX_TIMEOUT_SECONDS}，默认 ${CurlConfig.DEFAULT_MAX_TIMEOUT_SECONDS}）",
            )

            CurlLimitField(
                label = "最大响应体长度（KB）",
                value = maxResponseKbText,
                onValueChange = { maxResponseKbText = it.filter(Char::isDigit) },
                supporting = "超出部分自动停止读取并截断（范围 4–256，默认 ${CurlConfig.DEFAULT_MAX_RESPONSE_KB}）",
            )

            CurlLimitField(
                label = "-L 最大重定向次数",
                value = maxRedirectsText,
                onValueChange = { maxRedirectsText = it.filter(Char::isDigit) },
                supporting = "仅在模型显式传入 -L 时生效（范围 0–20，默认 ${CurlConfig.DEFAULT_MAX_REDIRECTS}）",
            )

            Spacer(modifier = Modifier.height(4.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedButton(
                    onClick = {
                        val def = CurlConfig()
                        allowWriteMethods = def.allowWriteMethods
                        allowPrivateNetwork = def.allowPrivateNetwork
                        useDefaultUserAgent = def.useDefaultUserAgent
                        defaultTimeoutText = def.defaultTimeoutSeconds.toString()
                        maxTimeoutText = def.maxTimeoutSeconds.toString()
                        maxResponseKbText = def.maxResponseKb.toString()
                        maxRedirectsText = def.maxRedirects.toString()
                        onSave(def)
                        scope.launch { snackbarHostState.showSnackbar("已恢复默认设置") }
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
                        allowWriteMethods = cfg.allowWriteMethods
                        allowPrivateNetwork = cfg.allowPrivateNetwork
                        useDefaultUserAgent = cfg.useDefaultUserAgent
                        defaultTimeoutText = cfg.defaultTimeoutSeconds.toString()
                        maxTimeoutText = cfg.maxTimeoutSeconds.toString()
                        maxResponseKbText = cfg.maxResponseKb.toString()
                        maxRedirectsText = cfg.maxRedirects.toString()
                        onSave(cfg)
                        scope.launch { snackbarHostState.showSnackbar("已保存 curl 配置") }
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
            title = { Text("网络请求 (curl) · 参数说明") },
            text = {
                Text(
                    text = "支持常用参数：\n" +
                        "• -X/--request、-H/--header、-A/--user-agent、-e/--referer\n" +
                        "• -d/--data/--data-raw/--data-urlencode、--json、-G/--get\n" +
                        "• -I/--head、-i/--include、-L/--location、-f/--fail、-m/--max-time\n" +
                        "• -s/-S/--compressed、-h/--help\n\n" +
                        "明确拒绝：\n" +
                        "• 文件读写参数（-o/-O/-T/-K/-c/-F/@file）\n" +
                        "• Shell 管道与重定向（| > && ;）\n" +
                        "• 非 http/https 协议\n\n" +
                        "提示：默认不跟随重定向，遇到 3xx 会返回 Location 并提示加 -L；如需筛选响应，可配合「脚本执行 (QuickJS)」调用 await curl(...)。",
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
            message = "离开前是否保存对网络请求 (curl) 配置的更改？",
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
private fun CurlSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun CurlLimitField(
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
