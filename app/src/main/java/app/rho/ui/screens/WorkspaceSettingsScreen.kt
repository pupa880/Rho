package app.rho.ui.screens

import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.rho.core.model.WorkspaceConfig
import app.rho.ui.components.UnsavedChangesDialog
import app.rho.ui.components.scrollableForm
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WorkspaceSettingsScreen(
    config: WorkspaceConfig,
    onSave: (WorkspaceConfig) -> Unit,
    onBack: () -> Unit,
) {
    val norm = remember(config) { config.normalized() }
    var maxSingleFileText by remember(norm) { mutableStateOf(norm.maxSingleFileMb.toString()) }
    var maxTotalText by remember(norm) { mutableStateOf(norm.maxTotalMb.toString()) }
    var maxFileCountText by remember(norm) { mutableStateOf(norm.maxFileCount.toString()) }
    var showUnsavedDialog by remember { mutableStateOf(false) }

    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    val singleMb = maxSingleFileText.trim().toIntOrNull()
    val totalMb = maxTotalText.trim().toIntOrNull()
    val fileCount = maxFileCountText.trim().toIntOrNull()

    val singleError = when {
        singleMb == null -> "请输入有效整数"
        singleMb !in WorkspaceConfig.MIN_SINGLE_FILE_MB..WorkspaceConfig.MAX_SINGLE_FILE_MB ->
            "范围 ${WorkspaceConfig.MIN_SINGLE_FILE_MB}–${WorkspaceConfig.MAX_SINGLE_FILE_MB} MB"
        else -> null
    }
    val totalError = when {
        totalMb == null -> "请输入有效整数"
        totalMb !in WorkspaceConfig.MIN_TOTAL_MB..WorkspaceConfig.MAX_TOTAL_MB ->
            "范围 ${WorkspaceConfig.MIN_TOTAL_MB}–${WorkspaceConfig.MAX_TOTAL_MB} MB"
        singleMb != null && totalMb < singleMb ->
            "不能小于单文件上限（$singleMb MB）"
        else -> null
    }
    val countError = when {
        fileCount == null -> "请输入有效整数"
        fileCount !in WorkspaceConfig.MIN_FILE_COUNT..WorkspaceConfig.MAX_FILE_COUNT ->
            "范围 ${WorkspaceConfig.MIN_FILE_COUNT}–${WorkspaceConfig.MAX_FILE_COUNT}"
        else -> null
    }

    val isValid = singleError == null && totalError == null && countError == null
    val parsedConfig = if (isValid) {
        WorkspaceConfig(
            maxSingleFileMb = singleMb!!,
            maxTotalMb = totalMb!!,
            maxFileCount = fileCount!!,
        ).normalized()
    } else {
        null
    }

    val isDirty = parsedConfig != null && parsedConfig != norm
    val hasRawChanges = maxSingleFileText.trim() != norm.maxSingleFileMb.toString() ||
        maxTotalText.trim() != norm.maxTotalMb.toString() ||
        maxFileCountText.trim() != norm.maxFileCount.toString()
    val hasUnsavedChanges = isDirty || (!isValid && hasRawChanges)

    fun requestBack() {
        if (hasUnsavedChanges) showUnsavedDialog = true else onBack()
    }

    BackHandler(enabled = hasUnsavedChanges) {
        showUnsavedDialog = true
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(Icons.Outlined.Folder, contentDescription = null, modifier = Modifier.size(22.dp))
                        Text("会话工作区")
                    }
                },
                navigationIcon = {
                    IconButton(onClick = { requestBack() }) {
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
                .scrollableForm(innerPadding)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = "每会话独立沙箱存储",
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Text(
                        text = "以下配额同时约束上传附件、curl -o 下载、QuickJS 文件写入及工作区命令（cp / tee / unzip / pdf2img），保存后立即生效。流式下载直接落盘，不占用整包内存；请留意设备剩余存储空间。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            Text(
                text = "存储配额",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp),
            )

            WorkspaceLimitField(
                label = "单文件写入上限（MB）",
                value = maxSingleFileText,
                onValueChange = { maxSingleFileText = it.filter(Char::isDigit) },
                supporting = "同时作为 curl -o 的下载大小上限（范围 ${WorkspaceConfig.MIN_SINGLE_FILE_MB}–${WorkspaceConfig.MAX_SINGLE_FILE_MB}，默认 ${WorkspaceConfig.DEFAULT_MAX_SINGLE_FILE_MB}）",
                errorText = singleError,
            )

            WorkspaceLimitField(
                label = "单会话总配额（MB）",
                value = maxTotalText,
                onValueChange = { maxTotalText = it.filter(Char::isDigit) },
                supporting = "单个对话工作区全部文件的体积上限（范围 ${WorkspaceConfig.MIN_TOTAL_MB}–${WorkspaceConfig.MAX_TOTAL_MB}，默认 ${WorkspaceConfig.DEFAULT_MAX_TOTAL_MB}）",
                errorText = totalError,
            )

            WorkspaceLimitField(
                label = "文件数量上限",
                value = maxFileCountText,
                onValueChange = { maxFileCountText = it.filter(Char::isDigit) },
                supporting = "单个对话工作区允许保留的最大文件数（范围 ${WorkspaceConfig.MIN_FILE_COUNT}–${WorkspaceConfig.MAX_FILE_COUNT}，默认 ${WorkspaceConfig.DEFAULT_MAX_FILE_COUNT}）",
                errorText = countError,
            )

            Spacer(modifier = Modifier.height(4.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedButton(
                    onClick = {
                        val def = WorkspaceConfig()
                        maxSingleFileText = def.maxSingleFileMb.toString()
                        maxTotalText = def.maxTotalMb.toString()
                        maxFileCountText = def.maxFileCount.toString()
                        onSave(def)
                        scope.launch { snackbarHostState.showSnackbar("已恢复默认配额") }
                    },
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Outlined.RestartAlt, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("恢复默认")
                }

                Button(
                    onClick = {
                        val cfg = parsedConfig ?: return@Button
                        maxSingleFileText = cfg.maxSingleFileMb.toString()
                        maxTotalText = cfg.maxTotalMb.toString()
                        maxFileCountText = cfg.maxFileCount.toString()
                        onSave(cfg)
                        scope.launch { snackbarHostState.showSnackbar("已保存工作区配额") }
                    },
                    enabled = isValid && isDirty,
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Outlined.Check, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("保存设置")
                }
            }

            Spacer(modifier = Modifier.height(16.dp))
        }
    }

    if (showUnsavedDialog) {
        UnsavedChangesDialog(
            message = "离开前是否保存对会话工作区配额的更改？",
            canSave = isValid,
            saveBlockedHint = "请先修正无效配额数值才能保存",
            onSaveAndExit = {
                val cfg = parsedConfig ?: return@UnsavedChangesDialog
                showUnsavedDialog = false
                onSave(cfg)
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
private fun WorkspaceLimitField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    supporting: String,
    errorText: String?,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        supportingText = {
            Text(errorText ?: supporting)
        },
        isError = errorText != null,
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        modifier = Modifier.fillMaxWidth(),
    )
}
