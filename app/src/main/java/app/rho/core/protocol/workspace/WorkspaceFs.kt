package app.rho.core.protocol.workspace

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction

/**
 * Metadata for a single file or directory inside a session workspace.
 */
data class WorkspaceFileInfo(
    /** Normalized workspace-relative path using `/` (e.g. `uploads/report.pdf`). */
    val relativePath: String,
    val name: String,
    val isDirectory: Boolean,
    val sizeBytes: Long,
    val lastModifiedMs: Long,
    val mimeType: String,
)

/**
 * Aggregate usage stats for a conversation workspace.
 */
data class WorkspaceUsageStats(
    val fileCount: Int,
    val totalBytes: Long,
)

/**
 * Sandboxed per-conversation virtual filesystem rooted strictly at [rootDir].
 *
 * Both relative paths (`uploads/a.png`, `./a.png`) and virtual absolute paths (`/uploads/a.png`)
 * resolve inside [rootDir]. Path traversal (`..`), symlink escapes, and host paths outside
 * [rootDir] are rejected with [SecurityException].
 */
class WorkspaceFs(
    val rootDir: File,
    val maxTotalBytes: Long = DEFAULT_MAX_TOTAL_BYTES,
    val maxFileCount: Int = DEFAULT_MAX_FILE_COUNT,
    val maxSingleWriteBytes: Long = DEFAULT_MAX_SINGLE_WRITE_BYTES,
) {
    private val rootCanonical: File by lazy {
        if (!rootDir.exists()) rootDir.mkdirs()
        rootDir.canonicalFile
    }

    private val rootCanonicalPrefix: String by lazy {
        val base = rootCanonical.path
        if (base.endsWith(File.separatorChar)) base else base + File.separatorChar
    }

    fun ensureRootExists() {
        if (!rootDir.exists()) rootDir.mkdirs()
    }

    /** Creates a `:shell-core` [app.rho.shell.core.VirtualFs] view sharing the same root and quotas. */
    fun toShellVirtualFs(): app.rho.shell.core.VirtualFs =
        app.rho.shell.core.VirtualFs(
            rootDir = rootDir,
            maxFileBytes = maxSingleWriteBytes,
            maxTotalBytes = maxTotalBytes,
            maxFileCount = maxFileCount,
            enabled = true,
        )

    /**
     * Resolves [rawPath] relative to [cwdRelative] (workspace-relative directory, `""` for root)
     * and enforces that the resulting file lies strictly within [rootDir].
     */
    fun resolve(rawPath: String, cwdRelative: String = ""): File {
        val trimmed = rawPath.trim()
        if (trimmed.isEmpty()) {
            return resolveNormalizedRelative(normalizeSegments(cwdRelative))
        }
        val cleaned = trimmed.replace('\\', '/')
        // Strip optional workspace:// prefix if passed by callers.
        val withoutScheme = if (cleaned.startsWith(WORKSPACE_URI_SCHEME, ignoreCase = true)) {
            cleaned.substring(WORKSPACE_URI_SCHEME.length).trimStart('/')
        } else {
            cleaned
        }
        if (withoutScheme.contains('\u0000')) {
            throw SecurityException("Path contains NUL character.")
        }
        // Reject explicit non-workspace URI schemes (e.g. file://, content://, http://).
        val schemeIdx = withoutScheme.indexOf("://")
        if (schemeIdx > 0) {
            throw SecurityException("External URI schemes are not permitted in workspace paths.")
        }

        val isVirtualAbsolute = withoutScheme.startsWith("/")
        val baseSegments = if (isVirtualAbsolute) {
            ArrayList()
        } else {
            ArrayList(normalizeSegments(cwdRelative))
        }

        for (seg in withoutScheme.split('/')) {
            when (seg) {
                "", "." -> Unit
                ".." -> {
                    if (baseSegments.isEmpty()) {
                        throw SecurityException("Path escapes workspace root: `$rawPath`.")
                    }
                    baseSegments.removeAt(baseSegments.lastIndex)
                }
                else -> baseSegments.add(seg)
            }
        }
        return resolveNormalizedRelative(baseSegments)
    }

    private fun resolveNormalizedRelative(segments: List<String>): File {
        ensureRootExists()
        var current = rootCanonical
        for (seg in segments) {
            current = File(current, seg)
        }
        verifyInsideSandbox(current)
        return current
    }

    private fun verifyInsideSandbox(target: File) {
        val canonical = try {
            target.canonicalFile
        } catch (e: IOException) {
            throw SecurityException("Cannot resolve workspace path: ${e.message}")
        }
        val path = canonical.path
        if (path == rootCanonical.path) return
        if (!path.startsWith(rootCanonicalPrefix)) {
            throw SecurityException("Path escapes workspace sandbox.")
        }
        // Also verify nearest existing parent to block symlink traversal into host directories.
        var ancestor = target.parentFile
        while (ancestor != null && !ancestor.exists()) {
            ancestor = ancestor.parentFile
        }
        if (ancestor != null) {
            val ancestorCanon = ancestor.canonicalFile.path
            if (ancestorCanon != rootCanonical.path && !ancestorCanon.startsWith(rootCanonicalPrefix)) {
                throw SecurityException("Path parent escapes workspace sandbox.")
            }
        }
    }

    /** Returns normalized workspace-relative path (`""` for root, `"uploads/a.png"` for children). */
    fun toRelativePath(file: File): String {
        verifyInsideSandbox(file)
        val canon = file.canonicalFile.path
        if (canon == rootCanonical.path) return ""
        return canon.removePrefix(rootCanonicalPrefix).replace(File.separatorChar, '/')
    }

    fun formatVirtualPwd(cwdRelative: String): String {
        val norm = normalizeSegments(cwdRelative)
        return if (norm.isEmpty()) "/" else "/" + norm.joinToString("/")
    }

    fun readBytes(rawPath: String, cwdRelative: String = "", maxBytes: Long = maxSingleWriteBytes): ByteArray {
        val file = resolve(rawPath, cwdRelative)
        if (!file.exists()) throw NoSuchFileException(file, reason = "File not found: `$rawPath`.")
        if (file.isDirectory) throw IllegalArgumentException("Path is a directory: `$rawPath`.")
        val len = file.length()
        if (len > maxBytes) {
            throw IllegalArgumentException("File `$rawPath` (${formatHumanSize(len)}) exceeds limit (${formatHumanSize(maxBytes)}).")
        }
        return file.readBytes()
    }

    fun readText(rawPath: String, cwdRelative: String = "", maxBytes: Long = maxSingleWriteBytes): String {
        val bytes = readBytes(rawPath, cwdRelative, maxBytes)
        return decodeUtf8OrThrow(bytes, rawPath)
    }

    fun writeBytes(
        rawPath: String,
        bytes: ByteArray,
        cwdRelative: String = "",
        append: Boolean = false,
    ): File {
        val target = resolve(rawPath, cwdRelative)
        if (target == rootCanonical) {
            throw IllegalArgumentException("Cannot write to workspace root directory.")
        }
        if (target.isDirectory) {
            throw IllegalArgumentException("Cannot write to directory: `$rawPath`.")
        }
        val existingSize = if (target.isFile) target.length() else 0L
        val nextFileSize = if (append) existingSize + bytes.size else bytes.size.toLong()
        if (nextFileSize > maxSingleWriteBytes) {
            throw IllegalArgumentException(
                "File `$rawPath` would exceed single-file limit (${formatHumanSize(maxSingleWriteBytes)}).",
            )
        }
        val usage = computeUsage()
        val deltaBytes = nextFileSize - existingSize
        val deltaFiles = if (target.isFile) 0 else 1
        if (usage.totalBytes + deltaBytes > maxTotalBytes) {
            throw IllegalStateException(
                "Workspace quota exceeded (limit ${formatHumanSize(maxTotalBytes)}).",
            )
        }
        if (usage.fileCount + deltaFiles > maxFileCount) {
            throw IllegalStateException("Workspace file count limit exceeded (max $maxFileCount files).")
        }

        val parent = target.parentFile
        if (parent != null && !parent.exists()) {
            verifyInsideSandbox(parent)
            if (!parent.mkdirs() && !parent.isDirectory) {
                throw IOException("Failed to create parent directory for `$rawPath`.")
            }
        }
        if (append && target.isFile) {
            target.appendBytes(bytes)
        } else {
            val tmp = File(target.parentFile ?: rootCanonical, ".${target.name}.tmp")
            tmp.writeBytes(bytes)
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
        }
        return target
    }

    fun writeText(
        rawPath: String,
        text: String,
        cwdRelative: String = "",
        append: Boolean = false,
    ): File = writeBytes(rawPath, text.toByteArray(Charsets.UTF_8), cwdRelative, append)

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
        val target = resolve(rawPath, cwdRelative)
        if (target == rootCanonical) {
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
                "Download exceeds limit (${formatHumanSize(effectiveMaxBytes)}).",
            )
        }
        if (expectedContentLength > allowedByQuota) {
            throw IllegalStateException(
                "Workspace quota exceeded (limit ${formatHumanSize(maxTotalBytes)}).",
            )
        }

        val parent = target.parentFile
        if (parent != null && !parent.exists()) {
            verifyInsideSandbox(parent)
            if (!parent.mkdirs() && !parent.isDirectory) {
                throw IOException("Failed to create parent directory for `$rawPath`.")
            }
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
                            "Download exceeds limit (${formatHumanSize(effectiveMaxBytes)}).",
                        )
                    }
                    if (total > allowedByQuota) {
                        throw IllegalStateException(
                            "Workspace quota exceeded (limit ${formatHumanSize(maxTotalBytes)}).",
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

    fun mkdir(rawPath: String, cwdRelative: String = "", parents: Boolean = false): File {
        val target = resolve(rawPath, cwdRelative)
        if (target.isDirectory) {
            if (!parents) throw IllegalArgumentException("Directory already exists: `$rawPath`.")
            return target
        }
        if (target.isFile) {
            throw IllegalArgumentException("A file already exists at `$rawPath`.")
        }
        val ok = if (parents) target.mkdirs() else target.mkdir()
        if (!ok && !target.isDirectory) {
            throw IOException("Cannot create directory `$rawPath` (use -p for nested directories).")
        }
        return target
    }

    fun delete(rawPath: String, cwdRelative: String = "", recursive: Boolean = false, force: Boolean = false): Boolean {
        val target = resolve(rawPath, cwdRelative)
        if (target == rootCanonical) {
            throw SecurityException("Cannot remove workspace root directory.")
        }
        if (!target.exists()) {
            if (force) return false
            throw NoSuchFileException(target, reason = "No such file or directory: `$rawPath`.")
        }
        if (target.isDirectory && !recursive) {
            val hasChildren = target.listFiles()?.isNotEmpty() == true
            if (hasChildren) {
                throw IllegalArgumentException("`$rawPath` is a non-empty directory (pass -r to remove recursively).")
            }
        }
        return if (target.isDirectory) target.deleteRecursively() else target.delete()
    }

    fun copy(srcPath: String, dstPath: String, cwdRelative: String = "", recursive: Boolean = false): File {
        val src = resolve(srcPath, cwdRelative)
        if (!src.exists()) throw NoSuchFileException(src, reason = "No such file or directory: `$srcPath`.")
        val rawDst = resolve(dstPath, cwdRelative)
        val dst = if (rawDst.isDirectory && src != rawDst) File(rawDst, src.name) else rawDst
        verifyInsideSandbox(dst)
        if (src.canonicalPath == dst.canonicalPath) {
            throw IllegalArgumentException("Source and destination are the same path.")
        }
        if (src.isDirectory) {
            if (!recursive) throw IllegalArgumentException("`$srcPath` is a directory (pass -r to copy recursively).")
            if (dst.canonicalPath.startsWith(src.canonicalPath + File.separatorChar)) {
                throw IllegalArgumentException("Cannot copy directory into itself.")
            }
            val srcStats = measureSubtree(src)
            val usage = computeUsage()
            if (usage.totalBytes + srcStats.totalBytes > maxTotalBytes) {
                throw IllegalStateException("Workspace quota exceeded (limit ${formatHumanSize(maxTotalBytes)}).")
            }
            if (usage.fileCount + srcStats.fileCount > maxFileCount) {
                throw IllegalStateException("Workspace file count limit exceeded (max $maxFileCount files).")
            }
            src.copyRecursively(dst, overwrite = true)
            return dst
        }
        val bytes = readBytes(srcPath, cwdRelative)
        return writeBytes(toRelativePath(dst), bytes, cwdRelative = "", append = false)
    }

    fun move(srcPath: String, dstPath: String, cwdRelative: String = ""): File {
        val src = resolve(srcPath, cwdRelative)
        if (src == rootCanonical) throw SecurityException("Cannot move workspace root directory.")
        if (!src.exists()) throw NoSuchFileException(src, reason = "No such file or directory: `$srcPath`.")
        val rawDst = resolve(dstPath, cwdRelative)
        val dst = if (rawDst.isDirectory && src != rawDst) File(rawDst, src.name) else rawDst
        verifyInsideSandbox(dst)
        if (src.canonicalPath == dst.canonicalPath) return dst
        if (src.isDirectory && dst.canonicalPath.startsWith(src.canonicalPath + File.separatorChar)) {
            throw IllegalArgumentException("Cannot move directory into itself.")
        }
        dst.parentFile?.mkdirs()
        if (dst.exists()) {
            if (dst.isDirectory) dst.deleteRecursively() else dst.delete()
        }
        if (!src.renameTo(dst)) {
            if (src.isDirectory) {
                src.copyRecursively(dst, overwrite = true)
                src.deleteRecursively()
            } else {
                src.copyTo(dst, overwrite = true)
                src.delete()
            }
        }
        return dst
    }

    fun listEntries(dirPath: String = "", cwdRelative: String = "", includeHidden: Boolean = false): List<WorkspaceFileInfo> {
        if (!rootDir.exists()) return emptyList()
        val dir = resolve(dirPath, cwdRelative)
        if (!dir.exists()) throw NoSuchFileException(dir, reason = "No such file or directory: `$dirPath`.")
        if (dir.isFile) return listOf(toInfo(dir))
        val children = dir.listFiles().orEmpty()
            .filter { includeHidden || !it.name.startsWith(".") }
            .sortedWith(compareBy<File> { !it.isDirectory }.thenBy { it.name.lowercase() })
        return children.map(::toInfo)
    }

    fun listAllFiles(includeHidden: Boolean = false): List<WorkspaceFileInfo> {
        if (!rootDir.exists()) return emptyList()
        val out = ArrayList<WorkspaceFileInfo>()
        fun walk(dir: File) {
            val children = dir.listFiles().orEmpty()
                .filter { includeHidden || !it.name.startsWith(".") }
                .sortedWith(compareBy<File> { !it.isDirectory }.thenBy { it.name.lowercase() })
            for (child in children) {
                if (child.isDirectory) {
                    walk(child)
                } else if (child.isFile) {
                    out.add(toInfo(child))
                }
            }
        }
        walk(rootCanonical)
        return out
    }

    fun stat(rawPath: String, cwdRelative: String = ""): WorkspaceFileInfo {
        val file = resolve(rawPath, cwdRelative)
        if (!file.exists()) throw NoSuchFileException(file, reason = "No such file or directory: `$rawPath`.")
        return toInfo(file)
    }

    fun computeUsage(): WorkspaceUsageStats {
        if (!rootDir.exists()) return WorkspaceUsageStats(fileCount = 0, totalBytes = 0L)
        return measureSubtree(rootCanonical)
    }

    private fun measureSubtree(node: File): WorkspaceUsageStats {
        if (!node.exists()) return WorkspaceUsageStats(0, 0L)
        if (node.isFile) return WorkspaceUsageStats(1, node.length())
        var count = 0
        var bytes = 0L
        node.walkTopDown().forEach { f ->
            if (f.isFile && !f.name.startsWith(".")) {
                count++
                bytes += f.length()
            }
        }
        return WorkspaceUsageStats(fileCount = count, totalBytes = bytes)
    }

    private fun toInfo(file: File): WorkspaceFileInfo = WorkspaceFileInfo(
        relativePath = toRelativePath(file),
        name = if (file == rootCanonical) "/" else file.name,
        isDirectory = file.isDirectory,
        sizeBytes = if (file.isFile) file.length() else 0L,
        lastModifiedMs = file.lastModified(),
        mimeType = if (file.isDirectory) "inode/directory" else sniffMime(file),
    )

    private fun normalizeSegments(rel: String): List<String> {
        if (rel.isBlank()) return emptyList()
        val out = ArrayList<String>()
        for (seg in rel.replace('\\', '/').split('/')) {
            when (seg) {
                "", "." -> Unit
                ".." -> if (out.isNotEmpty()) out.removeAt(out.lastIndex)
                else -> out.add(seg)
            }
        }
        return out
    }

    companion object {
        const val WORKSPACE_URI_SCHEME: String = "workspace://"
        const val DEFAULT_MAX_TOTAL_BYTES: Long = 200L * 1024L * 1024L
        const val DEFAULT_MAX_FILE_COUNT: Int = 500
        const val DEFAULT_MAX_SINGLE_WRITE_BYTES: Long = 50L * 1024L * 1024L

        fun formatHumanSize(bytes: Long): String = when {
            bytes < 1024L -> "$bytes B"
            bytes < 1024L * 1024L -> String.format(java.util.Locale.US, "%.1f KB", bytes / 1024.0)
            bytes < 1024L * 1024L * 1024L -> String.format(java.util.Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
            else -> String.format(java.util.Locale.US, "%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0))
        }

        fun decodeUtf8OrThrow(bytes: ByteArray, label: String): String {
            if (isLikelyBinary(bytes)) {
                val mime = sniffMimeFromBytes(bytes, label)
                throw BinaryFileException(
                    "Binary file `$label` ($mime, ${formatHumanSize(bytes.size.toLong())}). Use `file`, `stat`, `base64`, or a format-specific command instead.",
                )
            }
            return runCatching {
                val decoder = Charsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                decoder.decode(ByteBuffer.wrap(bytes)).toString().removePrefix("\uFEFF")
            }.getOrElse {
                val mime = sniffMimeFromBytes(bytes, label)
                throw BinaryFileException(
                    "File `$label` is not valid UTF-8 text ($mime, ${formatHumanSize(bytes.size.toLong())}).",
                )
            }
        }

        fun isLikelyBinary(bytes: ByteArray): Boolean {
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
            return controlCount > maxOf(4, sample / 25)
        }

        fun sniffMime(file: File): String {
            if (!file.isFile) return "application/octet-stream"
            val header = ByteArray(minOf(file.length(), 4096L).toInt())
            if (header.isNotEmpty()) {
                runCatching {
                    file.inputStream().use { it.read(header) }
                }
            }
            return sniffMimeFromBytes(header, file.name)
        }

        fun sniffMimeFromBytes(bytes: ByteArray, fileName: String = ""): String {
            if (bytes.size >= 5 &&
                bytes[0] == 0x25.toByte() && bytes[1] == 0x50.toByte() &&
                bytes[2] == 0x44.toByte() && bytes[3] == 0x46.toByte() && bytes[4] == 0x2D.toByte()
            ) return "application/pdf"

            if (bytes.size >= 4 &&
                bytes[0] == 0x89.toByte() && bytes[1] == 0x50.toByte() &&
                bytes[2] == 0x4E.toByte() && bytes[3] == 0x47.toByte()
            ) return "image/png"

            if (bytes.size >= 3 &&
                bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() && bytes[2] == 0xFF.toByte()
            ) return "image/jpeg"

            if (bytes.size >= 6 &&
                bytes[0] == 0x47.toByte() && bytes[1] == 0x49.toByte() &&
                bytes[2] == 0x46.toByte() && bytes[3] == 0x38.toByte()
            ) return "image/gif"

            if (bytes.size >= 12 &&
                bytes[0] == 0x52.toByte() && bytes[1] == 0x49.toByte() &&
                bytes[2] == 0x46.toByte() && bytes[3] == 0x46.toByte() &&
                bytes[8] == 0x57.toByte() && bytes[9] == 0x45.toByte() &&
                bytes[10] == 0x42.toByte() && bytes[11] == 0x50.toByte()
            ) return "image/webp"

            if (bytes.size >= 12 &&
                bytes[4] == 0x66.toByte() && bytes[5] == 0x74.toByte() &&
                bytes[6] == 0x79.toByte() && bytes[7] == 0x70.toByte()
            ) {
                val brand = String(bytes, 8, 4, Charsets.US_ASCII).lowercase()
                return when {
                    brand.startsWith("avif") -> "image/avif"
                    brand.startsWith("heic") || brand.startsWith("mif1") -> "image/heic"
                    brand.startsWith("qt") -> "video/quicktime"
                    else -> "video/mp4"
                }
            }

            if (bytes.size >= 4 &&
                bytes[0] == 0x1A.toByte() && bytes[1] == 0x45.toByte() &&
                bytes[2] == 0xDF.toByte() && bytes[3] == 0xA3.toByte()
            ) {
                val ext = fileName.substringAfterLast('.', "").lowercase()
                return if (ext == "mkv") "video/x-matroska" else "video/webm"
            }

            if (bytes.size >= 4 &&
                bytes[0] == 0x50.toByte() && bytes[1] == 0x4B.toByte() &&
                bytes[2] == 0x03.toByte() && bytes[3] == 0x04.toByte()
            ) {
                return when (fileName.substringAfterLast('.', "").lowercase()) {
                    "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
                    "xlsx" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
                    "pptx" -> "application/vnd.openxmlformats-officedocument.presentationml.presentation"
                    "epub" -> "application/epub+zip"
                    "apk" -> "application/vnd.android.package-archive"
                    else -> "application/zip"
                }
            }

            if (bytes.size >= 2 && bytes[0] == 0x1F.toByte() && bytes[1] == 0x8B.toByte()) {
                return "application/gzip"
            }

            val ext = fileName.substringAfterLast('.', "").lowercase()
            return when (ext) {
                "svg" -> "image/svg+xml"
                "bmp" -> "image/bmp"
                "mp4", "m4v" -> "video/mp4"
                "webm" -> "video/webm"
                "mov" -> "video/quicktime"
                "mkv" -> "video/x-matroska"
                "3gp" -> "video/3gpp"
                "mp3" -> "audio/mpeg"
                "wav" -> "audio/wav"
                "ogg", "opus" -> "audio/ogg"
                "m4a" -> "audio/mp4"
                "aac" -> "audio/aac"
                "flac" -> "audio/flac"
                "json", "jsonl", "ndjson" -> "application/json"
                "xml" -> "application/xml"
                "html", "htm" -> "text/html"
                "css" -> "text/css"
                "csv" -> "text/csv"
                "md", "markdown" -> "text/markdown"
                "yaml", "yml" -> "application/yaml"
                "js", "mjs", "cjs" -> "text/javascript"
                "ts", "tsx" -> "text/typescript"
                "py", "kt", "kts", "java", "c", "cpp", "h", "rs", "go", "sh", "sql", "txt", "log", "ini", "toml", "cfg" -> "text/plain"
                else -> if (!isLikelyBinary(bytes)) "text/plain" else "application/octet-stream"
            }
        }
    }
}

class BinaryFileException(message: String) : IllegalArgumentException(message)

class WorkspaceSizeLimitException(message: String) : IllegalArgumentException(message)
