package app.rho.core.data

import app.rho.core.model.Attachment
import app.rho.core.model.Modality
import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.util.UUID

private val UNSAFE_SEGMENT_RE = Regex("""[^a-zA-Z0-9._-]""")

private val NON_TEXT_EXTENSIONS = setOf(
    "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "odt", "ods", "odp", "rtf",
    "zip", "rar", "7z", "tar", "gz", "bz2", "xz", "zst", "jar", "war", "aar",
    "apk", "aab", "dex", "class", "so", "dll", "exe", "dylib", "wasm", "bin", "iso", "dmg",
    "mp3", "wav", "aac", "flac", "ogg", "opus", "m4a", "wma",
    "mp4", "mkv", "avi", "mov", "webm", "flv", "wmv", "3gp",
    "db", "sqlite", "sqlite3", "realm", "parquet", "feather", "arrow", "npy", "npz", "pt", "pth", "onnx", "gguf",
    "ttf", "otf", "woff", "woff2", "eot",
    "psd", "ai", "sketch", "fig", "xd", "epub", "mobi", "azw3",
)

private val TEXT_EXTENSIONS = setOf(
    "txt", "text", "md", "markdown", "mdx", "rst", "adoc", "tex", "org",
    "csv", "tsv", "psv", "json", "jsonl", "ndjson", "json5", "jsonc",
    "yaml", "yml", "toml", "ini", "cfg", "conf", "config", "properties", "env",
    "xml", "svg", "html", "htm", "xhtml", "css", "scss", "sass", "less",
    "js", "mjs", "cjs", "ts", "mts", "cts", "tsx", "jsx", "vue", "svelte",
    "kt", "kts", "java", "scala", "groovy", "gradle", "py", "pyi", "rb", "php",
    "rs", "go", "c", "h", "cpp", "cc", "cxx", "hpp", "hh", "cs", "fs", "vb",
    "swift", "m", "mm", "dart", "lua", "r", "pl", "pm", "zig", "nim", "elixir", "ex", "exs", "erl", "clj", "hs",
    "sh", "bash", "zsh", "fish", "ps1", "bat", "cmd", "sql", "graphql", "gql", "proto", "thrift",
    "log", "diff", "patch", "gitignore", "gitattributes", "editorconfig", "dockerignore", "dockerfile", "makefile",
)

private val KNOWN_TEXT_APP_MIMES = setOf(
    "application/json",
    "application/ld+json",
    "application/x-ndjson",
    "application/xml",
    "application/xhtml+xml",
    "application/javascript",
    "application/ecmascript",
    "application/x-javascript",
    "application/typescript",
    "application/x-yaml",
    "application/yaml",
    "application/toml",
    "application/x-toml",
    "application/sql",
    "application/csv",
    "application/x-sh",
    "application/x-shellscript",
    "application/x-python-code",
    "application/x-httpd-php",
)

sealed interface TextFileCheckResult {
    data class ValidText(val textContent: String, val normalizedMimeType: String) : TextFileCheckResult
    data class Unsupported(val title: String, val message: String) : TextFileCheckResult
}

/**
 * Classifies and validates whether a picked non-image file is a safe UTF-8 text file within size limits.
 * Non-text formats (PDF, Office documents, archives, audio/video, binaries) are rejected explicitly.
 */
object TextAttachmentValidator {
    const val MAX_TEXT_FILE_BYTES: Int = 512 * 1024

    fun isImageMimeOrExtension(displayName: String, mimeType: String): Boolean {
        val cleanMime = mimeType.lowercase().substringBefore(';').trim()
        if (cleanMime.startsWith("image/")) return true
        val ext = fileExtension(displayName)
        return ext in setOf("jpg", "jpeg", "png", "webp", "gif", "bmp", "heic", "heif", "avif")
    }

