package app.rho.ui.components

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
