package app.rho.ui.screens

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import app.rho.core.protocol.DeviceApprovalScopes
import app.rho.core.protocol.DeviceOsPermission
import app.rho.core.protocol.DevicePendingPrompt
import app.rho.core.protocol.DevicePermissionGrantState
import app.rho.core.protocol.DevicePermissionStatus

internal fun DeviceOsPermission.toAndroidRuntimePermission(): String? = when (this) {
    DeviceOsPermission.NOTIFICATIONS -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        Manifest.permission.POST_NOTIFICATIONS
    } else {
        null
    }
    DeviceOsPermission.EXACT_ALARM -> null
    DeviceOsPermission.CALENDAR_READ -> Manifest.permission.READ_CALENDAR
    DeviceOsPermission.CALENDAR_WRITE -> Manifest.permission.WRITE_CALENDAR
    DeviceOsPermission.LOCATION_COARSE -> Manifest.permission.ACCESS_COARSE_LOCATION
}

/**
 * Immutable bundle passed into `ConnectorDetailScreen` for `ConnectorId.DEVICE`.
 */
data class DeviceOsPermissionsActions(
    val loadStatuses: () -> List<DevicePermissionStatus>,
    val isGranted: (DeviceOsPermission) -> Boolean,
    val openExactAlarmSettings: () -> Unit,
    val openAppPermissionSettings: () -> Unit,
    val openApprovalSettings: (() -> Unit)? = null,
    val openReminders: (() -> Unit)? = null,
)

/**
 * Hosts user confirmation and Android runtime permission dialogs triggered by the `device` connector.
 */
@Composable
fun DevicePendingPromptHost(
    prompt: DevicePendingPrompt?,
    onResolve: (promptId: String, accepted: Boolean, alwaysAllow: Boolean) -> Unit,
    onOpenExactAlarmSettings: () -> Unit,
    onOpenAppSettings: () -> Unit,
) {
    when (prompt) {
        null -> Unit
        is DevicePendingPrompt.ActionApproval -> DeviceActionApprovalDialog(
            prompt = prompt,
            onApprove = { alwaysAllow -> onResolve(prompt.id, true, alwaysAllow) },
            onReject = { onResolve(prompt.id, false, false) },
        )
        is DevicePendingPrompt.PermissionRequest -> DevicePermissionRequestDialog(
            prompt = prompt,
            onResolve = { granted -> onResolve(prompt.id, granted, false) },
            onOpenExactAlarmSettings = onOpenExactAlarmSettings,
            onOpenAppSettings = onOpenAppSettings,
        )
    }
}

@Composable
private fun DeviceActionApprovalDialog(
    prompt: DevicePendingPrompt.ActionApproval,
    onApprove: (alwaysAllow: Boolean) -> Unit,
    onReject: () -> Unit,
) {
    var alwaysAllow by remember(prompt.id) { mutableStateOf(false) }
    val scopeDef = remember(prompt.approvalScope) { DeviceApprovalScopes.find(prompt.approvalScope) }
    val canAlwaysAllow = !prompt.approvalScope.isNullOrBlank()
    val isHighRisk = prompt.isDestructive || scopeDef?.isHighRisk == true
    AlertDialog(
        onDismissRequest = onReject,
        title = { Text(prompt.title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(prompt.summary, style = MaterialTheme.typography.bodyMedium)
                if (prompt.details.isNotEmpty()) {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            prompt.details.forEach { (label, value) ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Text(
                                        text = label,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.width(64.dp),
                                    )
                                    Text(
                                        text = value,
                                        style = MaterialTheme.typography.bodySmall,
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                            }
                        }
                    }
                }
                if (canAlwaysAllow) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(
                            checked = alwaysAllow,
                            onCheckedChange = { alwaysAllow = it },
                        )
                        Text(
                            text = if (isHighRisk) {
                                "以后默认自动执行此类高危操作（请谨慎开启，可在 设置 → 执行确认与弹窗 中撤销）"
                            } else {
                                "以后默认自动执行此类操作（可在 设置 → 执行确认与弹窗 中撤销）"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = if (isHighRisk) {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onApprove(canAlwaysAllow && alwaysAllow) },
                colors = if (prompt.isDestructive) {
                    ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError,
                    )
                } else {
                    ButtonDefaults.buttonColors()
                },
            ) {
                Text(prompt.confirmLabel)
            }
        },
        dismissButton = {
            TextButton(onClick = onReject) {
                Text("拒绝")
            }
        },
    )
}

