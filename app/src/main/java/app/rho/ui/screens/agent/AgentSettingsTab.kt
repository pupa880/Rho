package app.rho.ui.screens.agent

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.WarningAmber
import app.rho.ui.components.menuLabel
import androidx.compose.material3.FilterChip
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import app.rho.core.model.AgentSecretMeta
import app.rho.ui.components.SecretOutlinedTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.rho.core.model.AgentScheduleCalculator
import app.rho.core.model.AgentSettings
import app.rho.core.model.ProviderConfig
import app.rho.ui.BrandIcon
import app.rho.ui.components.FormDialog
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val SETTINGS_TS_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("MM-dd HH:mm")

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
internal fun AgentSettingsTab(
    innerBottomPadding: Dp,
    state: RhoAgentHubUiState,
    onUpdateSettings: ((AgentSettings) -> AgentSettings) -> Unit,
    onRunCheckInNow: () -> Unit,
    onOpenAppPermissionSettings: () -> Unit,
    onOpenExactAlarmSettings: () -> Unit,
    onOpenBatteryOptimizationSettings: () -> Unit,
    onResetAutoApprovedScopes: () -> Unit = {},
    onUpdateAgentConversation: ((app.rho.core.model.Conversation) -> app.rho.core.model.Conversation) -> Unit = {},
) {
    val cfg = state.agentSettings.normalized()
    val agentConv = state.agentConversation
    var showAddSlotDialog by remember { mutableStateOf(false) }
    var editingQuietTime by remember { mutableStateOf<String?>(null) } // "start" or "end"
    var showModelPicker by remember { mutableStateOf(false) }
    var showPrimaryModelPicker by remember { mutableStateOf(false) }
    var editingLimitKind by remember { mutableStateOf<String?>(null) }

    val nextCheckInMs = remember(cfg) {
        AgentScheduleCalculator.nextCheckInEpochMs(cfg, System.currentTimeMillis())
    }
    val selectedBgModelLabel = remember(cfg.backgroundProviderId, cfg.backgroundModelId, state.providers) {
        val provider = state.providers.firstOrNull { it.id == cfg.backgroundProviderId && it.enabled }
        val model = provider?.models?.firstOrNull { it.id == cfg.backgroundModelId }
        if (provider != null && model != null) {
            "${provider.name} · ${model.effectiveName}"
        } else {
            "跟随 rho agent 当前模型"
        }
    }
    val selectedPrimaryModel = remember(agentConv?.selectedProviderId, agentConv?.selectedModelId, state.providers) {
        val provider = state.providers.firstOrNull { it.id == agentConv?.selectedProviderId && it.enabled }
        provider?.models?.firstOrNull { it.id == agentConv?.selectedModelId }
    }
    val selectedPrimaryModelLabel = remember(agentConv?.selectedProviderId, agentConv?.selectedModelId, state.providers) {
        val provider = state.providers.firstOrNull { it.id == agentConv?.selectedProviderId && it.enabled }
        val model = provider?.models?.firstOrNull { it.id == agentConv?.selectedModelId }
        if (provider != null && model != null) {
            "${provider.name} · ${model.effectiveName}"
        } else {
            "未选择模型"
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(
                start = 16.dp,
                end = 16.dp,
                top = 12.dp,
                bottom = innerBottomPadding + 20.dp,
            ),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        // Independent primary chat configuration (isolated from normal chats)
        if (agentConv != null) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text("主对话专属配置", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "与普通聊天完全隔离；rho agent 聊天页不再显示这些切换按钮。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedButton(
                        onClick = { showPrimaryModelPicker = true },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("主模型：$selectedPrimaryModelLabel")
                    }
                    Text("思考深度", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    val primaryCaps = selectedPrimaryModel?.capabilities
                    val supportsEffort = primaryCaps?.let { it.supportsReasoning || it.supportsEffortControl } == true
                    if (supportsEffort) {
                        val effortOptions = remember(primaryCaps) { primaryCaps.effectiveEffortOptions() }
                        val displayEffort = remember(primaryCaps, agentConv.reasoningEffort) {
                            primaryCaps.effectiveDisplayEffort(agentConv.reasoningEffort)
                        }
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            effortOptions.forEach { effort ->
                                FilterChip(
                                    selected = displayEffort == effort,
                                    onClick = {
                                        onUpdateAgentConversation { it.copy(reasoningEffort = effort) }
                                    },
                                    label = { Text(effort.menuLabel()) },
                                )
                            }
                        }
                    } else {
                        Text(
                            text = if (selectedPrimaryModel == null) "请先选择主模型" else "当前主模型不支持思考深度调节",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Text("专属工具", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        app.rho.core.model.BuiltInToolId.entries.forEach { tool ->
                            val isWorkspace = tool == app.rho.core.model.BuiltInToolId.WORKSPACE
                            val checked = isWorkspace || tool in agentConv.enabledTools
                            FilterChip(
                                selected = checked,
                                enabled = !isWorkspace,
                                onClick = {
                                    if (!isWorkspace) {
                                        onUpdateAgentConversation { c ->
                                            val next = if (tool in c.enabledTools) c.enabledTools - tool else c.enabledTools + tool
                                            c.copy(enabledTools = next + app.rho.core.model.BuiltInToolId.WORKSPACE)
                                        }
                                    }
                                },
                                label = { Text(if (isWorkspace) "${tool.label}（必选）" else tool.label) },
                            )
                        }
                    }
                    Text("专属连接器", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        app.rho.core.model.ConnectorId.entries.forEach { conn ->
                            FilterChip(
                                selected = conn in agentConv.enabledConnectors,
                                onClick = {
                                    onUpdateAgentConversation { c ->
                                        val next = if (conn in c.enabledConnectors) c.enabledConnectors - conn else c.enabledConnectors + conn
                                        c.copy(enabledConnectors = next)
                                    }
                                },
                                label = { Text(conn.label) },
                            )
                        }
                    }
                }
            }
        }

        // Proactive Check-in card
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("主动关怀与巡检", style = MaterialTheme.typography.titleSmall)
                        Text(
                            text = "按设定时段结合长期记忆与近期日程判断是否值得搭话；无事时静默跳过，不打扰。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Switch(
                        checked = cfg.checkInEnabled,
                        onCheckedChange = { enabled ->
                            onUpdateSettings { it.copy(checkInEnabled = enabled) }
                        },
                    )
                }

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    for (slot in cfg.checkInTimesMinutes) {
                        InputChip(
                            selected = cfg.checkInEnabled,
                            onClick = {
                                if (cfg.checkInTimesMinutes.size > 1) {
                                    onUpdateSettings { s ->
                                        s.copy(checkInTimesMinutes = s.checkInTimesMinutes.filterNot { it == slot })
                                    }
                                }
                            },
                            label = { Text(AgentSettings.formatMinutesOfDay(slot)) },
                            trailingIcon = if (cfg.checkInTimesMinutes.size > 1) {
                                {
                                    Icon(
                                        imageVector = Icons.Outlined.Close,
                                        contentDescription = "移除时段",
                                        modifier = Modifier.size(14.dp),
                                    )
                                }
                            } else {
                                null
                            },
                        )
                    }
                    if (cfg.checkInTimesMinutes.size < AgentSettings.MAX_CHECK_IN_SLOTS) {
                        OutlinedButton(onClick = { showAddSlotDialog = true }) {
                            Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("添加时间")
                        }
                    }
                }

                val scheduleSummary = buildList {
                    cfg.lastCheckInAtMs?.let {
                        add("上次：${SETTINGS_TS_FMT.format(Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()))}")
                    }
                    nextCheckInMs?.let {
                        add("下次：${SETTINGS_TS_FMT.format(Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()))}")
                    }
                }.joinToString(" · ")
                if (scheduleSummary.isNotEmpty()) {
                    Text(
                        text = scheduleSummary,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                FilledTonalButton(
                    onClick = onRunCheckInNow,
                    enabled = !state.isRunningCheckIn,
                ) {
                    if (state.isRunningCheckIn) {
                        CircularProgressIndicator(modifier = Modifier.size(15.dp), strokeWidth = 2.dp)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("正在巡检…")
                    } else {
                        Icon(Icons.Outlined.NotificationsActive, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("立即巡检一次")
                    }
                }
            }
        }

        // Quiet hours card
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("免打扰时段", style = MaterialTheme.typography.titleSmall)
                        Text(
                            text = "免打扰期间主动巡检与普通监控任务将自动顺延至结束时间后执行。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Switch(
                        checked = cfg.quietHoursEnabled,
                        onCheckedChange = { enabled ->
                            onUpdateSettings { it.copy(quietHoursEnabled = enabled) }
                        },
                    )
                }

                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedButton(
                        onClick = { editingQuietTime = "start" },
                        enabled = cfg.quietHoursEnabled,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("开始 ${AgentSettings.formatMinutesOfDay(cfg.quietStartMinutes)}")
                    }
                    OutlinedButton(
                        onClick = { editingQuietTime = "end" },
                        enabled = cfg.quietHoursEnabled,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("结束 ${AgentSettings.formatMinutesOfDay(cfg.quietEndMinutes)}")
                    }
                }
            }
        }

        // Background model card
        Surface(
            onClick = { showModelPicker = true },
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text("后台任务专用模型", style = MaterialTheme.typography.titleSmall)
                Text(
                    text = selectedBgModelLabel,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
                Text(
                    text = "用于定时总结、主动巡检与记忆压缩；可选择性价比更高的模型控制后台开销。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        // Android background reliability & permissions
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text("后台运行与权限状态", style = MaterialTheme.typography.titleSmall)
                PermissionStatusRow(
                    title = "通知权限",
                    subtitle = if (state.notificationsGranted) "已允许发送主动提醒通知" else "未开启，后台触发将无法弹窗提醒",
                    granted = state.notificationsGranted,
                    actionLabel = "去开启",
                    onAction = onOpenAppPermissionSettings,
                )
                PermissionStatusRow(
                    title = "精确闹钟权限",
                    subtitle = if (state.exactAlarmsGranted) "定点定时任务可按时唤醒" else "未授权，定点任务可能被系统延迟合并",
                    granted = state.exactAlarmsGranted,
                    actionLabel = "去授权",
                    onAction = onOpenExactAlarmSettings,
                )
                PermissionStatusRow(
                    title = "忽略电池优化",
                    subtitle = if (state.batteryOptimizationIgnored) "已加入电池白名单，后台巡检更稳定" else "建议设为「无限制」以防国产 ROM 杀后台任务",
                    granted = state.batteryOptimizationIgnored,
                    actionLabel = "去设置",
                    onAction = onOpenBatteryOptimizationSettings,
                )
            }
        }

        // Execution limits & timeouts
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text("后台执行限制与超时", style = MaterialTheme.typography.titleSmall)
                Text(
                    "调整后台任务与主动巡检的单次执行边界。更多工具限制（QuickJS、HTTP、工作区单文件上限）可在全局「工具与连接器」中设置。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                LimitSettingRow(
                    title = "单次任务最大工具轮数",
                    valueText = "${cfg.maxTaskToolRounds} 轮",
                    onEdit = { editingLimitKind = "rounds" },
                )
                LimitSettingRow(
                    title = "后台任务总超时",
                    valueText = "${cfg.taskTimeoutSeconds} 秒",
                    onEdit = { editingLimitKind = "taskTimeout" },
                )
                LimitSettingRow(
                    title = "Watcher 探测脚本超时",
                    valueText = "${cfg.probeTimeoutSeconds} 秒",
                    onEdit = { editingLimitKind = "probeTimeout" },
                )
                LimitSettingRow(
                    title = "连续失败自动暂停阈值",
                    valueText = "${cfg.maxFailuresBeforePause} 次",
                    onEdit = { editingLimitKind = "maxFailures" },
                )
            }
        }

        // Auto-approved device actions & setup wizard re-entry
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text("操作确认", style = MaterialTheme.typography.titleSmall)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("已默认允许的操作", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            if (state.autoApprovedDeviceScopes.isEmpty()) {
                                "当前所有写操作仍会弹窗确认"
                            } else {
                                state.autoApprovedDeviceScopes.sorted().joinToString("、")
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (state.autoApprovedDeviceScopes.isNotEmpty()) {
                        TextButton(onClick = onResetAutoApprovedScopes) {
                            Text("全部重置")
                        }
                    }
                }
            }
        }
    }

    editingLimitKind?.let { kind ->
        val (title, current, min, max) = when (kind) {
            "rounds" -> LimitSpec("最大工具轮数 (4–60)", cfg.maxTaskToolRounds, 4, 60)
            "taskTimeout" -> LimitSpec("后台任务总超时秒数 (30–1200)", cfg.taskTimeoutSeconds, 30, 1_200)
            "probeTimeout" -> LimitSpec("探测脚本超时秒数 (10–300)", cfg.probeTimeoutSeconds, 10, 300)
            else -> LimitSpec("连续失败自动暂停阈值 (1–20)", cfg.maxFailuresBeforePause, 1, 20)
        }
        NumberLimitInputDialog(
            title = title,
            initialValue = current,
            min = min,
            max = max,
            onConfirm = { v ->
                editingLimitKind = null
                onUpdateSettings { s ->
                    when (kind) {
                        "rounds" -> s.copy(maxTaskToolRounds = v)
                        "taskTimeout" -> s.copy(taskTimeoutSeconds = v)
                        "probeTimeout" -> s.copy(probeTimeoutSeconds = v)
                        else -> s.copy(maxFailuresBeforePause = v)
                    }
                }
            },
            onDismiss = { editingLimitKind = null },
        )
    }

    if (showPrimaryModelPicker && agentConv != null) {
        BackgroundModelPickerSheet(
            providers = state.providers.filter { it.enabled && it.models.isNotEmpty() },
            selectedProviderId = agentConv.selectedProviderId,
            selectedModelId = agentConv.selectedModelId,
            onSelect = { providerId: String?, modelId: String? ->
                showPrimaryModelPicker = false
                if (providerId != null && modelId != null) {
                    onUpdateAgentConversation { it.copy(selectedProviderId = providerId, selectedModelId = modelId) }
                }
            },
            onDismiss = { showPrimaryModelPicker = false },
        )
    }

    if (showAddSlotDialog) {
        TimeInputDialog(
            title = "添加巡检时间（HH:MM）",
            initialText = "12:30",
            onConfirm = { mins ->
                showAddSlotDialog = false
                onUpdateSettings { s ->
                    s.copy(checkInTimesMinutes = (s.checkInTimesMinutes + mins).distinct().sorted())
                }
            },
            onDismiss = { showAddSlotDialog = false },
        )
    }

    editingQuietTime?.let { which ->
        val currentMins = if (which == "start") cfg.quietStartMinutes else cfg.quietEndMinutes
        TimeInputDialog(
            title = if (which == "start") "设置免打扰开始时间" else "设置免打扰结束时间",
            initialText = AgentSettings.formatMinutesOfDay(currentMins),
            onConfirm = { mins ->
                editingQuietTime = null
                onUpdateSettings { s ->
                    if (which == "start") s.copy(quietStartMinutes = mins) else s.copy(quietEndMinutes = mins)
                }
            },
            onDismiss = { editingQuietTime = null },
        )
    }

    if (showModelPicker) {
        BackgroundModelPickerSheet(
            providers = state.providers.filter { it.enabled && it.models.isNotEmpty() },
            selectedProviderId = cfg.backgroundProviderId,
            selectedModelId = cfg.backgroundModelId,
            onSelect = { providerId, modelId ->
                showModelPicker = false
                onUpdateSettings { it.copy(backgroundProviderId = providerId, backgroundModelId = modelId) }
            },
            onDismiss = { showModelPicker = false },
        )
    }
}

