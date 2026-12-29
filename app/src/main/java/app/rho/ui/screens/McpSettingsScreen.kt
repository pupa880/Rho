package app.rho.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.rho.core.model.ConnectorId
import app.rho.core.model.McpServerConfig
import app.rho.core.model.McpServerSecret
import app.rho.core.model.McpToolInfo
import app.rho.core.model.McpTransport
import app.rho.ui.components.FormDialog
import app.rho.ui.components.RotatingExpandChevron
import app.rho.ui.components.previewToolbarActionEnter
import app.rho.ui.components.previewToolbarActionExit
import app.rho.ui.components.verticalRevealEnter
import app.rho.ui.components.verticalRevealExit
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun McpSettingsScreen(
    servers: List<McpServerConfig>,
    isConnectorEnabled: Boolean,
    onToggleConnectorEnabled: (Boolean) -> Unit,
    secretFor: (String) -> McpServerSecret?,
    howItWorksText: String,
    onSaveServer: (McpServerConfig, McpServerSecret?) -> Unit,
    onDeleteServer: (String) -> Unit,
    onToggleServer: (String, Boolean) -> Unit,
    onToggleTool: (serverId: String, toolName: String, enabled: Boolean) -> Unit,
    onTestServer: suspend (McpServerConfig, McpServerSecret?) -> Result<List<McpToolInfo>>,
    onBack: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var showHelpDialog by remember { mutableStateOf(false) }
    var editingTarget by remember { mutableStateOf<McpServerConfig?>(null) }
    var showEditor by remember { mutableStateOf(false) }
    var deletingServer by remember { mutableStateOf<McpServerConfig?>(null) }

    val testingIds = remember { mutableStateMapOf<String, Boolean>() }
    val statusMessages = remember { mutableStateMapOf<String, Pair<Boolean, String>>() }
    val discoveredTools = remember { mutableStateMapOf<String, List<McpToolInfo>>() }
    var expandedServerId by remember { mutableStateOf<String?>(null) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("MCP 服务器") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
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
        floatingActionButton = {
            FloatingActionButton(
                onClick = {
                    editingTarget = null
                    showEditor = true
                },
            ) {
                Icon(Icons.Outlined.Add, contentDescription = "添加 MCP 服务器")
            }
        },
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item(key = "mcp_connector_enable") {
                Spacer(modifier = Modifier.height(2.dp))
                ConnectorEnableCard(
                    connectorId = ConnectorId.MCP,
                    enabled = isConnectorEnabled,
                    onToggle = onToggleConnectorEnabled,
                )
            }
            if (servers.isEmpty()) {
                item {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(20.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text("还没有自定义 MCP 服务器", style = MaterialTheme.typography.titleSmall)
                            Text(
                                "点击右下角 + 添加远程 HTTP MCP 服务（优先 Streamable HTTP，自动兼容旧版 HTTP+SSE）。添加后可在对话中通过 `mcp list`、`mcp <alias> list`、`mcp <alias> call` 按需调用。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            } else {
                item { Spacer(modifier = Modifier.height(2.dp)) }
                items(servers, key = { it.id }) { server ->
                    val isTesting = testingIds[server.id] == true
                    val status = statusMessages[server.id]
                    val tools = discoveredTools[server.id].orEmpty()
                    val isExpanded = expandedServerId == server.id

                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.padding(14.dp)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Column(
                                    modifier = Modifier
                                        .weight(1f)
                                        .clickable {
                                            expandedServerId = if (isExpanded) null else server.id
                                        },
                                ) {
                                    Text(
                                        text = "${server.name}  ·  ${server.alias}",
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = server.url,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = server.transport.label,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                AnimatedVisibility(
                                    visible = tools.isNotEmpty(),
                                    enter = previewToolbarActionEnter(),
                                    exit = previewToolbarActionExit(),
                                ) {
                                    IconButton(
                                        onClick = { expandedServerId = if (isExpanded) null else server.id },
                                        modifier = Modifier.size(32.dp),
                                    ) {
                                        RotatingExpandChevron(
                                            expanded = isExpanded,
                                            contentDescription = if (isExpanded) "收起工具列表" else "展开工具列表",
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(20.dp),
                                        )
                                    }
                                }
                                Switch(
                                    checked = server.enabled,
                                    onCheckedChange = { onToggleServer(server.id, it) },
                                )
                            }

                            Spacer(modifier = Modifier.height(8.dp))

                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                OutlinedButton(
                                    onClick = {
                                        testingIds[server.id] = true
                                        statusMessages.remove(server.id)
                                        scope.launch {
                                            val res = onTestServer(server, secretFor(server.id))
                                            testingIds[server.id] = false
                                            res.fold(
                                                onSuccess = { list ->
                                                    discoveredTools[server.id] = list
                                                    expandedServerId = server.id
                                                    statusMessages[server.id] = true to "连接成功，共 ${list.size} 个工具"
                                                },
                                                onFailure = { err ->
                                                    statusMessages[server.id] = false to (err.message ?: "连接失败")
                                                },
                                            )
                                        }
                                    },
                                    enabled = !isTesting,
                                ) {
                                    if (isTesting) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(16.dp),
                                            strokeWidth = 2.dp,
                                        )
                                    } else {
                                        Icon(Icons.Outlined.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                                    }
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(if (isTesting) "测试中…" else "测试并拉取工具")
                                }
                                Spacer(modifier = Modifier.weight(1f))
                                IconButton(
                                    onClick = {
                                        editingTarget = server
                                        showEditor = true
                                    },
                                ) {
                                    Icon(Icons.Outlined.Edit, contentDescription = "编辑")
                                }
                                IconButton(onClick = { deletingServer = server }) {
                                    Icon(Icons.Outlined.DeleteOutline, contentDescription = "删除")
                                }
                            }

                            val lastStatusHolder = remember(server.id) { arrayOfNulls<Pair<Boolean, String>>(1) }
                            if (status != null) lastStatusHolder[0] = status
                            AnimatedVisibility(
                                visible = status != null,
                                enter = verticalRevealEnter(durationMs = 180),
                                exit = verticalRevealExit(durationMs = 150),
                            ) {
                                val shownStatus = status ?: lastStatusHolder[0] ?: return@AnimatedVisibility
                                Text(
                                    text = shownStatus.second,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (shownStatus.first) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.error
                                    },
                                    modifier = Modifier.padding(top = 4.dp),
                                )
                            }

                            AnimatedVisibility(
                                visible = isExpanded && tools.isNotEmpty(),
                                enter = verticalRevealEnter(),
                                exit = verticalRevealExit(),
                            ) {
                                Column(modifier = Modifier.padding(top = 8.dp)) {
                                    HorizontalDivider()
                                    Spacer(modifier = Modifier.height(6.dp))
                                    Text(
                                        text = "工具开关（共 ${tools.size} 个）",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    tools.forEach { tool ->
                                        val enabled = tool.name !in server.disabledTools
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clickable { onToggleTool(server.id, tool.name, !enabled) }
                                                .padding(vertical = 6.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(tool.name, style = MaterialTheme.typography.bodyMedium)
                                                if (tool.description.isNotBlank()) {
                                                    Text(
                                                        tool.description.take(100),
                                                        style = MaterialTheme.typography.bodySmall,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                        maxLines = 2,
                                                        overflow = TextOverflow.Ellipsis,
                                                    )
                                                }
                                            }
                                            Checkbox(
                                                checked = enabled,
                                                onCheckedChange = { onToggleTool(server.id, tool.name, it) },
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                item { Spacer(modifier = Modifier.height(80.dp)) }
            }
        }
    }

    if (showEditor) {
        McpServerEditorDialog(
            editing = editingTarget,
            existingSecret = editingTarget?.let { secretFor(it.id) },
            existingAliases = servers.filter { it.id != editingTarget?.id }.map { it.alias.lowercase() }.toSet(),
            onDismiss = { showEditor = false },
            onSave = { config, secret ->
                onSaveServer(config, secret)
                showEditor = false
            },
        )
    }

    if (deletingServer != null) {
        val target = deletingServer!!
        AlertDialog(
            onDismissRequest = { deletingServer = null },
            title = { Text("删除 MCP 服务器？") },
            text = { Text("将移除「${target.name}」(${target.alias}) 及其本地保存的鉴权凭证。") },
            confirmButton = {
                TextButton(
                    onClick = {
                        onDeleteServer(target.id)
                        discoveredTools.remove(target.id)
                        statusMessages.remove(target.id)
                        deletingServer = null
                    },
                ) {
                    Text("删除", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { deletingServer = null }) { Text("取消") }
            },
        )
    }

    if (showHelpDialog) {
        AlertDialog(
            onDismissRequest = { showHelpDialog = false },
            title = { Text("MCP · 运行原理") },
            text = { Text(howItWorksText, style = MaterialTheme.typography.bodyMedium) },
            confirmButton = {
                TextButton(onClick = { showHelpDialog = false }) { Text("知道了") }
            },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun McpServerEditorDialog(
    editing: McpServerConfig?,
    existingSecret: McpServerSecret?,
    existingAliases: Set<String>,
    onDismiss: () -> Unit,
    onSave: (McpServerConfig, McpServerSecret?) -> Unit,
) {
    var name by remember { mutableStateOf(editing?.name.orEmpty()) }
    var alias by remember { mutableStateOf(editing?.alias.orEmpty()) }
    var url by remember { mutableStateOf(editing?.url.orEmpty()) }
    var transport by remember { mutableStateOf(editing?.transport ?: McpTransport.AUTO) }
    var bearerToken by remember { mutableStateOf(existingSecret?.bearerToken.orEmpty()) }
    var headersText by remember {
        mutableStateOf(
            existingSecret?.headers?.entries?.joinToString("\n") { "${it.key}: ${it.value}" }.orEmpty()
        )
    }
    var transportExpanded by remember { mutableStateOf(false) }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    FormDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (editing == null) "添加 MCP 服务器" else "编辑 MCP 服务器") },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it; errorMsg = null },
                    label = { Text("名称") },
                    placeholder = { Text("如：Chrome 浏览器") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = alias,
                    onValueChange = { alias = it.trim(); errorMsg = null },
                    label = { Text("命令别名") },
                    placeholder = { Text("仅字母/数字/-/_，如：chrome") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it.trim(); errorMsg = null },
                    label = { Text("服务器 URL") },
                    placeholder = { Text("https://your-host/mcp") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Column(modifier = Modifier.fillMaxWidth()) {
                    OutlinedTextField(
                        value = transport.label,
                        onValueChange = {},
                        readOnly = true,
                        label = { Text("传输协议") },
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { transportExpanded = true },
                    )
                    DropdownMenu(
                        expanded = transportExpanded,
                        onDismissRequest = { transportExpanded = false },
                    ) {
                        McpTransport.entries.forEach { option ->
                            DropdownMenuItem(
                                text = { Text(option.label) },
                                onClick = {
                                    transport = option
                                    transportExpanded = false
                                },
                            )
                        }
                    }
                }
                OutlinedTextField(
                    value = bearerToken,
                    onValueChange = { bearerToken = it },
                    label = { Text("Bearer Token（可选）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = headersText,
                    onValueChange = { headersText = it },
                    label = { Text("自定义请求头（可选，每行 Key: Value）") },
                    minLines = 2,
                    maxLines = 4,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (errorMsg != null) {
                    Text(
                        text = errorMsg.orEmpty(),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val trimmedName = name.trim()
                    val trimmedAlias = alias.trim().lowercase()
                    val trimmedUrl = url.trim()
                    when {
                        trimmedName.isEmpty() -> { errorMsg = "请输入服务器名称"; return@Button }
                        !McpServerConfig.isValidAlias(trimmedAlias) -> {
                            errorMsg = "别名仅支持 1-32 位字母、数字、下划线或短横线"; return@Button
                        }
                        trimmedAlias in setOf("list", "ls", "servers", "help") -> {
                            errorMsg = "别名不能使用保留词 list/ls/servers/help"; return@Button
                        }
                        trimmedAlias in existingAliases -> {
                            errorMsg = "别名「$trimmedAlias」已存在"; return@Button
                        }
                        !trimmedUrl.startsWith("http://") && !trimmedUrl.startsWith("https://") -> {
                            errorMsg = "URL 必须以 http:// 或 https:// 开头"; return@Button
                        }
                    }
                    val parsedHeaders = headersText.lineSequence()
                        .mapNotNull { line ->
                            val idx = line.indexOf(':')
                            if (idx <= 0) null
                            else line.substring(0, idx).trim() to line.substring(idx + 1).trim()
                        }
                        .filter { (k, v) -> k.isNotEmpty() && v.isNotEmpty() }
                        .toMap()
                    val tokenVal = bearerToken.trim().takeIf { it.isNotEmpty() }
                    val secret = if (tokenVal != null || parsedHeaders.isNotEmpty()) {
                        McpServerSecret(bearerToken = tokenVal, headers = parsedHeaders)
                    } else {
                        null
                    }
                    val config = (editing ?: McpServerConfig(alias = trimmedAlias, name = trimmedName, url = trimmedUrl)).copy(
                        alias = trimmedAlias,
                        name = trimmedName,
                        url = trimmedUrl,
                        transport = transport,
                        updatedAt = System.currentTimeMillis(),
                    )
                    onSave(config, secret)
                },
            ) {
                Text("保存")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}
