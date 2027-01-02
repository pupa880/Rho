package app.rho.ui.screens.agent

import androidx.compose.runtime.Immutable
import app.rho.core.model.AgentMemorySnapshot
import app.rho.core.model.InjectedSystemPromptSection
import app.rho.core.model.AgentSettings
import app.rho.core.model.AgentTask
import app.rho.core.model.AgentTaskRunLog
import app.rho.core.model.ProviderConfig

@Immutable
data class RhoAgentHubUiState(
    val agentSettings: AgentSettings,
    val tasks: List<AgentTask>,
    val runLogs: List<AgentTaskRunLog>,
    val providers: List<ProviderConfig>,
    val uncompactedMessageCount: Int,
    val latestContextTokens: Int? = null,
    val effectiveSuggestTokens: Int = AgentSettings.DEFAULT_COMPACTION_SUGGEST_TOKENS,
    val isCompacting: Boolean,
    val runningTaskIds: Set<String>,
    val isRunningCheckIn: Boolean,
    val notificationsGranted: Boolean,
    val exactAlarmsGranted: Boolean,
    val batteryOptimizationIgnored: Boolean,
    val agentConversation: app.rho.core.model.Conversation? = null,
)

@Immutable
data class RhoAgentHubActions(
    val onLoadMemory: suspend () -> AgentMemorySnapshot,
    val onSaveCoreMemory: suspend (userProfile: String, longTermMemory: String) -> Unit,
    val onReadDailyLog: suspend (fileName: String) -> String,
    val onDeleteDailyLog: suspend (fileName: String) -> Boolean,
    val onCompactNow: () -> Unit,
    val onFoldContextOnly: () -> Unit = {},
    val onLoadAgentPromptPreview: suspend () -> List<InjectedSystemPromptSection> = { emptyList() },
    val onSaveTask: (AgentTask) -> Unit,
    val onToggleTask: (taskId: String, enabled: Boolean) -> Unit,
    val onDeleteTask: (taskId: String) -> Unit,
    val onRunTaskNow: (taskId: String) -> Unit,
    val onRunCheckInNow: () -> Unit,
    val onUpdateAgentSettings: ((AgentSettings) -> AgentSettings) -> Unit,
    val onSaveAgentSecret: (name: String, value: String?, allowedHosts: List<String>) -> Result<app.rho.core.model.AgentSecretMeta>,
    val onDeleteAgentSecret: (name: String) -> Unit,
    val onOpenAppPermissionSettings: () -> Unit,
    val onOpenExactAlarmSettings: () -> Unit,
    val onOpenBatteryOptimizationSettings: () -> Unit,
    val onUpdateAgentConversation: ((app.rho.core.model.Conversation) -> app.rho.core.model.Conversation) -> Unit = {},
    val onOpenProviders: () -> Unit = {},
    val onOpenToolsSettings: () -> Unit = {},
    val onOpenConnectorsSettings: () -> Unit = {},
    val onBack: () -> Unit,
)
