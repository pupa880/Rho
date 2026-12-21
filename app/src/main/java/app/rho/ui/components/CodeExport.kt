package app.rho.ui.components

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material3.AlertDialogDefaults
import androidx.compose.material3.BasicAlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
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
    val mimeType: String,
    val onDone: ((Boolean) -> Unit)?,
)

/** Formats a user-facing folder label for dialogs and settings. */
internal fun formatSaveDirLabel(customDirName: String?): String {
    val cleaned = customDirName?.trim().orEmpty()
    return if (cleaned.isNotEmpty()) cleaned else "下载"
}

/** Derives a readable folder name from an Android SAF tree URI. */
internal fun extractTreeDirDisplayName(uri: Uri): String {
    val docId = runCatching { DocumentsContract.getTreeDocumentId(uri) }.getOrNull().orEmpty()
    if (docId.isNotEmpty()) {
        val afterColon = docId.substringAfter(':', docId).trim('/')
        val segment = afterColon.substringAfterLast('/').trim()
        if (segment.isNotEmpty()) return segment
    }
    return uri.lastPathSegment?.substringAfter(':')?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
        ?: "已选文件夹"
}

/**
 * Reusable code-file downloader with confirmation dialog:
 * - Shows a confirmation dialog naming the file and default target folder.
 * - Top button row: `选择其他位置` (one-off SAF CreateDocument without changing default settings).
 * - Bottom button row: `取消` and `确认` (writes to configured custom SAF tree or system Downloads).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun rememberCodeDownloader(
    defaultSaveDirUri: String? = null,
    defaultSaveDirName: String? = null,
    onResult: (success: Boolean, message: String) -> Unit,
): (code: String, language: String, onDone: ((Boolean) -> Unit)?) -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val currentDefaultUri by rememberUpdatedState(defaultSaveDirUri)
    val currentDefaultName by rememberUpdatedState(defaultSaveDirName)
    val currentOnResult by rememberUpdatedState(onResult)

    var confirmTarget by remember { mutableStateOf<PendingCodeSave?>(null) }
    var pendingPickerSave by remember { mutableStateOf<PendingCodeSave?>(null) }

    val createDocLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("*/*"),
    ) { uri: Uri? ->
        val payload = pendingPickerSave
        pendingPickerSave = null
        if (uri == null || payload == null) return@rememberLauncherForActivityResult
        scope.launch {
            val res = withContext(Dispatchers.IO) {
                writeTextToUri(context, uri, payload.code)
            }
            val ok = res.isSuccess
            payload.onDone?.invoke(ok)
            if (ok) {
                currentOnResult(true, "已保存：${payload.fileName}")
            } else {
                currentOnResult(false, "保存失败：${res.exceptionOrNull()?.message ?: "未知错误"}")
            }
        }
    }

    confirmTarget?.let { target ->
        val targetLabel = formatSaveDirLabel(currentDefaultName)
        val hasCustomDir = !currentDefaultUri.isNullOrBlank()
        val folderSummary = if (hasCustomDir || Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            "默认保存到「$targetLabel」文件夹"
        } else {
            "请选择保存位置"
        }
        BasicAlertDialog(
            onDismissRequest = { confirmTarget = null },
        ) {
            Surface(
                shape = AlertDialogDefaults.shape,
                color = AlertDialogDefaults.containerColor,
                tonalElevation = AlertDialogDefaults.TonalElevation,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(24.dp),
                ) {
                    Text(
                        text = "保存文件",
                        style = MaterialTheme.typography.headlineSmall,
                        color = AlertDialogDefaults.titleContentColor,
                    )
                    Spacer(modifier = Modifier.height(14.dp))
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerHighest,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                text = target.fileName,
                                style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = folderSummary,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(20.dp))
                    OutlinedButton(
                        onClick = {
                            confirmTarget = null
                            pendingPickerSave = target
                            createDocLauncher.launch(target.fileName)
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(44.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.FolderOpen,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("选择其他位置")
                    }
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        FilledTonalButton(
                            onClick = { confirmTarget = null },
                            modifier = Modifier
                                .weight(1f)
                                .height(44.dp),
                        ) {
                            Text("取消")
                        }
                        Button(
                            onClick = {
                                confirmTarget = null
                                val customUriStr = currentDefaultUri?.takeIf { it.isNotBlank() }
                                if (customUriStr != null) {
                                    scope.launch {
                                        val res = withContext(Dispatchers.IO) {
                                            saveToTreeUri(
                                                context = context,
                                                treeUri = Uri.parse(customUriStr),
                                                fileName = target.fileName,
                                                mimeType = target.mimeType,
                                                content = target.code,
                                            )
                                        }
                                        val ok = res.isSuccess
                                        target.onDone?.invoke(ok)
                                        if (ok) {
                                            currentOnResult(true, "已保存到「$targetLabel」文件夹：${target.fileName}")
                                        } else {
                                            currentOnResult(
                                                false,
                                                "保存失败：${res.exceptionOrNull()?.message ?: "目录不可用，请在设置中重新选择"}",
                                            )
                                        }
                                    }
                                } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                                    scope.launch {
                                        val res = withContext(Dispatchers.IO) {
                                            saveToDownloadsMediaStore(context, target.fileName, target.mimeType, target.code)
                                        }
                                        val ok = res.isSuccess
                                        target.onDone?.invoke(ok)
                                        if (ok) {
                                            currentOnResult(true, "已保存到下载文件夹：${target.fileName}")
                                        } else {
                                            currentOnResult(false, "保存失败：${res.exceptionOrNull()?.message ?: "未知错误"}")
                                        }
                                    }
                                } else {
                                    pendingPickerSave = target
                                    createDocLauncher.launch(target.fileName)
                                }
                            },
                            modifier = Modifier
                                .weight(1f)
                                .height(44.dp),
                        ) {
                            Text("确认")
                        }
                    }
                }
            }
        }
    }

    return remember(context) {
        { code: String, language: String, onDone: ((Boolean) -> Unit)? ->
            val ext = fileExtensionForLanguage(language)
            val mime = mimeTypeForExtension(ext)
            val fileName = buildCodeFileName(language)
            confirmTarget = PendingCodeSave(
                code = code,
                fileName = fileName,
                mimeType = mime,
                onDone = onDone,
            )
        }
    }
}

private fun saveToTreeUri(
    context: Context,
    treeUri: Uri,
    fileName: String,
    mimeType: String,
    content: String,
): Result<Unit> = runCatching {
    val resolver = context.contentResolver
    val treeDocId = DocumentsContract.getTreeDocumentId(treeUri)
    val parentDocUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, treeDocId)
    val targetUri = DocumentsContract.createDocument(resolver, parentDocUri, mimeType, fileName)
        ?: error("无法在所选目录创建文件，请确认目录仍可访问")
    try {
        val out = resolver.openOutputStream(targetUri) ?: error("无法写入目标文件")
        out.use { stream ->
            stream.write(content.toByteArray(Charsets.UTF_8))
            stream.flush()
        }
    } catch (e: Throwable) {
        runCatching { DocumentsContract.deleteDocument(resolver, targetUri) }
        throw e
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
