package app.rho.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import app.rho.core.protocol.ReminderRepeat
import app.rho.core.protocol.ScheduledReminder
import app.rho.ui.motion.RhoIconCrossfade
import app.rho.ui.motion.RhoStateContent
import app.rho.ui.motion.rhoListItemModifier
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.launch

private val REMINDER_TIME_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")

private enum class RemindersBodyStage {
    LOADING,
    EMPTY,
    LIST,
}

private fun repeatLabel(raw: String): String = when (ReminderRepeat.parse(raw)) {
    ReminderRepeat.DAILY -> "每天"
    ReminderRepeat.WEEKLY -> "每周"
    else -> "单次"
}

private fun formatReminderTime(epochMs: Long): String = runCatching {
    Instant.ofEpochMilli(epochMs).atZone(ZoneId.systemDefault()).format(REMINDER_TIME_FMT)
}.getOrDefault(epochMs.toString())

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RemindersSettingsScreen(
    isDeviceConnectorEnabled: Boolean = true,
    onLoadReminders: suspend () -> List<ScheduledReminder>,
    onCancelReminder: suspend (String) -> Result<Boolean>,
    onOpenDeviceConnector: (() -> Unit)? = null,
    onBack: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    var reminders by remember { mutableStateOf<List<ScheduledReminder>>(emptyList()) }
    var isLoading by remember { mutableStateOf(true) }
    var cancellingId by remember { mutableStateOf<String?>(null) }
    var pendingCancel by remember { mutableStateOf<ScheduledReminder?>(null) }

    fun refresh() {
        scope.launch {
            isLoading = true
            try {
                reminders = onLoadReminders()
            } finally {
                isLoading = false
            }
        }
    }

    LaunchedEffect(Unit) { refresh() }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { refresh() }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("定时提醒") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    IconButton(onClick = { refresh() }, enabled = !isLoading) {
                        Icon(Icons.Outlined.Refresh, contentDescription = "刷新")
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { innerPadding ->
        val bodyStage = when {
            isLoading && reminders.isEmpty() -> RemindersBodyStage.LOADING
            reminders.isEmpty() -> RemindersBodyStage.EMPTY
            else -> RemindersBodyStage.LIST
        }
        RhoStateContent(
            targetState = bodyStage,
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            label = "reminders_body_stage",
        ) { stage ->
            when (stage) {
                RemindersBodyStage.LOADING -> {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(28.dp), strokeWidth = 2.5.dp)
                    }
                }
                RemindersBodyStage.EMPTY -> {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 32.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.NotificationsActive,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(40.dp),
                            )
                            Text(
                                text = "暂无待触发的定时提醒",
                                style = MaterialTheme.typography.titleMedium,
                            )
                            Text(
                                text = if (isDeviceConnectorEnabled) {
                                    "已在对话中启用「本机能力」，直接在聊天中让模型为你创建单次、每天或每周重复的本地通知提醒即可。"
                                } else {
                                    "请先在「本机能力」连接器中启用开关与通知权限，即可在聊天中让模型为你创建单次、每天或每周重复的本地通知提醒。"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                            )
                            if (onOpenDeviceConnector != null) {
                                Spacer(modifier = Modifier.height(4.dp))
                                if (isDeviceConnectorEnabled) {
                                    TextButton(onClick = onOpenDeviceConnector) {
                                        Icon(Icons.Outlined.Settings, contentDescription = null, modifier = Modifier.size(18.dp))
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text("查看本机能力设置")
                                    }
                                } else {
                                    FilledTonalButton(onClick = onOpenDeviceConnector) {
                                        Icon(Icons.Outlined.Settings, contentDescription = null, modifier = Modifier.size(18.dp))
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text("去开启本机能力")
                                    }
                                }
                            }
                        }
                    }
                }
                RemindersBodyStage.LIST -> {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        item(key = "header") {
                            Text(
                                text = "共 ${reminders.size} 条待触发提醒（含单次与重复）。取消重复提醒后将不再触发。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(bottom = 2.dp),
                            )
                        }
                        items(reminders, key = { it.id }) { reminder ->
                            ReminderItemCard(
                                reminder = reminder,
                                isCancelling = cancellingId == reminder.id,
                                onRequestCancel = { pendingCancel = reminder },
                                modifier = rhoListItemModifier(),
                            )
                        }
                    }
                }
            }
        }
    }

    pendingCancel?.let { target ->
        val repeatText = repeatLabel(target.repeat)
        val isRepeating = ReminderRepeat.parse(target.repeat) != ReminderRepeat.NONE
        AlertDialog(
            onDismissRequest = { pendingCancel = null },
            title = { Text("取消定时提醒") },
            text = {
                Text(
                    if (isRepeating) {
                        "确定取消${repeatText}重复提醒「${target.title}」？取消后将不再发送后续通知。"
                    } else {
                        "确定取消提醒「${target.title}」？"
                    },
                    style = MaterialTheme.typography.bodyMedium,
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        pendingCancel = null
                        scope.launch {
                            cancellingId = target.id
                            try {
                                val result = onCancelReminder(target.id)
                                val message = result.fold(
                                    onSuccess = { removed ->
                                        reminders = onLoadReminders()
                                        if (removed) "已取消提醒「${target.title}」" else "提醒已不存在"
                                    },
                                    onFailure = { err ->
                                        "取消失败：${err.message ?: "请重试"}"
                                    },
                                )
                                snackbarHostState.showSnackbar(message)
                            } finally {
                                cancellingId = null
                            }
                        }
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError,
                    ),
                ) {
                    Text("取消提醒")
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingCancel = null }) {
                    Text("保留")
                }
            },
        )
    }
}

@Composable
private fun ReminderItemCard(
    reminder: ScheduledReminder,
    isCancelling: Boolean,
    onRequestCancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val repeatText = repeatLabel(reminder.repeat)
    val isRepeating = ReminderRepeat.parse(reminder.repeat) != ReminderRepeat.NONE
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(16.dp),
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = reminder.title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Medium,
                )
                if (reminder.body.isNotBlank()) {
                    Text(
                        text = reminder.body,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(modifier = Modifier.height(2.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = formatReminderTime(reminder.triggerAtEpochMs),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Surface(
                        color = if (isRepeating) {
                            MaterialTheme.colorScheme.primaryContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerHigh
                        },
                        shape = RoundedCornerShape(6.dp),
                    ) {
                        Text(
                            text = repeatText,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (isRepeating) {
                                MaterialTheme.colorScheme.onPrimaryContainer
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                        )
                    }
                    if (!reminder.exact) {
                        Surface(
                            color = MaterialTheme.colorScheme.tertiaryContainer,
                            shape = RoundedCornerShape(6.dp),
                        ) {
                            Text(
                                text = "非精确",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onTertiaryContainer,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            )
                        }
                    }
                }
            }
            RhoIconCrossfade(
                targetState = isCancelling,
                label = "reminder_cancel_icon",
            ) { cancelling ->
                if (cancelling) {
                    Box(
                        modifier = Modifier.size(48.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                    }
                } else {
                    IconButton(onClick = onRequestCancel) {
                        Icon(
                            imageVector = Icons.Outlined.DeleteOutline,
                            contentDescription = "取消提醒",
                            tint = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }
        }
    }
}
