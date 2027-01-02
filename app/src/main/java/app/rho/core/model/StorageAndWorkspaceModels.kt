package app.rho.core.model

import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.util.Locale

sealed interface AttachmentImportResult {
    data class Success(val attachment: Attachment) : AttachmentImportResult
    data class Unsupported(val title: String, val message: String) : AttachmentImportResult
}

/** Metadata for a single file or directory inside a session workspace. */
data class WorkspaceFileInfo(
    /** Normalized workspace-relative path using `/` (e.g. `uploads/report.pdf`). */
    val relativePath: String,
    val name: String,
    val isDirectory: Boolean,
    val sizeBytes: Long,
    val lastModifiedMs: Long,
    val mimeType: String,
)

/** Aggregate usage stats for a conversation workspace. */
data class WorkspaceUsageStats(
    val fileCount: Int,
    val totalBytes: Long,
)

/** Optional media/document metadata captured when saving an uploaded workspace attachment. */
data class WorkspaceUploadMetadata(
    val width: Int? = null,
    val height: Int? = null,
    val lineCount: Int? = null,
    val pageCount: Int? = null,
    val durationMs: Long? = null,
)

enum class WorkspaceBrowserSort(val label: String) {
    SIZE_DESC("按大小"),
    TIME_DESC("按时间"),
    NAME_ASC("按名称"),
}

sealed interface WorkspaceBrowserEntry {
    val name: String
    val relativePath: String
    val sizeBytes: Long
    val lastModifiedMs: Long

    data class Directory(
        override val name: String,
        override val relativePath: String,
        val fileCount: Int,
        override val sizeBytes: Long,
        override val lastModifiedMs: Long,
    ) : WorkspaceBrowserEntry

    data class FileItem(
        val info: WorkspaceFileInfo,
    ) : WorkspaceBrowserEntry {
        override val name: String get() = info.name
        override val relativePath: String get() = info.relativePath
        override val sizeBytes: Long get() = info.sizeBytes
        override val lastModifiedMs: Long get() = info.lastModifiedMs
    }
}

data class WorkspaceDirectoryView(
    val currentDir: String,
    val entries: List<WorkspaceBrowserEntry>,
    val totalFileCount: Int,
    val totalBytes: Long,
)

data class BreadcrumbSegment(
    val label: String,
    val relativeDir: String,
)

/**
 * Pure-Kotlin hierarchical directory view built from a flat [WorkspaceFileInfo] snapshot so
 * browsing nested folders is instant (zero extra disk I/O) and consistent across sheets and screens.
 */
object WorkspaceBrowserSupport {

    fun normalizeDir(raw: String): String =
        raw.replace('\\', '/').trim().trim('/')

    fun parentDirOf(raw: String): String {
        val norm = normalizeDir(raw)
        if (norm.isEmpty()) return ""
        val idx = norm.lastIndexOf('/')
        return if (idx < 0) "" else norm.substring(0, idx)
    }

    fun breadcrumbsFor(currentDir: String): List<BreadcrumbSegment> {
        val norm = normalizeDir(currentDir)
        val out = ArrayList<BreadcrumbSegment>()
        out.add(BreadcrumbSegment(label = "根目录", relativeDir = ""))
        if (norm.isEmpty()) return out
        var acc = ""
        for (part in norm.split('/')) {
            if (part.isEmpty()) continue
            acc = if (acc.isEmpty()) part else "$acc/$part"
            out.add(BreadcrumbSegment(label = part, relativeDir = acc))
        }
        return out
    }

    /**
     * Resolves the nearest existing ancestor directory for [requestedDir] given [allFiles],
     * stepping up automatically if the user deleted the last file inside a nested directory.
     */
    fun resolveExistingDir(allFiles: List<WorkspaceFileInfo>, requestedDir: String): String {
        var dir = normalizeDir(requestedDir)
        while (dir.isNotEmpty()) {
            val prefix = "$dir/"
            if (allFiles.any { it.relativePath.startsWith(prefix) }) {
                return dir
            }
            dir = parentDirOf(dir)
        }
        return ""
    }

