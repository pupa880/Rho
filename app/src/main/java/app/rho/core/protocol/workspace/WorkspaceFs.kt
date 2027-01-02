package app.rho.core.protocol.workspace

import app.rho.core.model.WorkspaceFileInfo
import app.rho.core.model.WorkspaceUsageStats
import app.rho.core.model.formatHumanSize as formatHumanSizeCore
import app.rho.shell.core.VirtualFileInfo
import app.rho.shell.core.VirtualFs
import java.io.File
import java.io.IOException
import java.io.InputStream

/**
 * Sandboxed per-conversation virtual filesystem rooted strictly at [rootDir],
 * delegating path resolution, quota enforcement, and MIME/text detection to `:shell-core` [VirtualFs].
 */
class WorkspaceFs(
    val rootDir: File,
    val maxTotalBytes: Long = DEFAULT_MAX_TOTAL_BYTES,
    val maxFileCount: Int = DEFAULT_MAX_FILE_COUNT,
    val maxSingleWriteBytes: Long = DEFAULT_MAX_SINGLE_WRITE_BYTES,
) {
    private val delegate: VirtualFs = VirtualFs(
        rootDir = rootDir,
        maxFileBytes = maxSingleWriteBytes,
        maxTotalBytes = maxTotalBytes,
        maxFileCount = maxFileCount,
        enabled = true,
    )

    /** Returns the underlying `:shell-core` [VirtualFs] sharing the same root and quotas. */
    fun toShellVirtualFs(): VirtualFs = delegate

    fun resolve(rawPath: String, cwdRelative: String = ""): File =
        delegate.resolve(rawPath, cwdRelative)

    fun toRelativePath(file: File): String =
        delegate.toRelativePath(file)

    fun readBytes(rawPath: String, cwdRelative: String = "", maxBytes: Long = maxSingleWriteBytes): ByteArray =
        delegate.readBytes(rawPath, cwdRelative, maxBytes)

    fun readText(rawPath: String, cwdRelative: String = "", maxBytes: Long = maxSingleWriteBytes): String =
        delegate.readText(rawPath, cwdRelative, maxBytes)

    fun writeBytes(
        rawPath: String,
        bytes: ByteArray,
        cwdRelative: String = "",
        append: Boolean = false,
    ): File = delegate.writeBytes(rawPath, bytes, cwdRelative, append)

    fun writeText(
        rawPath: String,
        text: String,
        cwdRelative: String = "",
        append: Boolean = false,
    ): File = delegate.writeText(rawPath, text, cwdRelative, append)

    /**
     * Streams [input] directly into a workspace temp file and atomically commits it to [rawPath],
     * enforcing [maxBytes] (clamped to [maxSingleWriteBytes]) and workspace quota limits without
     * buffering the entire payload in memory.
     */
    fun writeStream(
        rawPath: String,
        input: InputStream,
        expectedContentLength: Long = -1L,
        cwdRelative: String = "",
        maxBytes: Long = maxSingleWriteBytes,
    ): Pair<File, Long> {
        val target = delegate.resolve(rawPath, cwdRelative)
        val rootCanonical = rootDir.canonicalFile
        if (target.canonicalFile.path == rootCanonical.path) {
            throw IllegalArgumentException("Cannot write to workspace root directory.")
        }
        if (target.isDirectory) {
            throw IllegalArgumentException("Cannot write to directory: `$rawPath`.")
        }
        val effectiveMaxBytes = minOf(maxBytes, maxSingleWriteBytes)
        val existingSize = if (target.isFile) target.length() else 0L
        val usage = computeUsage()
        val deltaFiles = if (target.isFile) 0 else 1
        if (usage.fileCount + deltaFiles > maxFileCount) {
            throw IllegalStateException("Workspace file count limit exceeded (max $maxFileCount files).")
        }
        val allowedByQuota = (maxTotalBytes - (usage.totalBytes - existingSize)).coerceAtLeast(0L)
        if (expectedContentLength > effectiveMaxBytes) {
            throw WorkspaceSizeLimitException(
                "Download exceeds limit (${formatHumanSizeCore(effectiveMaxBytes)}).",
            )
        }
        if (expectedContentLength > allowedByQuota) {
            throw IllegalStateException(
                "Workspace quota exceeded (limit ${formatHumanSizeCore(maxTotalBytes)}).",
            )
        }

        val parent = target.parentFile
        if (parent != null && !parent.exists() && !parent.mkdirs() && !parent.isDirectory) {
            throw IOException("Failed to create parent directory for `$rawPath`.")
        }
        val tmp = File(parent ?: rootCanonical, ".${target.name}.${System.nanoTime()}.tmp")
        var total = 0L
        val buf = ByteArray(16 * 1024)
        try {
            tmp.outputStream().use { out ->
                while (true) {
                    val n = input.read(buf)
                    if (n == -1) break
                    if (n == 0) continue
                    total += n
                    if (total > effectiveMaxBytes) {
                        throw WorkspaceSizeLimitException(
                            "Download exceeds limit (${formatHumanSizeCore(effectiveMaxBytes)}).",
                        )
                    }
                    if (total > allowedByQuota) {
                        throw IllegalStateException(
                            "Workspace quota exceeded (limit ${formatHumanSizeCore(maxTotalBytes)}).",
                        )
                    }
                    out.write(buf, 0, n)
                }
            }
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
            return target to total
        } catch (t: Throwable) {
            tmp.delete()
            throw t
        }
    }

    fun mkdir(rawPath: String, cwdRelative: String = "", parents: Boolean = false): File =
        delegate.mkdir(rawPath, cwdRelative, parents)

    fun delete(rawPath: String, cwdRelative: String = "", recursive: Boolean = false, force: Boolean = false): Boolean =
        delegate.delete(rawPath, cwdRelative, recursive, force)

    fun listEntries(dirPath: String = "", cwdRelative: String = "", includeHidden: Boolean = false): List<WorkspaceFileInfo> {
        if (!rootDir.exists()) return emptyList()
        return delegate.listEntries(dirPath, cwdRelative, includeHidden).map(::toWorkspaceFileInfo)
    }

    fun listAllFiles(includeHidden: Boolean = false): List<WorkspaceFileInfo> =
        delegate.listAllFiles(includeHidden).map(::toWorkspaceFileInfo)

    fun stat(rawPath: String, cwdRelative: String = ""): WorkspaceFileInfo =
        toWorkspaceFileInfo(delegate.stat(rawPath, cwdRelative))

    fun computeUsage(): WorkspaceUsageStats {
        val (fileCount, totalBytes) = delegate.computeUsage(excludeHidden = true)
        return WorkspaceUsageStats(fileCount = fileCount, totalBytes = totalBytes)
    }

    private fun toWorkspaceFileInfo(info: VirtualFileInfo): WorkspaceFileInfo = WorkspaceFileInfo(
        relativePath = info.relativePath,
        name = info.name,
        isDirectory = info.isDirectory,
        sizeBytes = info.sizeBytes,
        lastModifiedMs = info.lastModifiedMs,
        mimeType = info.mimeType,
    )

    companion object {
        const val WORKSPACE_URI_SCHEME: String = "workspace://"
        const val DEFAULT_MAX_TOTAL_BYTES: Long = 200L * 1024L * 1024L
        const val DEFAULT_MAX_FILE_COUNT: Int = 500
        const val DEFAULT_MAX_SINGLE_WRITE_BYTES: Long = 50L * 1024L * 1024L

        fun formatHumanSize(bytes: Long): String = formatHumanSizeCore(bytes)

        fun isLikelyBinary(bytes: ByteArray): Boolean = VirtualFs.isLikelyBinary(bytes)

        fun sniffMime(file: File): String = VirtualFs.sniffMime(file)

        fun sniffMimeFromBytes(bytes: ByteArray, fileName: String = ""): String =
            VirtualFs.sniffMimeFromBytes(bytes, fileName)
    }
}

class WorkspaceSizeLimitException(message: String) : IllegalArgumentException(message)
