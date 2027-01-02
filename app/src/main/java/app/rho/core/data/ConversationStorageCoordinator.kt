package app.rho.core.data

import app.rho.core.model.AppSettings
import app.rho.core.model.Attachment
import app.rho.core.model.BuiltInToolId
import app.rho.core.model.ChatMessage
import app.rho.core.model.Conversation
import app.rho.core.model.MessageRole
import app.rho.core.model.Modality
import app.rho.core.model.ToolImageRef
import app.rho.core.protocol.llm.ToolImageAttachment
import app.rho.core.protocol.tools.PdfToolDriver
import app.rho.core.protocol.workspace.WorkspaceFileInfo
import app.rho.core.protocol.workspace.WorkspaceFs
import app.rho.core.protocol.workspace.WorkspaceUsageStats
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Coordinates conversation list persistence, per-conversation workspaces, tool image storage,
 * user attachment storage, PDF probing, and local storage usage scanning/pruning.
 */
internal class ConversationStorageCoordinator(
    private val dataDir: File,
    private val cacheDir: File,
    private val store: JsonStore,
    private val persistence: PersistenceScheduler,
    private val pdfDriver: PdfToolDriver?,
    settingsProvider: () -> AppSettings,
) {
    private val conversationsSavePending = AtomicBoolean(false)
    private val conversationsDirty = AtomicBoolean(false)

    val toolImagesDir = File(dataDir, "tool_images")
    val userAttachmentsDir = File(dataDir, "attachments")
    val workspacesDir = File(dataDir, "workspaces")
    val toolImageStorage = ToolImageStorage(toolImagesDir)
    val userAttachmentStorage = UserAttachmentStorage(userAttachmentsDir)
    val workspaceStorage = SessionWorkspaceStorage(
        rootDir = workspacesDir,
        configProvider = { settingsProvider().workspaceConfig },
    )

    private val initialConversationsResult = loadNormalizedConversations()
    private val _conversations = MutableStateFlow(initialConversationsResult.first)
    val conversations: StateFlow<List<Conversation>> = _conversations.asStateFlow()

    fun persistInitialNormalizationIfNeeded() {
        if (initialConversationsResult.second) {
            persistence.schedule(conversationsSavePending) { store.saveConversations(_conversations.value) }
        }
    }

    fun flushConversationsIfDirty() {
        if (conversationsDirty.compareAndSet(true, false)) {
            persistence.schedule(conversationsSavePending) { store.saveConversations(_conversations.value) }
        }
    }

    fun upsertConversation(conversation: Conversation, persist: Boolean = true) {
        // Never persist empty placeholder conversations into the history list (except pinned rho agent).
        if (conversation.isEmpty && !conversation.isRhoAgent) return
        val withTitle = if (conversation.isRhoAgent) {
            conversation.copy(
                title = Conversation.RHO_AGENT_TITLE,
                isTitleCustom = true,
                enabledTools = conversation.enabledTools + BuiltInToolId.WORKSPACE,
            )
        } else if (!conversation.isTitleCustom && conversation.title == "新对话") {
            val firstUserMsg = conversation.activeMessages()
                .firstOrNull { it.role == MessageRole.USER }
            val autoTitle = firstUserMsg?.plainText
                ?.trim()
                ?.replace("\n", " ")
                ?.takeIf { it.isNotEmpty() }
                ?: firstUserMsg?.attachments
                    ?.firstOrNull { it.displayName.isNotBlank() }
                    ?.displayName
                    ?.trim()
                    ?.replace("\n", " ")
            if (!autoTitle.isNullOrEmpty()) {
                conversation.copy(title = autoTitle.take(28))
            } else {
                conversation
            }
        } else {
            conversation
        }
        _conversations.update { list ->
            val next = list.toMutableList()
            val idx = next.indexOfFirst { it.id == withTitle.id }
            if (idx >= 0) {
                next[idx] = withTitle
                val alreadyTopSorted = idx == 0 && (next.size <= 1 || withTitle.updatedAt >= next[1].updatedAt)
                if (alreadyTopSorted) next else next.sortedByDescending { it.updatedAt }
            } else {
                next.add(0, withTitle)
                val alreadyTopSorted = next.size <= 1 || withTitle.updatedAt >= next[1].updatedAt
                if (alreadyTopSorted) next else next.sortedByDescending { it.updatedAt }
            }
        }
        if (persist) {
            conversationsDirty.set(false)
            persistence.schedule(conversationsSavePending) { store.saveConversations(_conversations.value) }
        } else {
            conversationsDirty.set(true)
        }
    }

    fun deleteConversation(conversationId: String) {
        if (conversationId == Conversation.RHO_AGENT_ID) return
        _conversations.update { list ->
            list.filterNot { it.id == conversationId }
        }
        persistence.schedule(conversationsSavePending) { store.saveConversations(_conversations.value) }
        persistence.runOrLaunch {
            toolImageStorage.deleteConversationImages(conversationId)
            userAttachmentStorage.deleteConversationAttachments(conversationId)
            workspaceStorage.deleteConversationWorkspace(conversationId)
        }
    }

    fun replaceFromBackup(nextConversations: List<Conversation>) {
        _conversations.value = nextConversations
        conversationsDirty.set(false)
        persistence.schedule(conversationsSavePending) { store.saveConversations(_conversations.value) }
    }

    fun loadToolImageAttachment(ref: ToolImageRef): ToolImageAttachment? =
        toolImageStorage.loadAsAttachment(ref)

    fun workspaceDirFor(conversationId: String?): File =
        workspaceStorage.workspaceDirFor(conversationId)

    fun workspaceFsFor(conversationId: String?): WorkspaceFs =
        workspaceStorage.workspaceFsFor(conversationId)

    fun listWorkspaceFiles(conversationId: String?): List<WorkspaceFileInfo> =
        workspaceStorage.listFiles(conversationId)

    fun workspaceUsage(conversationId: String?): WorkspaceUsageStats =
        workspaceStorage.computeUsage(conversationId)

    fun deleteWorkspaceFile(conversationId: String?, relativePath: String): Boolean =
        runCatching { workspaceStorage.workspaceFsFor(conversationId).delete(relativePath, recursive = true, force = true) }
            .getOrDefault(false)

    fun clearConversationWorkspace(conversationId: String): Int {
        if (conversationId.isBlank()) return 0
        val count = workspaceStorage.computeUsage(conversationId).fileCount
        workspaceStorage.deleteConversationWorkspace(conversationId)
        return count
    }

    fun clearConversationToolImages(conversationId: String) {
        if (conversationId.isBlank()) return
        toolImageStorage.deleteConversationImages(conversationId)
    }

    fun scanStorageUsage(appCacheDir: File? = null): StorageUsageSnapshot =
        StorageUsageScanner.scan(
            dataDir = dataDir,
            appCacheDir = appCacheDir,
            connectorCacheDir = cacheDir,
            conversations = _conversations.value,
        )

    fun scanConversationStorage(conversationId: String): ConversationStorageItem =
        StorageUsageScanner.scanSingleConversation(
            dataDir = dataDir,
            conversationId = conversationId,
            conversation = _conversations.value.firstOrNull { it.id == conversationId },
        )

    fun pruneOrphanStorageDirs(): OrphanPruneResult =
        StorageUsageScanner.pruneOrphanStorageDirs(
            dataDir = dataDir,
            activeConversationIds = _conversations.value.mapTo(HashSet()) { it.id },
        )

    fun probePdfPageCount(pdfFile: File): Int? =
        runCatching { pdfDriver?.getInfo(pdfFile)?.pageCount }.getOrNull()

    fun saveWorkspaceUploadBytes(
        scopeId: String?,
        bytes: ByteArray,
        modality: Modality,
        displayName: String,
        mimeType: String,
        width: Int? = null,
        height: Int? = null,
        lineCount: Int? = null,
        pageCount: Int? = null,
        durationMs: Long? = null,
    ): Attachment? = workspaceStorage.saveUploadBytes(
        scopeId = scopeId,
        bytes = bytes,
        modality = modality,
        displayName = displayName,
        mimeType = mimeType,
        width = width,
        height = height,
        lineCount = lineCount,
        pageCount = pageCount,
        durationMs = durationMs,
    )

    fun saveUserAttachmentBytes(
        scopeId: String?,
        bytes: ByteArray,
        modality: Modality,
        displayName: String,
        mimeType: String,
    ): Attachment? = userAttachmentStorage.saveBytes(
        scopeId = scopeId,
        bytes = bytes,
        modality = modality,
        displayName = displayName,
        mimeType = mimeType,
    )

    fun promoteDraftAttachments(conversationId: String, attachments: List<Attachment>): List<Attachment> {
        val afterWorkspace = workspaceStorage.promoteDraftWorkspace(conversationId, attachments)
        return userAttachmentStorage.promoteDraftAttachments(conversationId, afterWorkspace)
    }

    fun readStoredAttachmentBytes(path: String): ByteArray? =
        userAttachmentStorage.readLocalBytes(path)

    fun readStoredAttachmentText(path: String): String? =
        userAttachmentStorage.readLocalText(path)

    private fun loadNormalizedConversations(): Pair<List<Conversation>, Boolean> {
        val loaded = store.loadConversations()
            .filter { !it.isEmpty || it.isRhoAgent }
            .sortedByDescending { it.updatedAt }
        var changed = false
        val normalized = loaded.map { conv ->
            var convChanged = false
            val nextNodes = LinkedHashMap<String, ChatMessage>(conv.nodes.size)
            conv.nodes.forEach { (id, msg) ->
                val fixed = msg.finalizeStaleStreamingState()
                if (fixed !== msg) convChanged = true
                nextNodes[id] = fixed
            }
            var nextConv = if (convChanged) conv.copy(nodes = nextNodes) else conv
            if (nextConv.isRhoAgent) {
                val enforcedTools = nextConv.enabledTools + BuiltInToolId.WORKSPACE
                if (nextConv.title != Conversation.RHO_AGENT_TITLE ||
                    !nextConv.isTitleCustom ||
                    enforcedTools != nextConv.enabledTools
                ) {
                    nextConv = nextConv.copy(
                        title = Conversation.RHO_AGENT_TITLE,
                        isTitleCustom = true,
                        enabledTools = enforcedTools,
                    )
                    convChanged = true
                }
            }
            if (convChanged) changed = true
            nextConv
        }
        return normalized to changed
    }
}
