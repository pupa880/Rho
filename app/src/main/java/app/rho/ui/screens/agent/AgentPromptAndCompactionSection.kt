package app.rho.ui.screens.agent

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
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
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.rho.core.data.InjectedSystemPromptSection
import app.rho.core.model.AgentSettings
import app.rho.core.model.Conversation
import app.rho.core.protocol.agent.RhoAgentPrompt
import app.rho.ui.components.FormDialog
import app.rho.ui.components.LoadingFeedback
import app.rho.ui.icons.RhoIcons
import app.rho.ui.motion.RhoExpandChevron
import app.rho.ui.motion.RhoReveal
import app.rho.ui.theme.RhoIconSize

@Composable
internal fun AgentSystemPromptCard(
    agentConv: Conversation,
    cfg: AgentSettings,
    onEditPrompts: () -> Unit,
    onLoadPromptPreview: suspend () -> List<InjectedSystemPromptSection>,
) {
    var showPreview by remember { mutableStateOf(false) }
    var previewSections by remember { mutableStateOf<List<InjectedSystemPromptSection>?>(null) }
    var expandedSectionIds by remember { mutableStateOf(emptySet<String>()) }

    LaunchedEffect(
        showPreview,
        agentConv.systemPrompt,
        agentConv.enabledTools,
        agentConv.enabledConnectors,
        cfg.customBasePrompt,
        cfg.secrets,
    ) {
        if (showPreview) {
            previewSections = onLoadPromptPreview()
        }
    }

    val customPromptSummary = agentConv.systemPrompt.trim().let { text ->
        if (text.isEmpty()) "未单独设置（继承全局系统提示词）" else "已自定义（${text.length} 字符）"
    }
    val baseTemplateSummary = if (cfg.customBasePrompt.isNullOrBlank()) {
        "使用内置默认模板"
    } else {
        "已自定义（${cfg.customBasePrompt.length} 字符）"
    }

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
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = RhoIcons.SystemPrompt,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(RhoIconSize.md),
                )
                Text("系统提示词与注入预览", style = MaterialTheme.typography.titleSmall)
            }
            Text(
                text = "查看并编辑 rho agent 专属提示词与内置基础模板，或展开查看每次请求实际注入的完整提示词片段。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = "专属提示词：$customPromptSummary",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "基础模板：$baseTemplateSummary",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                FilledTonalButton(onClick = onEditPrompts) {
                    Text("编辑提示词")
                }
                OutlinedButton(onClick = { showPreview = !showPreview }) {
                    Text(if (showPreview) "收起注入预览" else "查看注入预览")
                }
            }

            RhoReveal(visible = showPreview) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    val sections = previewSections
                    if (sections == null) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 12.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            LoadingFeedback("正在生成注入预览…", immediate = true)
                        }
                    } else {
                        for (section in sections) {
                            val expanded = section.id in expandedSectionIds
                            val canExpand = section.content.isNotEmpty()
                            Surface(
                                color = MaterialTheme.colorScheme.surfaceContainer,
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Column(modifier = Modifier.fillMaxWidth()) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable(enabled = canExpand) {
                                                expandedSectionIds = if (expanded) {
                                                    expandedSectionIds - section.id
                                                } else {
                                                    expandedSectionIds + section.id
                                                }
                                            }
                                            .padding(horizontal = 12.dp, vertical = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = section.title,
                                                style = MaterialTheme.typography.labelLarge,
                                            )
                                            Text(
                                                text = if (section.enabled) "已注入 · ${section.content.length} 字符" else "未启用",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                        if (canExpand) {
                                            RhoExpandChevron(
                                                expanded = expanded,
                                                contentDescription = if (expanded) "收起" else "展开",
                                            )
                                        }
                                    }
                                    RhoReveal(visible = expanded && canExpand) {
                                        Surface(
                                            color = MaterialTheme.colorScheme.surfaceContainerHighest,
                                            shape = RoundedCornerShape(8.dp),
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(start = 10.dp, end = 10.dp, bottom = 10.dp),
                                        ) {
                                            SelectionContainer {
                                                Text(
                                                    text = section.content,
                                                    style = TextStyle(
                                                        fontFamily = FontFamily.Monospace,
                                                        fontSize = 11.5.sp,
                                                        lineHeight = 17.sp,
                                                    ),
                                                    modifier = Modifier.padding(10.dp),
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun AgentPromptEditorDialog(
    initialConversationPrompt: String,
    initialCustomBasePrompt: String?,
    onSave: (conversationPrompt: String, customBasePrompt: String?) -> Unit,
    onDismiss: () -> Unit,
) {
    var convPromptDraft by remember(initialConversationPrompt) { mutableStateOf(initialConversationPrompt) }
    var basePromptDraft by remember(initialCustomBasePrompt) {
        mutableStateOf(initialCustomBasePrompt?.takeIf { it.isNotBlank() } ?: RhoAgentPrompt.DEFAULT_BASE_INSTRUCTIONS)
    }
    val isUsingDefaultBase = basePromptDraft.trim() == RhoAgentPrompt.DEFAULT_BASE_INSTRUCTIONS.trim()

    FormDialog(
        onDismissRequest = onDismiss,
        title = { Text("rho agent 系统提示词") },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = "专属系统提示词（放在请求最前面；留空则沿用全局系统提示词）",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
                OutlinedTextField(
                    value = convPromptDraft,
                    onValueChange = { convPromptDraft = it },
                    placeholder = { Text("例如：回答偏向结论先行，或为 rho agent 设定专属角色与偏好") },
                    minLines = 3,
                    maxLines = 8,
                    modifier = Modifier.fillMaxWidth(),
                )
                HorizontalDivider()
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "内置基础模板（对话风格与记忆规则）",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.weight(1f),
                    )
                    if (!isUsingDefaultBase) {
                        TextButton(
                            onClick = { basePromptDraft = RhoAgentPrompt.DEFAULT_BASE_INSTRUCTIONS },
                        ) {
                            Text("恢复默认")
                        }
                    }
                }
                OutlinedTextField(
                    value = basePromptDraft,
                    onValueChange = { basePromptDraft = it },
                    minLines = 5,
                    maxLines = 12,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    text = "说明：当前时间、活跃任务列表、USER.md 与 MEMORY.md 会在基础模板之后自动追加。",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val trimmedBase = basePromptDraft.trim()
                    val persistedBase = if (trimmedBase.isEmpty() || trimmedBase == RhoAgentPrompt.DEFAULT_BASE_INSTRUCTIONS.trim()) {
                        null
                    } else {
                        trimmedBase
                    }
                    onSave(convPromptDraft, persistedBase)
                },
            ) { Text("保存") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}

@Composable
internal fun AgentCompactionSettingsCard(
    cfg: AgentSettings,
    onToggleIdleFold: (Boolean) -> Unit,
    onEditCompactionLimit: (String) -> Unit,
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
            Text("上下文折叠与记忆整理触发", style = MaterialTheme.typography.titleSmall)
            Text(
                text = "结合模型窗口比例与绝对阈值触发，避免大窗口模型长期积压上下文；自动触发仅折叠上下文（不改写 USER.md / MEMORY.md）。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            CompactionLimitRow(
                title = "提示整理上下文上限",
                valueText = "${cfg.compactionSuggestTokens / 1000}k tokens",
                onEdit = { onEditCompactionLimit("suggestTokens") },
            )
            CompactionLimitRow(
                title = "提示整理对话轮数",
                valueText = "${cfg.compactionSuggestTurns} 轮",
                onEdit = { onEditCompactionLimit("suggestTurns") },
            )
            CompactionLimitRow(
                title = "发送前自动折叠上限",
                valueText = "${cfg.compactionAutoTokens / 1000}k tokens",
                onEdit = { onEditCompactionLimit("autoTokens") },
            )
            HorizontalDivider(modifier = Modifier.padding(vertical = 2.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("闲置后自动折叠上下文", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        text = "超过设定闲置时长且累积一定轮数后，下次发消息前自动生成交接摘要，不写入长期记忆。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                Switch(
                    checked = cfg.idleFoldEnabled,
                    onCheckedChange = onToggleIdleFold,
                )
            }
            RhoReveal(visible = cfg.idleFoldEnabled) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    CompactionLimitRow(
                        title = "闲置触发时长",
                        valueText = "${cfg.idleFoldHours} 小时",
                        onEdit = { onEditCompactionLimit("idleHours") },
                    )
                    CompactionLimitRow(
                        title = "闲置触发最少轮数",
                        valueText = "${cfg.idleFoldMinTurns} 轮",
                        onEdit = { onEditCompactionLimit("idleMinTurns") },
                    )
                }
            }
        }
    }
}

@Composable
private fun CompactionLimitRow(
    title: String,
    valueText: String,
    onEdit: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(title, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        TextButton(onClick = onEdit) {
            Text(valueText)
        }
    }
}
