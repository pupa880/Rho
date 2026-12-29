package app.rho.core.data

import app.rho.core.model.Conversation
import java.io.File

private val STORAGE_SAFE_SEGMENT_RE = Regex("""[^a-zA-Z0-9._-]""")
private val RESERVED_SCOPE_DIRS = setOf(
    SessionWorkspaceStorage.DRAFT_DIR,
    UserAttachmentStorage.DRAFT_DIR,
    "_unscoped",
)

data class ConversationStorageItem(
    val conversationId: String,
    val title: String,
    val isRhoAgent: Boolean,
    val existsInList: Boolean,
    val updatedAt: Long,
    val messageCount: Int,
    val messagesBytes: Long,
    val workspaceBytes: Long,
    val workspaceFileCount: Int,
    val legacyAttachmentsBytes: Long,
    val legacyAttachmentsFileCount: Int,
    val toolImagesBytes: Long,
    val toolImagesFileCount: Int,
) {
    val totalBytes: Long
        get() = messagesBytes + workspaceBytes + legacyAttachmentsBytes + toolImagesBytes

    val mediaAndFilesBytes: Long
        get() = workspaceBytes + legacyAttachmentsBytes + toolImagesBytes

    val totalFileCount: Int
        get() = workspaceFileCount + legacyAttachmentsFileCount + toolImagesFileCount
}

data class StorageUsageSnapshot(
    val scannedAtMs: Long,
    val conversations: List<ConversationStorageItem>,
    val orphanBytes: Long,
    val orphanFileCount: Int,
    val draftAndTempBytes: Long,
    val appDataBytes: Long,
    val imageCacheBytes: Long,
    val widgetSnapshotCacheBytes: Long,
    val connectorCacheBytes: Long,
    val otherCacheBytes: Long,
) {
    val conversationsTotalBytes: Long
        get() = conversations.sumOf { it.totalBytes }

    val conversationsMessagesBytes: Long
        get() = conversations.sumOf { it.messagesBytes }

    val conversationsWorkspaceBytes: Long
        get() = conversations.sumOf { it.workspaceBytes }

    val conversationsWorkspaceFileCount: Int
        get() = conversations.sumOf { it.workspaceFileCount }

    val conversationsAttachmentsAndImagesBytes: Long
        get() = conversations.sumOf { it.legacyAttachmentsBytes + it.toolImagesBytes }

    val cacheBytes: Long
        get() = imageCacheBytes + widgetSnapshotCacheBytes + connectorCacheBytes + otherCacheBytes

    val otherDataBytes: Long
        get() = appDataBytes + draftAndTempBytes + orphanBytes

    val totalAppBytes: Long
        get() = conversationsTotalBytes + otherDataBytes + cacheBytes
}

data class OrphanPruneResult(
    val deletedDirCount: Int,
    val deletedFileCount: Int,
    val freedBytes: Long,
)

private data class DirStats(
    val fileCount: Int = 0,
    val bytes: Long = 0L,
)

/**
 * Pure-Kotlin disk storage scanner under `filesDir/rho` and `cacheDir`.
 * Runs off the main thread (`Dispatchers.IO`) and keeps per-session breakdown consistent
 * with [SessionWorkspaceStorage], [UserAttachmentStorage], and [ToolImageStorage].
 */
object StorageUsageScanner {

