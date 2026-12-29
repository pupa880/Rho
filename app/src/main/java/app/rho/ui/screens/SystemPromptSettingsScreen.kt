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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.rho.core.data.InjectedSystemPromptSection
import app.rho.ui.components.LoadingFeedback
import app.rho.ui.components.SettingsSaveBottomBar
import app.rho.ui.components.UnsavedChangesDialog
import app.rho.ui.components.scrollableForm
import app.rho.ui.motion.RhoExpandChevron
import app.rho.ui.motion.RhoReveal
import app.rho.ui.motion.rememberOverlayTransitionSettled
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SystemPromptSettingsScreen(
    systemPrompt: String,
    injectedSections: List<InjectedSystemPromptSection>?,
    onSave: (String) -> Unit,
    onBack: () -> Unit,
) {
    var draft by remember(systemPrompt) { mutableStateOf(systemPrompt) }
    var expandedIds by remember { mutableStateOf(emptySet<String>()) }
    var showUnsavedDialog by remember { mutableStateOf(false) }
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val transitionSettled = rememberOverlayTransitionSettled()
    val mountHeavyEditor = transitionSettled || systemPrompt.length <= 400
    val isDirty = draft != systemPrompt

    fun requestBack() {
        if (isDirty) showUnsavedDialog = true else onBack()
    }

    BackHandler(enabled = isDirty) {
        showUnsavedDialog = true
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("系统提示词") },
                navigationIcon = {
                    IconButton(onClick = { requestBack() }) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "返回")
                    }
                },
            )
        },
        bottomBar = {
            SettingsSaveBottomBar(
                primaryLabel = "保存设置",
                primaryIcon = Icons.Outlined.Check,
                primaryEnabled = isDirty,
                onPrimaryClick = {
                    onSave(draft)
                    scope.launch { snackbarHostState.showSnackbar("已保存系统提示词") }
                },
                secondaryLabel = "清空",
                secondaryIcon = Icons.Outlined.DeleteOutline,
                secondaryEnabled = draft.isNotEmpty(),
                onSecondaryClick = { draft = "" },
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .scrollableForm(innerPadding)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = "自定义系统提示词",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
            )

            if (mountHeavyEditor) {
                OutlinedTextField(
                    value = draft,
                    onValueChange = { draft = it },
                    placeholder = { Text("例如：回答尽量简洁，先给结论再展开细节。") },
                    supportingText = {
                        val trimmedLen = draft.trim().length
                        Text(
                            if (trimmedLen == 0) "留空则不额外添加自定义内容"
                            else "已输入 $trimmedLen 字符（发送时放在最前面）",
                        )
                    },
                    minLines = 6,
                    maxLines = 14,
                    modifier = Modifier.fillMaxWidth(),
                )
            } else {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 160.dp),
                ) {
                    Box(
                        modifier = Modifier.fillMaxWidth().padding(24.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        LoadingFeedback("正在加载提示词…", immediate = true)
                    }
                }
            }

            Spacer(modifier = Modifier.height(6.dp))

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Lock,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                    tint = MaterialTheme.colorScheme.primary,
                )
                Text(
                    text = "自动追加的系统提示词（只读）",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
            }

            Text(
                text = "以下内容自动注入在你的系统提示词末尾，不可直接修改；其中「Rho 信息注入」默认开启且不可关闭，其余项可通过对应功能开关控制。预览基于全局默认开关，具体会话以该会话工具栏为准。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            if (injectedSections == null) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 20.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    LoadingFeedback("正在生成注入预览…", immediate = true)
                }
            } else {
                injectedSections.forEach { section ->
                    val isExpanded = section.id in expandedIds
                    InjectedPromptSectionCard(
                        section = section,
                        expanded = isExpanded,
                        onToggleExpand = {
                            if (section.content.isNotEmpty()) {
                                expandedIds = if (isExpanded) expandedIds - section.id else expandedIds + section.id
                            }
                        },
                    )
                }
            }

            Spacer(modifier = Modifier.height(16.dp))
        }
    }

    if (showUnsavedDialog) {
        UnsavedChangesDialog(
            message = "离开前是否保存对系统提示词的更改？",
            onSaveAndExit = {
                showUnsavedDialog = false
                onSave(draft)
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
private fun InjectedPromptSectionCard(
    section: InjectedSystemPromptSection,
    expanded: Boolean,
    onToggleExpand: () -> Unit,
) {
    val canExpand = section.content.isNotEmpty()
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(enabled = canExpand, onClick = onToggleExpand)
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = section.title,
                            style = MaterialTheme.typography.titleSmall,
                        )
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = if (section.enabled) {
                                MaterialTheme.colorScheme.primaryContainer
                            } else {
                                MaterialTheme.colorScheme.surfaceContainerHighest
                            },
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                            ) {
                                if (section.locked) {
                                    Icon(
                                        imageVector = Icons.Outlined.Lock,
                                        contentDescription = null,
                                        modifier = Modifier.size(11.dp),
                                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                    )
                                }
                                Text(
                                    text = when {
                                        section.locked -> "始终启用"
                                        section.enabled -> "已启用"
                                        else -> "未启用"
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (section.enabled) {
                                        MaterialTheme.colorScheme.onPrimaryContainer
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                )
                            }
                        }
                    }
                    Text(
                        text = section.sourceHint,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (canExpand) {
                    RhoExpandChevron(
                        expanded = expanded,
                        contentDescription = if (expanded) "收起" else "展开",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            RhoReveal(visible = expanded && canExpand) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHighest,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
                ) {
                    SelectionContainer {
                        Text(
                            text = section.content,
                            style = TextStyle(
                                fontFamily = FontFamily.Monospace,
                                fontSize = 12.sp,
                                lineHeight = 18.sp,
                                letterSpacing = 0.sp,
                            ),
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.padding(10.dp),
                        )
                    }
                }
            }
        }
    }
}
