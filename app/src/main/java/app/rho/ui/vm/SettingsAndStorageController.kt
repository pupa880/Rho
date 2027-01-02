package app.rho.ui.vm

import android.content.Context
import android.net.Uri
import app.rho.BuildConfig
import app.rho.core.model.ConversationStorageItem
import app.rho.core.model.InjectedSystemPromptSection
import app.rho.core.model.ModelTestResult
import app.rho.core.model.OrphanPruneResult
import app.rho.core.data.RhoRepository
import app.rho.core.data.UsageAggregator
import app.rho.core.model.AppSettings
import app.rho.core.model.Conversation
import app.rho.core.model.StagedBackup
import app.rho.core.model.StorageUsageSnapshot
import app.rho.core.model.UsageEvent
import app.rho.core.model.UsageOverview
import app.rho.core.model.UsageTimeRange
import app.rho.core.model.BackupImportMode
import app.rho.core.model.BackupImportSummary
import app.rho.core.model.CurlConfig
import app.rho.core.model.ModelCapabilities
import app.rho.core.model.ModelConfig
import app.rho.core.model.ModelPricing
import app.rho.core.model.ProviderConfig
import app.rho.core.model.QuickJsConfig
import app.rho.core.model.ThemeMode
import app.rho.core.model.WebFetchResponse
import app.rho.core.model.WebPreviewNetworkPolicy
import app.rho.core.model.WebProviderConfig
import app.rho.core.model.WebProviderPricing
import app.rho.core.model.WebSearchResponse
import app.rho.core.model.WorkspaceConfig
import app.rho.core.model.DiscoveredModel
import app.rho.core.model.WorkspaceFileInfo
import app.rho.core.model.WorkspaceUsageStats
import app.rho.platform.AndroidAttachmentHelper
import app.rho.core.model.AttachmentImportResult
import coil3.SingletonImageLoader
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