@Composable
private fun DevicePermissionRequestDialog(
    prompt: DevicePendingPrompt.PermissionRequest,
    onResolve: (Boolean) -> Unit,
    onOpenExactAlarmSettings: () -> Unit,
    onOpenAppSettings: () -> Unit,
) {
    val runtimePerms = remember(prompt.id) {
        prompt.permissions.mapNotNull { it.toAndroidRuntimePermission() }.distinct()
    }
    val hasExactAlarm = remember(prompt.id) {
        DeviceOsPermission.EXACT_ALARM in prompt.permissions
    }
    val launcher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions(),
    ) { results ->
        val allGranted = runtimePerms.all { results[it] == true }
        onResolve(allGranted)
    }

    AlertDialog(
        onDismissRequest = { onResolve(false) },
        icon = { Icon(Icons.Outlined.Security, contentDescription = null) },
        title = { Text("需要本机系统权限") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(prompt.reason, style = MaterialTheme.typography.bodyMedium)
                prompt.permissions.forEach { perm ->
                    Text(
                        text = "• ${perm.displayLabel}：${perm.description}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    when {
                        runtimePerms.isNotEmpty() -> launcher.launch(runtimePerms.toTypedArray())
                        hasExactAlarm -> {
                            onOpenExactAlarmSettings()
                            onResolve(false)
                        }
                        else -> {
                            onOpenAppSettings()
                            onResolve(false)
                        }
                    }
                },
            ) {
                Text(if (runtimePerms.isNotEmpty()) "去授权" else "前往设置")
            }
        },
        dismissButton = {
            TextButton(onClick = { onResolve(false) }) {
                Text("暂不授权")
            }
        },
    )
}

/**
 * Displays live Android OS permission states for `ConnectorId.DEVICE` with one-tap grant/settings buttons.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DevicePermissionsAccessCard(
    actions: DeviceOsPermissionsActions,
) {
    var statuses by remember(actions) { mutableStateOf(actions.loadStatuses()) }
    val refresh = { statuses = actions.loadStatuses() }

    LaunchedEffect(actions) { refresh() }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { refresh() }

    val launcher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        refresh()
    }
    val deniedRuntimePerms = statuses
        .filter { it.state == DevicePermissionGrantState.DENIED }
        .mapNotNull { it.permission.toAndroidRuntimePermission() }
        .distinct()
    val exactAlarmDenied = statuses.any {
        it.permission == DeviceOsPermission.EXACT_ALARM && it.state == DevicePermissionGrantState.DENIED
    }

    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Security,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "系统权限状态",
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = refresh, modifier = Modifier.size(32.dp)) {
                    Icon(
                        imageVector = Icons.Outlined.Refresh,
                        contentDescription = "刷新权限状态",
                        modifier = Modifier.size(18.dp),
                    )
                }
            }

            Text(
                text = "本机能力无需账号登录。所有写入与跨应用动作在执行前都会弹窗确认；定时提醒在部分手机上受后台省电策略影响，建议将 Rho 设为不限制后台。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            if (deniedRuntimePerms.isNotEmpty()) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Button(
                        onClick = { launcher.launch(deniedRuntimePerms.toTypedArray()) },
                    ) {
                        Icon(Icons.Outlined.Security, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("一键授权全部（${deniedRuntimePerms.size}）")
                    }
                    if (exactAlarmDenied) {
                        Text(
                            text = "精确闹钟需单独去设置开启",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

            statuses.forEachIndexed { idx, status ->
                if (idx > 0) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f))
                }
                val granted = status.state != DevicePermissionGrantState.DENIED
                val runtimePerm = status.permission.toAndroidRuntimePermission()
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        imageVector = if (granted) Icons.Outlined.CheckCircle else Icons.Outlined.WarningAmber,
                        contentDescription = null,
                        tint = if (granted) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = status.permission.displayLabel,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                        )
                        Text(
                            text = when (status.state) {
                                DevicePermissionGrantState.GRANTED -> "已授权"
                                DevicePermissionGrantState.NOT_REQUIRED -> "当前系统版本无需单独授权"
                                DevicePermissionGrantState.DENIED -> status.permission.description
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (!granted) {
                        OutlinedButton(
                            onClick = {
                                when {
                                    status.permission == DeviceOsPermission.EXACT_ALARM -> actions.openExactAlarmSettings()
                                    runtimePerm != null -> launcher.launch(arrayOf(runtimePerm))
                                    else -> actions.openAppPermissionSettings()
                                }
                            },
                        ) {
                            Text(if (status.permission.isSpecialAccess) "去设置" else "授权")
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(2.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                TextButton(onClick = actions.openAppPermissionSettings) {
                    Icon(Icons.Outlined.Settings, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("系统应用权限")
                }
                actions.openApprovalSettings?.let { openApproval ->
                    TextButton(onClick = openApproval) {
                        Icon(Icons.Outlined.Security, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("执行确认与弹窗")
                    }
                }
                actions.openReminders?.let { openReminders ->
                    TextButton(onClick = openReminders) {
                        Icon(Icons.Outlined.NotificationsActive, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("定时提醒")
                    }
                }
            }
        }
    }
}