@Composable
private fun PermissionStatusRow(
    title: String,
    subtitle: String,
    granted: Boolean,
    actionLabel: String,
    onAction: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(
            imageVector = if (granted) Icons.Outlined.CheckCircle else Icons.Outlined.WarningAmber,
            contentDescription = null,
            tint = if (granted) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
            modifier = Modifier.size(20.dp),
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium)
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (!granted) {
            TextButton(onClick = onAction) { Text(actionLabel) }
        }
    }
}

@Composable
private fun TimeInputDialog(
    title: String,
    initialText: String,
    onConfirm: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    var text by remember { mutableStateOf(initialText) }
    var error by remember { mutableStateOf<String?>(null) }

    FormDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it; error = null },
                    placeholder = { Text("例如 09:00") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (error != null) {
                    Text(error!!, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val parts = text.trim().split(':')
                    val h = parts.getOrNull(0)?.toIntOrNull()
                    val m = parts.getOrNull(1)?.toIntOrNull()
                    if (h == null || m == null || h !in 0..23 || m !in 0..59) {
                        error = "请输入有效 24 小时制时间（如 09:00）"
                    } else {
                        onConfirm(h * 60 + m)
                    }
                },
            ) { Text("确定") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BackgroundModelPickerSheet(
    providers: List<ProviderConfig>,
    selectedProviderId: String?,
    selectedModelId: String?,
    onSelect: (providerId: String?, modelId: String?) -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("选择后台任务模型", style = MaterialTheme.typography.titleMedium)
            val followActive = selectedProviderId == null || selectedModelId == null
            Surface(
                onClick = { onSelect(null, null) },
                shape = RoundedCornerShape(12.dp),
                color = if (followActive) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surface,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
                    Text("跟随 rho agent 当前模型", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        "自动使用你在 rho agent 顶栏选中的模型",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 360.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                providers.forEach { provider ->
                    item(key = "bg_hdr_${provider.id}") {
                        Text(
                            text = provider.name,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 6.dp, bottom = 2.dp),
                        )
                    }
                    items(provider.models, key = { "bg_${provider.id}_${it.id}" }) { model ->
                        val isSelected = selectedProviderId == provider.id && selectedModelId == model.id
                        Surface(
                            onClick = { onSelect(provider.id, model.id) },
                            shape = RoundedCornerShape(12.dp),
                            color = if (isSelected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surface,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                BrandIcon(modelId = model.id, providerName = provider.name, size = 20.dp)
                                Text(model.effectiveName, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                            }
                        }
                    }
                }
            }
            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}

private data class LimitSpec(
    val title: String,
    val current: Int,
    val min: Int,
    val max: Int,
)

@Composable
private fun LimitSettingRow(
    title: String,
    valueText: String,
    onEdit: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(title, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        TextButton(onClick = onEdit) {
            Text(valueText)
        }
    }
}

@Composable
private fun NumberLimitInputDialog(
    title: String,
    initialValue: Int,
    min: Int,
    max: Int,
    onConfirm: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    var text by remember(title, initialValue) { mutableStateOf(initialValue.toString()) }
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(
                    value = text,
                    onValueChange = {
                        text = it
                        error = null
                    },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (error != null) {
                    Text(error!!, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val parsed = text.trim().toIntOrNull()
                    if (parsed == null || parsed !in min..max) {
                        error = "请输入 $min–$max 之间的整数"
                    } else {
                        onConfirm(parsed)
                    }
                },
            ) { Text("确定") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}
