package app.rho.shell.core

import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.util.Locale

data class VirtualFileInfo(
    val name: String,
    val relativePath: String,
    val isDirectory: Boolean,
    val sizeBytes: Long,
    val lastModifiedMs: Long,
    val mimeType: String,
)

class BinaryFileException(message: String) : IllegalArgumentException(message)

/**
 * Sandboxed virtual filesystem rooted at [rootDir].
 * Every path is normalized and checked to prevent `..` or symlink traversal outside [rootDir].
 */
class VirtualFs(
    val rootDir: File,
    val maxFileBytes: Long = 20L * 1024L * 1024L,
    val maxTotalBytes: Long = Long.MAX_VALUE,
    val maxFileCount: Int = Int.MAX_VALUE,
    val enabled: Boolean = true,
) {
    private val canonicalRoot: File by lazy {
        if (!rootDir.exists()) rootDir.mkdirs()
        rootDir.canonicalFile
    }

    private val canonicalRootPath: String by lazy { canonicalRoot.path }

    private fun requireEnabled() {
        if (!enabled) {
            throw SecurityException("Session workspace is not enabled in this conversation.")
        }
    }

    fun ensureRoot() {
        requireEnabled()
        if (!canonicalRoot.exists()) canonicalRoot.mkdirs()
    }

    fun formatVirtualPwd(cwdRelative: String): String =
        if (cwdRelative.isBlank()) "/" else "/${cwdRelative.trim('/')}"

    fun resolve(rawPath: String, cwdRelative: String): File {
        ensureRoot()
        val trimmed = rawPath.trim()
        val withoutScheme = if (trimmed.startsWith("workspace://", ignoreCase = true)) {
            trimmed.substring("workspace://".length).trimStart('/')
        } else {
            trimmed
        }
        if (withoutScheme.contains('\u0000')) {
            throw SecurityException("Path contains NUL character")
        }
        if (withoutScheme.indexOf("://") > 0) {
            throw SecurityException("External URI schemes are not permitted in workspace paths")
        }
        val expanded = expandHome(withoutScheme)
        val combined = when {
            expanded.isEmpty() || expanded == "." -> cwdRelative
            expanded.startsWith("/") -> expanded.trimStart('/')
            cwdRelative.isBlank() -> expanded
            else -> "${cwdRelative.trim('/')}/$expanded"
        }
        val normalized = normalizeRelativeStrict(combined, rawPath)
        val candidate = if (normalized.isEmpty()) canonicalRoot else File(canonicalRoot, normalized)
        val canonical = candidate.canonicalFile
        if (canonical.path == canonicalRootPath) {
            return canonical
        }
        if (!canonical.path.startsWith(canonicalRootPath + File.separator)) {
            throw SecurityException("Path escapes workspace sandbox: '$rawPath'")
        }
        // Verify nearest existing ancestor to block symlink traversal for not-yet-created paths.
        var ancestor = candidate.parentFile
        while (ancestor != null && !ancestor.exists()) {
            ancestor = ancestor.parentFile
        }
        if (ancestor != null) {
            val ancestorCanon = ancestor.canonicalFile.path
            if (ancestorCanon != canonicalRootPath && !ancestorCanon.startsWith(canonicalRootPath + File.separator)) {
                throw SecurityException("Path parent escapes workspace sandbox: '$rawPath'")
            }
        }
        return canonical
    }

    fun toRelativePath(file: File): String {
        val canonical = file.canonicalFile
        if (canonical.path == canonicalRootPath) return ""
        val prefix = canonicalRootPath + File.separator
        if (!canonical.path.startsWith(prefix)) {
            throw SecurityException("Path escapes workspace sandbox")
        }
        return canonical.path.removePrefix(prefix).replace(File.separatorChar, '/')
    }

    fun listEntries(
        rawPath: String,
        cwdRelative: String,
        includeHidden: Boolean = false,
    ): List<VirtualFileInfo> {
        val dir = resolve(rawPath, cwdRelative)
        if (!dir.exists()) throw NoSuchFileException(dir, reason = "No such file or directory: '$rawPath'")
        if (!dir.isDirectory) return listOf(statFile(dir))
        return dir.listFiles().orEmpty()
            .filter { includeHidden || !it.name.startsWith('.') }
            .sortedWith(compareBy<File> { !it.isDirectory }.thenBy { it.name.lowercase(Locale.ROOT) })
            .map(::statFile)
    }

    fun stat(rawPath: String, cwdRelative: String): VirtualFileInfo {
        val file = resolve(rawPath, cwdRelative)
        if (!file.exists()) throw NoSuchFileException(file, reason = "No such file or directory: '$rawPath'")
        return statFile(file)
    }

    private fun statFile(file: File): VirtualFileInfo = VirtualFileInfo(
        name = if (file.canonicalFile.path == canonicalRootPath) "/" else file.name,
        relativePath = toRelativePath(file),
        isDirectory = file.isDirectory,
        sizeBytes = if (file.isFile) file.length() else 0L,
        lastModifiedMs = file.lastModified(),
        mimeType = if (file.isDirectory) "inode/directory" else sniffMime(file),
    )

    fun readBytes(rawPath: String, cwdRelative: String, maxBytes: Long = maxFileBytes): ByteArray {
        val file = resolve(rawPath, cwdRelative)
        if (!file.exists()) throw NoSuchFileException(file, reason = "No such file: '$rawPath'")
        if (file.isDirectory) throw IllegalArgumentException("'$rawPath' is a directory")
        if (file.length() > maxBytes) {
            throw IllegalStateException("File '$rawPath' (${formatHumanSize(file.length())}) exceeds limit (${formatHumanSize(maxBytes)})")
        }
        return file.readBytes()
    }

    fun readText(rawPath: String, cwdRelative: String, maxBytes: Long = maxFileBytes): String {
        val bytes = readBytes(rawPath, cwdRelative, maxBytes)
        if (isLikelyBinary(bytes)) {
            throw BinaryFileException("'$rawPath' appears to be a binary file")
        }
        return decodeUtf8OrThrow(bytes, rawPath)
    }

    fun writeBytes(rawPath: String, bytes: ByteArray, cwdRelative: String, append: Boolean = false): File {
        val target = resolve(rawPath, cwdRelative)
        if (target.isDirectory) throw IllegalArgumentException("Cannot write to directory: '$rawPath'")
        val existingLen = if (target.isFile) target.length() else 0L
        val finalSize = if (append && target.isFile) existingLen + bytes.size.toLong() else bytes.size.toLong()
        if (finalSize > maxFileBytes) {
            throw IllegalStateException("Write size (${formatHumanSize(finalSize)}) exceeds limit (${formatHumanSize(maxFileBytes)})")
        }
        if (maxTotalBytes < Long.MAX_VALUE || maxFileCount < Int.MAX_VALUE) {
            val (curCount, curBytes) = computeUsage()
            val addedFiles = if (target.exists()) 0 else 1
            val deltaBytes = finalSize - existingLen
            if (curCount + addedFiles > maxFileCount) {
                throw IllegalStateException("Workspace file count limit exceeded (max $maxFileCount files)")
            }
            if (curBytes + deltaBytes > maxTotalBytes) {
                throw IllegalStateException("Workspace storage limit exceeded (max ${formatHumanSize(maxTotalBytes)})")
            }
        }
        target.parentFile?.mkdirs()
        if (append && target.exists()) {
            target.appendBytes(bytes)
        } else {
            target.writeBytes(bytes)
        }
        return target
    }

    private fun computeUsage(): Pair<Int, Long> {
        if (!canonicalRoot.exists()) return 0 to 0L
        var count = 0
        var total = 0L
        canonicalRoot.walkTopDown().forEach { f ->
            if (f.isFile) {
                count++
                total += f.length()
            }
        }
        return count to total
    }

    fun writeText(rawPath: String, text: String, cwdRelative: String, append: Boolean = false): File =
        writeBytes(rawPath, text.toByteArray(Charsets.UTF_8), cwdRelative, append)

    fun mkdir(rawPath: String, cwdRelative: String, parents: Boolean): File {
        val target = resolve(rawPath, cwdRelative)
        if (target.exists()) {
            if (target.isDirectory) {
                if (parents) return target
                throw IllegalArgumentException("Directory already exists: '$rawPath'")
            }
            throw IllegalArgumentException("File already exists: '$rawPath'")
        }
        val ok = if (parents) target.mkdirs() else target.mkdir()
        if (!ok) throw IllegalStateException("Failed to create directory: '$rawPath'")
        return target
    }

    fun copy(srcPath: String, dstPath: String, cwdRelative: String, recursive: Boolean): File {
        val src = resolve(srcPath, cwdRelative)
        if (!src.exists()) throw NoSuchFileException(src, reason = "No such file or directory: '$srcPath'")
        var dst = resolve(dstPath, cwdRelative)
        if (dst.exists() && dst.isDirectory) {
            dst = File(dst, src.name).canonicalFile
        }
        if (src.isDirectory) {
            if (!recursive) throw IllegalArgumentException("Omitting directory '$srcPath' (use -r)")
            if (!src.copyRecursively(dst, overwrite = true)) {
                throw IllegalStateException("Failed to copy directory '$srcPath' to '$dstPath'")
            }
        } else {
            dst.parentFile?.mkdirs()
            src.copyTo(dst, overwrite = true)
        }
        return dst
    }

    fun move(srcPath: String, dstPath: String, cwdRelative: String): File {
        val src = resolve(srcPath, cwdRelative)
        if (!src.exists()) throw NoSuchFileException(src, reason = "No such file or directory: '$srcPath'")
        if (src.path == canonicalRootPath) throw SecurityException("Cannot move workspace root")
        var dst = resolve(dstPath, cwdRelative)
        if (dst.exists() && dst.isDirectory) {
            dst = File(dst, src.name).canonicalFile
        }
        dst.parentFile?.mkdirs()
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

    fun delete(rawPath: String, cwdRelative: String, recursive: Boolean, force: Boolean) {
        val target = resolve(rawPath, cwdRelative)
        if (!target.exists()) {
            if (force) return
            throw NoSuchFileException(target, reason = "No such file or directory: '$rawPath'")
        }
        if (target.canonicalFile.path == canonicalRootPath) {
            throw SecurityException("Cannot remove workspace root directory")
        }
        if (target.isDirectory) {
            if (!recursive) throw IllegalArgumentException("Cannot remove directory '$rawPath' (use -r)")
            if (!target.deleteRecursively()) throw IllegalStateException("Failed to remove directory '$rawPath'")
        } else {
            if (!target.delete()) throw IllegalStateException("Failed to remove file '$rawPath'")
        }
    }

    /** Expands a simple glob pattern containing `*`, `?`, or `[...]` inside the sandbox. */
    fun expandGlob(pattern: String, cwdRelative: String): List<String> {
        ensureRoot()
        val hasGlob = pattern.any { it == '*' || it == '?' || it == '[' }
        if (!hasGlob) return listOf(pattern)

        val isAbs = pattern.startsWith('/')
        val clean = expandHome(pattern).trimStart('/')
        val segments = clean.split('/').filter { it.isNotEmpty() && it != "." }
        if (segments.isEmpty()) return listOf(pattern)

        val startDir = if (isAbs) canonicalRoot else resolve(".", cwdRelative)
        val matches = ArrayList<File>()

        fun walk(dir: File, idx: Int) {
            if (idx >= segments.size) {
                matches.add(dir)
                return
            }
            val seg = segments[idx]
            if (seg == "..") {
                val parent = dir.parentFile ?: return
                val cp = parent.canonicalFile
                if (cp.path == canonicalRootPath || cp.path.startsWith(canonicalRootPath + File.separator)) {
                    walk(cp, idx + 1)
                }
                return
            }
            if (seg == "**") {
                walk(dir, idx + 1)
                dir.listFiles().orEmpty()
                    .filter { it.isDirectory && !it.name.startsWith('.') }
                    .forEach { walk(it, idx) }
                return
            }
            val hasWild = seg.any { it == '*' || it == '?' || it == '[' }
            if (!hasWild) {
                val next = File(dir, seg)
                if (next.exists()) walk(next, idx + 1)
                return
            }
            val showDot = seg.startsWith('.')
            val rx = globToRegex(seg, ignoreCase = false)
            dir.listFiles().orEmpty()
                .filter { (showDot || !it.name.startsWith('.')) && rx.matches(it.name) }
                .sortedBy { it.name.lowercase(Locale.ROOT) }
                .forEach { child ->
                    if (idx == segments.lastIndex) {
                        matches.add(child)
                    } else if (child.isDirectory) {
                        walk(child, idx + 1)
                    }
                }
        }

        walk(startDir, 0)
        if (matches.isEmpty()) return listOf(pattern)

        val cwdFile = resolve(".", cwdRelative)
        return matches.map { file ->
            if (isAbs) {
                "/${toRelativePath(file)}"
            } else {
                val rel = runCatching { file.relativeTo(cwdFile).path }.getOrNull()
                    ?.replace(File.separatorChar, '/')
                if (rel.isNullOrEmpty()) toRelativePath(file) else rel
            }
        }
    }

    private fun expandHome(raw: String): String = when {
        raw == "~" -> "/"
        raw.startsWith("~/") -> "/${raw.substring(2)}"
        else -> raw
    }

    private fun normalizeRelativeStrict(raw: String, original: String): String {
        val parts = ArrayDeque<String>()
        for (segment in raw.replace('\\', '/').split('/')) {
            when (segment) {
                "", "." -> Unit
                ".." -> {
                    if (parts.isEmpty()) {
                        throw SecurityException("Path escapes workspace sandbox: '$original'")
                    }
                    parts.removeLast()
                }
                else -> parts.addLast(segment)
            }
        }
        return parts.joinToString("/")
    }

    companion object {
        fun globToRegex(glob: String, ignoreCase: Boolean = false): Regex {
            val sb = StringBuilder("^")
            var i = 0
            while (i < glob.length) {
                when (val ch = glob[i]) {
                    '*' -> {
                        if (i + 1 < glob.length && glob[i + 1] == '*') {
                            sb.append(".*")
                            i++
                        } else {
                            sb.append("[^/]*")
                        }
                    }
                    '?' -> sb.append("[^/]")
                    '[' -> {
                        val close = glob.indexOf(']', i + 1)
                        if (close > i + 1) {
                            val body = glob.substring(i + 1, close).replace("^", "\\^")
                            sb.append('[').append(if (body.startsWith("!")) "^" + body.drop(1) else body).append(']')
                            i = close
                        } else {
                            sb.append("\\[")
                        }
                    }
                    '.', '(', ')', '{', '}', '+', '^', '$', '|', '\\' -> sb.append('\\').append(ch)
                    else -> sb.append(ch)
                }
                i++
            }
            sb.append('$')
            val opts = if (ignoreCase) setOf(RegexOption.IGNORE_CASE) else emptySet()
            return Regex(sb.toString(), opts)
        }

        fun formatHumanSize(bytes: Long): String {
            if (bytes < 1024L) return "${bytes}B"
            val units = arrayOf("K", "M", "G", "T")
            var value = bytes.toDouble() / 1024.0
            var idx = 0
            while (value >= 1024.0 && idx < units.lastIndex) {
                value /= 1024.0
                idx++
            }
            return if (value >= 100.0) "${value.toLong()}${units[idx]}" else String.format(Locale.US, "%.1f%s", value, units[idx])
        }

        fun isLikelyBinary(bytes: ByteArray): Boolean {
            if (bytes.isEmpty()) return false
            val sample = minOf(bytes.size, 8192)
            var control = 0
            for (i in 0 until sample) {
                val b = bytes[i].toInt() and 0xFF
                if (b == 0) return true
                if (b < 0x09 || (b in 0x0E..0x1F && b != 0x1B)) control++
            }
            return control > sample * 0.1
        }

        fun decodeUtf8OrThrow(bytes: ByteArray, label: String): String {
            val decoder = Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
            return try {
                decoder.decode(ByteBuffer.wrap(bytes)).toString()
            } catch (_: CharacterCodingException) {
                throw BinaryFileException("'$label' is not valid UTF-8 text")
            }
        }

        fun sniffMimeFromBytes(bytes: ByteArray, fileName: String = ""): String {
            val ext = fileName.substringAfterLast('.', "").lowercase(Locale.ROOT)
            if (ext.isNotEmpty()) EXT_MIME[ext]?.let { return it }
            return when {
                bytes.size >= 4 && bytes[0] == 0x25.toByte() && bytes[1] == 0x50.toByte() && bytes[2] == 0x44.toByte() && bytes[3] == 0x46.toByte() -> "application/pdf"
                bytes.size >= 4 && bytes[0] == 0x89.toByte() && bytes[1] == 0x50.toByte() && bytes[2] == 0x4E.toByte() && bytes[3] == 0x47.toByte() -> "image/png"
                bytes.size >= 3 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() && bytes[2] == 0xFF.toByte() -> "image/jpeg"
                bytes.size >= 3 && bytes[0] == 0x47.toByte() && bytes[1] == 0x49.toByte() && bytes[2] == 0x46.toByte() -> "image/gif"
                bytes.size >= 12 && bytes[0] == 'R'.code.toByte() && bytes[1] == 'I'.code.toByte() && bytes[2] == 'F'.code.toByte() && bytes[3] == 'F'.code.toByte() &&
                    bytes[8] == 'W'.code.toByte() && bytes[9] == 'E'.code.toByte() && bytes[10] == 'B'.code.toByte() && bytes[11] == 'P'.code.toByte() -> "image/webp"
                bytes.size >= 4 && bytes[0] == 0x50.toByte() && bytes[1] == 0x4B.toByte() && bytes[2] == 0x03.toByte() && bytes[3] == 0x04.toByte() -> "application/zip"
                bytes.size >= 2 && bytes[0] == 0x1F.toByte() && bytes[1] == 0x8B.toByte() -> "application/gzip"
                bytes.isNotEmpty() && !isLikelyBinary(bytes) -> "text/plain"
                else -> "application/octet-stream"
            }
        }

        fun sniffMime(file: File): String {
            val ext = file.extension.lowercase(Locale.ROOT)
            EXT_MIME[ext]?.let { return it }
            val header = runCatching {
                val n = minOf(file.length(), 16L).toInt()
                if (n <= 0) return@runCatching ByteArray(0)
                val buf = ByteArray(n)
                file.inputStream().use { it.read(buf) }
                buf
            }.getOrDefault(ByteArray(0))
            return when {
                header.size >= 4 && header[0] == 0x25.toByte() && header[1] == 0x50.toByte() && header[2] == 0x44.toByte() && header[3] == 0x46.toByte() -> "application/pdf"
                header.size >= 4 && header[0] == 0x89.toByte() && header[1] == 0x50.toByte() && header[2] == 0x4E.toByte() && header[3] == 0x47.toByte() -> "image/png"
                header.size >= 3 && header[0] == 0xFF.toByte() && header[1] == 0xD8.toByte() && header[2] == 0xFF.toByte() -> "image/jpeg"
                header.size >= 3 && header[0] == 0x47.toByte() && header[1] == 0x49.toByte() && header[2] == 0x46.toByte() -> "image/gif"
                header.size >= 4 && header[0] == 0x50.toByte() && header[1] == 0x4B.toByte() && header[2] == 0x03.toByte() && header[3] == 0x04.toByte() -> "application/zip"
                header.size >= 2 && header[0] == 0x1F.toByte() && header[1] == 0x8B.toByte() -> "application/gzip"
                header.isNotEmpty() && !isLikelyBinary(header) -> "text/plain"
                else -> "application/octet-stream"
            }
        }

        private val EXT_MIME = mapOf(
            "txt" to "text/plain",
            "md" to "text/markdown",
            "markdown" to "text/markdown",
            "kt" to "text/x-kotlin",
            "kts" to "text/x-kotlin",
            "java" to "text/x-java",
            "py" to "text/x-python",
            "js" to "application/javascript",
            "mjs" to "application/javascript",
            "ts" to "application/typescript",
            "json" to "application/json",
            "yaml" to "application/yaml",
            "yml" to "application/yaml",
            "toml" to "application/toml",
            "xml" to "application/xml",
            "html" to "text/html",
            "htm" to "text/html",
            "css" to "text/css",
            "csv" to "text/csv",
            "tsv" to "text/tab-separated-values",
            "sh" to "text/x-shellscript",
            "log" to "text/plain",
            "sql" to "application/sql",
            "ini" to "text/plain",
            "properties" to "text/plain",
            "pdf" to "application/pdf",
            "png" to "image/png",
            "jpg" to "image/jpeg",
            "jpeg" to "image/jpeg",
            "gif" to "image/gif",
            "webp" to "image/webp",
            "svg" to "image/svg+xml",
            "zip" to "application/zip",
            "gz" to "application/gzip",
            "tar" to "application/x-tar",
        )
    }
}
