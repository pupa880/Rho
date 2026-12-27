package app.rho.core.data

import app.rho.core.model.BackupExportStats
import app.rho.core.model.ContentBlock
import app.rho.core.model.RhoBackupData
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

private val UNSAFE_ARCHIVE_SEGMENT_RE = Regex("""[^a-zA-Z0-9._-]""")

data class StagedBackup(
    val data: RhoBackupData,
    val isArchive: Boolean,
    val mediaFileCount: Int,
    val stageDir: File? = null,
)

/**
 * Handles portable ZIP backup archives bundling `backup.json` together with local user attachments
 * (`attachments/...`) and tool-returned images (`tool_images/...`), while remaining backward-compatible
 * with legacy JSON-only backups.
 */
internal object BackupArchiveSupport {
    const val BACKUP_JSON_ENTRY = "backup.json"
    const val ATTACHMENTS_PREFIX = "attachments/"
    const val TOOL_IMAGES_PREFIX = "tool_images/"
    const val WORKSPACES_PREFIX = "workspaces/"
    const val BACKUP_URI_SCHEME = "backup://"

    private const val MAX_JSON_ENTRY_BYTES = 64L * 1024L * 1024L
    private const val MAX_MEDIA_ENTRY_BYTES = 64L * 1024L * 1024L
    private const val MAX_TOTAL_EXTRACTED_BYTES = 512L * 1024L * 1024L

    fun exportArchive(
        snapshot: RhoBackupData,
        outputStream: OutputStream,
        workspacesRoot: File? = null,
    ): BackupExportStats {
        val canonicalToEntry = LinkedHashMap<String, String>()
        val usedEntries = HashSet<String>()
        val entryToSource = LinkedHashMap<String, File>()
        var skippedExternal = 0

        val workspacesCanonicalPrefix = workspacesRoot
            ?.let { runCatching { it.canonicalPath + File.separator }.getOrNull() }

        fun registerExactEntry(file: File, entryName: String): String? {
            if (!file.isFile) return null
            val canonical = runCatching { file.canonicalPath }.getOrNull() ?: return null
            canonicalToEntry[canonical]?.let { return "$BACKUP_URI_SCHEME$it" }
            if (entryName in usedEntries) return "$BACKUP_URI_SCHEME$entryName"
            usedEntries.add(entryName)
            canonicalToEntry[canonical] = entryName
            entryToSource[entryName] = file
            return "$BACKUP_URI_SCHEME$entryName"
        }

        fun registerLocalFile(rawPath: String, rootPrefix: String, convId: String): String {
            if (rawPath.isBlank() || rawPath.contains("://")) {
                if (rawPath.isNotBlank()) skippedExternal++
                return rawPath
            }
            val file = File(rawPath)
            if (!file.isFile) return rawPath
            val canonical = runCatching { file.canonicalPath }.getOrNull() ?: return rawPath
            canonicalToEntry[canonical]?.let { existing ->
                return "$BACKUP_URI_SCHEME$existing"
            }
            if (workspacesCanonicalPrefix != null && canonical.startsWith(workspacesCanonicalPrefix)) {
                val relInsideWorkspaces = canonical.removePrefix(workspacesCanonicalPrefix)
                    .replace(File.separatorChar, '/')
                val normEntry = normalizeEntryName("$WORKSPACES_PREFIX$relInsideWorkspaces")
                if (normEntry != null) {
                    return registerExactEntry(file, normEntry) ?: rawPath
                }
            }
            val safeConv = sanitizeSegment(convId)
            val safeName = sanitizeSegment(file.name.ifBlank { UUID.randomUUID().toString() })
            var candidate = "$rootPrefix$safeConv/$safeName"
            if (candidate in usedEntries) {
                candidate = "$rootPrefix$safeConv/${UUID.randomUUID().toString().take(8)}_$safeName"
            }
            usedEntries.add(candidate)
            canonicalToEntry[canonical] = candidate
            entryToSource[candidate] = file
            return "$BACKUP_URI_SCHEME$candidate"
        }

        val rewrittenConversations = snapshot.conversations.map { conv ->
            val nextNodes = LinkedHashMap<String, app.rho.core.model.ChatMessage>(conv.nodes.size)
            conv.nodes.forEach { (id, msg) ->
                val nextAttachments = msg.attachments.map { att ->
                    val nextUri = registerLocalFile(att.uri, ATTACHMENTS_PREFIX, conv.id)
                    if (nextUri == att.uri) att else att.copy(uri = nextUri)
                }
                val nextBlocks = msg.blocks.map { blk ->
                    if (blk is ContentBlock.ToolCallBlock && blk.images.isNotEmpty()) {
                        val nextImages = blk.images.map { ref ->
                            val nextPath = registerLocalFile(ref.path, TOOL_IMAGES_PREFIX, conv.id)
                            if (nextPath == ref.path) ref else ref.copy(path = nextPath)
                        }
                        blk.copy(images = nextImages)
                    } else {
                        blk
                    }
                }
                nextNodes[id] = msg.copy(attachments = nextAttachments, blocks = nextBlocks)
            }
            // Also include all workspace files created in this conversation (even if not in attachments).
            if (workspacesRoot != null) {
                val safeConv = sanitizeSegment(conv.id)
                val convWsDir = File(workspacesRoot, safeConv)
                if (convWsDir.isDirectory) {
                    val convPrefix = runCatching { convWsDir.canonicalPath + File.separator }.getOrNull()
                    if (convPrefix != null) {
                        convWsDir.walkTopDown().forEach { f ->
                            if (f.isFile && !f.name.startsWith(".")) {
                                val canon = runCatching { f.canonicalPath }.getOrNull() ?: return@forEach
                                if (canon.startsWith(convPrefix)) {
                                    val rel = canon.removePrefix(convPrefix).replace(File.separatorChar, '/')
                                    val norm = normalizeEntryName("$WORKSPACES_PREFIX$safeConv/$rel")
                                    if (norm != null) registerExactEntry(f, norm)
                                }
                            }
                        }
                    }
                }
            }
            conv.copy(nodes = nextNodes)
        }

        val rewrittenSnapshot = snapshot.copy(conversations = rewrittenConversations)
        val jsonBytes = JsonStore.PrettyJson
            .encodeToString(RhoBackupData.serializer(), rewrittenSnapshot)
            .toByteArray(Charsets.UTF_8)

        ZipOutputStream(outputStream.buffered()).use { zos ->
            zos.setLevel(Deflater.DEFAULT_COMPRESSION)
            zos.putNextEntry(ZipEntry(BACKUP_JSON_ENTRY))
            zos.write(jsonBytes)
            zos.closeEntry()

            for ((entryName, sourceFile) in entryToSource) {
                zos.putNextEntry(ZipEntry(entryName))
                sourceFile.inputStream().buffered().use { input ->
                    input.copyTo(zos)
                }
                zos.closeEntry()
            }
            zos.finish()
        }

        return BackupExportStats(
            conversationCount = rewrittenConversations.count { !it.isEmpty },
            mediaFileCount = entryToSource.size,
            skippedExternalCount = skippedExternal,
        )
    }

