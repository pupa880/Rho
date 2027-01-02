package app.rho.ui.screens.agent

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import app.rho.ui.icons.RhoIcons
import app.rho.ui.theme.RhoIconSize
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.rho.core.model.AgentMemoryLimits
import app.rho.core.model.DailyMemoryLogEntry
import app.rho.ui.components.LoadingFeedback
import app.rho.ui.components.scrollableForm
import kotlinx.coroutines.launch

@Immutable
internal data class AgentMemoryUiState(
    val loading: Boolean,
    val userProfile: String,
    val longTermMemory: String,
    val dailyLogs: List<DailyMemoryLogEntry>,
    val isDirty: Boolean,
    val isSaving: Boolean,
    val uncompactedMessageCount: Int,
    val latestContextTokens: Int?,
    val effectiveSuggestTokens: Int,
    val isCompacting: Boolean,
)

@Immutable
internal data class AgentMemoryActions(
    val onUserProfileChange: (String) -> Unit,
    val onLongTermMemoryChange: (String) -> Unit,
    val onSaveMemory: () -> Unit,
    val onResetDraft: () -> Unit,
    val onCompactNow: () -> Unit,
    val onFoldContextOnly: () -> Unit,
    val onReadDailyLog: suspend (String) -> String,
    val onDeleteDailyLog: (String) -> Unit,
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AgentMemoryTab(
    innerBottomPadding: Dp,
    state: AgentMemoryUiState,
    actions: AgentMemoryActions,
) {
    val scope = rememberCoroutineScope()
    var viewingLogTitle by remember { mutableStateOf<String?>(null) }
    var viewingLogContent by remember { mutableStateOf<String?>(null) }
    var deleteConfirmLog by remember { mutableStateOf<DailyMemoryLogEntry?>(null) }

    Crossfade(
        targetState = state.loading,
        animationSpec = tween(durationMillis = 160, easing = FastOutSlowInEasing),
        label = "agent_memory_loading",
    ) { isLoading ->
        if (isLoading) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                LoadingFeedback("正在读取记忆文件…")
            }
            return@Crossfade
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .scrollableForm(PaddingValues(bottom = innerBottomPadding))
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
        // Compaction action card
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            shape = RoundedCornerShape(16.dp),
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
                    Icon(
                        imageVector = RhoIcons.Agent,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(RhoIconSize.lg),
                    )
                    Text("上下文压缩与记忆整理", style = MaterialTheme.typography.titleSmall)
                }
                val tokenHint = state.latestContextTokens?.let { tok ->
                    val tokLabel = if (tok >= 1000) "${tok / 1000}k" else tok.toString()
                    val thresholdLabel = "${state.effectiveSuggestTokens / 1000}k"
                    "当前上下文约 $tokLabel / 建议阈值 $thresholdLabel tokens · "
                }.orEmpty()
                Text(
                    text = if (state.uncompactedMessageCount > 0) {
                        "${tokenHint}共 ${state.uncompactedMessageCount} 条未归档消息。可选择「整理记忆」同步更新下方记忆文件，或「仅折叠上下文」只压缩对话不改长期记忆。"
                    } else {
                        "当前上下文已处于最新状态，暂无待整理的新对话内容。"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FilledTonalButton(
                        onClick = actions.onCompactNow,
                        enabled = state.uncompactedMessageCount > 0 && !state.isCompacting,
                    ) {
                        if (state.isCompacting) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("正在整理…")
                        } else {
                            Text("整理记忆并开启新上下文")
                        }
                    }
                    OutlinedButton(
                        onClick = actions.onFoldContextOnly,
                        enabled = state.uncompactedMessageCount > 0 && !state.isCompacting,
                    ) {
                        Text("仅折叠上下文")
                    }
                }
            }
        }

        // USER.md
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = "用户画像与偏好（USER.md）",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
            )
            OutlinedTextField(
                value = state.userProfile,
                onValueChange = { next ->
                    if (next.length <= AgentMemoryLimits.MAX_USER_PROFILE_CHARS) {
                        actions.onUserProfileChange(next)
                    }
                },
                placeholder = { Text("例如：称呼、职业背景、回答风格偏好、作息习惯等") },
                supportingText = {
                    Text("${state.userProfile.length} / ${AgentMemoryLimits.MAX_USER_PROFILE_CHARS} 字符 · 每次请求自动注入")
                },
                minLines = 4,
                maxLines = 10,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        // MEMORY.md
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = "精选长期记忆（MEMORY.md）",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
            )
            OutlinedTextField(
                value = state.longTermMemory,
                onValueChange = { next ->
                    if (next.length <= AgentMemoryLimits.MAX_LONG_TERM_MEMORY_CHARS) {
                        actions.onLongTermMemoryChange(next)
                    }
                },
                placeholder = { Text("例如：进行中的项目、关注列表、重要决定与待办线索") },
                supportingText = {
                    Text("${state.longTermMemory.length} / ${AgentMemoryLimits.MAX_LONG_TERM_MEMORY_CHARS} 字符 · 每次请求自动注入")
                },
                minLines = 5,
                maxLines = 12,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Button(
                onClick = actions.onSaveMemory,
                enabled = state.isDirty && !state.isSaving,
                modifier = Modifier.weight(1f),
            ) {
                if (state.isSaving) {
                    CircularProgressIndicator(modifier = Modifier.size(RhoIconSize.sm), strokeWidth = 2.dp)
                    Spacer(modifier = Modifier.width(6.dp))
                }
                Text(if (state.isSaving) "保存中…" else "保存记忆")
            }
            OutlinedButton(
                onClick = actions.onResetDraft,
                enabled = state.isDirty && !state.isSaving,
            ) {
                Text("撤销")
            }
        }

        // Daily logs
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = "每日归档日志（memory/daily/）",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
            )
            if (state.dailyLogs.isEmpty()) {
                Text(
                    text = "暂无每日归档日志。整理上下文或由 rho agent 写入后将显示在此处。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                for (entry in state.dailyLogs) {
                    Surface(
                        onClick = {
                            viewingLogTitle = entry.fileName
                            viewingLogContent = null
                            scope.launch {
                                viewingLogContent = actions.onReadDailyLog(entry.fileName)
                            }
                        },
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Icon(
                                imageVector = RhoIcons.FileText,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp),
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(entry.fileName, style = MaterialTheme.typography.bodyMedium)
                                Text(
                                    text = "${(entry.sizeBytes / 1024.0).let { if (it < 1.0) "${entry.sizeBytes} B" else "%.1f KB".format(it) }}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            IconButton(onClick = { deleteConfirmLog = entry }) {
                                Icon(
                                    imageVector = RhoIcons.Delete,
                                    contentDescription = "删除日志",
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(16.dp))
        }
    }

    viewingLogTitle?.let { title ->
        AlertDialog(
            onDismissRequest = { viewingLogTitle = null },
            title = { Text(title) },
            text = {
                val content = viewingLogContent
                if (content == null) {
                    Box(modifier = Modifier.fillMaxWidth().padding(vertical = 16.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp)
                    }
                } else {
                    Text(
                        text = content.ifBlank { "（空文件）" },
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier
                            .heightIn(max = 360.dp)
                            .verticalScroll(rememberScrollState()),
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { viewingLogTitle = null }) { Text("关闭") }
            },
        )
    }

    deleteConfirmLog?.let { entry ->
        AlertDialog(
            onDismissRequest = { deleteConfirmLog = null },
            title = { Text("删除每日日志") },
            text = { Text("确定要删除 ${entry.fileName} 吗？删除后无法恢复。") },
            confirmButton = {
                TextButton(
                    onClick = {
                        deleteConfirmLog = null
                        actions.onDeleteDailyLog(entry.fileName)
                    },
                ) { Text("删除") }
            },
            dismissButton = {
                TextButton(onClick = { deleteConfirmLog = null }) { Text("取消") }
            },
        )
    }
}