    fun scan(
        dataDir: File,
        appCacheDir: File?,
        connectorCacheDir: File,
        conversations: List<Conversation>,
        nowMs: Long = System.currentTimeMillis(),
    ): StorageUsageSnapshot {
        val workspacesRoot = File(dataDir, "workspaces")
        val attachmentsRoot = File(dataDir, "attachments")
        val toolImagesRoot = File(dataDir, "tool_images")

        val convById = conversations.associateBy { it.id }
        val activeScopes = HashSet<String>(conversations.size + 1)
        val items = ArrayList<ConversationStorageItem>(conversations.size + 1)

        for (conv in conversations) {
            val scope = sanitizeScope(conv.id)
            activeScopes.add(scope)
            items.add(
                measureConversationItem(
                    conversationId = conv.id,
                    conversation = conv,
                    workspacesRoot = workspacesRoot,
                    attachmentsRoot = attachmentsRoot,
                    toolImagesRoot = toolImagesRoot,
                )
            )
        }

        // Always include rho agent so users can inspect and manage its workspace/memory files directly.
        if (Conversation.RHO_AGENT_ID !in convById) {
            val agentScope = sanitizeScope(Conversation.RHO_AGENT_ID)
            val wsDir = File(workspacesRoot, agentScope)
            val wsStats = measureSubtree(wsDir, skipHidden = true)
            val attStats = measureSubtree(File(attachmentsRoot, agentScope), skipHidden = false)
            val imgStats = measureSubtree(File(toolImagesRoot, agentScope), skipHidden = false)
            activeScopes.add(agentScope)
            items.add(
                ConversationStorageItem(
                    conversationId = Conversation.RHO_AGENT_ID,
                    title = Conversation.RHO_AGENT_TITLE,
                    isRhoAgent = true,
                    existsInList = true,
                    updatedAt = if (wsDir.exists()) wsDir.lastModified() else 0L,
                    messageCount = 0,
                    messagesBytes = 0L,
                    workspaceBytes = wsStats.bytes,
                    workspaceFileCount = wsStats.fileCount,
                    legacyAttachmentsBytes = attStats.bytes,
                    legacyAttachmentsFileCount = attStats.fileCount,
                    toolImagesBytes = imgStats.bytes,
                    toolImagesFileCount = imgStats.fileCount,
                )
            )
        }

        items.sortWith(
            compareByDescending<ConversationStorageItem> { it.totalBytes }
                .thenByDescending { it.updatedAt }
        )

        var orphanBytes = 0L
        var orphanFileCount = 0
        var draftAndTempBytes = 0L

        fun scanUnclaimedScopes(root: File, skipHidden: Boolean) {
            if (!root.isDirectory) return
            for (child in root.listFiles().orEmpty()) {
                if (child.isDirectory) {
                    val name = child.name
                    if (name in activeScopes) continue
                    val stats = measureSubtree(child, skipHidden = skipHidden)
                    if (name in RESERVED_SCOPE_DIRS) {
                        draftAndTempBytes += stats.bytes
                    } else {
                        orphanBytes += stats.bytes
                        orphanFileCount += stats.fileCount
                    }
                } else if (child.isFile) {
                    draftAndTempBytes += child.length()
                }
            }
        }

        scanUnclaimedScopes(workspacesRoot, skipHidden = true)
        scanUnclaimedScopes(attachmentsRoot, skipHidden = false)
        scanUnclaimedScopes(toolImagesRoot, skipHidden = false)

        val connectorCacheCanon = canonicalPathOrNull(connectorCacheDir)
        val dataDirExcluded = buildSet {
            add("conversations.json")
            add("conversations.json.tmp")
            add("workspaces")
            add("attachments")
            add("tool_images")
        }
        var appDataBytes = 0L
        if (dataDir.isDirectory) {
            for (child in dataDir.listFiles().orEmpty()) {
                if (child.name in dataDirExcluded) continue
                val childCanon = canonicalPathOrNull(child)
                if (connectorCacheCanon != null && childCanon == connectorCacheCanon) continue
                appDataBytes += measureSubtree(child, skipHidden = false).bytes
            }
        }

        val connectorCacheBytes = measureSubtree(connectorCacheDir, skipHidden = false).bytes
        var imageCacheBytes = 0L
        var widgetSnapshotCacheBytes = 0L
        var otherCacheBytes = 0L

        if (appCacheDir != null && appCacheDir.isDirectory) {
            for (child in appCacheDir.listFiles().orEmpty()) {
                val childCanon = canonicalPathOrNull(child)
                if (connectorCacheCanon != null && childCanon == connectorCacheCanon) continue
                val bytes = measureSubtree(child, skipHidden = false).bytes
                when (child.name) {
                    "image_cache" -> imageCacheBytes += bytes
                    "widget_snapshots" -> widgetSnapshotCacheBytes += bytes
                    else -> otherCacheBytes += bytes
                }
            }
        }

        return StorageUsageSnapshot(
            scannedAtMs = nowMs,
            conversations = items,
            orphanBytes = orphanBytes,
            orphanFileCount = orphanFileCount,
            draftAndTempBytes = draftAndTempBytes,
            appDataBytes = appDataBytes,
            imageCacheBytes = imageCacheBytes,
            widgetSnapshotCacheBytes = widgetSnapshotCacheBytes,
            connectorCacheBytes = connectorCacheBytes,
            otherCacheBytes = otherCacheBytes,
        )
    }

