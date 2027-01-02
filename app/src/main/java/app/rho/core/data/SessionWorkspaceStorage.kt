package app.rho.core.data

import app.rho.core.model.Attachment
import app.rho.core.model.Modality
import app.rho.core.model.WorkspaceConfig
import app.rho.core.protocol.workspace.WorkspaceFileInfo
import app.rho.core.protocol.workspace.WorkspaceFs
import app.rho.core.protocol.workspace.WorkspaceUsageStats
import java.io.File

private val WORKSPACE_SAFE_SCOPE_RE = Regex("""[^a-zA-Z0-9._-]""")
private val WORKSPACE_SAFE_FILENAME_RE = Regex("""[\\/:*?"<>|\u0000-\u001F]""")

/**
 * Manages per-conversation sandboxed workspace directories under `filesDir/rho/workspaces/<conversationId>/`.
 */
class SessionWorkspaceStorage(
    val rootDir: File,
    private val configProvider: () -> WorkspaceConfig = { WorkspaceConfig() },
) {
    fun workspaceDirFor(conversationId: String?): File {
        val dirName = sanitizeScope(conversationId)
        return File(rootDir, dirName)
    }

    fun workspaceFsFor(conversationId: String?): WorkspaceFs {
        val cfg = configProvider().normalized()
        return WorkspaceFs(
            rootDir = workspaceDirFor(conversationId),
            maxTotalBytes = cfg.maxTotalBytes,
            maxFileCount = cfg.maxFileCount,
            maxSingleWriteBytes = cfg.maxSingleWriteBytes,
        )
    }

    fun hasWorkspaceFiles(conversationId: String?): Boolean {
        val dir = workspaceDirFor(conversationId)
        if (!dir.isDirectory) return false
        return workspaceFsFor(conversationId).listAllFiles().isNotEmpty()
    }

    fun listFiles(conversationId: String?): List<WorkspaceFileInfo> =
        workspaceFsFor(conversationId).listAllFiles()

    fun computeUsage(conversationId: String?): WorkspaceUsageStats =
        workspaceFsFor(conversationId).computeUsage()

    /**
     * Saves user-uploaded bytes into `workspaces/<scope>/uploads/<cleanName>` with collision deduplication,
     * preserving human-readable filenames so the LLM and user see meaningful workspace paths.
     */
    fun saveUploadBytes(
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
    ): Attachment? {
        if (modality == Modality.IMAGE && bytes.isEmpty()) return null
        return runCatching {
            val fs = workspaceFsFor(scopeId)
            val uploadsDir = fs.mkdir(UPLOADS_DIR, parents = true)
            val uniqueName = allocateUniqueFileName(uploadsDir, sanitizeFileName(displayName, mimeType, modality))
            val relPath = "$UPLOADS_DIR/$uniqueName"
            val savedFile = fs.writeBytes(relPath, bytes)
            Attachment(
                modality = modality,
                displayName = displayName.ifBlank { uniqueName },
                mimeType = mimeType.ifBlank { WorkspaceFs.sniffMime(savedFile) },
                uri = savedFile.absolutePath,
                sizeBytes = bytes.size.toLong(),
                workspacePath = relPath,
                width = width,
                height = height,
                lineCount = lineCount,
                pageCount = pageCount,
                durationMs = durationMs,
            )
        }.getOrNull()
    }

    /**
     * Moves any files staged in `_draft/` (both attachments and pre-imported workspace files)
     * into [conversationId]'s workspace directory once the draft becomes a persisted conversation.
     */
    fun promoteDraftWorkspace(
        conversationId: String,
        attachments: List<Attachment>,
    ): List<Attachment> {
        if (conversationId.isBlank()) return attachments
        val draftDir = File(rootDir, DRAFT_DIR)
        val draftCanonical = runCatching { draftDir.canonicalFile }.getOrNull() ?: return attachments
        val draftPrefix = draftCanonical.path + File.separator
        val targetFs = workspaceFsFor(conversationId)

        val updatedAttachments = attachments.map { att ->
            if (att.uri.contains("://")) return@map att
            val source = File(att.uri)
            val sourceCanon = runCatching { source.canonicalPath }.getOrNull() ?: return@map att
            if (!sourceCanon.startsWith(draftPrefix) || !source.isFile) return@map att
            val rel = att.workspacePath?.takeIf { it.isNotBlank() }
                ?: sourceCanon.removePrefix(draftPrefix).replace(File.separatorChar, '/')
            runCatching {
                val targetFile = targetFs.resolve(rel)
                targetFile.parentFile?.mkdirs()
                val finalDest = if (targetFile.exists()) {
                    val parent = targetFile.parentFile ?: targetFs.rootDir
                    val unique = allocateUniqueFileName(parent, targetFile.name)
                    File(parent, unique)
                } else {
                    targetFile
                }
                if (!source.renameTo(finalDest)) {
                    source.copyTo(finalDest, overwrite = true)
                    source.delete()
                }
                att.copy(
                    uri = finalDest.absolutePath,
                    workspacePath = targetFs.toRelativePath(finalDest),
                )
            }.getOrDefault(att)
        }

        // Also promote any remaining files placed directly in `_draft/` (e.g. via Workspace panel before first send).
        if (draftDir.isDirectory) {
            runCatching {
                val draftFs = workspaceFsFor(null)
                for (info in draftFs.listAllFiles()) {
                    val src = draftFs.resolve(info.relativePath)
                    if (!src.isFile) continue
                    val dst = targetFs.resolve(info.relativePath)
                    dst.parentFile?.mkdirs()
                    val finalDest = if (dst.exists()) {
                        val parent = dst.parentFile ?: targetFs.rootDir
                        File(parent, allocateUniqueFileName(parent, dst.name))
                    } else {
                        dst
                    }
                    if (!src.renameTo(finalDest)) {
                        src.copyTo(finalDest, overwrite = true)
                        src.delete()
                    }
                }
                cleanEmptyDirs(draftDir)
            }
        }
        return updatedAttachments
    }

    fun deleteConversationWorkspace(conversationId: String) {
        runCatching {
            val dirName = sanitizeScope(conversationId)
            if (dirName == DRAFT_DIR) return@runCatching
            val dir = File(rootDir, dirName)
            if (dir.exists()) dir.deleteRecursively()
        }
    }

    fun clearDraftWorkspace() {
        runCatching {
            val draftDir = File(rootDir, DRAFT_DIR)
            if (draftDir.exists()) draftDir.deleteRecursively()
        }
    }

    private fun cleanEmptyDirs(dir: File) {
        val children = dir.listFiles().orEmpty()
        for (c in children) {
            if (c.isDirectory) cleanEmptyDirs(c)
        }
        if (dir != rootDir && dir.listFiles()?.isEmpty() == true) {
            dir.delete()
        }
    }

    private fun allocateUniqueFileName(dir: File, desiredName: String): String {
        val candidate = File(dir, desiredName)
        if (!candidate.exists()) return desiredName
        val dot = desiredName.lastIndexOf('.')
        val stem = if (dot > 0) desiredName.substring(0, dot) else desiredName
        val ext = if (dot > 0) desiredName.substring(dot) else ""
        var index = 2
        while (index < 10_000) {
            val next = "${stem}_${index}$ext"
            if (!File(dir, next).exists()) return next
            index++
        }
        return "${stem}_${System.currentTimeMillis()}$ext"
    }

    internal fun sanitizeFileName(displayName: String, mimeType: String, modality: Modality): String {
        val rawLeaf = displayName.trim().substringAfterLast('/').substringAfterLast('\\')
        val cleaned = rawLeaf
            .replace(WORKSPACE_SAFE_FILENAME_RE, "_")
            .replace(Regex("""\s+"""), "_")
            .trim('.', '_')
            .take(80)
        if (cleaned.isNotEmpty() && cleaned != "." && cleaned != "..") {
            return if ('.' in cleaned) cleaned else "$cleaned.${defaultExtension(mimeType, modality)}"
        }
        val base = if (modality == Modality.IMAGE) "image" else "file"
        return "$base.${defaultExtension(mimeType, modality)}"
    }

    private fun defaultExtension(mimeType: String, modality: Modality): String {
        val cleanMime = mimeType.lowercase().substringBefore(';').trim()
        return when (cleanMime) {
            "image/png" -> "png"
            "image/gif" -> "gif"
            "image/webp" -> "webp"
            "image/avif" -> "avif"
            "image/jpeg" -> "jpg"
            "application/pdf" -> "pdf"
            "video/mp4" -> "mp4"
            "video/webm" -> "webm"
            "video/quicktime" -> "mov"
            "text/markdown" -> "md"
            "application/json" -> "json"
            "text/csv" -> "csv"
            "text/html" -> "html"
            "text/xml", "application/xml" -> "xml"
            "application/zip" -> "zip"
            else -> if (modality == Modality.IMAGE) "jpg" else "bin"
        }
    }

    private fun sanitizeScope(raw: String?): String {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return DRAFT_DIR
        return trimmed.replace(WORKSPACE_SAFE_SCOPE_RE, "_").take(80).ifBlank { DRAFT_DIR }
    }

    companion object {
        const val DRAFT_DIR: String = "_draft"
        const val UPLOADS_DIR: String = "uploads"
    }
}