    fun stageImport(
        inputStream: InputStream,
        stageDir: File,
        parseJson: (String) -> Result<RhoBackupData>,
    ): Result<StagedBackup> = runCatching {
        discardStageDir(stageDir)
        val buffered = BufferedInputStream(inputStream)
        val looksLikeZip = isZipStream(buffered)
        if (!looksLikeZip) {
            val raw = buffered.bufferedReader(Charsets.UTF_8).readText()
            val parsed = parseJson(raw).getOrThrow()
            return@runCatching StagedBackup(
                data = parsed,
                isArchive = false,
                mediaFileCount = 0,
                stageDir = null,
            )
        }

        if (!stageDir.exists() && !stageDir.mkdirs()) {
            error("无法创建临时解压目录")
        }
        val stageCanonicalPrefix = stageDir.canonicalPath + File.separator
        var backupJsonText: String? = null
        var extractedMediaCount = 0
        var totalExtractedBytes = 0L

        try {
            ZipInputStream(buffered).use { zis ->
                while (true) {
                    val entry = zis.nextEntry ?: break
                    val normalizedName = normalizeEntryName(entry.name)
                    if (entry.isDirectory || normalizedName == null) {
                        zis.closeEntry()
                        continue
                    }

                    when {
                        normalizedName == BACKUP_JSON_ENTRY -> {
                            val bytes = readCappedBytes(zis, MAX_JSON_ENTRY_BYTES, "backup.json 体积超过限制")
                            totalExtractedBytes += bytes.size
                            if (totalExtractedBytes > MAX_TOTAL_EXTRACTED_BYTES) {
                                error("备份解压总大小超过 512 MB 限制")
                            }
                            backupJsonText = bytes.toString(Charsets.UTF_8)
                        }

                        normalizedName.startsWith(ATTACHMENTS_PREFIX) ||
                            normalizedName.startsWith(TOOL_IMAGES_PREFIX) ||
                            normalizedName.startsWith(WORKSPACES_PREFIX) -> {
                            val dest = File(stageDir, normalizedName)
                            if (!dest.canonicalPath.startsWith(stageCanonicalPrefix)) {
                                error("备份包含非法文件路径：$normalizedName")
                            }
                            dest.parentFile?.mkdirs()
                            val written = copyCappedToFile(
                                input = zis,
                                dest = dest,
                                maxEntryBytes = MAX_MEDIA_ENTRY_BYTES,
                                remainingTotalBytes = MAX_TOTAL_EXTRACTED_BYTES - totalExtractedBytes,
                            )
                            totalExtractedBytes += written
                            extractedMediaCount++
                        }

                        else -> Unit
                    }
                    zis.closeEntry()
                }
            }
            val jsonText = backupJsonText ?: error("备份包中缺少 $BACKUP_JSON_ENTRY")
            val parsed = parseJson(jsonText).getOrThrow()
            StagedBackup(
                data = parsed,
                isArchive = true,
                mediaFileCount = extractedMediaCount,
                stageDir = stageDir,
            )
        } catch (t: Throwable) {
            discardStageDir(stageDir)
            throw t
        }
    }