    fun scanSingleConversation(
        dataDir: File,
        conversationId: String,
        conversation: Conversation?,
    ): ConversationStorageItem = measureConversationItem(
        conversationId = conversationId,
        conversation = conversation,
        workspacesRoot = File(dataDir, "workspaces"),
        attachmentsRoot = File(dataDir, "attachments"),
        toolImagesRoot = File(dataDir, "tool_images"),
    )

    fun pruneOrphanStorageDirs(
        dataDir: File,
        activeConversationIds: Set<String>,
    ): OrphanPruneResult {
        val keepScopes = activeConversationIds.map(::sanitizeScope).toMutableSet()
        keepScopes.add(sanitizeScope(Conversation.RHO_AGENT_ID))
        keepScopes.addAll(RESERVED_SCOPE_DIRS)

        var deletedDirs = 0
        var deletedFiles = 0
        var freedBytes = 0L

        val roots = listOf(
            File(dataDir, "workspaces") to true,
            File(dataDir, "attachments") to false,
            File(dataDir, "tool_images") to false,
        )
        for ((root, skipHidden) in roots) {
            if (!root.isDirectory) continue
            for (child in root.listFiles().orEmpty()) {
                if (!child.isDirectory || child.name in keepScopes) continue
                val stats = measureSubtree(child, skipHidden = skipHidden)
                val deleted = runCatching { child.deleteRecursively() }.getOrDefault(false)
                if (deleted || !child.exists()) {
                    deletedDirs++
                    deletedFiles += stats.fileCount
                    freedBytes += stats.bytes
                }
            }
        }
        return OrphanPruneResult(
            deletedDirCount = deletedDirs,
            deletedFileCount = deletedFiles,
            freedBytes = freedBytes,
        )
    }

    private fun measureConversationItem(
        conversationId: String,
        conversation: Conversation?,
        workspacesRoot: File,
        attachmentsRoot: File,
        toolImagesRoot: File,
    ): ConversationStorageItem {
        val scope = sanitizeScope(conversationId)
        val wsStats = measureSubtree(File(workspacesRoot, scope), skipHidden = true)
        val attStats = measureSubtree(File(attachmentsRoot, scope), skipHidden = false)
        val imgStats = measureSubtree(File(toolImagesRoot, scope), skipHidden = false)
        val messagesBytes = if (conversation != null) {
            runCatching {
                JsonStore.CompactJson
                    .encodeToString(Conversation.serializer(), conversation)
                    .toByteArray(Charsets.UTF_8)
                    .size
                    .toLong()
            }.getOrDefault(0L)
        } else {
            0L
        }
        val isAgent = conversation?.isRhoAgent ?: (conversationId == Conversation.RHO_AGENT_ID)
        val title = conversation?.title?.ifBlank { "未命名会话" }
            ?: if (isAgent) Conversation.RHO_AGENT_TITLE else "已删除会话"
        return ConversationStorageItem(
            conversationId = conversationId,
            title = title,
            isRhoAgent = isAgent,
            existsInList = conversation != null,
            updatedAt = conversation?.updatedAt ?: File(workspacesRoot, scope).lastModified(),
            messageCount = conversation?.nodes?.size ?: 0,
            messagesBytes = messagesBytes,
            workspaceBytes = wsStats.bytes,
            workspaceFileCount = wsStats.fileCount,
            legacyAttachmentsBytes = attStats.bytes,
            legacyAttachmentsFileCount = attStats.fileCount,
            toolImagesBytes = imgStats.bytes,
            toolImagesFileCount = imgStats.fileCount,
        )
    }

    private fun measureSubtree(node: File, skipHidden: Boolean): DirStats {
        if (!node.exists()) return DirStats()
        if (node.isFile) {
            return if (skipHidden && node.name.startsWith(".")) DirStats() else DirStats(1, node.length())
        }
        var count = 0
        var bytes = 0L
        node.walkTopDown().forEach { f ->
            if (!f.isFile) return@forEach
            if (skipHidden && f.name.startsWith(".")) return@forEach
            count++
            bytes += f.length()
        }
        return DirStats(fileCount = count, bytes = bytes)
    }

    private fun canonicalPathOrNull(file: File): String? =
        runCatching { file.canonicalPath }.getOrNull()

    internal fun sanitizeScope(raw: String): String =
        raw.trim().replace(STORAGE_SAFE_SEGMENT_RE, "_").take(80).ifBlank { SessionWorkspaceStorage.DRAFT_DIR }
}
