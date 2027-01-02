package app.rho.core.data

import app.rho.core.model.AgentBackgroundScope
import app.rho.core.model.AgentSecretMeta
import app.rho.core.model.AgentSettings
import app.rho.core.model.AgentTask
import app.rho.core.model.AgentTaskRunLog
import app.rho.core.model.AppSettings
import app.rho.core.model.BuiltInToolId
import app.rho.core.model.ChatMessage
import app.rho.core.model.ContentBlock
import app.rho.core.model.Conversation
import app.rho.core.model.LlmProtocolType
import app.rho.core.model.MessageRole
import app.rho.core.model.ModelConfig
import app.rho.core.model.ProviderConfig
import app.rho.core.model.TokenUsage
import app.rho.core.model.UsageEvent
import app.rho.core.protocol.agent.AgentCliRuntime
import app.rho.core.protocol.agent.ProbeDryRunResult
import app.rho.core.protocol.connectors.device.DeviceInteractionGate
import app.rho.core.protocol.llm.LlmProtocolAdapter
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Coordinates `rho agent` persistent state: agent settings, secrets, tasks, run logs,
 * long-term memory store, conversation compaction, proactive messaging, and CLI runtime bridge.
 */
internal class AgentDataCoordinator(
    private val store: JsonStore,
    private val persistence: PersistenceScheduler,
    private val credentialStore: ConnectorCredentialStore,
    workspaceStorage: SessionWorkspaceStorage,
    adapterFor: (LlmProtocolType) -> LlmProtocolAdapter,
    private val deviceInteractionGate: DeviceInteractionGate,
    private val settingsProvider: () -> AppSettings,
    private val providersProvider: () -> List<ProviderConfig>,
    private val conversationsProvider: () -> List<Conversation>,
    private val upsertConversation: (Conversation, Boolean) -> Unit,
    private val findModel: (String?, String?) -> Pair<ProviderConfig, ModelConfig>?,
    private val recordLlmUsage: (String?, String?, ProviderConfig, ModelConfig, TokenUsage, String) -> Unit,
    private val dryRunProbeExecutor: suspend (String, String?) -> ProbeDryRunResult,
    private val onScheduleChanged: () -> Unit,
    private val isRhoAgentActiveInForeground: () -> Boolean,
) {
    private val agentSettingsSavePending = AtomicBoolean(false)
    private val agentTasksSavePending = AtomicBoolean(false)
    private val agentRunLogsSavePending = AtomicBoolean(false)

    val agentMemoryStore = AgentMemoryStore(workspaceStorage)
    val agentCompactionService = AgentCompactionService(
        memoryStore = agentMemoryStore,
        adapterFor = adapterFor,
        defaultUserAgentProvider = { settingsProvider().defaultUserAgent },
    )

    private val _agentSettings = MutableStateFlow(store.loadAgentSettings())
    val agentSettings: StateFlow<AgentSettings> = _agentSettings.asStateFlow()

    private val _agentTasks = MutableStateFlow(store.loadAgentTasks())
    val agentTasks: StateFlow<List<AgentTask>> = _agentTasks.asStateFlow()

    private val _agentTaskRunLogs = MutableStateFlow(store.loadAgentRunLogs())
    val agentTaskRunLogs: StateFlow<List<AgentTaskRunLog>> = _agentTaskRunLogs.asStateFlow()

    val agentCliRuntime: AgentCliRuntime = object : AgentCliRuntime {
        override fun listTasks(): List<AgentTask> = _agentTasks.value
        override fun getTask(id: String): AgentTask? = _agentTasks.value.firstOrNull { it.id == id }
        override fun createTask(task: AgentTask): AgentTask = upsertAgentTask(task)
        override fun updateTask(task: AgentTask): AgentTask = upsertAgentTask(task)
        override fun deleteTask(id: String): Boolean = deleteAgentTask(id)
        override fun getAgentSettings(): AgentSettings = _agentSettings.value
        override suspend fun dryRunProbe(script: String, stateJson: String?): ProbeDryRunResult =
            dryRunProbeExecutor(script, stateJson)

        override suspend fun requestBackgroundScopeApproval(
            taskName: String,
            scopes: Set<AgentBackgroundScope>,
        ): Boolean {
            if (scopes.isEmpty()) return true
            val scopeLabels = scopes.joinToString("、") { "${it.label}（单次上限 ${it.maxPerRun} 条）" }
            return deviceInteractionGate.requestActionApproval(
                title = "授权后台自动写入",
                summary = "允许任务「$taskName」在后台触发时无需再次弹窗直接执行：$scopeLabels",
                details = listOf(
                    "任务" to taskName,
                    "授权范围" to scopeLabels,
                    "安全限制" to "仅限新增，禁止删除/修改已有数据与跨应用跳转",
                ),
                confirmLabel = "允许授权",
            )
        }
    }

    /** Ensures the pinned `rho agent` conversation exists with independent persisted tools & forced Workspace. */
    fun ensureRhoAgentConversation(): Conversation {
        val existing = conversationsProvider().firstOrNull { it.isRhoAgent }
        if (existing != null) {
            val normalized = existing.copy(
                title = Conversation.RHO_AGENT_TITLE,
                isTitleCustom = true,
                enabledTools = existing.enabledTools + BuiltInToolId.WORKSPACE,
            )
            if (normalized != existing) {
                upsertConversation(normalized, true)
            }
            return normalized
        }
        val currentSettings = settingsProvider()
        val now = System.currentTimeMillis()
        val created = Conversation(
            id = Conversation.RHO_AGENT_ID,
            title = Conversation.RHO_AGENT_TITLE,
            isTitleCustom = true,
            selectedProviderId = currentSettings.lastProviderId,
            selectedModelId = currentSettings.lastModelId,
            enabledTools = currentSettings.defaultEnabledTools + BuiltInToolId.WORKSPACE,
            enabledConnectors = currentSettings.defaultEnabledConnectors,
            createdAt = now,
            updatedAt = now,
        )
        upsertConversation(created, true)
        return created
    }

    fun updateAgentSettings(transform: (AgentSettings) -> AgentSettings) {
        _agentSettings.update { current -> transform(current).normalized() }
        persistence.schedule(agentSettingsSavePending) { store.saveAgentSettings(_agentSettings.value) }
        onScheduleChanged()
    }

    fun saveAgentSecret(rawName: String, secretValue: String?, allowedHosts: List<String>): Result<AgentSecretMeta> = runCatching {
        val name = AgentSecretMeta.normalizeName(rawName)
        require(AgentSecretMeta.VALID_NAME_RE.matches(name)) { "密钥名称须以大写字母开头，仅含大写字母、数字与下划线" }
        val hosts = allowedHosts.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.distinct()
        require(hosts.isNotEmpty()) { "请至少指定一个允许发送该密钥的目标域名（如 api.openai.com）" }
        val storageKey = agentSecretKey(name)
        val cleanedSecret = secretValue?.trim().orEmpty()
        if (cleanedSecret.isNotEmpty()) {
            credentialStore.saveRawSecret(storageKey, cleanedSecret)
        } else {
            require(!credentialStore.getRawSecret(storageKey).isNullOrBlank()) { "请填写密钥值" }
        }
        val meta = AgentSecretMeta(name = name, allowedHosts = hosts, updatedAt = System.currentTimeMillis())
        updateAgentSettings { s ->
            val next = s.secrets.filterNot { it.name == name } + meta
            s.copy(secrets = next.sortedBy { it.name })
        }
        meta
    }

    fun deleteAgentSecret(name: String) {
        credentialStore.clearRawSecret(agentSecretKey(name))
        updateAgentSettings { s ->
            s.copy(secrets = s.secrets.filterNot { it.name == name })
        }
    }

    fun resolveAgentSecret(name: String, targetHost: String): String? {
        val meta = _agentSettings.value.secrets.firstOrNull { it.name == name } ?: return null
        if (!meta.matchesHost(targetHost)) return null
        return credentialStore.getRawSecret(agentSecretKey(name))?.takeIf { it.isNotBlank() }
    }

    fun clearUnreadProactiveCount() {
        if (_agentSettings.value.unreadProactiveCount == 0) return
        _agentSettings.update { it.copy(unreadProactiveCount = 0) }
        persistence.schedule(agentSettingsSavePending) { store.saveAgentSettings(_agentSettings.value) }
    }

    fun upsertAgentTask(task: AgentTask): AgentTask {
        _agentTasks.update { list ->
            val next = list.toMutableList()
            val idx = next.indexOfFirst { it.id == task.id }
            if (idx >= 0) next[idx] = task else next.add(0, task)
            next
        }
        persistence.schedule(agentTasksSavePending) { store.saveAgentTasks(_agentTasks.value) }
        onScheduleChanged()
        return task
    }

    fun deleteAgentTask(taskId: String): Boolean {
        var removed = false
        _agentTasks.update { list ->
            val next = list.filterNot { it.id == taskId }
            removed = next.size != list.size
            next
        }
        if (removed) {
            persistence.schedule(agentTasksSavePending) { store.saveAgentTasks(_agentTasks.value) }
            onScheduleChanged()
        }
        return removed
    }

    fun appendAgentTaskRunLog(log: AgentTaskRunLog) {
        _agentTaskRunLogs.update { list -> (listOf(log) + list).take(MAX_AGENT_RUN_LOGS) }
        persistence.schedule(agentRunLogsSavePending) { store.saveAgentRunLogs(_agentTaskRunLogs.value) }
    }

    fun appendProactiveAgentMessage(message: ChatMessage) {
        val conv = ensureRhoAgentConversation()
        val now = System.currentTimeMillis()
        val updated = conv.appendMessage(message).copy(updatedAt = now)
        upsertConversation(updated, true)
        if (!isRhoAgentActiveInForeground()) {
            _agentSettings.update { it.copy(unreadProactiveCount = it.unreadProactiveCount + 1) }
            persistence.schedule(agentSettingsSavePending) { store.saveAgentSettings(_agentSettings.value) }
        }
    }

    fun resolveAgentBackgroundModel(): Pair<ProviderConfig, ModelConfig>? {
        val agentCfg = _agentSettings.value
        findModel(agentCfg.backgroundProviderId, agentCfg.backgroundModelId)?.let { return it }
        val conv = conversationsProvider().firstOrNull { it.isRhoAgent }
        findModel(conv?.selectedProviderId, conv?.selectedModelId)?.let { return it }
        val s = settingsProvider()
        findModel(s.lastProviderId, s.lastModelId)?.let { return it }
        val fallbackProvider = providersProvider().firstOrNull { it.enabled && it.models.isNotEmpty() } ?: return null
        return fallbackProvider to fallbackProvider.models.first()
    }

    suspend fun compactRhoAgentConversation(
        providerOverride: ProviderConfig? = null,
        modelOverride: ModelConfig? = null,
        mode: CompactionMode = CompactionMode.FULL_MEMORY,
    ): Result<CompactionOutcome> {
        val conv = ensureRhoAgentConversation()
        val pair = if (providerOverride != null && modelOverride != null) {
            providerOverride to modelOverride
        } else {
            resolveAgentBackgroundModel()
        } ?: return Result.failure(IllegalStateException("请先配置提供商和模型"))

        val outcome = agentCompactionService.compact(conv, pair.first, pair.second, mode = mode)
        return outcome.onSuccess { res ->
            res.usage?.let { usage ->
                recordLlmUsage(
                    Conversation.RHO_AGENT_ID,
                    Conversation.RHO_AGENT_TITLE,
                    pair.first,
                    pair.second,
                    usage,
                    UsageEvent.SOURCE_AGENT_COMPACT,
                )
            }
            val latest = ensureRhoAgentConversation()
            val parentId = latest.activeMessages().lastOrNull()?.id
            val checkpointMsg = ChatMessage(
                parentId = parentId,
                role = MessageRole.SYSTEM,
                blocks = listOf(ContentBlock.TextBlock(text = res.checkpoint.summary)),
                compactionMeta = res.checkpoint,
                createdAt = res.checkpoint.createdAt,
            )
            upsertConversation(
                latest.appendMessage(checkpointMsg).copy(updatedAt = System.currentTimeMillis()),
                true,
            )
        }
    }

    fun replaceFromBackup(nextAgentSettings: AgentSettings, nextAgentTasks: List<AgentTask>) {
        _agentSettings.value = nextAgentSettings
        _agentTasks.value = nextAgentTasks
        persistence.schedule(agentSettingsSavePending) { store.saveAgentSettings(_agentSettings.value) }
        persistence.schedule(agentTasksSavePending) { store.saveAgentTasks(_agentTasks.value) }
    }

    private fun agentSecretKey(name: String): String = "agent_secret_$name"

    companion object {
        private const val MAX_AGENT_RUN_LOGS = 100
    }
}
