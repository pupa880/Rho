package app.rho.core.model

import kotlinx.serialization.Serializable
import java.io.File

/**
 * Portable JSON snapshot of Rho user data (providers, web tools, connector permissions,
 * conversations, and app settings). Hardware-backed connector cookies stay in Android Keystore
 * and are intentionally excluded from plaintext backup files.
 */
@Serializable
data class RhoBackupData(
    val version: Int = CURRENT_VERSION,
    val exportedAt: Long = System.currentTimeMillis(),
    val providers: List<ProviderConfig> = emptyList(),
    val webProviders: List<WebProviderConfig> = emptyList(),
    val connectors: List<ConnectorConfig> = emptyList(),
    val conversations: List<Conversation> = emptyList(),
    val settings: AppSettings = AppSettings(),
    val agentSettings: AgentSettings = AgentSettings(),
    val agentTasks: List<AgentTask> = emptyList(),
) {
    companion object {
        const val CURRENT_VERSION: Int = 1
    }
}

enum class BackupImportMode {
    /** Merge backup items with existing local data by ID without deleting local-only conversations/providers. */
    MERGE,

    /** Replace all local conversations, providers, web tools, connector permissions, and settings with backup data. */
    REPLACE,
}

data class BackupImportSummary(
    val providerCount: Int,
    val webProviderCount: Int,
    val connectorCount: Int,
    val conversationCount: Int,
    val mediaFileCount: Int = 0,
)

data class BackupExportStats(
    val conversationCount: Int,
    val mediaFileCount: Int,
    val skippedExternalCount: Int = 0,
)

data class StagedBackup(
    val data: RhoBackupData,
    val isArchive: Boolean,
    val mediaFileCount: Int,
    val stageDir: File? = null,
)
