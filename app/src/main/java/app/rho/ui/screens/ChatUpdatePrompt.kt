package app.rho.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Snackbar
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
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.dismiss
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import app.rho.core.model.AppReleaseInfo
import app.rho.ui.components.MarkdownText
import app.rho.ui.components.RhoInfoBanner
import app.rho.ui.components.rememberFormSheetState
import app.rho.ui.icons.RhoIcons
import app.rho.ui.motion.RhoReveal
import app.rho.ui.theme.RhoIconSize
import app.rho.ui.theme.RhoRadius
import app.rho.ui.theme.RhoSpacing
import app.rho.ui.theme.RhoTone
import kotlinx.coroutines.delay

private const val PROMPT_DURATION_MS = 6_000L

@Composable
internal fun ChatUpdatePrompt(
    pending: AppReleaseInfo?,
    idle: Boolean,
    onShown: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var visible by remember { mutableStateOf<AppReleaseInfo?>(null) }
    var details by remember { mutableStateOf<AppReleaseInfo?>(null) }
    val ready = idle && LocalWindowInfo.current.isWindowFocused && details == null
    val accessibility = LocalAccessibilityManager.current

    // Keep the displayed snapshot after recording it removes the release from the pending queue.
    LaunchedEffect(ready, pending) {
        if (!ready) {
            visible = null
        } else if (pending != null) {
            delay(500L) // Let a quick focus change or navigation settle before consuming the prompt.
            visible = pending
        }
    }
    LaunchedEffect(visible) {
        val release = visible ?: return@LaunchedEffect
        onShown(release.versionName)
        delay(accessibility?.calculateRecommendedTimeoutMillis(
            originalTimeoutMillis = PROMPT_DURATION_MS,
            containsIcons = true,
            containsText = true,
            containsControls = true,
        ) ?: PROMPT_DURATION_MS)
        visible = null
    }

    RhoReveal(
        value = visible,
        expandFrom = Alignment.Bottom,
        modifier = modifier.padding(horizontal = RhoSpacing.lg, vertical = RhoSpacing.sm),
        label = "chat_update_prompt",
    ) { release ->
        Snackbar(
            modifier = Modifier.semantics {
                liveRegion = LiveRegionMode.Polite
                dismiss { visible = null; true }
            },
            shape = RoundedCornerShape(RhoRadius.md),
            containerColor = MaterialTheme.colorScheme.inverseSurface,
            contentColor = MaterialTheme.colorScheme.inverseOnSurface,
            action = {
                TextButton(onClick = {
                    visible = null
                    details = release
                }) {
                    Text("查看更新", color = MaterialTheme.colorScheme.inversePrimary)
                }
            },
            dismissAction = {
                IconButton(onClick = { visible = null }) {
                    Icon(RhoIcons.Close, contentDescription = "关闭更新提示", modifier = Modifier.size(RhoIconSize.md))
                }
            },
        ) {
            Text("发现新版本 v${release.versionName}")
        }
    }

    details?.let { release ->
        UpdateDetailsSheet(release, onDismiss = { details = null })
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun UpdateDetailsSheet(release: AppReleaseInfo, onDismiss: () -> Unit) {
    val context = LocalContext.current
    var error by remember { mutableStateOf<String?>(null) }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberFormSheetState()) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = RhoSpacing.xl).padding(bottom = RhoSpacing.lg),
            verticalArrangement = Arrangement.spacedBy(RhoSpacing.md),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) { ReleaseHeader(release) }
                IconButton(onClick = onDismiss) {
                    Icon(RhoIcons.Close, contentDescription = "关闭更新详情")
                }
            }
            if (release.body.isNotBlank()) {
                MarkdownText(
                    markdown = release.body,
                    modifier = Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(rememberScrollState()),
                )
            }
            RhoReveal(value = error, label = "update_download_error") {
                RhoInfoBanner(text = it, tone = RhoTone.DANGER, onDismiss = { error = null })
            }
            ReleaseDownloadButton(release) { url ->
                openExternalUrl(context, url) { error = it }
            }
        }
    }
}
