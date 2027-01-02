package app.rho.ui.components.activity

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.rho.core.model.BuiltInToolId
import app.rho.core.model.ContentBlock
import app.rho.core.model.CoreJson
import app.rho.core.model.ToolCallStatus
import app.rho.core.model.int
import app.rho.core.model.str
import app.rho.ui.components.CopyIconButton
import app.rho.ui.components.CopyIconStyle
import app.rho.ui.components.ImageViewerDialog
import app.rho.ui.components.ImageViewerItem
import app.rho.ui.components.ImageViewerRequest
import app.rho.ui.components.copyPlainText
import app.rho.ui.icons.RhoIcons
import app.rho.ui.theme.RhoIconSize
import app.rho.ui.theme.RhoRadius
import app.rho.ui.theme.RhoThemeTokens

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ThinkingDetailBottomSheet(
    block: ContentBlock.ThinkingBlock,
    onDismiss: () -> Unit,
) {
    val clipboard = LocalClipboard.current
    val statusText = if (block.isStreaming) "思考中" else "已完成"
    val fullText = block.text.trim()

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(
                        imageVector = RhoIcons.Thinking,
                        contentDescription = null,
                        modifier = Modifier.size(RhoIconSize.lg),
                        tint = MaterialTheme.colorScheme.primary,
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "思考过程",
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        LiveDurationText(
                            key = "thinking:${block.id}",
                            reportedDurationMs = block.durationMs,
                            isRunning = block.isStreaming,
                            prefix = "$statusText · ",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                CopyIconButton(
                    onCopy = { clipboard.copyPlainText(fullText) },
                    contentDescription = "复制思考内容",
                    key = block.id,
                    enabled = fullText.isNotEmpty(),
                    style = CopyIconStyle(iconSize = 20.dp, label = "thinking_copy_icon"),
                )
            }

            HorizontalDivider()

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(340.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    SelectionContainer {
                        Text(
                            text = fullText.ifEmpty { "（无思考内容）" },
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.padding(12.dp),
                        )
                    }
                }
            }
            Spacer(modifier = Modifier.height(8.dp))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ProcessNoteDetailBottomSheet(
    text: String,
    onDismiss: () -> Unit,
) {
    val clipboard = LocalClipboard.current
    val fullText = text.trim()

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(
                        imageVector = RhoIcons.Notes,
                        contentDescription = null,
                        modifier = Modifier.size(RhoIconSize.lg),
                        tint = MaterialTheme.colorScheme.primary,
                    )
                    Text(
                        text = "过程说明",
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                CopyIconButton(
                    onCopy = { clipboard.copyPlainText(fullText) },
                    contentDescription = "复制内容",
                    key = fullText,
                    enabled = fullText.isNotEmpty(),
                    style = CopyIconStyle(iconSize = 20.dp, label = "process_note_copy_icon"),
                )
            }

            HorizontalDivider()

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 120.dp, max = 380.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    SelectionContainer {
                        Text(
                            text = fullText.ifEmpty { "（无内容）" },
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.padding(12.dp),
                        )
                    }
                }
            }
            Spacer(modifier = Modifier.height(8.dp))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ToolCallDetailBottomSheet(
    tool: ContentBlock.ToolCallBlock,
    onDismiss: () -> Unit,
) {
    val uriHandler = LocalUriHandler.current
    val clipboard = LocalClipboard.current
    val toolId = BuiltInToolId.fromApiName(tool.name)
    val icon = when (toolId) {
        BuiltInToolId.WORKSPACE -> RhoIcons.Workspace
        BuiltInToolId.WEB_SEARCH -> RhoIcons.Search
        BuiltInToolId.WEB_IMAGE_SEARCH -> RhoIcons.ImageSearch
        BuiltInToolId.WEB_FETCH -> RhoIcons.Web
        BuiltInToolId.CURL -> RhoIcons.Terminal
        BuiltInToolId.READ_IMAGE -> RhoIcons.Image
        BuiltInToolId.RUN_JS -> RhoIcons.Code
        null -> RhoIcons.Tools
    }
    val statusText = when (tool.status) {
        ToolCallStatus.RUNNING -> "执行中"
        ToolCallStatus.DONE -> "已完成"
        ToolCallStatus.ERROR -> "执行失败"
        ToolCallStatus.CANCELLED -> "已停止"
    }
    val parsedArgs = remember(tool.arguments) { CoreJson.parseObjectOrNull(tool.arguments.ifBlank { "{}" }) }
    var viewerRequest by remember { mutableStateOf<ImageViewerRequest?>(null) }
    val jsCode = remember(toolId, parsedArgs) {
        if (toolId == BuiltInToolId.RUN_JS) parsedArgs?.str("code") else null
    }
    val curlCommand = remember(toolId, parsedArgs) {
        if (toolId == BuiltInToolId.CURL) parsedArgs?.str("command") else null
    }
    val jsTimeoutSec = remember(toolId, parsedArgs) {
        if (toolId == BuiltInToolId.RUN_JS) parsedArgs?.int("timeout_seconds") else null
    }
    val prettyArgs = remember(tool.arguments) { formatPrettyJson(tool.arguments) }
    val rawDisplayResult = remember(tool.result) { tool.result?.trim().orEmpty() }
    val rawProtocolOutput = remember(tool.protocolOutput) { tool.protocolOutput?.trim().orEmpty() }
    val hasDistinctFullOutput = remember(rawDisplayResult, rawProtocolOutput) {
        rawProtocolOutput.isNotEmpty() &&
            rawProtocolOutput != rawDisplayResult &&
            (rawProtocolOutput.length > rawDisplayResult.length || rawDisplayResult.endsWith("…"))
    }
    var showFullOutput by remember(tool.id) { mutableStateOf(false) }
    val activeResultText = remember(showFullOutput, hasDistinctFullOutput, rawDisplayResult, rawProtocolOutput) {
        when {
            showFullOutput && rawProtocolOutput.isNotEmpty() -> rawProtocolOutput
            rawDisplayResult.isNotEmpty() -> rawDisplayResult
            else -> rawProtocolOutput
        }
    }
    val resultChunks = remember(activeResultText) { splitToolOutputChunks(activeResultText) }
    val copyOutputText = rawProtocolOutput.ifEmpty { rawDisplayResult }
    val copyPayload = remember(tool.name, tool.arguments, jsCode, curlCommand, copyOutputText) {
        buildString {
            appendLine("工具：${tool.name}")
            if (!jsCode.isNullOrBlank()) {
                appendLine("脚本代码：")
                appendLine(jsCode)
            } else if (!curlCommand.isNullOrBlank()) {
                appendLine("请求命令：")
                appendLine(curlCommand)
            } else if (tool.arguments.isNotBlank()) {
                appendLine("参数：")
                appendLine(prettyArgs)
            }
            if (copyOutputText.isNotBlank()) {
                appendLine("返回结果：")
                append(copyOutputText)
            }
        }.trim()
    }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
                        tint = if (tool.status == ToolCallStatus.ERROR) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.primary
                        },
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = formatToolCompactLabel(tool),
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        LiveDurationText(
                            key = "tool:${tool.id}",
                            reportedDurationMs = tool.durationMs,
                            isRunning = tool.status == ToolCallStatus.RUNNING,
                            prefix = "${tool.name} · $statusText · ",
                            style = MaterialTheme.typography.bodySmall,
                            color = if (tool.status == ToolCallStatus.ERROR) {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        )
                    }
                }
                CopyIconButton(
                    onCopy = { clipboard.copyPlainText(copyPayload) },
                    contentDescription = "复制详情",
                    key = tool.id,
                    style = CopyIconStyle(iconSize = 20.dp, label = "tool_detail_copy_icon"),
                )
            }

            HorizontalDivider()

            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 180.dp, max = 480.dp),
            ) {
                if (tool.images.isNotEmpty()) {
                    item(key = "images") {
                        ToolImagePreviewSection(
                            images = tool.images,
                            modifier = Modifier.padding(bottom = 12.dp),
                            onImageClick = { index ->
                                viewerRequest = ImageViewerRequest(
                                    items = tool.images.map { ref ->
                                        ImageViewerItem(
                                            uri = ref.path,
                                            title = ref.sourceLabel.ifBlank { "图片" },
                                            subtitle = formatToolImageMeta(ref),
                                            originalUrl = if (toolId == BuiltInToolId.READ_IMAGE && tool.images.size == 1) {
                                                parsedArgs?.str("url")
                                            } else {
                                                null
                                            },
                                        )
                                    },
                                    initialIndex = index,
                                )
                            },
                        )
                    }
                }
                if (!jsCode.isNullOrBlank()) {
                    item(key = "js_code") {
                        ToolMonospaceSection(
                            title = if (jsTimeoutSec != null) "脚本代码（超时 ${jsTimeoutSec}s）" else "脚本代码",
                            content = jsCode,
                        )
                    }
                } else if (!curlCommand.isNullOrBlank()) {
                    item(key = "curl_cmd") {
                        ToolMonospaceSection(
                            title = "请求命令",
                            content = curlCommand,
                        )
                    }
                } else if (prettyArgs.isNotBlank()) {
                    item(key = "pretty_args") {
                        ToolMonospaceSection(
                            title = "调用参数",
                            content = prettyArgs,
                        )
                    }
                }

                item(key = "result_header") {
                    Text(
                        text = when {
                            !hasDistinctFullOutput -> "返回结果"
                            showFullOutput -> "返回结果（完整 · ${formatCharCount(rawProtocolOutput.length)}）"
                            else -> "返回结果（已截断 · 共 ${formatCharCount(rawProtocolOutput.length)}）"
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(bottom = 6.dp),
                    )
                }

                if (resultChunks.isEmpty()) {
                    item(key = "result_empty") {
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = if (tool.status == ToolCallStatus.RUNNING) "正在等待返回…" else "（无返回内容）",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(12.dp),
                            )
                        }
                    }
                } else {
                    itemsIndexed(
                        items = resultChunks,
                        key = { idx, _ -> "res_$idx" },
                    ) { idx, chunk ->
                        val isFirst = idx == 0
                        val isLast = idx == resultChunks.lastIndex
                        val shape = RoundedCornerShape(
                            topStart = if (isFirst) 12.dp else 0.dp,
                            topEnd = if (isFirst) 12.dp else 0.dp,
                            bottomStart = if (isLast) 12.dp else 0.dp,
                            bottomEnd = if (isLast) 12.dp else 0.dp,
                        )
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            shape = shape,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            ToolOutputChunkContent(
                                chunk = chunk,
                                isFirst = isFirst,
                                isLast = isLast,
                                onOpenUrl = { url ->
                                    try {
                                        uriHandler.openUri(url)
                                    } catch (_: Throwable) {
                                    }
                                },
                            )
                        }
                    }
                }

                if (hasDistinctFullOutput) {
                    item(key = "result_expand_footer") {
                        Surface(
                            onClick = { showFullOutput = !showFullOutput },
                            shape = RoundedCornerShape(RhoRadius.md),
                            color = RhoThemeTokens.colors.activeControlContainer,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 8.dp),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                            ) {
                                Icon(
                                    imageVector = if (showFullOutput) {
                                        RhoIcons.UnfoldLess
                                    } else {
                                        RhoIcons.UnfoldMore
                                    },
                                    contentDescription = null,
                                    modifier = Modifier.size(RhoIconSize.sm),
                                    tint = RhoThemeTokens.colors.onActiveControlContainer,
                                )
                                Text(
                                    text = if (showFullOutput) {
                                        "收起为摘要"
                                    } else {
                                        "展开全部（${formatCharCount(rawProtocolOutput.length)}）"
                                    },
                                    style = MaterialTheme.typography.labelMedium,
                                    color = RhoThemeTokens.colors.onActiveControlContainer,
                                )
                            }
                        }
                    }
                }
            }
            Spacer(modifier = Modifier.height(8.dp))
        }
    }

    viewerRequest?.let { request ->
        ImageViewerDialog(
            request = request,
            onDismiss = { viewerRequest = null },
        )
    }
}
