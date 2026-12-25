package app.rho.ui.components

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import dev.snipme.highlights.Highlights
import dev.snipme.highlights.model.BoldHighlight
import dev.snipme.highlights.model.ColorHighlight
import dev.snipme.highlights.model.SyntaxLanguage
import dev.snipme.highlights.model.SyntaxThemes

/**
 * Syntax highlighter backed by SnipMeDev/Highlights (pure Kotlin Multiplatform engine,
 * zero WebView overhead) using the Atom One light/dark theme palettes.
 * Results are LRU-cached so scrolling and repeated renders stay smooth.
 */
object SyntaxHighlighter {

    private const val MAX_HIGHLIGHT_LENGTH = 60_000

    private val INLINE_CACHE = object : LinkedHashMap<String, AnnotatedString>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, AnnotatedString>?): Boolean = size > 128
    }

    private val PLAIN_OR_UNSUPPORTED_LANGS = setOf(
        "text", "txt", "plain", "plaintext", "log", "csv", "tsv",
        "latex", "tex", "math", "markdown", "md",
        "xml", "html", "svg", "xhtml", "rho-widget", "json", "jsonc", "yaml", "yml", "sql", "css", "toml", "ini",
    )

    fun getCached(code: String, language: String, isDark: Boolean): AnnotatedString? {
        if (code.isEmpty() || code.length > MAX_HIGHLIGHT_LENGTH) return AnnotatedString(code)
        val lang = language.trim().lowercase()
        if (lang.isEmpty() || lang in PLAIN_OR_UNSUPPORTED_LANGS) return AnnotatedString(code)
        val cacheKey = "${if (isDark) 1 else 0}|$lang|$code"
        return synchronized(INLINE_CACHE) { INLINE_CACHE[cacheKey] }
    }

    fun highlight(code: String, language: String, isDark: Boolean): AnnotatedString {
        if (code.isEmpty()) return AnnotatedString("")
        if (code.length > MAX_HIGHLIGHT_LENGTH) return AnnotatedString(code)

        val lang = language.trim().lowercase()
        // Avoid Highlights' expensive 17-language auto-detector for empty or unsupported/prose languages.
        if (lang.isEmpty() || lang in PLAIN_OR_UNSUPPORTED_LANGS) return AnnotatedString(code)

        val cacheKey = "${if (isDark) 1 else 0}|$lang|$code"
        synchronized(INLINE_CACHE) {
            INLINE_CACHE[cacheKey]?.let { return it }
        }

        val result = runCatching {
            val highlights = Highlights.Builder()
                .code(code)
                .theme(SyntaxThemes.atom(darkMode = isDark))
                .language(resolveLanguage(lang))
                .build()
            toAnnotatedString(code, highlights)
        }.getOrElse {
            AnnotatedString(code)
        }

        synchronized(INLINE_CACHE) {
            INLINE_CACHE[cacheKey] = result
        }
        return result
    }

    private fun toAnnotatedString(code: String, highlights: Highlights): AnnotatedString = buildAnnotatedString {
        append(code)
        val len = code.length
        for (h in highlights.getHighlights()) {
            val start = h.location.start.coerceIn(0, len)
            val end = h.location.end.coerceIn(0, len)
            if (end <= start) continue
            when (h) {
                is ColorHighlight -> addStyle(
                    style = SpanStyle(color = Color(h.rgb or 0xFF000000.toInt())),
                    start = start,
                    end = end,
                )
                is BoldHighlight -> addStyle(
                    style = SpanStyle(fontWeight = FontWeight.Bold),
                    start = start,
                    end = end,
                )
            }
        }
    }

    private fun resolveLanguage(lang: String): SyntaxLanguage = when (lang) {
        "c", "h" -> SyntaxLanguage.C
        "cpp", "c++", "cc", "cxx", "hpp", "hxx" -> SyntaxLanguage.CPP
        "dart" -> SyntaxLanguage.DART
        "java" -> SyntaxLanguage.JAVA
        "kt", "kotlin", "kts" -> SyntaxLanguage.KOTLIN
        "rs", "rust" -> SyntaxLanguage.RUST
        "cs", "csharp", "c#" -> SyntaxLanguage.CSHARP
        "coffee", "coffeescript" -> SyntaxLanguage.COFFEESCRIPT
        "js", "jsx", "mjs", "cjs", "javascript" -> SyntaxLanguage.JAVASCRIPT
        "pl", "perl" -> SyntaxLanguage.PERL
        "py", "py3", "python", "python3" -> SyntaxLanguage.PYTHON
        "rb", "ruby" -> SyntaxLanguage.RUBY
        "sh", "bash", "zsh", "shell", "console" -> SyntaxLanguage.SHELL
        "swift" -> SyntaxLanguage.SWIFT
        "ts", "tsx", "mts", "cts", "typescript" -> SyntaxLanguage.TYPESCRIPT
        "go", "golang" -> SyntaxLanguage.GO
        "php" -> SyntaxLanguage.PHP
        else -> SyntaxLanguage.DEFAULT
    }
}