    fun validateTextFile(
        displayName: String,
        mimeType: String,
        bytes: ByteArray,
    ): TextFileCheckResult {
        val cleanMime = mimeType.lowercase().substringBefore(';').trim()
        val ext = fileExtension(displayName)
        val label = displayName.ifBlank { "所选文件" }

        if (cleanMime == "application/pdf" || ext == "pdf") {
            return TextFileCheckResult.Unsupported(
                title = "暂不支持此文件格式",
                message = "「$label」是 PDF 文件，当前暂不支持解析非文本文件。目前支持图片及常见纯文本/代码文件（如 txt、md、json、csv、代码等）。",
            )
        }
        if (ext in NON_TEXT_EXTENSIONS || isDefinitelyBinaryMime(cleanMime)) {
            return TextFileCheckResult.Unsupported(
                title = "暂不支持此文件格式",
                message = "「$label」不是纯文本文件，当前暂不支持上传此类非文本格式。目前支持图片及常见纯文本/代码文件（如 txt、md、json、csv、代码等）。",
            )
        }
        if (bytes.size > MAX_TEXT_FILE_BYTES) {
            val sizeKb = (bytes.size + 1023) / 1024
            return TextFileCheckResult.Unsupported(
                title = "文本文件过大",
                message = "「$label」大小约 $sizeKb KB，超过当前 512 KB 的单文件限制，请拆分或精简后再上传。",
            )
        }
        if (hasBinaryMagicHeader(bytes) || containsNulByte(bytes)) {
            return TextFileCheckResult.Unsupported(
                title = "暂不支持此文件格式",
                message = "「$label」包含二进制内容，当前暂不支持上传非文本文件。",
            )
        }

        val mimeOrExtLooksText = cleanMime.startsWith("text/") ||
            cleanMime in KNOWN_TEXT_APP_MIMES ||
            ext in TEXT_EXTENSIONS
        val decoded = decodeStrictUtf8(bytes)
        if (decoded == null) {
            return TextFileCheckResult.Unsupported(
                title = "无法识别为纯文本",
                message = "「$label」不是有效的 UTF-8 文本文件（可能是非文本格式或暂不支持的编码）。",
            )
        }
        if (!mimeOrExtLooksText && hasExcessiveControlChars(decoded)) {
            return TextFileCheckResult.Unsupported(
                title = "暂不支持此文件格式",
                message = "「$label」内容看起来不是纯文本，当前仅支持图片及纯文本/代码文件。",
            )
        }
        val normalizedMime = if (cleanMime.startsWith("text/") || cleanMime in KNOWN_TEXT_APP_MIMES) {
            cleanMime
        } else {
            "text/plain"
        }
        return TextFileCheckResult.ValidText(
            textContent = decoded,
            normalizedMimeType = normalizedMime,
        )
    }

    private fun isDefinitelyBinaryMime(cleanMime: String): Boolean =
        cleanMime.startsWith("audio/") ||
            cleanMime.startsWith("video/") ||
            cleanMime.startsWith("font/") ||
            cleanMime == "application/zip" ||
            cleanMime == "application/x-rar-compressed" ||
            cleanMime == "application/x-7z-compressed" ||
            cleanMime == "application/gzip" ||
            cleanMime == "application/x-tar" ||
            cleanMime == "application/msword" ||
            cleanMime == "application/vnd.ms-excel" ||
            cleanMime == "application/vnd.ms-powerpoint" ||
            cleanMime.startsWith("application/vnd.openxmlformats-officedocument.") ||
            cleanMime.startsWith("application/vnd.oasis.opendocument.") ||
            cleanMime == "application/vnd.android.package-archive" ||
            cleanMime == "application/x-msdownload" ||
            cleanMime == "application/epub+zip" ||
            cleanMime == "application/rtf"

    private fun hasBinaryMagicHeader(bytes: ByteArray): Boolean {
        if (bytes.size >= 5 &&
            bytes[0] == 0x25.toByte() && bytes[1] == 0x50.toByte() &&
            bytes[2] == 0x44.toByte() && bytes[3] == 0x46.toByte() && bytes[4] == 0x2D.toByte()
        ) {
            return true // %PDF-
        }
        if (bytes.size >= 4 &&
            bytes[0] == 0x50.toByte() && bytes[1] == 0x4B.toByte() &&
            bytes[2] == 0x03.toByte() && bytes[3] == 0x04.toByte()
        ) {
            return true // PK.. (zip/docx/xlsx/jar/apk)
        }
        if (bytes.size >= 4 &&
            bytes[0] == 0x7F.toByte() && bytes[1] == 0x45.toByte() &&
            bytes[2] == 0x4C.toByte() && bytes[3] == 0x46.toByte()
        ) {
            return true // ELF
        }
        if (bytes.size >= 4 &&
            bytes[0] == 0x89.toByte() && bytes[1] == 0x50.toByte() &&
            bytes[2] == 0x4E.toByte() && bytes[3] == 0x47.toByte()
        ) {
            return true // PNG
        }
        if (bytes.size >= 3 &&
            bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() && bytes[2] == 0xFF.toByte()
        ) {
            return true // JPEG
        }
        if (bytes.size >= 4 &&
            bytes[0] == 0x47.toByte() && bytes[1] == 0x49.toByte() &&
            bytes[2] == 0x46.toByte() && bytes[3] == 0x38.toByte()
        ) {
            return true // GIF8
        }
        return false
    }

    private fun containsNulByte(bytes: ByteArray): Boolean {
        val checkLen = minOf(bytes.size, 16 * 1024)
        for (i in 0 until checkLen) {
            if (bytes[i] == 0.toByte()) return true
        }
        return false
    }

    private fun decodeStrictUtf8(bytes: ByteArray): String? {
        if (bytes.isEmpty()) return ""
        return runCatching {
            val decoder = Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
            val text = decoder.decode(ByteBuffer.wrap(bytes)).toString()
            text.removePrefix("\uFEFF")
        }.getOrNull()
    }

    private fun hasExcessiveControlChars(text: String): Boolean {
        if (text.isEmpty()) return false
        val sampleLen = minOf(text.length, 4096)
        var controlCount = 0
        for (i in 0 until sampleLen) {
            val ch = text[i]
            val code = ch.code
            if (code < 0x20 && ch != '\n' && ch != '\r' && ch != '\t') {
                controlCount++
            }
        }
        return controlCount > maxOf(2, sampleLen / 50)
    }

