package app.rho.ui.vm

import android.content.Context
import app.rho.core.data.AgentCompactionService
import app.rho.core.model.AgentMemorySnapshot
import app.rho.core.data.AutoCompactionReason
import app.rho.core.data.CompactionMode
import app.rho.core.model.InjectedSystemPromptSection
import app.rho.core.data.RhoRepository
import app.rho.core.model.AgentScheduleCalculator
import app.rho.core.model.AgentSecretMeta
import app.rho.core.model.AgentSettings
import app.rho.core.model.AgentTask
import app.rho.core.model.AgentTaskRunLog
import app.rho.core.model.Attachment
import app.rho.core.model.BuiltInToolId
import app.rho.core.model.ContentBlock
import app.rho.core.model.Conversation
import app.rho.core.model.ModelConfig
import app.rho.core.model.ProviderConfig
import app.rho.platform.AgentWorkScheduler
import app.rho.ui.screens.agent.RhoAgentSetupResult
import app.rho.ui.screens.chat.PinnedAgentDrawerState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class AgentUiController(
    private val appContext: Context,
    private val repository: RhoRepository,
    private val scope: CoroutineScope,
    activeConversation: StateFlow<Conversation?>,
    private val activeConversationId: StateFlow<String?>,
    streamingMessageIds: StateFlow<Map<String, String>>,
    private val isConversationStreaming: (String) -> Boolean,
    private val selectedProviderAndModel: () -> Pair<ProviderConfig, ModelConfig>?,
    private val onStatusBanner: (String) -> Unit,
    private val onSendMessage: (List<ContentBlock>, List<Attachment>) -> Unit,
) {
    val agentSettings: StateFlow<AgentSettings> = repository.agentSettings
    val agentTasks: StateFlow<List<AgentTask>> = repository.agentTasks
    val agentTaskRunLogs: StateFlow<List<AgentTaskRunLog>> = repository.agentTaskRunLogs

    private val _isCompactingAgent = MutableStateFlow(false)
    val isCompactingAgent: StateFlow<Boolean> = _isCompactingAgent.asStateFlow()

    private val _runningAgentTaskIds = MutableStateFlow<Set<String>>(emptySet())
    val runningAgentTaskIds: StateFlow<Set<String>> = _runningAgentTaskIds.asStateFlow()

    private val _isRunningCheckIn = MutableStateFlow(false)
    val isRunningCheckIn: StateFlow<Boolean> = _isRunningCheckIn.asStateFlow()

    val rhoAgentConversation: StateFlow<Conversation?> = repository.conversations
        .map { list -> list.firstOrNull { it.isRhoAgent } }
        .distinctUntilChanged()
        .stateIn(scope, SharingStarted.Eagerly, repository.conversations.value.firstOrNull { it.isRhoAgent })

    val firstRunAgentConversation: StateFlow<Conversation?> = combine(
        activeConversation,
        repository.agentSettings.map { it.setupCompleted }.distinctUntilChanged(),
    ) { conv, setupCompleted ->
        if (!setupCompleted && conv != null && conv.isRhoAgent && conv.nodes.isEmpty()) conv else null
    }.distinctUntilChanged()
        .stateIn(scope, SharingStarted.Eagerly, null)

    val pinnedAgentState: StateFlow<PinnedAgentDrawerState> = combine(
        streamingMessageIds,
        repository.agentTasks,
        repository.agentSettings,
    ) { streaming, tasks, cfg ->
        PinnedAgentDrawerState(
            isStreaming = streaming.containsKey(Conversation.RHO_AGENT_ID),
            activeTaskCount = tasks.count { it.enabled },
            unreadProactiveCount = cfg.unreadProactiveCount,
        )
    }.distinctUntilChanged()
        .stateIn(scope, SharingStarted.Eagerly, PinnedAgentDrawerState())

    suspend fun agentPromptPreviewSections(): List<InjectedSystemPromptSection> = withContext(Dispatchers.IO) {
        val conv = repository.agentStore.ensureRhoAgentConversation()
        repository.promptComposer.buildInjectedSystemPromptSections(
            enabledTools = conv.enabledTools + BuiltInToolId.WORKSPACE,
            enabledConnectors = conv.enabledConnectors,
            includeToolsPrompts = true,
            isRhoAgent = true,
        )
    }

    fun shouldSuggestAgentCompaction(conv: Conversation?, selectedModel: ModelConfig?): Boolean {
        val contextWindow = selectedModel?.capabilities?.contextWindow
            ?: selectedModel?.id?.let { repository.providerStore.lookupCapabilities(it)?.contextWindow }
        return AgentCompactionService.shouldSuggestCompaction(
            conversation = conv,
            contextWindow = contextWindow,
            settings = repository.agentSettings.value,
        )
    }

    fun tryLaunchAutoCompactBeforeSend(
        baseConv: Conversation,
        provider: ProviderConfig,
        model: ModelConfig,
        onCompacted: (Conversation) -> Unit,
    ): Boolean {
        val contextWindow = model.capabilities.contextWindow
            ?: repository.providerStore.lookupCapabilities(model.id)?.contextWindow
        val autoReason = if (baseConv.isRhoAgent && !_isCompactingAgent.value) {
            AgentCompactionService.resolveAutoCompactBeforeSend(
                conversation = baseConv,
                contextWindow = contextWindow,
                settings = repository.agentSettings.value,
            )
        } else {
            null
        } ?: return false

        scope.launch {
            _isCompactingAgent.value = true
            onStatusBanner(
                when (autoReason) {
                    AutoCompactionReason.IDLE_GAP -> "距上次对话已闲置，正在自动折叠上下文并继续发送…"
                    AutoCompactionReason.TOKEN_LIMIT -> "上下文接近上限，正在自动折叠上下文并继续发送…"
                }
            )
            try {
                withContext(Dispatchers.IO) {
                    repository.agentStore.compactRhoAgentConversation(
                        providerOverride = provider,
                        modelOverride = model,
                        mode = CompactionMode.CONTEXT_ONLY,
                    )
                }
            } finally {
                _isCompactingAgent.value = false
            }
            val refreshed = repository.agentStore.ensureRhoAgentConversation().copy(
                selectedProviderId = provider.id,
                selectedModelId = model.id,
            )
            onCompacted(refreshed)
        }
        return true
    }

    fun compactRhoAgent(mode: CompactionMode = CompactionMode.FULL_MEMORY) {
        if (_isCompactingAgent.value) return
        if (isConversationStreaming(Conversation.RHO_AGENT_ID)) {
            onStatusBanner("请等待当前回复完成后再整理")
            return
        }
        scope.launch {
            _isCompactingAgent.value = true
            try {
                val pair = selectedProviderAndModel()
                val res = withContext(Dispatchers.IO) {
                    repository.agentStore.compactRhoAgentConversation(
                        providerOverride = pair?.first,
                        modelOverride = pair?.second,
                        mode = mode,
                    )
                }
                onStatusBanner(
                    res.fold(
                        onSuccess = { outcome ->
                            if (mode == CompactionMode.CONTEXT_ONLY) {
                                "已折叠 ${outcome.checkpoint.compactedTurnCount} 轮对话上下文（未修改长期记忆）"
                            } else {
                                val parts = buildList {
                                    add("已归档 ${outcome.checkpoint.compactedTurnCount} 轮对话并开启新上下文")
                                    if (outcome.userProfileUpdated) add("已更新 USER.md")
                                    if (outcome.longTermMemoryUpdated) add("已更新 MEMORY.md")
                                }
                                parts.joinToString(" · ")
                            }
                        },
                        onFailure = {
                            val prefix = if (mode == CompactionMode.CONTEXT_ONLY) "折叠上下文失败" else "整理记忆失败"
                            "$prefix：${it.message ?: "请稍后重试"}"
                        },
                    )
                )
            } finally {
                _isCompactingAgent.value = false
            }
        }
    }

    fun foldRhoAgentContextOnly() {
        compactRhoAgent(CompactionMode.CONTEXT_ONLY)
    }

    fun continueProactiveMessage() {
        if (activeConversationId.value != Conversation.RHO_AGENT_ID) return
        onSendMessage(
            listOf(ContentBlock.TextBlock(text = "请基于上面的进度继续完成未完成的任务")),
            emptyList(),
        )
    }

    suspend fun loadAgentMemorySnapshot(): AgentMemorySnapshot = withContext(Dispatchers.IO) {
        repository.agentMemoryStore.readSnapshot()
    }

    suspend fun saveAgentCoreMemory(userProfile: String, longTermMemory: String) = withContext(Dispatchers.IO) {
        repository.agentMemoryStore.writeUserProfile(userProfile)
        repository.agentMemoryStore.writeLongTermMemory(longTermMemory)
    }

    suspend fun readAgentDailyLog(fileName: String): String = withContext(Dispatchers.IO) {
        repository.agentMemoryStore.readDailyLog(fileName)
    }

    suspend fun deleteAgentDailyLog(fileName: String): Boolean = withContext(Dispatchers.IO) {
        repository.agentMemoryStore.deleteDailyLog(fileName)
    }

    fun updateAgentSettings(transform: (AgentSettings) -> AgentSettings) {
        repository.agentStore.updateAgentSettings(transform)
    }

    fun completeRhoAgentSetup(result: RhoAgentSetupResult) {
        val conv = repository.agentStore.ensureRhoAgentConversation()
        repository.conversationStore.upsertConversation(
            conv.copy(
                selectedProviderId = result.providerId,
                selectedModelId = result.modelId,
                reasoningEffort = result.reasoningEffort,
                enabledTools = result.enabledTools + BuiltInToolId.WORKSPACE,
                enabledConnectors = result.enabledConnectors,
                updatedAt = System.currentTimeMillis(),
            ),
            persist = true,
        )
        repository.agentStore.updateAgentSettings {
            it.copy(
                setupCompleted = true,
                checkInEnabled = result.checkInEnabled,
            )
        }
    }

    fun markRhoAgentSetupSkipped() {
        repository.agentStore.updateAgentSettings { it.copy(setupCompleted = true) }
    }

    fun updateRhoAgentConversation(transform: (Conversation) -> Conversation) {
        val conv = repository.agentStore.ensureRhoAgentConversation()
        val next = transform(conv).let {
            it.copy(
                id = Conversation.RHO_AGENT_ID,
                title = Conversation.RHO_AGENT_TITLE,
                isTitleCustom = true,
                enabledTools = it.enabledTools + BuiltInToolId.WORKSPACE,
                updatedAt = System.currentTimeMillis(),
            )
        }
        repository.conversationStore.upsertConversation(next, persist = true)
    }

    fun saveAgentSecret(name: String, secretValue: String?, allowedHosts: List<String>): Result<AgentSecretMeta> =
        repository.agentStore.saveAgentSecret(name, secretValue, allowedHosts)

    fun deleteAgentSecret(name: String) {
        repository.agentStore.deleteAgentSecret(name)
    }

    fun saveAgentTask(task: AgentTask) {
        repository.agentStore.upsertAgentTask(task)
    }

    fun toggleAgentTaskEnabled(taskId: String, enabled: Boolean) {
        val existing = repository.agentTasks.value.firstOrNull { it.id == taskId } ?: return
        val now = System.currentTimeMillis()
        val nextRun = if (enabled) {
            AgentScheduleCalculator.computeInitialNextRunMs(existing.schedule, now)
        } else {
            null
        }
        repository.agentStore.upsertAgentTask(
            existing.copy(
                enabled = enabled,
                pausedReason = if (enabled) null else "已手动暂停",
                consecutiveFailures = if (enabled) 0 else existing.consecutiveFailures,
                nextRunAtMs = nextRun,
                updatedAt = now,
            )
        )
    }

    fun deleteAgentTask(taskId: String) {
        repository.agentStore.deleteAgentTask(taskId)
    }

    fun runAgentTaskNow(taskId: String) {
        if (taskId in _runningAgentTaskIds.value) return
        scope.launch {
            _runningAgentTaskIds.update { it + taskId }
            try {
                val outcome = withContext(Dispatchers.IO) {
                    repository.agentTaskExecutor.executeTask(taskId, manualTrigger = true)
                }
                onStatusBanner(outcome.summary)
            } finally {
                _runningAgentTaskIds.update { it - taskId }
            }
        }
    }

    fun runAgentCheckInNow() {
        if (_isRunningCheckIn.value) return
        scope.launch {
            _isRunningCheckIn.value = true
            try {
                val outcome = withContext(Dispatchers.IO) {
                    repository.agentTaskExecutor.executeCheckIn(manualTrigger = true)
                }
                onStatusBanner(outcome.summary)
            } finally {
                _isRunningCheckIn.value = false
            }
        }
    }

    fun isIgnoringBatteryOptimizations(): Boolean =
        AgentWorkScheduler.isIgnoringBatteryOptimizations(appContext)

    fun openBatteryOptimizationSettings() =
        AgentWorkScheduler.openBatteryOptimizationSettings(appContext)

    fun canScheduleExactAlarms(): Boolean =
        AgentWorkScheduler.canScheduleExactAlarms(appContext)
}