    /**
     * Copies staged media referenced by [backup] into [attachmentsRoot] and [toolImagesRoot],
     * rewriting `backup://...` references to local absolute paths on the current device.
     */
    fun commitStagedMedia(
        backup: RhoBackupData,
        stageDir: File?,
        attachmentsRoot: File,
        toolImagesRoot: File,
        workspacesRoot: File? = null,
    ): Pair<RhoBackupData, Int> {
        if (stageDir == null || !stageDir.isDirectory) {
            return backup to 0
        }
        val stageCanonicalPrefix = runCatching { stageDir.canonicalPath + File.separator }.getOrNull()
            ?: return backup to 0
        val restoredPaths = HashMap<String, String>()
        var restoredCount = 0

        fun restoreEntry(rawRef: String, expectedPrefix: String, targetRoot: File): String {
            if (!rawRef.startsWith(BACKUP_URI_SCHEME)) return rawRef
            val relPath = rawRef.removePrefix(BACKUP_URI_SCHEME)
            val normalized = normalizeEntryName(relPath) ?: return rawRef
            if (!normalized.startsWith(expectedPrefix)) return rawRef
            restoredPaths[normalized]?.let { return it }

            val stagedFile = File(stageDir, normalized)
            val stagedCanonical = runCatching { stagedFile.canonicalPath }.getOrNull() ?: return rawRef
            if (!stagedCanonical.startsWith(stageCanonicalPrefix) || !stagedFile.isFile) return rawRef

            val subPath = normalized.removePrefix(expectedPrefix)
            val destFile = File(targetRoot, subPath)
            val rootCanonicalPrefix = runCatching { targetRoot.canonicalPath + File.separator }.getOrNull()
                ?: return rawRef
            val destCanonical = runCatching { destFile.canonicalPath }.getOrNull() ?: return rawRef
            if (!destCanonical.startsWith(rootCanonicalPrefix)) return rawRef

            return runCatching {
                destFile.parentFile?.mkdirs()
                val tmp = File(destFile.parentFile ?: targetRoot, "${destFile.name}.tmp")
                stagedFile.copyTo(tmp, overwrite = true)
                if (!tmp.renameTo(destFile)) {
                    tmp.copyTo(destFile, overwrite = true)
                    tmp.delete()
                }
                restoredPaths[normalized] = destFile.absolutePath
                restoredCount++
                destFile.absolutePath
            }.getOrDefault(rawRef)
        }

        val rewrittenConvs = backup.conversations.map { conv ->
            val nextNodes = LinkedHashMap<String, app.rho.core.model.ChatMessage>(conv.nodes.size)
            conv.nodes.forEach { (id, msg) ->
                val nextAttachments = msg.attachments.map { att ->
                    val nextUri = when {
                        workspacesRoot != null && att.uri.startsWith("$BACKUP_URI_SCHEME$WORKSPACES_PREFIX") ->
                            restoreEntry(att.uri, WORKSPACES_PREFIX, workspacesRoot)
                        else ->
                            restoreEntry(att.uri, ATTACHMENTS_PREFIX, attachmentsRoot)
                    }
                    if (nextUri == att.uri) att else att.copy(uri = nextUri)
                }
                val nextBlocks = msg.blocks.map { blk ->
                    if (blk is ContentBlock.ToolCallBlock && blk.images.isNotEmpty()) {
                        val nextImages = blk.images.map { ref ->
                            val nextPath = restoreEntry(ref.path, TOOL_IMAGES_PREFIX, toolImagesRoot)
                            if (nextPath == ref.path) ref else ref.copy(path = nextPath)
                        }
                        blk.copy(images = nextImages)
                    } else {
                        blk
                    }
                }
                nextNodes[id] = msg.copy(attachments = nextAttachments, blocks = nextBlocks)
            }
            conv.copy(nodes = nextNodes)
        }

        // Restore all remaining staged workspace files (including LLM-created files not attached to messages).
        if (workspacesRoot != null) {
            val stagedWorkspacesDir = File(stageDir, WORKSPACES_PREFIX.trimEnd('/'))
            if (stagedWorkspacesDir.isDirectory) {
                stagedWorkspacesDir.walkTopDown().forEach { f ->
                    if (!f.isFile) return@forEach
                    val canon = runCatching { f.canonicalPath }.getOrNull() ?: return@forEach
                    if (!canon.startsWith(stageCanonicalPrefix)) return@forEach
                    val entryRel = canon.removePrefix(stageCanonicalPrefix).replace(File.separatorChar, '/')
                    if (entryRel.startsWith(WORKSPACES_PREFIX) && entryRel !in restoredPaths) {
                        restoreEntry("$BACKUP_URI_SCHEME$entryRel", WORKSPACES_PREFIX, workspacesRoot)
                    }
                }
            }
        }

        return backup.copy(conversations = rewrittenConvs) to restoredCount
    }

