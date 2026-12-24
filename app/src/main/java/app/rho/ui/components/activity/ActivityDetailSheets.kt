package app.rho.ui.components.activity

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboard
import app.rho.ui.components.AttachmentThumbnailImage
import app.rho.ui.components.ImageViewerDialog
import app.rho.ui.components.ImageViewerItem
import app.rho.ui.components.ImageViewerRequest
import app.rho.ui.components.copyPlainText
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.rho.core.model.Attachment
import app.rho.core.model.BuiltInToolId
import app.rho.core.model.ContentBlock
import app.rho.core.model.CoreJson
import app.rho.core.model.Modality
import app.rho.core.model.ToolCallStatus
import app.rho.core.model.ToolImageRef
import app.rho.core.model.int
import app.rho.core.model.str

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
                        imageVector = Icons.Outlined.Psychology,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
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
                IconButton(
                    onClick = { clipboard.copyPlainText(fullText) },
                    enabled = fullText.isNotEmpty(),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.ContentCopy,
                        contentDescription = "复制思考内容",
                        modifier = Modifier.size(20.dp),
                    )
                }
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
internal fun ToolCallDetailBottomSheet(
    tool: ContentBlock.ToolCallBlock,
    onDismiss: () -> Unit,
) {
    val uriHandler = LocalUriHandler.current
    val clipboard = LocalClipboard.current
    val toolId = BuiltInToolId.fromApiName(tool.name)
    val icon = when (toolId) {
        BuiltInToolId.WEB_SEARCH -> Icons.Outlined.Search
        BuiltInToolId.WEB_FETCH -> Icons.Outlined.Language
        BuiltInToolId.CURL -> Icons.Outlined.Terminal
        BuiltInToolId.READ_IMAGE -> Icons.Outlined.Image
        BuiltInToolId.RUN_JS -> Icons.Outlined.Code
        null -> Icons.Outlined.Build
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
    val copyPayload = remember(tool.name, tool.arguments, jsCode, curlCommand, tool.result) {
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
            if (!tool.result.isNullOrBlank()) {
                appendLine("返回结果：")
                append(tool.result)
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
                IconButton(
                    onClick = { clipboard.copyPlainText(copyPayload) },
                ) {
                    Icon(
                        imageVector = Icons.Outlined.ContentCopy,
                        contentDescription = "复制详情",
                        modifier = Modifier.size(20.dp),
                    )
                }
            }

            HorizontalDivider()

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 180.dp, max = 460.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (tool.images.isNotEmpty()) {
                    ToolImagePreviewSection(
                        images = tool.images,
                        onImageClick = { index ->
                            viewerRequest = ImageViewerRequest(
                                items = tool.images.map { ref ->
                                    ImageViewerItem(
                                        uri = ref.path,
                                        title = ref.sourceLabel.ifBlank { "图片" },
                                        subtitle = formatToolImageMeta(ref),
                                        originalUrl = if (toolId == BuiltInToolId.READ_IMAGE && tool.images.size == 1) {
                                            parsedArgs?.str("url")
                                        } else null,
                                    )
                                },
                                initialIndex = index,
                            )
                        },
                    )
                }
                if (!jsCode.isNullOrBlank()) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = if (jsTimeoutSec != null) "脚本代码（超时 ${jsTimeoutSec}s）" else "脚本代码",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            SelectionContainer {
                                Text(
                                    text = jsCode,
                                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                    color = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.padding(12.dp),
                                )
                            }
                        }
                    }
                } else if (!curlCommand.isNullOrBlank()) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = "请求命令",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            SelectionContainer {
                                Text(
                                    text = curlCommand,
                                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                    color = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.padding(12.dp),
                                )
                            }
                        }
                    }
                } else if (prettyArgs.isNotBlank()) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = "调用参数",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            SelectionContainer {
                                Text(
                                    text = prettyArgs,
                                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                    color = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.padding(12.dp),
                                )
                            }
                        }
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "返回结果",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        val resultText = tool.result
                        if (resultText.isNullOrBlank()) {
                            Text(
                                text = if (tool.status == ToolCallStatus.RUNNING) "正在等待返回…" else "（无返回内容）",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(12.dp),
                            )
                        } else {
                            val lines = remember(resultText) { resultText.lines() }
                            SelectionContainer {
                                Column(
                                    modifier = Modifier.padding(12.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    for (line in lines) {
                                        val trimmed = line.trim()
                                        val isUrl = trimmed.startsWith("http://", ignoreCase = true) ||
                                            trimmed.startsWith("https://", ignoreCase = true)
                                        if (isUrl) {
                                            Text(
                                                text = trimmed,
                                                style = MaterialTheme.typography.bodySmall.copy(
                                                    textDecoration = TextDecoration.Underline,
                                                ),
                                                color = MaterialTheme.colorScheme.primary,
                                                modifier = Modifier.clickable {
                                                    try {
                                                        uriHandler.openUri(trimmed)
                                                    } catch (_: Throwable) {
                                                    }
                                                },
                                            )
                                        } else if (trimmed.isNotEmpty()) {
                                            Text(
                                                text = trimmed,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurface,
                                            )
                                        }
                                    }
                                }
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ToolImagePreviewSection(
    images: List<ToolImageRef>,
    onImageClick: (Int) -> Unit,
) {
    val sectionTitle = if (images.size > 1) "读取的图片（${images.size}）" else "读取的图片"
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = sectionTitle,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (images.size == 1) {
            val ref = images.first()
            val attachment = remember(ref.path, ref.mimeType, ref.sourceLabel) {
                ref.toPreviewAttachment()
            }
            val meta = remember(ref) { formatToolImageMeta(ref) }
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
                    modifier = Modifier
                        .widthIn(min = 100.dp, max = 280.dp)
                        .heightIn(min = 80.dp, max = 240.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .clickable { onImageClick(0) },
                ) {
                    AttachmentThumbnailImage(
                        attachment = attachment,
                        maxSizePx = 960,
                        preserveAspectRatio = true,
                        contentScale = ContentScale.Crop,
                    )
                }
                if (meta.isNotBlank()) {
                    Text(
                        text = meta,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        } else {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                images.forEachIndexed { idx, ref ->
                    val attachment = remember(ref.path, ref.mimeType, ref.sourceLabel) {
                        ref.toPreviewAttachment()
                    }
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
                        modifier = Modifier
                            .size(96.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .clickable { onImageClick(idx) },
                    ) {
                        AttachmentThumbnailImage(
                            attachment = attachment,
                            maxSizePx = 420,
                            contentScale = ContentScale.Crop,
                        )
                    }
                }
            }
        }
    }
}

private fun ToolImageRef.toPreviewAttachment(): Attachment = Attachment(
    id = path,
    modality = Modality.IMAGE,
    displayName = sourceLabel.ifBlank { "图片" },
    mimeType = mimeType.ifBlank { "image/jpeg" },
    uri = path,
    sizeBytes = byteSize.takeIf { it > 0 }?.toLong(),
)

private fun formatToolImageMeta(ref: ToolImageRef): String = buildList {
    if (ref.width > 0 && ref.height > 0) add("${ref.width}×${ref.height}")
    if (ref.byteSize > 0) add("${((ref.byteSize + 512) / 1024).coerceAtLeast(1)} KB")
    if (ref.mimeType.isNotBlank()) add(ref.mimeType)
}.joinToString(" · ")