internal class SettingsAndStorageController(
    private val appContext: Context,
    private val repository: RhoRepository,
    private val scope: CoroutineScope,
    private val attachmentHelper: AndroidAttachmentHelper,
    private val activeConversationId: StateFlow<String?>,
    private val onStatusBanner: (String) -> Unit,
    private val onBumpStorageRevision: () -> Unit,
    private val onFinishOnboardingScreen: () -> Unit,
    private val onBeforeReplaceBackup: () -> Unit,
    private val onAfterBackupApplied: (BackupImportMode) -> Unit,
) {
    val appSettings: StateFlow<AppSettings> = repository.settings
    val providers: StateFlow<List<ProviderConfig>> = repository.providers
    val webProviders: StateFlow<List<WebProviderConfig>> = repository.webProviders
    val usageEvents: StateFlow<List<UsageEvent>> = repository.usageEvents
    val modelCacheReady: StateFlow<Boolean> = repository.modelRegistry.cacheReady

    fun aggregateUsage(
        events: List<UsageEvent>,
        conversations: List<Conversation>,
        range: UsageTimeRange,
        usdToCnyRate: Double,
    ): UsageOverview = UsageAggregator.aggregate(events, conversations, range, usdToCnyRate = usdToCnyRate)

    private val _registryRefreshing = MutableStateFlow(false)
    val registryRefreshing: StateFlow<Boolean> = _registryRefreshing.asStateFlow()

    private val _updateChecking = MutableStateFlow(false)
    val updateChecking: StateFlow<Boolean> = _updateChecking.asStateFlow()

    private var activeUpdateCheckSilent: Boolean = true

    private val _updateCheckError = MutableStateFlow<String?>(null)
    val updateCheckError: StateFlow<String?> = _updateCheckError.asStateFlow()

    fun initStartupChecks() {
        scope.launch(Dispatchers.IO) {
            repository.modelRegistry.ensureCacheLoaded()
            if (repository.providerStore.shouldAutoRefreshModelRegistry()) {
                repository.providerStore.refreshModelRegistry()
            }
        }
        scope.launch {
            if (repository.providerStore.shouldAutoCheckAppUpdate()) {
                checkAppUpdate(silent = true)
            }
        }
    }

    fun finishOnboarding() {
        repository.providerStore.updateSettings { it.copy(onboardingCompleted = true) }
        onFinishOnboardingScreen()
    }

    fun setThemeMode(mode: ThemeMode) {
        repository.providerStore.updateSettings { it.copy(themeMode = mode) }
    }

    fun setWidgetVisualizationEnabled(enabled: Boolean) {
        repository.providerStore.updateSettings { it.copy(widgetVisualizationEnabled = enabled) }
    }

    fun setWebPreviewNetworkPolicy(policy: WebPreviewNetworkPolicy) {
        repository.providerStore.updateSettings { it.copy(webPreviewNetworkPolicy = policy) }
    }

    fun setSystemPrompt(prompt: String) {
        repository.providerStore.updateSettings { it.copy(systemPrompt = prompt) }
    }

    fun systemPromptPreviewSections(): List<InjectedSystemPromptSection> {
        val current = repository.settings.value
        return repository.promptComposer.buildInjectedSystemPromptSections(
            enabledTools = current.defaultEnabledTools,
            enabledConnectors = current.defaultEnabledConnectors,
            includeToolsPrompts = true,
        )
    }

    fun updateQuickJsConfig(config: QuickJsConfig) {
        repository.providerStore.updateSettings { it.copy(quickJsConfig = config.normalized()) }
    }

    fun updateCurlConfig(config: CurlConfig) {
        repository.providerStore.updateSettings { it.copy(curlConfig = config.normalized()) }
    }

    fun updateWorkspaceConfig(config: WorkspaceConfig) {
        repository.providerStore.updateSettings { it.copy(workspaceConfig = config.normalized()) }
    }

    fun activeWebProvider(): WebProviderConfig? = repository.providerStore.activeWebProvider()

    fun selectWebProvider(providerId: String?) {
        repository.providerStore.setActiveWebProvider(providerId)
    }

    fun saveWebProvider(config: WebProviderConfig, setActive: Boolean? = null) {
        repository.providerStore.upsertWebProvider(config, activate = setActive)
    }

    fun deleteWebProvider(id: String) {
        repository.providerStore.deleteWebProvider(id)
    }

    suspend fun testWebSearch(config: WebProviderConfig): Result<WebSearchResponse> =
        repository.providerStore.testWebSearch(config)

    suspend fun testWebFetch(config: WebProviderConfig): Result<WebFetchResponse> =
        repository.providerStore.testWebFetch(config)

    fun effectiveSupportsTools(provider: ProviderConfig, model: ModelConfig): Boolean =
        repository.providerStore.effectiveSupportsTools(provider, model)

    fun saveProvider(provider: ProviderConfig) {
        repository.providerStore.upsertProvider(provider)
        if (repository.settings.value.lastProviderId == null && provider.models.isNotEmpty()) {
            repository.providerStore.updateSettings {
                it.copy(lastProviderId = provider.id, lastModelId = provider.models.first().id)
            }
        }
    }

    fun deleteProvider(providerId: String) {
        repository.providerStore.deleteProvider(providerId)
    }

    fun lookupCapabilities(
        modelId: String,
        providerBaseUrl: String? = null,
        providerName: String? = null,
    ): ModelCapabilities? = repository.providerStore.lookupCapabilities(modelId, providerBaseUrl, providerName)

    suspend fun fetchModels(provider: ProviderConfig): Result<List<DiscoveredModel>> =
        repository.providerStore.fetchModels(provider)

    suspend fun testModel(provider: ProviderConfig, modelId: String): Result<ModelTestResult> {
        val cleanedId = modelId.trim()
        if (cleanedId.isEmpty()) {
            return Result.failure(IllegalArgumentException("请先指定要测试的模型 ID"))
        }
        val model = provider.models.firstOrNull { it.id == cleanedId }
            ?: ModelConfig(
                id = cleanedId,
                capabilities = lookupCapabilities(cleanedId, provider.baseUrl, provider.name) ?: ModelCapabilities(),
            )
        return repository.providerStore.testModel(provider, model)
    }

    fun refreshModelRegistry() {
        if (_registryRefreshing.value) return
        scope.launch {
            _registryRefreshing.value = true
            try {
                val res = repository.providerStore.refreshModelRegistry()
                onStatusBanner(
                    res.fold(
                        onSuccess = { "已更新模型能力库（$it 条记录）" },
                        onFailure = { "更新失败：${it.message}" },
                    )
                )
            } finally {
                _registryRefreshing.value = false
            }
        }
    }

    fun checkAppUpdate(silent: Boolean = false) {
        if (_updateChecking.value) {
            if (!silent) {
                activeUpdateCheckSilent = false
                _updateCheckError.value = null
            }
            return
        }
        activeUpdateCheckSilent = silent
        scope.launch {
            _updateChecking.value = true
            if (!silent) {
                _updateCheckError.value = null
            }
            try {
                val res = repository.providerStore.checkAppUpdate(BuildConfig.VERSION_NAME)
                if (!activeUpdateCheckSilent) {
                    res.fold(
                        onSuccess = { check ->
                            onStatusBanner(
                                if (check.hasUpdate) {
                                    "发现新版本 v${check.latestRelease.versionName}"
                                } else {
                                    "当前已是最新版本（v${BuildConfig.VERSION_NAME}）"
                                }
                            )
                        },
                        onFailure = { err ->
                            _updateCheckError.value = err.message ?: "检查更新失败，请稍后重试"
                        },
                    )
                }
            } finally {
                _updateChecking.value = false
            }
        }
    }

    fun markUpdatePromptShown(version: String) = repository.providerStore.markUpdatePromptShown(version)

    fun setAutoCheckUpdatesEnabled(enabled: Boolean) {
        repository.providerStore.setAutoCheckUpdatesEnabled(enabled)
    }

    fun clearUpdateCheckError() {
        _updateCheckError.value = null
    }

    suspend fun exportBackupToUri(uri: Uri): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val stats = appContext.contentResolver.openOutputStream(uri, "wt")?.use { out ->
                repository.backupStore.exportBackupArchive(out)
            } ?: error("无法打开目标文件进行写入")
            val name = attachmentHelper.queryDisplayName(uri) ?: "备份文件"
            buildString {
                append("已导出至「$name」（${stats.conversationCount} 条会话")
                if (stats.mediaFileCount > 0) append("、${stats.mediaFileCount} 个附件")
                append("）")
                if (stats.skippedExternalCount > 0) {
                    append("，另有 ${stats.skippedExternalCount} 个旧外部链接未打包")
                }
            }
        }
    }

    suspend fun parseBackupFromUri(uri: Uri): Result<StagedBackup> = withContext(Dispatchers.IO) {
        val stageDir = File(appContext.cacheDir, "backup_import_stage")
        runCatching {
            appContext.contentResolver.openInputStream(uri)?.use { input ->
                repository.backupStore.stageImportBackup(input, stageDir).getOrThrow()
            } ?: error("无法读取所选文件")
        }
    }

    fun discardPendingBackup(staged: StagedBackup?) {
        if (staged?.stageDir == null) return
        scope.launch(Dispatchers.IO) {
            repository.backupStore.discardStagedBackup(staged)
        }
    }

    suspend fun applyImportedBackup(
        staged: StagedBackup,
        mode: BackupImportMode,
    ): BackupImportSummary = withContext(Dispatchers.IO) {
        if (mode == BackupImportMode.REPLACE) {
            onBeforeReplaceBackup()
        }
        val summary = repository.backupStore.applyStagedBackup(staged, mode)
        onAfterBackupApplied(mode)
        summary
    }

    fun resolveModelPricing(provider: ProviderConfig, model: ModelConfig): ModelPricing? =
        repository.usageStore.resolveModelPricing(provider, model)

    fun resolveMessageModelPricing(provider: ProviderConfig?, modelId: String?): ModelPricing? =
        repository.usageStore.resolveMessageModelPricing(provider, modelId)

    fun resolveWebProviderPricing(provider: WebProviderConfig): WebProviderPricing? =
        repository.usageStore.resolveWebProviderPricing(provider)

    fun updateModelPricing(providerId: String, modelId: String, pricing: ModelPricing?) {
        repository.providerStore.updateModelPricing(providerId, modelId, pricing)
    }

    fun updateWebProviderPricing(webProviderId: String, pricing: WebProviderPricing?) {
        repository.providerStore.updateWebProviderPricing(webProviderId, pricing)
    }

    fun updateUsageDisplaySettings(convertToCny: Boolean, usdToCnyRate: Double) {
        repository.providerStore.updateUsageDisplaySettings(convertToCny, usdToCnyRate)
    }

    fun clearUsageLedger() {
        repository.usageStore.clearUsageLedger()
    }

    suspend fun importAttachment(
        uri: Uri,
        deleteTempCacheFile: Boolean = false,
    ): AttachmentImportResult = attachmentHelper.importFromUri(
        uri = uri,
        // Keep unsent composer attachments in _draft until send/edit commits them to a conversation.
        conversationId = null,
        deleteSourceCacheFile = deleteTempCacheFile,
    )

    fun workspaceDirFor(conversationId: String?): File =
        repository.conversationStore.workspaceDirFor(conversationId)

    suspend fun listActiveWorkspaceFiles(): Pair<List<WorkspaceFileInfo>, WorkspaceUsageStats> =
        withContext(Dispatchers.IO) {
            val convId = activeConversationId.value
            repository.conversationStore.listWorkspaceFiles(convId) to repository.conversationStore.workspaceUsage(convId)
        }

    suspend fun importFileToActiveWorkspace(uri: Uri): AttachmentImportResult =
        attachmentHelper.importFromUri(
            uri = uri,
            conversationId = activeConversationId.value,
            deleteSourceCacheFile = false,
        ).also {
            if (it is AttachmentImportResult.Success) onBumpStorageRevision()
        }

    suspend fun deleteActiveWorkspaceFile(relativePath: String): Boolean =
        withContext(Dispatchers.IO) {
            repository.conversationStore.deleteWorkspaceFile(activeConversationId.value, relativePath).also { deleted ->
                if (deleted) onBumpStorageRevision()
            }
        }

    suspend fun scanStorageUsage(): StorageUsageSnapshot = withContext(Dispatchers.IO) {
        repository.conversationStore.scanStorageUsage(appCacheDir = appContext.cacheDir)
    }

    suspend fun loadConversationStorageDetail(
        conversationId: String,
    ): Triple<ConversationStorageItem, List<WorkspaceFileInfo>, WorkspaceUsageStats> =
        withContext(Dispatchers.IO) {
            val item = repository.conversationStore.scanConversationStorage(conversationId)
            val files = repository.conversationStore.listWorkspaceFiles(conversationId)
            val usage = repository.conversationStore.workspaceUsage(conversationId)
            Triple(item, files, usage)
        }

    suspend fun importFileToWorkspace(conversationId: String, uri: Uri): AttachmentImportResult =
        attachmentHelper.importFromUri(
            uri = uri,
            conversationId = conversationId,
            deleteSourceCacheFile = false,
        ).also {
            if (it is AttachmentImportResult.Success) onBumpStorageRevision()
        }

    suspend fun deleteWorkspaceFile(conversationId: String, relativePath: String): Boolean =
        withContext(Dispatchers.IO) {
            repository.conversationStore.deleteWorkspaceFile(conversationId, relativePath).also { deleted ->
                if (deleted) onBumpStorageRevision()
            }
        }

    suspend fun clearConversationWorkspace(conversationId: String): Int =
        withContext(Dispatchers.IO) {
            repository.conversationStore.clearConversationWorkspace(conversationId).also {
                onBumpStorageRevision()
            }
        }

    suspend fun clearConversationToolImages(conversationId: String) =
        withContext(Dispatchers.IO) {
            repository.conversationStore.clearConversationToolImages(conversationId)
            onBumpStorageRevision()
        }

    suspend fun pruneOrphanStorage(): OrphanPruneResult =
        withContext(Dispatchers.IO) {
            repository.conversationStore.pruneOrphanStorageDirs().also {
                onBumpStorageRevision()
            }
        }

    suspend fun clearAppCaches(): Long = withContext(Dispatchers.IO) {
        val before = repository.conversationStore.scanStorageUsage(appCacheDir = appContext.cacheDir).cacheBytes
        try {
            SingletonImageLoader.get(appContext).diskCache?.clear()
        } catch (_: Throwable) {
            // Best-effort Coil disk cache clear.
        }
        deleteChildrenQuietly(File(appContext.cacheDir, "image_cache"))
        deleteChildrenQuietly(File(appContext.cacheDir, "widget_snapshots"))
        deleteChildrenQuietly(File(appContext.cacheDir, "camera"))
        try {
            repository.connectorStore.clearConnectorCache()
        } catch (_: Throwable) {
            // Best-effort connector cache clear.
        }
        onBumpStorageRevision()
        val after = repository.conversationStore.scanStorageUsage(appCacheDir = appContext.cacheDir).cacheBytes
        (before - after).coerceAtLeast(0L)
    }

    private fun deleteChildrenQuietly(dir: File) {
        if (!dir.isDirectory) return
        dir.listFiles()?.forEach { child ->
            try {
                child.deleteRecursively()
            } catch (_: Throwable) {
                // Ignore individual cache delete failures.
            }
        }
    }
}
