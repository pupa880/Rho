package app.rho.ui.components

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val HTML_TITLE_RE = Regex("""<title[^>]*>([\s\S]*?)</title>""", RegexOption.IGNORE_CASE)
private val HTML_HEAD_OPEN_RE = Regex("""<head[^>]*>""", RegexOption.IGNORE_CASE)
private val HTML_META_VIEWPORT_RE = Regex("""<meta\s+[^>]*name\s*=\s*["']viewport["']""", RegexOption.IGNORE_CASE)

/** Returns true when a fenced code block represents an HTML document or snippet. */
internal fun isHtmlCodeBlock(language: String, code: String): Boolean {
    val lang = normalizeCodeLanguage(language)
    if (lang == "html" || lang == "htm" || lang == "xhtml") return true
    if (lang.isEmpty() || lang == "xml") {
        val trimmed = code.trimStart()
        return trimmed.startsWith("<!doctype html", ignoreCase = true) ||
            trimmed.startsWith("<html", ignoreCase = true)
    }
    return false
}

internal fun normalizeCodeLanguage(language: String): String =
    language.trim().substringBefore(' ').substringBefore('\t').lowercase(Locale.ROOT)

/** Extracts the trimmed `<title>` text from HTML when present, otherwise falls back. */
internal fun extractHtmlTitle(html: String, fallback: String = "HTML 预览"): String {
    val raw = HTML_TITLE_RE.find(html)?.groupValues?.getOrNull(1) ?: return fallback
    val cleaned = raw
        .replace(Regex("""\s+"""), " ")
        .trim()
        .replace("&amp;", "&")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
    return cleaned.ifEmpty { fallback }
}

/**
 * Ensures HTML renders cleanly in a mobile WebView:
 * - Complete documents get a viewport meta tag injected if missing.
 * - Bare HTML snippets are wrapped in a minimal HTML5 document shell.
 */
internal fun prepareHtmlForPreview(rawHtml: String): String {
    val trimmed = rawHtml.trimStart()
    val hasDocRoot = trimmed.startsWith("<!doctype", ignoreCase = true) ||
        trimmed.contains("<html", ignoreCase = true)
    if (hasDocRoot) {
        if (HTML_META_VIEWPORT_RE.containsMatchIn(rawHtml)) return rawHtml
        val headMatch = HTML_HEAD_OPEN_RE.find(rawHtml)
        if (headMatch != null) {
            val insertAt = headMatch.range.last + 1
            return rawHtml.substring(0, insertAt) +
                "\n<meta name=\"viewport\" content=\"width=device-width, initial-scale=1.0\">" +
                rawHtml.substring(insertAt)
        }
        return rawHtml
    }
    return """
        <!DOCTYPE html>
        <html lang="zh-CN">
        <head>
        <meta charset="UTF-8">
        <meta name="viewport" content="width=device-width, initial-scale=1.0">
        <style>
          body { margin: 16px; font-family: system-ui, -apple-system, sans-serif; line-height: 1.5; }
        </style>
        </head>
        <body>
        $rawHtml
        </body>
        </html>
    """.trimIndent()
}

internal fun fileExtensionForLanguage(language: String): String = when (normalizeCodeLanguage(language)) {
    "html", "htm" -> "html"
    "xhtml" -> "xhtml"
    "css" -> "css"
    "javascript", "js", "mjs", "cjs" -> "js"
    "typescript", "ts", "mts" -> "ts"
    "jsx" -> "jsx"
    "tsx" -> "tsx"
    "json", "jsonc" -> "json"
    "xml" -> "xml"
    "svg" -> "svg"
    "kotlin", "kt", "kts" -> "kt"
    "java" -> "java"
    "python", "py" -> "py"
    "rust", "rs" -> "rs"
    "go", "golang" -> "go"
    "c", "h" -> "c"
    "cpp", "cc", "cxx", "c++", "hpp" -> "cpp"
    "csharp", "cs" -> "cs"
    "swift" -> "swift"
    "dart" -> "dart"
    "ruby", "rb" -> "rb"
    "php" -> "php"
    "sql" -> "sql"
    "bash", "sh", "zsh", "shell" -> "sh"
    "powershell", "ps1" -> "ps1"
    "yaml", "yml" -> "yaml"
    "toml" -> "toml"
    "ini", "conf" -> "ini"
    "markdown", "md" -> "md"
    "csv" -> "csv"
    "diff", "patch" -> "diff"
    "dockerfile" -> "dockerfile"
    "gradle" -> "gradle"
    "mermaid", "mmd" -> "mmd"
    "latex", "tex" -> "tex"
    "vue" -> "vue"
    "svelte" -> "svelte"
    "scss" -> "scss"
    "sass" -> "sass"
    "less" -> "less"
    "r" -> "r"
    "lua" -> "lua"
    "perl", "pl" -> "pl"
    "text", "txt", "plain", "plaintext", "" -> "txt"
    else -> normalizeCodeLanguage(language).filter { it.isLetterOrDigit() }.take(8).ifEmpty { "txt" }
}

