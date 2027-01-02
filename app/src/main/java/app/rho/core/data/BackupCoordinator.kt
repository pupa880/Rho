package app.rho.core.data
import app.rho.core.model.StagedBackup

import app.rho.core.model.AgentTask
import app.rho.core.model.BackupExportStats
import app.rho.core.model.BackupImportMode
import app.rho.core.model.BackupImportSummary
import app.rho.core.model.BuiltInToolId
import app.rho.core.model.ConnectorConfig
import app.rho.core.model.ConnectorId
import app.rho.core.model.Conversation
import app.rho.core.model.ProviderConfig
import app.rho.core.model.RhoBackupData
import app.rho.core.model.WebProviderConfig
import java.io.File
import java.io.InputStream
import java.io.OutputStream

/**
 * Coordinates JSON/archive backup export, staging, media commit, orphan cleanup,
 * and merge/replace backup import across all repository domains.
 */
internal class BackupCoordinator(
    private val credentialStore: ConnectorCredentialStore,
    private val providerCoordinator: ProviderSettingsCoordinator,
    private val connectorAuthCoordinator: ConnectorAuthCoordinator,
    private val conversationCoordinator: ConversationStorageCoordinator,
    private val agentCoordinator: AgentDataCoordinator,
    private val onAgentScheduleChanged: () -> Unit,
) {
    fun exportBackupJson(): String =
        JsonStore.PrettyJson.encodeToString(RhoBackupData.serializer(), buildBackupSnapshot())

    fun exportBackupArchive(outputStream: OutputStream): BackupExportStats =
        BackupArchiveSupport.exportArchive(
            snapshot = buildBackupSnapshot(),
            outputStream = outputStream,
            workspacesRoot = conversationCoordinator.workspacesDir,
        )

    fun stageImportBackup(inputStream: InputStream, stageDir: File): Result<StagedBackup> =
        BackupArchiveSupport.stageImport(
            inputStream = inputStream,
            stageDir = stageDir,
            parseJson = ::parseBackupJson,
        )

    fun discardStagedBackup(staged: StagedBackup?) {
        BackupArchiveSupport.discardStageDir(staged?.stageDir)
    }

    fun applyStagedBackup(
        staged: StagedBackup,
        mode: BackupImportMode = BackupImportMode.MERGE,
    ): BackupImportSummary {
        return try {
            val (rewritten, restoredMediaCount) = BackupArchiveSupport.commitStagedMedia(
                backup = staged.data,
                stageDir = staged.stageDir,
                attachmentsRoot = conversationCoordinator.userAttachmentsDir,
                toolImagesRoot = conversationCoordinator.toolImagesDir,
                workspacesRoot = conversationCoordinator.workspacesDir,
            )
            val summary = importBackup(rewritten, mode)
            if (mode == BackupImportMode.REPLACE) {
                val keepIds = conversationCoordinator.conversations.value.map { it.id }.toSet()
                BackupArchiveSupport.pruneOrphanConversationDirs(
                    rootDir = conversationCoordinator.userAttachmentsDir,
                    keepConversationIds = keepIds,
                    preserveDirName = UserAttachmentStorage.DRAFT_DIR,
                )
                BackupArchiveSupport.pruneOrphanConversationDirs(
                    rootDir = conversationCoordinator.toolImagesDir,
                    keepConversationIds = keepIds,
                )
                BackupArchiveSupport.pruneOrphanConversationDirs(
                    rootDir = conversationCoordinator.workspacesDir,
                    keepConversationIds = keepIds,
                    preserveDirName = SessionWorkspaceStorage.DRAFT_DIR,
                )
            }
            summary.copy(mediaFileCount = restoredMediaCount)
        } finally {
            BackupArchiveSupport.discardStageDir(staged.stageDir)
        }
    }

    fun parseBackupJson(rawJson: String): Result<RhoBackupData> = runCatching {
        val trimmed = rawJson.trim()
        require(trimmed.isNotEmpty()) { "备份文件为空" }
        val parsed = JsonStore.PrettyJson.decodeFromString(RhoBackupData.serializer(), trimmed)
        require(parsed.version >= 1) { "不支持的备份文件版本：${parsed.version}" }
        parsed
    }

    fun importBackup(
        backup: RhoBackupData,
        mode: BackupImportMode = BackupImportMode.MERGE,
    ): BackupImportSummary {
        val currentProviders = providerCoordinator.providers.value
        val currentWebProviders = providerCoordinator.webProviders.value
        val currentConnectors = connectorAuthCoordinator.connectorConfigs.value
        val currentConversations = conversationCoordinator.conversations.value
        val currentAgentTasks = agentCoordinator.agentTasks.value
        val currentAgentSettings = agentCoordinator.agentSettings.value
        val localSettings = providerCoordinator.settings.value

        val nextProviders = when (mode) {
            BackupImportMode.REPLACE -> backup.providers
            BackupImportMode.MERGE -> {
                val merged = LinkedHashMap<String, ProviderConfig>()
                currentProviders.forEach { merged[it.id] = it }
                backup.providers.forEach { merged[it.id] = it }
                merged.values.toList()
            }
        }
        val nextWebProviders = when (mode) {
            BackupImportMode.REPLACE -> backup.webProviders
            BackupImportMode.MERGE -> {
                val merged = LinkedHashMap<String, WebProviderConfig>()
                currentWebProviders.forEach { merged[it.id] = it }
                backup.webProviders.forEach { merged[it.id] = it }
                merged.values.toList()
            }
        }
        val incomingConnectors = backup.connectors.associateBy { it.id }
        val nextConnectors = LinkedHashMap<ConnectorId, ConnectorConfig>()
        for (id in ConnectorId.entries) {
            val local = currentConnectors[id] ?: ConnectorConfig(id = id)
            val imported = incomingConnectors[id]
            val hasLocalSecret = !credentialStore.getSecret(id).isNullOrBlank()
            val mergedPermissions = when {
                imported != null -> imported.enabledPermissions
                mode == BackupImportMode.REPLACE -> null
                else -> local.enabledPermissions
            }
            nextConnectors[id] = ConnectorConfig(
                id = id,
                enabledPermissions = mergedPermissions,
                isLoggedIn = local.isLoggedIn && hasLocalSecret,
                accountLabel = if (local.isLoggedIn && hasLocalSecret) local.accountLabel else null,
                updatedAt = System.currentTimeMillis(),
            )
        }
        val validImportedConvs = backup.conversations.filter { !it.isEmpty || it.isRhoAgent }
        val nextConversations = when (mode) {
            BackupImportMode.REPLACE -> validImportedConvs.sortedByDescending { it.updatedAt }
            BackupImportMode.MERGE -> {
                val merged = LinkedHashMap<String, Conversation>()
                currentConversations.forEach { merged[it.id] = it }
                validImportedConvs.forEach { incoming ->
                    val existing = merged[incoming.id]
                    if (existing == null || incoming.updatedAt >= existing.updatedAt) {
                        merged[incoming.id] = incoming
                    }
                }
                merged.values.sortedByDescending { it.updatedAt }
            }
        }
        val nextAgentTasks = when (mode) {
            BackupImportMode.REPLACE -> backup.agentTasks
            BackupImportMode.MERGE -> {
                val merged = LinkedHashMap<String, AgentTask>()
                currentAgentTasks.forEach { merged[it.id] = it }
                backup.agentTasks.forEach { incoming ->
                    val existing = merged[incoming.id]
                    if (existing == null || incoming.updatedAt >= existing.updatedAt) {
                        merged[incoming.id] = incoming
                    }
                }
                merged.values.toList()
            }
        }
        val nextAgentSettings = when (mode) {
            BackupImportMode.REPLACE -> backup.agentSettings.normalized()
            BackupImportMode.MERGE -> if (backup.agentTasks.isNotEmpty() || backup.conversations.any { it.isRhoAgent }) {
                backup.agentSettings.normalized()
            } else {
                currentAgentSettings
            }
        }
        val validWebIds = nextWebProviders.filter { it.isConfigured }.map { it.id }.toSet()
        val rawSettings = backup.settings
        val resolvedActiveWebId = rawSettings.activeWebProviderId?.takeIf { it in validWebIds }
            ?: if (mode == BackupImportMode.MERGE) localSettings.activeWebProviderId?.takeIf { it in validWebIds } else null
        val nextSettings = rawSettings.copy(
            onboardingCompleted = localSettings.onboardingCompleted || rawSettings.onboardingCompleted || nextProviders.isNotEmpty(),
            activeWebProviderId = resolvedActiveWebId,
            quickJsConfig = rawSettings.quickJsConfig.normalized(),
            curlConfig = rawSettings.curlConfig.normalized(),
            workspaceConfig = rawSettings.workspaceConfig.normalized(),
        )

        providerCoordinator.replaceFromBackup(nextProviders, nextWebProviders, nextSettings)
        connectorAuthCoordinator.replaceFromBackup(nextConnectors)
        conversationCoordinator.replaceFromBackup(nextConversations)
        agentCoordinator.replaceFromBackup(nextAgentSettings, nextAgentTasks)
        onAgentScheduleChanged()

        return BackupImportSummary(
            providerCount = backup.providers.size,
            webProviderCount = backup.webProviders.size,
            connectorCount = backup.connectors.size,
            conversationCount = validImportedConvs.size,
        )
    }

    private fun buildBackupSnapshot(): RhoBackupData {
        val currentSettings = providerCoordinator.settings.value
        val exportedConversations = buildList {
            addAll(conversationCoordinator.conversations.value.filter { !it.isEmpty || it.isRhoAgent })
            if (none { it.isRhoAgent } && agentCoordinator.agentMemoryStore.hasAnyMemoryFiles()) {
                add(
                    Conversation(
                        id = Conversation.RHO_AGENT_ID,
                        title = Conversation.RHO_AGENT_TITLE,
                        isTitleCustom = true,
                        enabledTools = currentSettings.defaultEnabledTools + BuiltInToolId.WORKSPACE,
                        enabledConnectors = currentSettings.defaultEnabledConnectors,
                    )
                )
            }
        }
        return RhoBackupData(
            version = RhoBackupData.CURRENT_VERSION,
            exportedAt = System.currentTimeMillis(),
            providers = providerCoordinator.providers.value,
            webProviders = providerCoordinator.webProviders.value,
            connectors = connectorAuthCoordinator.connectorConfigs.value.values.map { cfg ->
                // Strip account login flags in portable export since cookies live in hardware Keystore.
                cfg.copy(isLoggedIn = false, accountLabel = null)
            },
            conversations = exportedConversations,
            settings = currentSettings.copy(
                lastUpdateCheckAt = 0L,
                cachedLatestRelease = null,
                lastPromptedUpdateVersion = null,
            ),
            agentSettings = agentCoordinator.agentSettings.value,
            agentTasks = agentCoordinator.agentTasks.value,
        )
    }
}
