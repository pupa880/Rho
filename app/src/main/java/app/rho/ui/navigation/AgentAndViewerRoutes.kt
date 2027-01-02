package app.rho.ui.navigation

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import app.rho.core.data.AgentCompactionService
import app.rho.ui.RhoScreen
import app.rho.ui.RhoViewModel
import app.rho.ui.motion.rememberOverlayTransitionSettled
import app.rho.ui.screens.CodeViewerScreen
import app.rho.ui.screens.HtmlPreviewScreen
import app.rho.ui.screens.agent.RhoAgentHubActions
import app.rho.ui.screens.agent.RhoAgentHubScreen
import app.rho.ui.screens.agent.RhoAgentHubUiState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun HtmlPreviewRoute(
    screen: RhoScreen.HtmlPreview,
    viewModel: RhoViewModel,
) {
    val settings by viewModel.settings.appSettings.collectAsState()
    val activeConvId by viewModel.chat.activeConversationId.collectAsState()
    val workspaceDir = remember(activeConvId) {
        viewModel.settings.workspaceDirFor(activeConvId)
    }
    HtmlPreviewScreen(
        html = screen.html,
        title = screen.title,
        isWidget = screen.isWidget,
        startInCode = screen.startInCode,
        workspaceRoot = workspaceDir,
        networkPolicy = settings.webPreviewNetworkPolicy,
        onQuoteText = viewModel.chat::quoteTextFromViewer,
        onBack = { viewModel.navigateBack() },
    )
}

@Composable
internal fun CodeViewerRoute(
    screen: RhoScreen.CodeViewer,
    viewModel: RhoViewModel,
) {
    CodeViewerScreen(
        code = screen.code,
        language = screen.language,
        onQuoteText = viewModel.chat::quoteTextFromViewer,
        onPreviewHtml = { html, title ->
            viewModel.navigateTo(RhoScreen.HtmlPreview(html = html, title = title))
        },
        onPreviewWidget = { code, title ->
            viewModel.navigateTo(RhoScreen.HtmlPreview(html = code, title = title, isWidget = true))
        },
        onBack = { viewModel.navigateBack() },
    )
}

@Composable
internal fun RhoAgentHubRoute(viewModel: RhoViewModel) {
    val agentSettings by viewModel.agent.agentSettings.collectAsState()
    val agentTasks by viewModel.agent.agentTasks.collectAsState()
    val runLogs by viewModel.agent.agentTaskRunLogs.collectAsState()
    val providers by viewModel.settings.providers.collectAsState()
    val rhoAgentConv by viewModel.agent.rhoAgentConversation.collectAsState()
    val isCompacting by viewModel.agent.isCompactingAgent.collectAsState()
    val runningTaskIds by viewModel.agent.runningAgentTaskIds.collectAsState()
    val isRunningCheckIn by viewModel.agent.isRunningCheckIn.collectAsState()
    val uncompactedCount = remember(rhoAgentConv) {
        AgentCompactionService.uncompactedMessageCount(rhoAgentConv)
    }
    val latestContextTokens = remember(rhoAgentConv) {
        AgentCompactionService.latestContextInputTokens(rhoAgentConv)
    }
    val agentModelContextWindow = remember(rhoAgentConv, providers) {
        val p = providers.firstOrNull { it.id == rhoAgentConv?.selectedProviderId && it.enabled }
        val m = p?.models?.firstOrNull { it.id == rhoAgentConv?.selectedModelId }
        m?.capabilities?.contextWindow ?: m?.id?.let { viewModel.settings.lookupCapabilities(it)?.contextWindow }
    }
    val effectiveSuggestTokens = remember(agentModelContextWindow, agentSettings) {
        AgentCompactionService.effectiveSuggestTokenThreshold(agentModelContextWindow, agentSettings)
    }
    val transitionSettled = rememberOverlayTransitionSettled()
    val appCtx = LocalContext.current.applicationContext
    var permRefreshTick by remember { mutableStateOf(0) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { permRefreshTick++ }
    val systemPermStatus by produceState(
        initialValue = Triple(true, true, true),
        key1 = permRefreshTick,
        key2 = transitionSettled,
    ) {
        if (!transitionSettled && permRefreshTick <= 1) return@produceState
        value = withContext(Dispatchers.IO) {
            val notifications = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                ContextCompat.checkSelfPermission(appCtx, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
            val exactAlarms = viewModel.agent.canScheduleExactAlarms()
            val battery = viewModel.agent.isIgnoringBatteryOptimizations()
            Triple(notifications, exactAlarms, battery)
        }
    }
    val (notificationsGranted, exactAlarmsGranted, batteryIgnored) = systemPermStatus
    val hubActions = remember(viewModel) {
        RhoAgentHubActions(
            onLoadMemory = viewModel.agent::loadAgentMemorySnapshot,
            onSaveCoreMemory = viewModel.agent::saveAgentCoreMemory,
            onReadDailyLog = viewModel.agent::readAgentDailyLog,
            onDeleteDailyLog = viewModel.agent::deleteAgentDailyLog,
            onCompactNow = { viewModel.agent.compactRhoAgent() },
            onFoldContextOnly = viewModel.agent::foldRhoAgentContextOnly,
            onLoadAgentPromptPreview = viewModel.agent::agentPromptPreviewSections,
            onSaveTask = viewModel.agent::saveAgentTask,
            onToggleTask = viewModel.agent::toggleAgentTaskEnabled,
            onDeleteTask = viewModel.agent::deleteAgentTask,
            onRunTaskNow = viewModel.agent::runAgentTaskNow,
            onRunCheckInNow = viewModel.agent::runAgentCheckInNow,
            onUpdateAgentSettings = viewModel.agent::updateAgentSettings,
            onSaveAgentSecret = viewModel.agent::saveAgentSecret,
            onDeleteAgentSecret = viewModel.agent::deleteAgentSecret,
            onOpenAppPermissionSettings = viewModel.connectors::openAppPermissionSettings,
            onOpenExactAlarmSettings = viewModel.connectors::openExactAlarmSettings,
            onOpenBatteryOptimizationSettings = viewModel.agent::openBatteryOptimizationSettings,
            onUpdateAgentConversation = viewModel.agent::updateRhoAgentConversation,
            onOpenProviders = { viewModel.navigateTo(RhoScreen.Providers) },
            onOpenToolsSettings = { viewModel.navigateTo(RhoScreen.ToolsSettings) },
            onOpenConnectorsSettings = { viewModel.navigateTo(RhoScreen.ConnectorsSettings) },
            onBack = { viewModel.navigateBack() },
        )
    }
    RhoAgentHubScreen(
        state = RhoAgentHubUiState(
            agentSettings = agentSettings,
            tasks = agentTasks,
            runLogs = runLogs,
            providers = providers,
            uncompactedMessageCount = uncompactedCount,
            latestContextTokens = latestContextTokens,
            effectiveSuggestTokens = effectiveSuggestTokens,
            isCompacting = isCompacting,
            runningTaskIds = runningTaskIds,
            isRunningCheckIn = isRunningCheckIn,
            notificationsGranted = notificationsGranted,
            exactAlarmsGranted = exactAlarmsGranted,
            batteryOptimizationIgnored = batteryIgnored,
            agentConversation = rhoAgentConv,
        ),
        actions = hubActions,
    )
}
