package app.rho.core.data

import app.rho.core.model.AgentSettings
import app.rho.core.model.AgentTask
import app.rho.core.model.AgentTaskRunLog
import app.rho.core.model.AppSettings
import app.rho.core.model.ConnectorConfig
import app.rho.core.model.Conversation
import app.rho.core.model.McpServerConfig
import app.rho.core.model.ProviderConfig
import app.rho.core.model.UsageEvent
import app.rho.core.model.WebProviderConfig
import app.rho.core.model.writeTextAtomically
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File

/**
 * Lightweight atomic JSON file store under a single base directory (e.g. `context.filesDir/rho`).
 */
class JsonStore(
    private val baseDir: File,
    private val json: Json = PrettyJson,
) {
    private val providersFile = File(baseDir, "providers.json")
    private val webProvidersFile = File(baseDir, "web_providers.json")
    private val connectorsFile = File(baseDir, "connectors.json")
    private val mcpServersFile = File(baseDir, "mcp_servers.json")
    private val conversationsFile = File(baseDir, "conversations.json")
    private val settingsFile = File(baseDir, "settings.json")
    private val usageLedgerFile = File(baseDir, "usage_ledger.json")
    private val agentSettingsFile = File(baseDir, "agent_settings.json")
    private val agentTasksFile = File(baseDir, "agent_tasks.json")
    private val agentRunLogsFile = File(baseDir, "agent_run_logs.json")

    private val providersLock = Any()
    private val webProvidersLock = Any()
    private val connectorsLock = Any()
    private val mcpServersLock = Any()
    private val conversationsLock = Any()
    private val settingsLock = Any()
    private val usageLedgerLock = Any()
    private val agentSettingsLock = Any()
    private val agentTasksLock = Any()
    private val agentRunLogsLock = Any()

    fun loadProviders(): List<ProviderConfig> = synchronized(providersLock) {
        readJson(providersFile, ListSerializer(ProviderConfig.serializer()), emptyList())
    }

    fun saveProviders(providers: List<ProviderConfig>) = synchronized(providersLock) {
        writeAtomic(providersFile, ListSerializer(ProviderConfig.serializer()), providers)
    }

    fun loadWebProviders(): List<WebProviderConfig> = synchronized(webProvidersLock) {
        readJson(webProvidersFile, ListSerializer(WebProviderConfig.serializer()), emptyList())
    }

    fun saveWebProviders(providers: List<WebProviderConfig>) = synchronized(webProvidersLock) {
        writeAtomic(webProvidersFile, ListSerializer(WebProviderConfig.serializer()), providers)
    }

    fun loadConnectors(): List<ConnectorConfig> = synchronized(connectorsLock) {
        readJson(connectorsFile, ListSerializer(ConnectorConfig.serializer()), emptyList())
    }

    fun saveConnectors(connectors: List<ConnectorConfig>) = synchronized(connectorsLock) {
        writeAtomic(connectorsFile, ListSerializer(ConnectorConfig.serializer()), connectors)
    }

    fun loadMcpServers(): List<McpServerConfig> = synchronized(mcpServersLock) {
        readJson(mcpServersFile, ListSerializer(McpServerConfig.serializer()), emptyList())
    }

    fun saveMcpServers(servers: List<McpServerConfig>) = synchronized(mcpServersLock) {
        writeAtomic(mcpServersFile, ListSerializer(McpServerConfig.serializer()), servers)
    }

    fun loadConversations(): List<Conversation> = synchronized(conversationsLock) {
        readJson(conversationsFile, ListSerializer(Conversation.serializer()), emptyList(), CompactJson)
    }

    fun saveConversations(conversations: List<Conversation>) = synchronized(conversationsLock) {
        writeAtomic(conversationsFile, ListSerializer(Conversation.serializer()), conversations, CompactJson)
    }

    fun loadSettings(): AppSettings = synchronized(settingsLock) {
        readJson(settingsFile, AppSettings.serializer(), AppSettings())
    }

    fun saveSettings(settings: AppSettings) = synchronized(settingsLock) {
        writeAtomic(settingsFile, AppSettings.serializer(), settings)
    }

    fun loadUsageLedger(): List<UsageEvent> = synchronized(usageLedgerLock) {
        readJson(usageLedgerFile, ListSerializer(UsageEvent.serializer()), emptyList())
    }

    fun saveUsageLedger(events: List<UsageEvent>) = synchronized(usageLedgerLock) {
        writeAtomic(usageLedgerFile, ListSerializer(UsageEvent.serializer()), events)
    }

    fun loadAgentSettings(): AgentSettings = synchronized(agentSettingsLock) {
        readJson(agentSettingsFile, AgentSettings.serializer(), AgentSettings()).normalized()
    }

    fun saveAgentSettings(settings: AgentSettings) = synchronized(agentSettingsLock) {
        writeAtomic(agentSettingsFile, AgentSettings.serializer(), settings.normalized())
    }

    fun loadAgentTasks(): List<AgentTask> = synchronized(agentTasksLock) {
        readJson(agentTasksFile, ListSerializer(AgentTask.serializer()), emptyList())
    }

    fun saveAgentTasks(tasks: List<AgentTask>) = synchronized(agentTasksLock) {
        writeAtomic(agentTasksFile, ListSerializer(AgentTask.serializer()), tasks)
    }

    fun loadAgentRunLogs(): List<AgentTaskRunLog> = synchronized(agentRunLogsLock) {
        readJson(agentRunLogsFile, ListSerializer(AgentTaskRunLog.serializer()), emptyList())
    }

    fun saveAgentRunLogs(logs: List<AgentTaskRunLog>) = synchronized(agentRunLogsLock) {
        writeAtomic(agentRunLogsFile, ListSerializer(AgentTaskRunLog.serializer()), logs, CompactJson)
    }

    private fun <T> readJson(
        file: File,
        serializer: KSerializer<T>,
        default: T,
        codec: Json = json,
    ): T {
        if (!file.exists()) return default
        return runCatching {
            codec.decodeFromString(serializer, file.readText())
        }.getOrDefault(default)
    }

    private fun <T> writeAtomic(
        file: File,
        serializer: KSerializer<T>,
        value: T,
        codec: Json = json,
    ) {
        val content = codec.encodeToString(serializer, value)
        writeTextAtomically(file, content)
    }

    companion object {
        val PrettyJson = Json {
            ignoreUnknownKeys = true
            isLenient = true
            encodeDefaults = true
            prettyPrint = true
        }

        val CompactJson = Json {
            ignoreUnknownKeys = true
            isLenient = true
            encodeDefaults = false
            prettyPrint = false
        }
    }
}

private val SAFE_STORAGE_SEGMENT_RE = Regex("""[^a-zA-Z0-9._-]""")

/** Sanitizes an arbitrary scope/file segment into a safe directory/filename component. */
internal fun sanitizeStorageSegment(raw: String?, fallback: String): String {
    val trimmed = raw?.trim().orEmpty()
    if (trimmed.isEmpty()) return fallback
    return trimmed.replace(SAFE_STORAGE_SEGMENT_RE, "_").take(80).ifBlank { fallback }
}
