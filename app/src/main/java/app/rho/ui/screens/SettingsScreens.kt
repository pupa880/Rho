package app.rho.ui.screens

import app.rho.BuildConfig
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.Contrast
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.ImportExport
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material.icons.outlined.UploadFile
import androidx.compose.material.icons.outlined.Widgets
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.rho.core.data.StagedBackup
import app.rho.core.model.BackupImportMode
import app.rho.core.model.BackupImportSummary
import app.rho.core.model.LlmProtocolType
import app.rho.core.model.ProviderConfig
import app.rho.core.model.ThemeMode
import app.rho.ui.BrandIcon
import app.rho.ui.RhoMark
import app.rho.ui.components.LoadingFeedback
import app.rho.ui.components.SettingsSectionHeader
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Immutable
data class SettingsUiState(
    val providerCount: Int,
    val conversationCount: Int = 0,
    val themeMode: ThemeMode,
    val systemPrompt: String = "",
    val widgetVisualizationEnabled: Boolean = true,
    val autoApprovedDeviceScopeCount: Int = 0,
    val pendingReminderCount: Int = 0,
)

@Immutable
data class SettingsActions(
    val onThemeModeChange: (ThemeMode) -> Unit,
    val onWidgetVisualizationChange: (Boolean) -> Unit = {},
    val onExportBackup: suspend (Uri) -> Result<String> = { Result.failure(UnsupportedOperationException()) },
    val onParseBackup: suspend (Uri) -> Result<StagedBackup> = { Result.failure(UnsupportedOperationException()) },
    val onApplyBackup: suspend (StagedBackup, BackupImportMode) -> BackupImportSummary = { _, _ -> BackupImportSummary(0, 0, 0, 0) },
    val onDiscardBackup: (StagedBackup?) -> Unit = {},
    val onOpenProviders: () -> Unit,
    val onOpenTools: () -> Unit,
    val onOpenPermissions: () -> Unit = {},
    val onOpenReminders: () -> Unit = {},
    val onOpenSystemPrompt: () -> Unit = {},
    val onOpenStorageUsage: () -> Unit = {},
    val onOpenAbout: () -> Unit,
    val onBack: () -> Unit,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    state: SettingsUiState,
    actions: SettingsActions,
) {
    val providerCount = state.providerCount
    val conversationCount = state.conversationCount
    val themeMode = state.themeMode
    val systemPrompt = state.systemPrompt
    val widgetVisualizationEnabled = state.widgetVisualizationEnabled
    val onThemeModeChange = actions.onThemeModeChange
    val onWidgetVisualizationChange = actions.onWidgetVisualizationChange
    val onExportBackup = actions.onExportBackup
    val onParseBackup = actions.onParseBackup
    val onApplyBackup = actions.onApplyBackup
    val onDiscardBackup = actions.onDiscardBackup
    val onOpenProviders = actions.onOpenProviders
    val onOpenTools = actions.onOpenTools
    val onOpenPermissions = actions.onOpenPermissions
    val onOpenReminders = actions.onOpenReminders
    val onOpenSystemPrompt = actions.onOpenSystemPrompt
    val onOpenStorageUsage = actions.onOpenStorageUsage
    val onOpenAbout = actions.onOpenAbout
    val onBack = actions.onBack
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    var showThemeDialog by remember { mutableStateOf(false) }
    var showBackupDialog by remember { mutableStateOf(false) }
    var backupBusy by remember { mutableStateOf(false) }
    var pendingImportBackup by remember { mutableStateOf<StagedBackup?>(null) }
    val themeLabel = when (themeMode) {
        ThemeMode.SYSTEM -> "跟随系统"
        ThemeMode.LIGHT -> "浅色模式"
        ThemeMode.DARK -> "深色模式"
    }

    val exportBackupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/zip"),
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            backupBusy = true
            val result = try {
                onExportBackup(uri)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            } finally {
                backupBusy = false
            }
            snackbarHostState.showSnackbar(
                result.fold({ it }, { "导出失败：${it.message ?: "请重试"}" })
            )
        }
    }

    val importBackupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            backupBusy = true
            val result = try {
                onParseBackup(uri)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            } finally {
                backupBusy = false
            }
            result.onSuccess { pendingImportBackup = it }
                .onFailure { snackbarHostState.showSnackbar("解析备份失败：${it.message ?: "文件格式无效"}") }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("设置") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "返回")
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
                .verticalScroll(rememberScrollState()),
        ) {
            SettingsSectionHeader(title = "模型与对话", modifier = Modifier.padding(top = 4.dp))
            ListItem(
                supportingContent = { Text("已配置 $providerCount 个提供商") },
                leadingContent = { Icon(Icons.Outlined.Hub, contentDescription = null) },
                trailingContent = { Icon(Icons.Outlined.ChevronRight, contentDescription = null) },
                modifier = Modifier.clickable(onClick = onOpenProviders),
            ) { Text("提供商与模型") }
            HorizontalDivider()
            ListItem(
                supportingContent = {
                    val promptPreview = remember(systemPrompt) {
                        val trimmed = systemPrompt.trim()
                        if (trimmed.isEmpty()) {
                            "未设置（仅注入内置规则）"
                        } else {
                            // Truncate before Text layout so multi-thousand-char prompts never block Settings frame 0.
                            val prefix = trimmed.take(96).replace('\n', ' ').replace('\r', ' ').trim()
                            if (trimmed.length > 96) "$prefix…" else prefix
                        }
                    }
                    Text(
                        text = promptPreview,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                leadingContent = { Icon(Icons.Outlined.Description, contentDescription = null) },
                trailingContent = { Icon(Icons.Outlined.ChevronRight, contentDescription = null) },
                modifier = Modifier.clickable(onClick = onOpenSystemPrompt),
            ) { Text("系统提示词") }

            SettingsSectionHeader(title = "工具与能力")
            ListItem(
                supportingContent = { Text("联网搜索、连接器、MCP 与沙箱限制") },
                leadingContent = { Icon(Icons.Outlined.Build, contentDescription = null) },
                trailingContent = { Icon(Icons.Outlined.ChevronRight, contentDescription = null) },
                modifier = Modifier.clickable(onClick = onOpenTools),
            ) { Text("工具与连接器") }
            HorizontalDivider()
            ListItem(
                supportingContent = {
                    Text(
                        if (state.pendingReminderCount > 0) {
                            "${state.pendingReminderCount} 条待触发 · 查看与取消单次/重复通知"
                        } else {
                            "暂无待触发的本地定时通知提醒"
                        }
                    )
                },
                leadingContent = { Icon(Icons.Outlined.NotificationsActive, contentDescription = null) },
                trailingContent = { Icon(Icons.Outlined.ChevronRight, contentDescription = null) },
                modifier = Modifier.clickable(onClick = onOpenReminders),
            ) { Text("定时提醒") }
            HorizontalDivider()
            ListItem(
                supportingContent = {
                    val countLabel = if (state.autoApprovedDeviceScopeCount > 0) {
                        "已设 ${state.autoApprovedDeviceScopeCount} 项自动执行"
                    } else {
                        "全部本机操作每次询问"
                    }
                    Text("$countLabel · 组件联网与操作确认策略")
                },
                leadingContent = { Icon(Icons.Outlined.Security, contentDescription = null) },
                trailingContent = { Icon(Icons.Outlined.ChevronRight, contentDescription = null) },
                modifier = Modifier.clickable(onClick = onOpenPermissions),
            ) { Text("执行确认与弹窗") }

            SettingsSectionHeader(title = "外观与预览")
            ListItem(
                supportingContent = { Text(themeLabel) },
                leadingContent = { Icon(Icons.Outlined.Contrast, contentDescription = null) },
                trailingContent = { Icon(Icons.Outlined.ChevronRight, contentDescription = null) },
                modifier = Modifier.clickable { showThemeDialog = true },
            ) { Text("外观主题") }
            HorizontalDivider()
            ListItem(
                supportingContent = { Text("允许模型输出并渲染内联交互组件") },
                leadingContent = { Icon(Icons.Outlined.Widgets, contentDescription = null) },
                trailingContent = {
                    Switch(
                        checked = widgetVisualizationEnabled,
                        onCheckedChange = onWidgetVisualizationChange,
                    )
                },
                modifier = Modifier.clickable { onWidgetVisualizationChange(!widgetVisualizationEnabled) },
            ) { Text("交互可视化") }

            SettingsSectionHeader(title = "数据与关于")
            ListItem(
                supportingContent = { Text("查看各会话与 Agent 存储占用，管理工作区文件与缓存") },
                leadingContent = { Icon(Icons.Outlined.Storage, contentDescription = null) },
                trailingContent = { Icon(Icons.Outlined.ChevronRight, contentDescription = null) },
                modifier = Modifier.clickable(onClick = onOpenStorageUsage),
            ) { Text("会话文件管理") }
            HorizontalDivider()
            ListItem(
                supportingContent = {
                    Text(
                        if (backupBusy) "正在处理备份文件…"
                        else "导出或导入会话记录（$conversationCount 条）与全部配置"
                    )
                },
                leadingContent = { Icon(Icons.Outlined.ImportExport, contentDescription = null) },
                trailingContent = {
                    if (backupBusy) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(Icons.Outlined.ChevronRight, contentDescription = null)
                    }
                },
                modifier = Modifier.clickable(enabled = !backupBusy) { showBackupDialog = true },
            ) { Text("数据备份与恢复") }
            HorizontalDivider()
            ListItem(
                supportingContent = { Text("Rho v${BuildConfig.VERSION_NAME} · 能力库更新") },
                leadingContent = { Icon(Icons.Outlined.Info, contentDescription = null) },
                trailingContent = { Icon(Icons.Outlined.ChevronRight, contentDescription = null) },
                modifier = Modifier.clickable(onClick = onOpenAbout),
            ) { Text("关于") }
            Spacer(modifier = Modifier.height(16.dp))
        }
    }

    if (showBackupDialog) {
        AlertDialog(
            onDismissRequest = { showBackupDialog = false },
            title = { Text("数据备份与恢复") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "完整备份 (ZIP) 包含：会话记录、已保存的图片与文本附件、工具读取的图片、LLM 提供商与模型、联网工具提供商、连接器权限与应用设置（含 API Key，请妥善保管；B 站等连接器登录态受系统加密保护，恢复后需重新登录）。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Button(
                        onClick = {
                            showBackupDialog = false
                            val stamp = SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(Date())
                            exportBackupLauncher.launch("rho_backup_$stamp.zip")
                        },
                        enabled = !backupBusy,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(Icons.Outlined.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.size(8.dp))
                        Text("导出完整备份 (ZIP)")
                    }
                    OutlinedButton(
                        onClick = {
                            showBackupDialog = false
                            importBackupLauncher.launch(arrayOf("application/zip", "application/json", "text/plain", "*/*"))
                        },
                        enabled = !backupBusy,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(Icons.Outlined.UploadFile, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.size(8.dp))
                        Text("导入备份 (ZIP / JSON)")
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showBackupDialog = false }) { Text("关闭") }
            },
        )
    }

    pendingImportBackup?.let { staged ->
        var importError by remember(staged) { mutableStateOf<String?>(null) }
        val backup = staged.data
        val exportedDate = if (backup.exportedAt > 0L) {
            SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(backup.exportedAt))
        } else {
            "未知时间"
        }
        val nonEmptyConvCount = backup.conversations.count { !it.isEmpty }
        val mediaPart = if (staged.mediaFileCount > 0) " · ${staged.mediaFileCount} 个附件" else ""
        val dismissImport: () -> Unit = {
            if (!backupBusy) {
                pendingImportBackup = null
                onDiscardBackup(staged)
            }
        }
        val applyImport: (BackupImportMode, String) -> Unit = { mode, verb ->
            if (!backupBusy) {
                backupBusy = true
                importError = null
                scope.launch {
                    val summary = try {
                        onApplyBackup(staged, mode)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        importError = "导入失败：${e.message ?: "请重试"}"
                        return@launch
                    } finally {
                        backupBusy = false
                    }
                    pendingImportBackup = null
                    val mediaMsg = if (summary.mediaFileCount > 0) "、${summary.mediaFileCount} 个附件" else ""
                    snackbarHostState.showSnackbar(
                        "$verb：${summary.providerCount} 个提供商、${summary.conversationCount} 条会话$mediaMsg"
                    )
                }
            }
        }
        AlertDialog(
            onDismissRequest = dismissImport,
            title = {
                if (backupBusy) LoadingFeedback("正在导入备份…", immediate = true)
                else Text("确认导入备份")
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "导出时间：$exportedDate\n" +
                            "包含：${backup.providers.size} 个 LLM 提供商 · ${backup.webProviders.size} 个联网工具 · $nonEmptyConvCount 条会话 · ${backup.connectors.size} 项连接器配置$mediaPart",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(
                        text = "「合并导入」会保留本机独有的会话和配置，仅按 ID 合并更新；「覆盖导入」会清空当前本机数据并完全恢复备份。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    importError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    Button(
                        onClick = { applyImport(BackupImportMode.MERGE, "已合并导入") },
                        enabled = !backupBusy,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("合并导入（推荐）")
                    }
                    OutlinedButton(
                        onClick = { applyImport(BackupImportMode.REPLACE, "已覆盖恢复") },
                        enabled = !backupBusy,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("覆盖导入（替换全部本地数据）")
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = dismissImport,
                    enabled = !backupBusy,
                ) { Text("取消") }
            },
        )
    }

    if (showThemeDialog) {
        val options = listOf(
            ThemeMode.SYSTEM to "跟随系统",
            ThemeMode.LIGHT to "浅色模式",
            ThemeMode.DARK to "深色模式",
        )
        AlertDialog(
            onDismissRequest = { showThemeDialog = false },
            title = { Text("外观主题") },
            text = {
                Column {
                    options.forEach { (mode, label) ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    onThemeModeChange(mode)
                                    showThemeDialog = false
                                }
                                .padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(
                                selected = mode == themeMode,
                                onClick = {
                                    onThemeModeChange(mode)
                                    showThemeDialog = false
                                },
                            )
                            Text(label, style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showThemeDialog = false }) { Text("关闭") }
            },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProvidersListScreen(
    providers: List<ProviderConfig>,
    onAddProvider: () -> Unit,
    onEditProvider: (ProviderConfig) -> Unit,
    onBack: () -> Unit,
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("提供商与模型") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "返回")
                    }
                },
            )
        },
        floatingActionButton = {
            FloatingActionButton(onClick = onAddProvider) {
                Icon(Icons.Outlined.Add, contentDescription = "添加提供商")
            }
        },
    ) { innerPadding ->
        if (providers.isEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .padding(24.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text("还没有配置任何提供商", style = MaterialTheme.typography.titleMedium)
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    "点击右下角 + 添加提供商与模型",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(providers, key = { it.id }) { provider ->
                    Surface(
                        onClick = { onEditProvider(provider) },
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.padding(16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            BrandIcon(modelId = null, providerName = provider.name, size = 24.dp)
                            Column(modifier = Modifier.weight(1f)) {
                                Text(provider.name, style = MaterialTheme.typography.titleSmall)
                                val protoLabel = if (provider.protocol == LlmProtocolType.OPENAI_CHAT) "Chat" else "Responses"
                                val stateLabel = if (provider.enabled) "${provider.models.size} 个模型" else "已停用"
                                Text(
                                    "$protoLabel · $stateLabel",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Icon(
                                Icons.Outlined.ChevronRight,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AboutScreen(
    registryUpdatedAt: Long,
    registryRefreshing: Boolean,
    statusBanner: String?,
    onDismissBanner: () -> Unit,
    onRefreshRegistry: () -> Unit,
    onBack: () -> Unit,
) {
    val snackbarHostState = remember { SnackbarHostState() }
    LaunchedEffect(statusBanner) {
        if (!statusBanner.isNullOrBlank()) {
            snackbarHostState.showSnackbar(statusBanner)
            onDismissBanner()
        }
    }

    val updatedLabel = remember(registryUpdatedAt) {
        if (registryUpdatedAt <= 0L) {
            "当前使用内置默认快照（尚未在线更新）"
        } else {
            val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())
            "上次更新：${fmt.format(Date(registryUpdatedAt))}"
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = { Text("关于") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "返回")
                    }
                },
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Spacer(modifier = Modifier.height(24.dp))
            RhoMark(size = 64.dp)
            Text("Rho", style = MaterialTheme.typography.headlineMedium)
            Text(
                "版本 ${BuildConfig.VERSION_NAME}",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                "轻量级多提供商 LLM 对话聚合客户端\n支持 OpenAI Chat 与 Responses（有状态 + 无状态回退）\n模型能力参考 models.dev · 品牌图标来自 LobeHub Icons（编译期内置）",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            Spacer(modifier = Modifier.height(8.dp))
            OutlinedButton(
                onClick = onRefreshRegistry,
                enabled = !registryRefreshing,
            ) {
                if (registryRefreshing) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                    )
                } else {
                    Icon(Icons.Outlined.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                }
                Spacer(modifier = Modifier.size(8.dp))
                Text(if (registryRefreshing) "正在更新…" else "更新 models.dev 能力库缓存")
            }
            Text(
                text = updatedLabel,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