    fun buildDirectoryView(
        allFiles: List<WorkspaceFileInfo>,
        requestedDir: String,
        sort: WorkspaceBrowserSort = WorkspaceBrowserSort.NAME_ASC,
    ): WorkspaceDirectoryView {
        val currentDir = resolveExistingDir(allFiles, requestedDir)
        val prefix = if (currentDir.isEmpty()) "" else "$currentDir/"

        class DirAcc(
            var fileCount: Int = 0,
            var totalBytes: Long = 0L,
            var lastModifiedMs: Long = 0L,
        )

        val dirMap = LinkedHashMap<String, DirAcc>()
        val directFiles = ArrayList<WorkspaceBrowserEntry.FileItem>()
        var totalFilesHere = 0
        var totalBytesHere = 0L

        for (file in allFiles) {
            val rel = file.relativePath.trimStart('/')
            if (prefix.isNotEmpty() && !rel.startsWith(prefix)) continue
            val remainder = rel.removePrefix(prefix)
            if (remainder.isEmpty()) continue

            totalFilesHere++
            totalBytesHere += file.sizeBytes

            val slashIdx = remainder.indexOf('/')
            if (slashIdx < 0) {
                directFiles.add(WorkspaceBrowserEntry.FileItem(file))
            } else {
                val childDirName = remainder.substring(0, slashIdx)
                val acc = dirMap.getOrPut(childDirName) { DirAcc() }
                acc.fileCount++
                acc.totalBytes += file.sizeBytes
                if (file.lastModifiedMs > acc.lastModifiedMs) {
                    acc.lastModifiedMs = file.lastModifiedMs
                }
            }
        }

        val dirs = dirMap.map { (name, acc) ->
            val relPath = if (currentDir.isEmpty()) name else "$currentDir/$name"
            WorkspaceBrowserEntry.Directory(
                name = name,
                relativePath = relPath,
                fileCount = acc.fileCount,
                sizeBytes = acc.totalBytes,
                lastModifiedMs = acc.lastModifiedMs,
            )
        }

        val comparator = when (sort) {
            WorkspaceBrowserSort.SIZE_DESC -> compareByDescending<WorkspaceBrowserEntry> { it.sizeBytes }
                .thenBy { it.name.lowercase() }
            WorkspaceBrowserSort.TIME_DESC -> compareByDescending<WorkspaceBrowserEntry> { it.lastModifiedMs }
                .thenBy { it.name.lowercase() }
            WorkspaceBrowserSort.NAME_ASC -> compareBy<WorkspaceBrowserEntry> { it.name.lowercase() }
        }

        val sortedEntries = ArrayList<WorkspaceBrowserEntry>(dirs.size + directFiles.size).apply {
            addAll(dirs.sortedWith(comparator))
            addAll(directFiles.sortedWith(comparator))
        }

        return WorkspaceDirectoryView(
            currentDir = currentDir,
            entries = sortedEntries,
            totalFileCount = totalFilesHere,
            totalBytes = totalBytesHere,
        )
    }
}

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

fun formatHumanSize(bytes: Long): String = when {
    bytes < 1024L -> "$bytes B"
    bytes < 1024L * 1024L -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
    bytes < 1024L * 1024L * 1024L -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
    else -> String.format(Locale.US, "%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0))
}

fun isLikelyBinaryBytes(bytes: ByteArray): Boolean {
    if (bytes.isEmpty()) return false
    val sample = minOf(bytes.size, 8192)
    var controlCount = 0
    for (i in 0 until sample) {
        val b = bytes[i].toInt() and 0xFF
        if (b == 0) return true
        if (b < 0x20 && b != 0x09 && b != 0x0A && b != 0x0D && b != 0x0C) {
            controlCount++
        }
    }
    return controlCount.toDouble() / sample > 0.15
}

fun decodeStrictUtf8OrNull(bytes: ByteArray): String? {
    if (isLikelyBinaryBytes(bytes)) return null
    return runCatching {
        val decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        decoder.decode(ByteBuffer.wrap(bytes)).toString().removePrefix("\uFEFF")
    }.getOrNull()
}