    /** Deletes orphaned per-conversation directories under [rootDir] after a REPLACE import. */
    fun pruneOrphanConversationDirs(
        rootDir: File,
        keepConversationIds: Set<String>,
        preserveDirName: String? = null,
    ) {
        if (!rootDir.isDirectory) return
        val allowedNames = keepConversationIds.map { sanitizeSegment(it) }.toMutableSet()
        preserveDirName?.let { allowedNames.add(it) }
        rootDir.listFiles()?.forEach { child ->
            if (child.isDirectory && child.name !in allowedNames) {
                runCatching { child.deleteRecursively() }
            }
        }
    }

    fun discardStageDir(stageDir: File?) {
        if (stageDir != null && stageDir.exists()) {
            runCatching { stageDir.deleteRecursively() }
        }
    }

    private fun isZipStream(stream: BufferedInputStream): Boolean {
        stream.mark(4)
        val header = ByteArray(4)
        val read = stream.read(header)
        stream.reset()
        if (read < 4) return false
        val isLocalHeader = header[0] == 0x50.toByte() && header[1] == 0x4B.toByte() &&
            header[2] == 0x03.toByte() && header[3] == 0x04.toByte()
        val isEmptyArchive = header[0] == 0x50.toByte() && header[1] == 0x4B.toByte() &&
            header[2] == 0x05.toByte() && header[3] == 0x06.toByte()
        return isLocalHeader || isEmptyArchive
    }

    private fun normalizeEntryName(raw: String): String? {
        val cleaned = raw.replace('\\', '/').trim()
        if (cleaned.isEmpty() || cleaned.startsWith('/') || cleaned.contains(':')) return null
        val parts = cleaned.split('/')
        if (parts.any { it.isEmpty() || it == "." || it == ".." }) return null
        return parts.joinToString("/")
    }

    private fun readCappedBytes(input: InputStream, maxBytes: Long, errorMsg: String): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0L
        while (true) {
            val n = input.read(buf)
            if (n <= 0) break
            total += n
            if (total > maxBytes) error(errorMsg)
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    private fun copyCappedToFile(
        input: InputStream,
        dest: File,
        maxEntryBytes: Long,
        remainingTotalBytes: Long,
    ): Long {
        if (remainingTotalBytes <= 0L) error("备份解压总大小超过 512 MB 限制")
        var total = 0L
        val buf = ByteArray(8192)
        dest.outputStream().buffered().use { out ->
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                total += n
                if (total > maxEntryBytes) error("备份中单个附件超过 64 MB 限制")
                if (total > remainingTotalBytes) error("备份解压总大小超过 512 MB 限制")
                out.write(buf, 0, n)
            }
        }
        return total
    }

    private fun sanitizeSegment(raw: String): String =
        raw.replace(UNSAFE_ARCHIVE_SEGMENT_RE, "_").take(80).ifBlank { "item" }
}
