package app.rho.ui.screens.agent

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.rho.core.model.AgentSettings
import app.rho.core.model.ProviderConfig
import app.rho.ui.BrandIcon
import app.rho.ui.components.FormDialog
import app.rho.ui.icons.RhoIcons
import app.rho.ui.theme.RhoIconSize
import app.rho.ui.theme.RhoThemeTokens
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val SETTINGS_TS_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("MM-dd HH:mm")

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
internal fun AgentProactiveCheckInCard(
    cfg: AgentSettings,
    nextCheckInMs: Long?,
    isRunningCheckIn: Boolean,
    onToggleCheckIn: (Boolean) -> Unit,
    onRemoveSlot: (Int) -> Unit,
    onRequestAddSlot: () -> Unit,
    onRunCheckInNow: () -> Unit,
) {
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
                    onCheckedChange = onToggleCheckIn,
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
                                onRemoveSlot(slot)
                            }
                        },
                        label = { Text(AgentSettings.formatMinutesOfDay(slot)) },
                        trailingIcon = if (cfg.checkInTimesMinutes.size > 1) {
                            {
                                Icon(
                                    imageVector = RhoIcons.Close,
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
                    OutlinedButton(onClick = onRequestAddSlot) {
                        Icon(RhoIcons.Add, contentDescription = null, modifier = Modifier.size(RhoIconSize.sm))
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
                enabled = !isRunningCheckIn,
            ) {
                if (isRunningCheckIn) {
                    CircularProgressIndicator(modifier = Modifier.size(15.dp), strokeWidth = 2.dp)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("正在巡检…")
                } else {
                    Icon(RhoIcons.Reminder, contentDescription = null, modifier = Modifier.size(RhoIconSize.sm))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("立即巡检一次")
                }
            }
        }
    }
}

@Composable
internal fun AgentBackgroundPermissionsCard(
    notificationsGranted: Boolean,
    exactAlarmsGranted: Boolean,
    batteryOptimizationIgnored: Boolean,
    onOpenAppPermissionSettings: () -> Unit,
    onOpenExactAlarmSettings: () -> Unit,
    onOpenBatteryOptimizationSettings: () -> Unit,
) {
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
                subtitle = if (notificationsGranted) "已允许发送主动提醒通知" else "未开启，后台触发将无法弹窗提醒",
                granted = notificationsGranted,
                actionLabel = "去开启",
                onAction = onOpenAppPermissionSettings,
            )
            PermissionStatusRow(
                title = "精确闹钟权限",
                subtitle = if (exactAlarmsGranted) "定点定时任务可按时唤醒" else "未授权，定点任务可能被系统延迟合并",
                granted = exactAlarmsGranted,
                actionLabel = "去授权",
                onAction = onOpenExactAlarmSettings,
            )
            PermissionStatusRow(
                title = "忽略电池优化",
                subtitle = if (batteryOptimizationIgnored) "已加入电池白名单，后台巡检更稳定" else "建议设为「无限制」以防国产 ROM 杀后台任务",
                granted = batteryOptimizationIgnored,
                actionLabel = "去设置",
                onAction = onOpenBatteryOptimizationSettings,
            )
        }
    }
}

@Composable
internal fun PermissionStatusRow(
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
            imageVector = if (granted) RhoIcons.Success else RhoIcons.Warning,
            contentDescription = null,
            tint = if (granted) RhoThemeTokens.colors.success else RhoThemeTokens.colors.warning,
            modifier = Modifier.size(RhoIconSize.lg),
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
internal fun TimeInputDialog(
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

@Composable
internal fun SettingsSubSectionHeader(
    title: String,
    actionLabel: String,
    onAction: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        CompactSettingsLinkButton(label = actionLabel, onClick = onAction)
    }
}

@Composable
internal fun CompactSettingsLinkButton(
    label: String,
    onClick: () -> Unit,
) {
    TextButton(
        onClick = onClick,
        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
        modifier = Modifier.heightIn(min = 32.dp),
    ) {
        Text(label, style = MaterialTheme.typography.labelMedium)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AgentModelPickerSheet(
    title: String,
    allowFollowPrimary: Boolean,
    providers: List<ProviderConfig>,
    selectedProviderId: String?,
    selectedModelId: String?,
    onSelect: (providerId: String?, modelId: String?) -> Unit,
    onOpenProviders: () -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                TextButton(onClick = onOpenProviders) { Text("管理提供商") }
            }
            if (allowFollowPrimary) {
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
                            "自动使用主对话专属配置中选中的模型",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            if (providers.isEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        "暂无可用模型，请先添加提供商并勾选模型。",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    FilledTonalButton(onClick = onOpenProviders) {
                        Icon(RhoIcons.Settings, contentDescription = null, modifier = Modifier.size(RhoIconSize.md))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("去配置提供商")
                    }
                }
            } else {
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
            }
            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}

internal data class LimitSpec(
    val title: String,
    val current: Int,
    val min: Int,
    val max: Int,
)

@Composable
internal fun LimitSettingRow(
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
internal fun NumberLimitInputDialog(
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
