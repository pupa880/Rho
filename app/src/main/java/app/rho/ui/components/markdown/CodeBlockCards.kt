package app.rho.ui.components.markdown

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.rho.ui.components.copyPlainText
import app.rho.ui.components.extractHtmlTitle
import app.rho.ui.components.isHtmlCodeBlock
import app.rho.ui.components.previewIconFadeThroughTransform
import app.rho.ui.components.previewToolbarActionEnter
import app.rho.ui.components.previewToolbarActionExit
import kotlinx.coroutines.delay

@Composable
internal fun CodeBlockCard(
    language: String,
    code: String,
    isStreaming: Boolean = false,
    headerColor: Color,
    bodyColor: Color,
    onPreviewHtml: ((html: String, title: String) -> Unit)? = null,
    onOpenHtmlCode: ((html: String, title: String) -> Unit)? = null,
    onOpenCodeViewer: ((code: String, language: String) -> Unit)? = null,
) {
    val clipboard = LocalClipboard.current
    var copied by remember { mutableStateOf(false) }
    var isBodyOverflowing by remember { mutableStateOf(false) }
    val isHtml = remember(language, code) { isHtmlCodeBlock(language, code) }
    val lineCount = remember(code) { countCodeLines(code) }
    val showOpenInNew = lineCount > CODE_MAX_VISIBLE_LINES || isBodyOverflowing

    LaunchedEffect(copied) {
        if (copied) {
            delay(1500)
            copied = false
        }
    }

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = CODE_BLOCK_DARK_BG,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 32.dp)
                    .padding(start = 12.dp, end = 4.dp, top = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = language.ifBlank { "code" },
                    style = MaterialTheme.typography.labelSmall,
                    color = CODE_BLOCK_DARK_MUTED,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (isStreaming) {
                    CodeStreamingBadge(lineCount = lineCount, tint = CODE_BLOCK_DARK_MUTED)
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (isHtml && onPreviewHtml != null) {
                            IconButton(
                                onClick = { onPreviewHtml(code, extractHtmlTitle(code)) },
                                modifier = Modifier.size(28.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Visibility,
                                    contentDescription = "预览",
                                    modifier = Modifier.size(15.dp),
                                    tint = CODE_BLOCK_DARK_MUTED,
                                )
                            }
                            if (onOpenHtmlCode != null) {
                                IconButton(
                                    onClick = { onOpenHtmlCode(code, extractHtmlTitle(code)) },
                                    modifier = Modifier.size(28.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.Code,
                                        contentDescription = "全屏查看代码",
                                        modifier = Modifier.size(15.dp),
                                        tint = CODE_BLOCK_DARK_MUTED,
                                    )
                                }
                            }
                        } else {
                            val openViewer = onOpenCodeViewer
                            AnimatedVisibility(
                                visible = openViewer != null && showOpenInNew,
                                enter = previewToolbarActionEnter(),
                                exit = previewToolbarActionExit(),
                            ) {
                                IconButton(
                                    onClick = { openViewer?.invoke(code, language) },
                                    modifier = Modifier.size(28.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Outlined.OpenInNew,
                                        contentDescription = "在新页面打开",
                                        modifier = Modifier.size(15.dp),
                                        tint = CODE_BLOCK_DARK_MUTED,
                                    )
                                }
                            }
                        }
                        IconButton(
                            onClick = {
                                clipboard.copyPlainText(code)
                                copied = true
                            },
                            modifier = Modifier.size(28.dp),
                        ) {
                            AnimatedContent(
                                targetState = copied,
                                transitionSpec = { previewIconFadeThroughTransform() },
                                label = "code_block_copy_icon",
                            ) { isCopied ->
                                Icon(
                                    imageVector = if (isCopied) Icons.Outlined.Check else Icons.Outlined.ContentCopy,
                                    contentDescription = "复制代码",
                                    modifier = Modifier.size(15.dp),
                                    tint = CODE_BLOCK_DARK_MUTED,
                                )
                            }
                        }
                    }
                }
            }
            val handleOverflowChanged = remember { { overflowing: Boolean -> isBodyOverflowing = overflowing } }
            ScrollableCodeBody(
                code = code,
                language = language,
                isDark = true,
                isStreaming = isStreaming,
                fadeColor = CODE_BLOCK_DARK_BG,
                topPadding = CODE_UNIFIED_TOP_PADDING,
                onOverflowChanged = handleOverflowChanged,
            )
        }
    }
}
