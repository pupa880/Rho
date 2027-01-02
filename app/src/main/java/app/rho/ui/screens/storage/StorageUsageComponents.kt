package app.rho.ui.screens.storage

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.rho.core.data.ConversationStorageItem
import app.rho.core.data.StorageUsageSnapshot
import app.rho.core.protocol.workspace.WorkspaceFs
import app.rho.ui.icons.RhoIcons
import app.rho.ui.motion.RhoCollapsibleSection
import app.rho.ui.motion.RhoReveal
import app.rho.ui.theme.RhoIconSize
import kotlin.math.roundToInt

@Composable
internal fun StorageOverviewCard(
    snapshot: StorageUsageSnapshot,
    busyCleaning: Boolean,
    onRequestClearCaches: () -> Unit,
    onRequestPruneOrphans: () -> Unit,
) {
    var cacheExpanded by remember { mutableStateOf(false) }

    val filesBytes = snapshot.conversationsWorkspaceBytes + snapshot.conversationsAttachmentsAndImagesBytes
    val messagesBytes = snapshot.conversationsMessagesBytes
    val cacheBytes = snapshot.cacheBytes
    val otherBytes = snapshot.otherDataBytes

    val colorFiles = MaterialTheme.colorScheme.primary
    val colorMessages = MaterialTheme.colorScheme.tertiary
    val colorCache = MaterialTheme.colorScheme.secondary
    val colorOther = MaterialTheme.colorScheme.outlineVariant

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = "应用总占用",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = WorkspaceFs.formatHumanSize(snapshot.totalAppBytes),
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "共 ${snapshot.conversations.size} 个会话 · ${snapshot.conversationsWorkspaceFileCount} 个工作区文件",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            StorageStackedBar(
                segments = listOf(
                    filesBytes to colorFiles,
                    messagesBytes to colorMessages,
                    cacheBytes to colorCache,
                    otherBytes to colorOther,
                ),
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                StorageLegendDot(label = "工作区与附件", color = colorFiles)
                StorageLegendDot(label = "对话记录", color = colorMessages)
                StorageLegendDot(label = "缓存", color = colorCache)
                StorageLegendDot(label = "其他", color = colorOther)
            }

            HorizontalDivider()

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                StorageMetricCell(
                    label = "会话总计",
                    value = WorkspaceFs.formatHumanSize(snapshot.conversationsTotalBytes),
                    sub = "工作区 ${WorkspaceFs.formatHumanSize(snapshot.conversationsWorkspaceBytes)}",
                    modifier = Modifier.weight(1f),
                )
                StorageMetricCell(
                    label = "应用缓存",
                    value = WorkspaceFs.formatHumanSize(cacheBytes),
                    sub = "图片·快照·连接器",
                    modifier = Modifier.weight(1f),
                )
                StorageMetricCell(
                    label = "配置与其他",
                    value = WorkspaceFs.formatHumanSize(otherBytes),
                    sub = if (snapshot.orphanBytes > 0L) {
                        "含残留 ${WorkspaceFs.formatHumanSize(snapshot.orphanBytes)}"
                    } else {
                        "配置与用量等"
                    },
                    modifier = Modifier.weight(1f),
                )
            }

            RhoReveal(
                visible = cacheBytes > 0L || snapshot.orphanBytes > 0L,
                label = "storage_cleanup_actions",
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (cacheBytes > 0L) {
                            OutlinedButton(
                                enabled = !busyCleaning,
                                onClick = onRequestClearCaches,
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            ) {
                                if (busyCleaning) {
                                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                                } else {
                                    Icon(RhoIcons.CleanSweep, contentDescription = null, modifier = Modifier.size(RhoIconSize.sm))
                                }
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("清理缓存")
                            }
                        }
                        if (snapshot.orphanBytes > 0L) {
                            OutlinedButton(
                                enabled = !busyCleaning,
                                onClick = onRequestPruneOrphans,
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            ) {
                                Icon(RhoIcons.CleanSweep, contentDescription = null, modifier = Modifier.size(RhoIconSize.sm))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("清理残留 (${WorkspaceFs.formatHumanSize(snapshot.orphanBytes)})")
                            }
                        }
                    }

                    if (cacheBytes > 0L) {
                        RhoCollapsibleSection(
                            title = "缓存明细",
                            expanded = cacheExpanded,
                            onToggle = { cacheExpanded = !cacheExpanded },
                            titleColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        ) {
                            Column(
                                modifier = Modifier.padding(top = 4.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                CacheDetailLine("图片磁盘缓存", snapshot.imageCacheBytes)
                                CacheDetailLine("交互组件快照缓存", snapshot.widgetSnapshotCacheBytes)
                                CacheDetailLine("连接器命令缓存", snapshot.connectorCacheBytes)
                                if (snapshot.otherCacheBytes > 0L) {
                                    CacheDetailLine("其他临时缓存", snapshot.otherCacheBytes)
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
private fun CacheDetailLine(label: String, bytes: Long) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = WorkspaceFs.formatHumanSize(bytes),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

@Composable
private fun StorageStackedBar(
    segments: List<Pair<Long, Color>>,
    modifier: Modifier = Modifier,
) {
    val total = segments.sumOf { it.first.coerceAtLeast(0L) }
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(8.dp)
            .clip(RoundedCornerShape(999.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHighest),
    ) {
        if (total > 0L) {
            Row(modifier = Modifier.fillMaxSize()) {
                for ((bytes, color) in segments) {
                    if (bytes <= 0L) continue
                    val weight = (bytes.toFloat() / total.toFloat()).coerceAtLeast(0.015f)
                    Box(
                        modifier = Modifier
                            .weight(weight)
                            .fillMaxHeight()
                            .background(color),
                    )
                }
            }
        }
    }
}

@Composable
private fun StorageLegendDot(label: String, color: Color) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(color),
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
        )
    }
}

@Composable
private fun StorageMetricCell(
    label: String,
    value: String,
    sub: String,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
        )
        Text(
            text = sub,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
internal fun ConversationStorageRow(
    item: ConversationStorageItem,
    totalConversationsBytes: Long,
    maxConversationBytes: Long,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shareText = remember(item.totalBytes, totalConversationsBytes) {
        if (totalConversationsBytes <= 0L || item.totalBytes <= 0L) {
            "0%"
        } else {
            val pct = (item.totalBytes.toDouble() / totalConversationsBytes.toDouble()) * 100.0
            if (pct < 1.0) "<1%" else "${pct.roundToInt()}%"
        }
    }
    val relativeFraction = remember(item.totalBytes, maxConversationBytes) {
        if (item.totalBytes <= 0L || maxConversationBytes <= 0L) 0f
        else (item.totalBytes.toFloat() / maxConversationBytes.toFloat()).coerceIn(0.02f, 1f)
    }
    val subtitle = remember(item) {
        buildList {
            if (item.messagesBytes > 0L) {
                add("对话 ${WorkspaceFs.formatHumanSize(item.messagesBytes)}")
            }
            if (item.workspaceFileCount > 0 || item.workspaceBytes > 0L) {
                add("工作区 ${WorkspaceFs.formatHumanSize(item.workspaceBytes)} (${item.workspaceFileCount})")
            } else {
                add("无工作区文件")
            }
            val extraFilesBytes = item.legacyAttachmentsBytes + item.toolImagesBytes
            if (extraFilesBytes > 0L) {
                add("附件/图片 ${WorkspaceFs.formatHumanSize(extraFilesBytes)}")
            }
        }.joinToString(" · ")
    }

    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = item.title,
                            style = MaterialTheme.typography.bodyLarge,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        if (item.isRhoAgent) {
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = MaterialTheme.colorScheme.primaryContainer,
                            ) {
                                Text(
                                    text = "Agent",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
                                )
                            }
                        }
                    }
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                Column(horizontalAlignment = Alignment.End) {
                    Text(
                        text = WorkspaceFs.formatHumanSize(item.totalBytes),
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                    )
                    Text(
                        text = shareText,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                Icon(
                    imageVector = RhoIcons.ChevronRight,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(3.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerHighest),
            ) {
                if (relativeFraction > 0f) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(relativeFraction)
                            .fillMaxHeight()
                            .clip(RoundedCornerShape(999.dp))
                            .background(MaterialTheme.colorScheme.primary),
                    )
                }
            }
        }
    }
}
