package app.rho.ui.screens

import android.content.Context
import android.content.Intent
import android.net.Uri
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.NewReleases
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.SystemUpdate
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.rho.BuildConfig
import app.rho.core.model.AppReleaseInfo
import app.rho.core.protocol.GitHubReleaseClient
import app.rho.ui.RhoMark
import app.rho.ui.components.MarkdownText
import app.rho.ui.motion.RhoCollapsibleSection
import app.rho.ui.motion.RhoHorizontalBadgeReveal
import app.rho.ui.motion.RhoReveal
import java.text.SimpleDateFormat
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.launch

@Immutable
data class AboutUiState(
    val currentVersion: String = BuildConfig.VERSION_NAME,
    val autoCheckUpdatesEnabled: Boolean = true,
    val lastUpdateCheckAt: Long = 0L,
    val cachedLatestRelease: AppReleaseInfo? = null,
    val updateChecking: Boolean = false,
    val updateCheckError: String? = null,
    val registryUpdatedAt: Long = 0L,
    val registryRefreshing: Boolean = false,
    val statusBanner: String? = null,
)

@Immutable
data class AboutActions(
    val onCheckUpdate: () -> Unit,
    val onToggleAutoCheckUpdates: (Boolean) -> Unit,
    val onDismissUpdateError: () -> Unit = {},
    val onDismissBanner: () -> Unit,
    val onRefreshRegistry: () -> Unit,
    val onBack: () -> Unit,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AboutScreen(
    state: AboutUiState,
    actions: AboutActions,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(state.statusBanner) {
        if (!state.statusBanner.isNullOrBlank()) {
            snackbarHostState.showSnackbar(state.statusBanner)
            actions.onDismissBanner()
        }
    }

    val availableUpdate = remember(state.cachedLatestRelease, state.currentVersion) {
        state.cachedLatestRelease?.takeIf { it.isNewerThan(state.currentVersion) }
    }

    val openUrl: (String) -> Unit = remember(context, scope, snackbarHostState) {
        { url ->
            openExternalUrl(context, url) { errMsg ->
                scope.launch { snackbarHostState.showSnackbar(errMsg) }
            }
        }
    }

    val registryUpdatedLabel = remember(state.registryUpdatedAt) {
        if (state.registryUpdatedAt <= 0L) {
            "当前使用内置默认快照（尚未在线更新）"
        } else {
            val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())
            "上次更新：${fmt.format(Date(state.registryUpdatedAt))}"
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = { Text("关于") },
                navigationIcon = {
                    IconButton(onClick = actions.onBack) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "返回")
                    }
                },
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp, bottom = 4.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                RhoMark(size = 64.dp)
                Text("Rho", style = MaterialTheme.typography.headlineMedium)
                Text(
                    "版本 ${state.currentVersion}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    "轻量级多提供商 LLM 对话聚合客户端\n支持 OpenAI Chat 与 Responses（有状态 + 无状态回退）\n模型能力参考 models.dev · 品牌图标来自 LobeHub Icons（编译期内置）",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }

            AppUpdateCard(
                state = state,
                availableUpdate = availableUpdate,
                onCheckUpdate = actions.onCheckUpdate,
                onToggleAutoCheckUpdates = actions.onToggleAutoCheckUpdates,
                onDismissUpdateError = actions.onDismissUpdateError,
                onOpenUrl = openUrl,
            )

            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text("模型能力库", style = MaterialTheme.typography.titleSmall)
                    Text(
                        text = registryUpdatedLabel,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedButton(
                        onClick = actions.onRefreshRegistry,
                        enabled = !state.registryRefreshing,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        if (state.registryRefreshing) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                            )
                        } else {
                            Icon(Icons.Outlined.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                        }
                        Spacer(modifier = Modifier.size(8.dp))
                        Text(if (state.registryRefreshing) "正在更新…" else "更新 models.dev 能力库缓存")
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))
        }
    }
}

