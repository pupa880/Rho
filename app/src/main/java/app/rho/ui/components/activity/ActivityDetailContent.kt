package app.rho.ui.components.activity

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import app.rho.core.model.Attachment
import app.rho.core.model.Modality
import app.rho.core.model.ToolImageRef
import app.rho.ui.components.AttachmentThumbnailImage

@Composable
internal fun ToolMonospaceSection(
    title: String,
    content: String,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.padding(bottom = 12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = title,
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
                    text = content,
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(12.dp),
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ToolImagePreviewSection(
    images: List<ToolImageRef>,
    onImageClick: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val sectionTitle = if (images.size > 1) "读取的图片（${images.size}）" else "读取的图片"
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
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

internal fun formatToolImageMeta(ref: ToolImageRef): String = buildList {
    if (ref.width > 0 && ref.height > 0) add("${ref.width}×${ref.height}")
    if (ref.byteSize > 0) add("${((ref.byteSize + 512) / 1024).coerceAtLeast(1)} KB")
    if (ref.mimeType.isNotBlank()) add(ref.mimeType)
}.joinToString(" · ")

internal fun splitToolOutputChunks(text: String, maxChunkChars: Int = 1600): List<String> {
    if (text.isBlank()) return emptyList()
    if (text.length <= maxChunkChars) return listOf(text)
    val chunks = ArrayList<String>()
    val buf = StringBuilder()
    for (line in text.lineSequence()) {
        if (buf.isNotEmpty() && buf.length + line.length + 1 > maxChunkChars) {
            chunks.add(buf.toString())
            buf.setLength(0)
        }
        if (line.length > maxChunkChars) {
            if (buf.isNotEmpty()) {
                chunks.add(buf.toString())
                buf.setLength(0)
            }
            var start = 0
            while (start < line.length) {
                val end = (start + maxChunkChars).coerceAtMost(line.length)
                chunks.add(line.substring(start, end))
                start = end
            }
        } else {
            if (buf.isNotEmpty()) buf.append('\n')
            buf.append(line)
        }
    }
    if (buf.isNotEmpty()) chunks.add(buf.toString())
    return chunks
}

@Composable
internal fun ToolOutputChunkContent(
    chunk: String,
    isFirst: Boolean,
    isLast: Boolean,
    onOpenUrl: (String) -> Unit,
) {
    val segments = remember(chunk) {
        // Group consecutive non-URL lines into a single Text block while keeping standalone URL lines clickable.
        val out = ArrayList<Pair<Boolean, String>>()
        val plainBuf = StringBuilder()
        fun flushPlain() {
            if (plainBuf.isNotEmpty()) {
                out.add(false to plainBuf.toString())
                plainBuf.setLength(0)
            }
        }
        for (line in chunk.lineSequence()) {
            val trimmed = line.trim()
            val isStandaloneUrl = (trimmed.startsWith("http://", ignoreCase = true) ||
                trimmed.startsWith("https://", ignoreCase = true)) &&
                trimmed.none { it.isWhitespace() }
            if (isStandaloneUrl) {
                flushPlain()
                out.add(true to trimmed)
            } else {
                if (plainBuf.isNotEmpty()) plainBuf.append('\n')
                plainBuf.append(line)
            }
        }
        flushPlain()
        out
    }
    SelectionContainer {
        Column(
            modifier = Modifier.padding(
                start = 12.dp,
                end = 12.dp,
                top = if (isFirst) 12.dp else 2.dp,
                bottom = if (isLast) 12.dp else 2.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            for ((isUrl, content) in segments) {
                if (isUrl) {
                    Text(
                        text = content,
                        style = MaterialTheme.typography.bodySmall.copy(
                            textDecoration = TextDecoration.Underline,
                        ),
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.clickable { onOpenUrl(content) },
                    )
                } else {
                    Text(
                        text = content,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        }
    }
}
