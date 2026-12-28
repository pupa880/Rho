package app.rho.ui.components.widget

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

private const val MAX_DISPLAYED_HOSTS = 5

@Immutable
data class WebNetworkPermissionPrompt(
    val componentKey: String,
    val componentTitle: String,
    val hosts: List<String>,
)

/**
 * Confirmation dialog shown when a rendered web component (`rho-widget`, HTML preview, SVG)
 * attempts to fetch external HTTP(S) resources under [app.rho.core.model.WebPreviewNetworkPolicy.ASK].
 */
@Composable
fun WebNetworkPermissionDialog(
    prompt: WebNetworkPermissionPrompt,
    onAllow: () -> Unit,
    onDeny: () -> Unit,
) {
    val label = prompt.componentTitle.ifBlank { "交互组件" }
    val visibleHosts = prompt.hosts.take(MAX_DISPLAYED_HOSTS)
    val overflowCount = (prompt.hosts.size - visibleHosts.size).coerceAtLeast(0)

    AlertDialog(
        onDismissRequest = onDeny,
        title = { Text("允许组件访问网络？") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "组件「$label」正在尝试加载外部网络资源：",
                    style = MaterialTheme.typography.bodyMedium,
                )
                if (visibleHosts.isNotEmpty()) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHighest,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            visibleHosts.forEach { host ->
                                Text(
                                    text = host,
                                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (overflowCount > 0) {
                                Text(
                                    text = "以及其他 $overflowCount 个域名",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
                Text(
                    text = "允许后将重新加载该组件。你也可以在「设置 → 组件网络权限」中调整默认策略。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDeny) { Text("拒绝") }
        },
        confirmButton = {
            TextButton(onClick = onAllow) { Text("允许本次") }
        },
    )
}