internal fun mimeTypeForExtension(ext: String): String = when (ext.lowercase(Locale.ROOT)) {
    "html", "htm" -> "text/html"
    "xhtml" -> "application/xhtml+xml"
    "svg" -> "image/svg+xml"
    "json" -> "application/json"
    "xml" -> "application/xml"
    "css" -> "text/css"
    "js" -> "text/javascript"
    "csv" -> "text/csv"
    "md" -> "text/markdown"
    else -> "text/plain"
}

internal fun buildCodeFileName(language: String, timestampMillis: Long = System.currentTimeMillis()): String {
    val ext = fileExtensionForLanguage(language)
    val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(timestampMillis))
    return "rho_$stamp.$ext"
}

private data class PendingCodeSave(
    val code: String,
    val fileName: String,
    val onDone: ((Boolean) -> Unit)?,
)

/**
 * Reusable code-file downloader:
 * - Android 10+ (API 29+): writes directly to public Downloads via MediaStore (no permission required).
 * - Android 8–9 (API 26–28): launches SAF CreateDocument so no storage permission is required.
 */
@Composable
fun rememberCodeDownloader(
    onResult: (success: Boolean, message: String) -> Unit,
): (code: String, language: String, onDone: ((Boolean) -> Unit)?) -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var pendingSave by remember { mutableStateOf<PendingCodeSave?>(null) }

    val createDocLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("*/*"),
    ) { uri: Uri? ->
        val payload = pendingSave
        pendingSave = null
        if (uri == null || payload == null) return@rememberLauncherForActivityResult
        scope.launch {
            val res = withContext(Dispatchers.IO) {
                writeTextToUri(context, uri, payload.code)
            }
            val ok = res.isSuccess
            payload.onDone?.invoke(ok)
            if (ok) {
                onResult(true, "已保存：${payload.fileName}")
            } else {
                onResult(false, "保存失败：${res.exceptionOrNull()?.message ?: "未知错误"}")
            }
        }
    }

    return remember(context, scope, onResult) {
        { code: String, language: String, onDone: ((Boolean) -> Unit)? ->
            val ext = fileExtensionForLanguage(language)
            val mime = mimeTypeForExtension(ext)
            val fileName = buildCodeFileName(language)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                scope.launch {
                    val res = withContext(Dispatchers.IO) {
                        saveToDownloadsMediaStore(context, fileName, mime, code)
                    }
                    val ok = res.isSuccess
                    onDone?.invoke(ok)
                    if (ok) {
                        onResult(true, "已保存到下载目录：$fileName")
                    } else {
                        onResult(false, "保存失败：${res.exceptionOrNull()?.message ?: "未知错误"}")
                    }
                }
            } else {
                pendingSave = PendingCodeSave(code = code, fileName = fileName, onDone = onDone)
                createDocLauncher.launch(fileName)
            }
        }
    }
}

private fun writeTextToUri(context: Context, uri: Uri, content: String): Result<Unit> = runCatching {
    val out = context.contentResolver.openOutputStream(uri)
        ?: error("无法打开目标文件")
    out.use { stream ->
        stream.write(content.toByteArray(Charsets.UTF_8))
        stream.flush()
    }
}

private fun saveToDownloadsMediaStore(
    context: Context,
    fileName: String,
    mimeType: String,
    content: String,
): Result<Unit> = runCatching {
    val resolver = context.contentResolver
    val values = ContentValues().apply {
        put(MediaStore.Downloads.DISPLAY_NAME, fileName)
        put(MediaStore.Downloads.MIME_TYPE, mimeType)
        put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
        put(MediaStore.Downloads.IS_PENDING, 1)
    }
    val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
        ?: error("无法创建下载文件")
    try {
        val out = resolver.openOutputStream(uri) ?: error("无法写入下载文件")
        out.use { stream ->
            stream.write(content.toByteArray(Charsets.UTF_8))
            stream.flush()
        }
        val done = ContentValues().apply {
            put(MediaStore.Downloads.IS_PENDING, 0)
        }
        resolver.update(uri, done, null, null)
    } catch (e: Throwable) {
        resolver.delete(uri, null, null)
        throw e
    }
}
