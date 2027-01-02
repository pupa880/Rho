package app.rho.ui.screens.agent

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import app.rho.ui.icons.RhoIcons
import app.rho.ui.theme.RhoIconSize
import app.rho.ui.theme.RhoThemeTokens
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.rho.core.model.AgentBackgroundScope
import app.rho.core.model.AgentScheduleCalculator
import app.rho.core.model.AgentTask
import app.rho.core.model.AgentTaskKind
import app.rho.core.model.AgentTaskRunLog
import app.rho.core.model.AgentTaskRunStatus
import app.rho.core.model.AgentTaskSchedule
import app.rho.core.model.CoreJson
import app.rho.ui.components.FormDialog
import app.rho.ui.motion.RhoExpandChevron
import app.rho.ui.motion.RhoReveal
import app.rho.ui.motion.RhoStateContent
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val TASK_TS_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("MM-dd HH:mm")

private fun formatShortTime(epochMs: Long?): String {
    if (epochMs == null) return "-"
    return TASK_TS_FMT.format(Instant.ofEpochMilli(epochMs).atZone(ZoneId.systemDefault()))
}

@Composable
internal fun AgentTasksTab(
    innerBottomPadding: Dp,
    tasks: List<AgentTask>,
    runLogs: List<AgentTaskRunLog>,
    runningTaskIds: Set<String>,
    onSaveTask: (AgentTask) -> Unit,
    onToggleTask: (String, Boolean) -> Unit,
    onDeleteTask: (String) -> Unit,
    onRunTaskNow: (String) -> Unit,
) {
    var editingTask by remember { mutableStateOf<AgentTask?>(null) }
    var showCreateDialog by remember { mutableStateOf(false) }
    var deleteConfirmTask by remember { mutableStateOf<AgentTask?>(null) }
    var showLogs by remember { mutableStateOf(false) }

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
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "你可以直接在 rho agent 对话中用自然语言交代定时/监控需求（如「某 UP 主在 B 站更新了提醒我并总结新视频」），也可以在此手动管理任务。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FilledTonalButton(onClick = { showCreateDialog = true }) {
                    Icon(RhoIcons.Add, contentDescription = null, modifier = Modifier.size(RhoIconSize.sm))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("新建定时任务")
                }
            }
        }

        if (tasks.isEmpty()) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerLowest,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = RhoIcons.Schedule,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(28.dp),
                    )
                    Text("暂无定时或监控任务", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        text = "条件监控任务通过本地脚本零 token 探测，仅检测到更新时才唤醒模型总结。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        } else {
            for (task in tasks) {
                AgentTaskCard(
                    task = task,
                    isRunning = task.id in runningTaskIds,
                    onToggle = { enabled -> onToggleTask(task.id, enabled) },
                    onRunNow = { onRunTaskNow(task.id) },
                    onEdit = { editingTask = task },
                    onDelete = { deleteConfirmTask = task },
                )
            }
        }

        // Recent run logs
        Surface(
            onClick = { showLogs = !showLogs },
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "最近运行记录（${runLogs.size}）",
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.weight(1f),
                )
                RhoExpandChevron(
                    expanded = showLogs,
                    contentDescription = if (showLogs) "收起运行记录" else "展开运行记录",
                )
            }
        }

        RhoReveal(visible = showLogs) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (runLogs.isEmpty()) {
                    Text(
                        text = "暂无运行记录",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 4.dp),
                    )
                } else {
                    for (log in runLogs.take(20)) {
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceContainerLowest,
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text(
                                        text = "${log.taskName} · ${log.status.label}",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = if (log.status == AgentTaskRunStatus.ERROR) {
                                            MaterialTheme.colorScheme.error
                                        } else {
                                            MaterialTheme.colorScheme.onSurface
                                        },
                                    )
                                    Text(
                                        text = "${formatShortTime(log.startedAtMs)} (${log.durationMs}ms)",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                val detail = log.error ?: log.summary
                                if (!detail.isNullOrBlank()) {
                                    Text(
                                        text = detail,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showCreateDialog) {
        AgentTaskEditorDialog(
            initial = null,
            onSave = { task ->
                showCreateDialog = false
                onSaveTask(task)
            },
            onDismiss = { showCreateDialog = false },
        )
    }

    editingTask?.let { target ->
        AgentTaskEditorDialog(
            initial = target,
            onSave = { updated ->
                editingTask = null
                onSaveTask(updated)
            },
            onDismiss = { editingTask = null },
        )
    }

    deleteConfirmTask?.let { target ->
        AlertDialog(
            onDismissRequest = { deleteConfirmTask = null },
            title = { Text("删除任务") },
            text = { Text("确定要删除「${target.name}」吗？") },
            confirmButton = {
                TextButton(
                    onClick = {
                        deleteConfirmTask = null
                        onDeleteTask(target.id)
                    },
                ) { Text("删除") }
            },
            dismissButton = {
                TextButton(onClick = { deleteConfirmTask = null }) { Text("取消") }
            },
        )
    }
}

@Composable
private fun AgentTaskCard(
    task: AgentTask,
    isRunning: Boolean,
    onToggle: (Boolean) -> Unit,
    onRunNow: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = task.name,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "${task.kind.label} · ${AgentScheduleCalculator.formatScheduleLabel(task.schedule)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                Switch(checked = task.enabled, onCheckedChange = onToggle)
            }

            Text(
                text = task.prompt,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )

            val metaLine = buildList {
                if (task.enabled && task.nextRunAtMs != null) {
                    add("下次：${formatShortTime(task.nextRunAtMs)}")
                }
                task.lastStatus?.let { st ->
                    add("上次：${st.label} (${formatShortTime(task.lastCheckedAtMs)})")
                }
                if (task.allowedBackgroundScopes.isNotEmpty()) {
                    add("后台授权：${task.allowedBackgroundScopes.joinToString("、") { it.label }}")
                }
                if (!task.probeScript.isNullOrBlank()) {
                    add("含探测脚本")
                }
                if (!task.stateJson.isNullOrBlank()) {
                    add("状态：${task.stateJson.take(40)}")
                }
            }.joinToString(" · ")
            if (metaLine.isNotEmpty()) {
                Text(
                    text = metaLine,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            val feedbackText = task.lastError ?: task.pausedReason ?: task.lastSummary
            if (!feedbackText.isNullOrBlank()) {
                Text(
                    text = feedbackText,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (task.lastError != null) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                FilledTonalButton(
                    onClick = onRunNow,
                    enabled = !isRunning,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    if (isRunning) {
                        CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 1.8.dp)
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("运行中…")
                    } else {
                        Icon(RhoIcons.Play, contentDescription = null, modifier = Modifier.size(RhoIconSize.sm))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("立即运行")
                    }
                }
                Spacer(modifier = Modifier.weight(1f))
                IconButton(onClick = onEdit, modifier = Modifier.size(36.dp)) {
                    Icon(RhoIcons.Edit, contentDescription = "编辑任务", modifier = Modifier.size(RhoIconSize.md))
                }
                IconButton(onClick = onDelete, modifier = Modifier.size(36.dp)) {
                    Icon(
                        RhoIcons.Delete,
                        contentDescription = "删除任务",
                        tint = RhoThemeTokens.colors.danger,
                        modifier = Modifier.size(RhoIconSize.md),
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AgentTaskEditorDialog(
    initial: AgentTask?,
    onSave: (AgentTask) -> Unit,
    onDismiss: () -> Unit,
) {
    var name by remember { mutableStateOf(initial?.name.orEmpty()) }
    var kind by remember { mutableStateOf(initial?.kind ?: AgentTaskKind.SCHEDULED_PROMPT) }
    var useDaily by remember { mutableStateOf(initial?.schedule is AgentTaskSchedule.Daily) }
    var intervalText by remember {
        mutableStateOf(
            ((initial?.schedule as? AgentTaskSchedule.Interval)?.effectiveMinutes
                ?: AgentTaskSchedule.DEFAULT_INTERVAL_MINUTES).toString()
        )
    }
    var dailyTimeText by remember {
        mutableStateOf(
            (initial?.schedule as? AgentTaskSchedule.Daily)?.let {
                "%02d:%02d".format(it.effectiveHour, it.effectiveMinute)
            } ?: "08:30"
        )
    }
    var prompt by remember { mutableStateOf(initial?.prompt.orEmpty()) }
    var probeScript by remember { mutableStateOf(initial?.probeScript.orEmpty()) }
    var stateJson by remember { mutableStateOf(initial?.stateJson.orEmpty()) }
    var allowedScopes by remember { mutableStateOf(initial?.allowedBackgroundScopes ?: emptySet()) }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    FormDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initial == null) "新建定时任务" else "编辑任务") },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("任务名称") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    FilterChip(
                        selected = kind == AgentTaskKind.SCHEDULED_PROMPT,
                        onClick = { kind = AgentTaskKind.SCHEDULED_PROMPT },
                        label = { Text("定时任务") },
                    )
                    FilterChip(
                        selected = kind == AgentTaskKind.WATCHER,
                        onClick = { kind = AgentTaskKind.WATCHER },
                        label = { Text("条件监控") },
                    )
                }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    FilterChip(
                        selected = !useDaily,
                        onClick = { useDaily = false },
                        label = { Text("按间隔") },
                    )
                    FilterChip(
                        selected = useDaily,
                        onClick = { useDaily = true },
                        label = { Text("每天定点") },
                    )
                }
                RhoStateContent(
                    targetState = useDaily,
                    clip = false,
                    label = "task_schedule_mode",
                ) { daily ->
                    if (daily) {
                        OutlinedTextField(
                            value = dailyTimeText,
                            onValueChange = { dailyTimeText = it },
                            label = { Text("触发时间（HH:MM）") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    } else {
                        OutlinedTextField(
                            value = intervalText,
                            onValueChange = { intervalText = it.filter(Char::isDigit) },
                            label = { Text("检查间隔（分钟，最低 15）") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
                OutlinedTextField(
                    value = prompt,
                    onValueChange = { prompt = it },
                    label = { Text("触发后给 rho agent 的指令") },
                    minLines = 3,
                    maxLines = 6,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = probeScript,
                    onValueChange = { probeScript = it },
                    label = {
                        Text(
                            if (kind == AgentTaskKind.WATCHER) {
                                "QuickJS 探测脚本（必填，零 token）"
                            } else {
                                "QuickJS 探测脚本（可选，触发前零 token 执行）"
                            }
                        )
                    },
                    placeholder = { Text("返回 { triggered: true/false, payload, state }") },
                    minLines = 3,
                    maxLines = 8,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = stateJson,
                    onValueChange = { stateJson = it },
                    label = { Text("持久化状态 STATE（JSON，可选）") },
                    placeholder = { Text("""例如 {"idx": 0}""") },
                    minLines = 1,
                    maxLines = 4,
                    modifier = Modifier.fillMaxWidth(),
                )
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = "后台自动写入预授权（单次上限 5 条，仅限新增）",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        for (scope in AgentBackgroundScope.entries) {
                            val selected = scope in allowedScopes
                            FilterChip(
                                selected = selected,
                                onClick = {
                                    allowedScopes = if (selected) allowedScopes - scope else allowedScopes + scope
                                },
                                label = { Text(scope.label) },
                            )
                        }
                    }
                }
                RhoReveal(
                    value = errorMsg,
                    enterDurationMs = 180,
                    exitDurationMs = 150,
                ) { err ->
                    Text(
                        text = err,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val cleanName = name.trim()
                    val cleanPrompt = prompt.trim()
                    if (cleanName.isEmpty() || cleanPrompt.isEmpty()) {
                        errorMsg = "请填写任务名称与指令"
                        return@Button
                    }
                    if (kind == AgentTaskKind.WATCHER && probeScript.isBlank()) {
                        errorMsg = "条件监控任务需要填写探测脚本"
                        return@Button
                    }
                    val trimmedState = stateJson.trim().takeIf { it.isNotEmpty() }
                    if (trimmedState != null && CoreJson.parseElementOrNull(trimmedState) == null) {
                        errorMsg = "状态 STATE 必须是合法 JSON"
                        return@Button
                    }
                    val schedule: AgentTaskSchedule = if (useDaily) {
                        val parts = dailyTimeText.trim().split(':')
                        val h = parts.getOrNull(0)?.toIntOrNull()
                        val m = parts.getOrNull(1)?.toIntOrNull()
                        if (h == null || m == null || h !in 0..23 || m !in 0..59) {
                            errorMsg = "请输入有效的时间（如 08:30）"
                            return@Button
                        }
                        AgentTaskSchedule.Daily(h, m)
                    } else {
                        val mins = intervalText.toIntOrNull()
                        if (mins == null || mins < AgentTaskSchedule.MIN_INTERVAL_MINUTES) {
                            errorMsg = "间隔不能小于 ${AgentTaskSchedule.MIN_INTERVAL_MINUTES} 分钟"
                            return@Button
                        }
                        AgentTaskSchedule.Interval(mins.coerceAtMost(AgentTaskSchedule.MAX_INTERVAL_MINUTES))
                    }
                    val now = System.currentTimeMillis()
                    val base = initial ?: AgentTask(
                        name = cleanName,
                        kind = kind,
                        schedule = schedule,
                        prompt = cleanPrompt,
                    )
                    val nextRun = if (base.enabled) {
                        AgentScheduleCalculator.computeInitialNextRunMs(schedule, now)
                    } else {
                        null
                    }
                    onSave(
                        base.copy(
                            name = cleanName.take(64),
                            kind = kind,
                            schedule = schedule,
                            prompt = cleanPrompt,
                            probeScript = probeScript.trim().takeIf { it.isNotEmpty() },
                            stateJson = trimmedState,
                            allowedBackgroundScopes = allowedScopes,
                            nextRunAtMs = nextRun,
                            updatedAt = now,
                        )
                    )
                },
            ) { Text("保存") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}