    internal fun fileExtension(displayName: String): String {
        val clean = displayName.trim().substringAfterLast('/').substringAfterLast('\\')
        val lower = clean.lowercase()
        return when {
            lower == "dockerfile" || lower == "makefile" -> lower
            '.' in lower -> lower.substringAfterLast('.').trim()
            else -> ""
        }
    }
}

/**
 * Persists user-selected images and validated text files under app-private storage (`filesDir/rho/attachments`)
 * so attachments remain readable across restarts, permission revocations, and cache cleanups.
 */
class UserAttachmentStorage(
    private val rootDir: File,
) {
    fun saveBytes(
        scopeId: String?,
        bytes: ByteArray,
        modality: Modality,
        displayName: String,
        mimeType: String,
    ): Attachment? {
        if (modality == Modality.IMAGE && bytes.isEmpty()) return null
        return runCatching {
            val dirName = sanitizeSegment(scopeId?.takeIf { it.isNotBlank() } ?: DRAFT_DIR)
            val dir = File(rootDir, dirName)
            if (!dir.exists() && !dir.mkdirs()) return@runCatching null
            val ext = extensionFor(displayName, mimeType, modality)
            val target = File(dir, "${UUID.randomUUID()}.$ext")
            writeBytesAtomically(target, bytes)
            Attachment(
                modality = modality,
                displayName = displayName,
                mimeType = mimeType,
                uri = target.absolutePath,
                sizeBytes = bytes.size.toLong(),
            )
        }.getOrNull()
    }

    /**
     * Moves any attachments created in the shared `_draft` folder into [conversationId]'s folder
     * once the draft becomes a real conversation so deleting that conversation cleans up its files.
     */
    fun promoteDraftAttachments(
        conversationId: String,
        attachments: List<Attachment>,
    ): List<Attachment> {
        if (attachments.isEmpty() || conversationId.isBlank()) return attachments
        val draftDir = File(rootDir, DRAFT_DIR)
        val draftCanonicalPrefix = runCatching { draftDir.canonicalPath + File.separator }.getOrNull()
            ?: return attachments
        val targetDir = File(rootDir, sanitizeSegment(conversationId))
        return attachments.map { att ->
            if (att.uri.contains("://")) return@map att
            val source = File(att.uri)
            val sourceCanonical = runCatching { source.canonicalPath }.getOrNull() ?: return@map att
            if (!sourceCanonical.startsWith(draftCanonicalPrefix) || !source.isFile) return@map att
            runCatching {
                if (!targetDir.exists() && !targetDir.mkdirs()) return@runCatching att
                val dest = File(targetDir, source.name)
                if (source.renameTo(dest)) {
                    att.copy(uri = dest.absolutePath)
                } else {
                    source.copyTo(dest, overwrite = true)
                    source.delete()
                    att.copy(uri = dest.absolutePath)
                }
            }.getOrDefault(att)
        }
    }

    fun readLocalBytes(path: String): ByteArray? {
        if (path.isBlank() || path.contains("://")) return null
        return runCatching {
            val file = File(path)
            if (!file.isFile) null else file.readBytes()
        }.getOrNull()
    }

    fun readLocalText(path: String): String? {
        val bytes = readLocalBytes(path) ?: return null
        return runCatching {
            bytes.toString(Charsets.UTF_8).removePrefix("\uFEFF")
        }.getOrNull()
    }

    fun deleteConversationAttachments(conversationId: String) {
        runCatching {
            val dirName = sanitizeSegment(conversationId)
            if (dirName == DRAFT_DIR) return@runCatching
            val dir = File(rootDir, dirName)
            if (dir.exists()) dir.deleteRecursively()
        }
    }

    private fun writeBytesAtomically(target: File, bytes: ByteArray) {
        val tmp = File(target.parentFile ?: File("."), "${target.name}.tmp")
        tmp.writeBytes(bytes)
        if (!tmp.renameTo(target)) {
            tmp.copyTo(target, overwrite = true)
            tmp.delete()
        }
    }

    private fun extensionFor(displayName: String, mimeType: String, modality: Modality): String {
        val extFromName = TextAttachmentValidator.fileExtension(displayName)
        if (extFromName.isNotEmpty() && extFromName.length <= 12 && extFromName.all { it.isLetterOrDigit() }) {
            return extFromName
        }
        val cleanMime = mimeType.lowercase().substringBefore(';').trim()
        return when (cleanMime) {
            "image/png" -> "png"
            "image/gif" -> "gif"
            "image/webp" -> "webp"
            "image/avif" -> "avif"
            "image/jpeg" -> "jpg"
            "text/markdown" -> "md"
            "application/json" -> "json"
            "text/csv" -> "csv"
            "text/html" -> "html"
            "text/xml", "application/xml" -> "xml"
            else -> if (modality == Modality.IMAGE) "jpg" else "txt"
        }
    }

    private fun sanitizeSegment(raw: String): String =
        raw.replace(UNSAFE_SEGMENT_RE, "_").take(80).ifBlank { DRAFT_DIR }

    companion object {
        const val DRAFT_DIR = "_draft"
    }
}