@Composable
private fun AppUpdateCard(
    state: AboutUiState,
    availableUpdate: AppReleaseInfo?,
    onCheckUpdate: () -> Unit,
    onToggleAutoCheckUpdates: (Boolean) -> Unit,
    onDismissUpdateError: () -> Unit,
    onOpenUrl: (String) -> Unit,
) {
    val lastCheckedLabel = remember(state.lastUpdateCheckAt, availableUpdate, state.currentVersion) {
        if (state.lastUpdateCheckAt <= 0L) {
            "尚未检查更新"
        } else {
            val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())
            val timeStr = fmt.format(Date(state.lastUpdateCheckAt))
            if (availableUpdate != null) {
                "发现新版本 v${availableUpdate.versionName}\n上次检查：$timeStr"
            } else {
                "当前已是最新版本（v${state.currentVersion}）\n上次检查：$timeStr"
            }
        }
    }

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("应用更新", style = MaterialTheme.typography.titleSmall)
                RhoHorizontalBadgeReveal(
                    value = availableUpdate,
                    label = "about_update_badge",
                ) { release ->
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = MaterialTheme.colorScheme.primaryContainer,
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.NewReleases,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.size(14.dp),
                            )
                            Text(
                                text = "v${release.versionName}",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Medium,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                            )
                        }
                    }
                }
            }

            Text(
                text = lastCheckedLabel,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            RhoReveal(
                value = state.updateCheckError,
                label = "about_update_error",
            ) { errorMsg ->
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.errorContainer,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(start = 12.dp, top = 8.dp, bottom = 8.dp, end = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.ErrorOutline,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = errorMsg,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.weight(1f),
                        )
                        IconButton(
                            onClick = onDismissUpdateError,
                            modifier = Modifier.size(32.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Close,
                                contentDescription = "关闭提示",
                                tint = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                }
            }

            RhoReveal(
                value = availableUpdate,
                label = "about_update_details",
            ) { release ->
                ReleaseUpdateDetailPanel(
                    release = release,
                    onOpenUrl = onOpenUrl,
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (availableUpdate == null) {
                    Button(
                        onClick = onCheckUpdate,
                        enabled = !state.updateChecking,
                        modifier = Modifier.weight(1f),
                    ) {
                        CheckUpdateButtonContent(checking = state.updateChecking)
                    }
                } else {
                    OutlinedButton(
                        onClick = onCheckUpdate,
                        enabled = !state.updateChecking,
                        modifier = Modifier.weight(1f),
                    ) {
                        CheckUpdateButtonContent(checking = state.updateChecking)
                    }
                }
                TextButton(
                    onClick = { onOpenUrl(GitHubReleaseClient.RELEASES_PAGE_URL) },
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Outlined.OpenInNew,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.size(4.dp))
                    Text("历史版本")
                }
            }

            HorizontalDivider()

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onToggleAutoCheckUpdates(!state.autoCheckUpdatesEnabled) }
                    .padding(vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "启动时自动检查更新",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(
                        text = "每 24 小时最多静默检查一次正式版",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = state.autoCheckUpdatesEnabled,
                    onCheckedChange = onToggleAutoCheckUpdates,
                )
            }
        }
    }
}

@Composable
private fun CheckUpdateButtonContent(checking: Boolean) {
    if (checking) {
        CircularProgressIndicator(
            modifier = Modifier.size(16.dp),
            strokeWidth = 2.dp,
        )
    } else {
        Icon(
            imageVector = Icons.Outlined.SystemUpdate,
            contentDescription = null,
            modifier = Modifier.size(18.dp),
        )
    }
    Spacer(modifier = Modifier.size(8.dp))
    Text(if (checking) "正在检查…" else "检查更新")
}

@Composable
private fun ReleaseUpdateDetailPanel(
    release: AppReleaseInfo,
    onOpenUrl: (String) -> Unit,
) {
    var notesExpanded by remember(release.tagName) { mutableStateOf(true) }
    val metaLine = remember(release.publishedAt, release.apkSizeBytes) {
        buildList {
            formatPublishedDate(release.publishedAt)?.let { add("发布于 $it") }
            release.apkSizeBytes?.let { add("APK ${formatByteSize(it)}") }
        }.joinToString(" · ")
    }

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = release.title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                if (metaLine.isNotEmpty()) {
                    Text(
                        text = metaLine,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            if (release.body.isNotBlank()) {
                RhoCollapsibleSection(
                    title = "更新说明",
                    expanded = notesExpanded,
                    onToggle = { notesExpanded = !notesExpanded },
                ) {
                    MarkdownText(
                        markdown = release.body,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 4.dp),
                    )
                }
            }

            val apkUrl = release.apkDownloadUrl
            if (apkUrl != null) {
                Button(
                    onClick = { onOpenUrl(apkUrl) },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Outlined.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.size(8.dp))
                    Text("浏览器下载 APK")
                }
                OutlinedButton(
                    onClick = { onOpenUrl(release.htmlUrl) },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.AutoMirrored.Outlined.OpenInNew, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.size(8.dp))
                    Text("前往 GitHub Release 页面")
                }
            } else {
                Button(
                    onClick = { onOpenUrl(release.htmlUrl) },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.AutoMirrored.Outlined.OpenInNew, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.size(8.dp))
                    Text("前往 GitHub 下载更新")
                }
            }
        }
    }
}

internal fun formatPublishedDate(isoString: String?): String? {
    val raw = isoString?.trim().orEmpty()
    if (raw.isEmpty()) return null
    return runCatching {
        Instant.parse(raw)
            .atZone(ZoneId.systemDefault())
            .format(DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.US))
    }.getOrNull() ?: raw.take(10).takeIf { it.length == 10 && it[4] == '-' && it[7] == '-' }
}

internal fun formatByteSize(bytes: Long): String {
    if (bytes < 1024L) return "$bytes B"
    val kb = bytes / 1024.0
    if (kb < 1024.0) return String.format(Locale.US, "%.0f KB", kb)
    val mb = kb / 1024.0
    if (mb < 1024.0) return String.format(Locale.US, "%.1f MB", mb)
    val gb = mb / 1024.0
    return String.format(Locale.US, "%.2f GB", gb)
}

private fun openExternalUrl(
    context: Context,
    url: String,
    onError: (String) -> Unit,
) {
    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    try {
        context.startActivity(intent)
    } catch (_: Throwable) {
        onError("无法打开链接，请确认已安装浏览器")
    }
}
