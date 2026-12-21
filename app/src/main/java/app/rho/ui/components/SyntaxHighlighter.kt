package app.rho.ui.components

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle

/**
 * Lightweight, zero-dependency syntax highlighter for streaming LLM code blocks.
 * Runs in O(n) single pass so it stays 60fps smooth while tokens arrive.
 */
object SyntaxHighlighter {

    private data class Palette(
        val keyword: Color,
        val string: Color,
        val comment: Color,
        val number: Color,
        val typeOrTag: Color,
        val annotation: Color,
    )

    private val LightPalette = Palette(
        keyword = Color(0xFF7C3AED),    // Violet
        string = Color(0xFF047857),     // Emerald
        comment = Color(0xFF64748B),    // Slate
        number = Color(0xFFB45309),     // Amber
        typeOrTag = Color(0xFF0369A1),  // Sky blue
        annotation = Color(0xFFBE185D), // Rose
    )

    private val DarkPalette = Palette(
        keyword = Color(0xFFC4B5FD),
        string = Color(0xFF6EE7B7),
        comment = Color(0xFF94A3B8),
        number = Color(0xFFFCD34D),
        typeOrTag = Color(0xFF7DD3FC),
        annotation = Color(0xFFF9A8D4),
    )

    private val KEYWORDS = setOf(
        // Kotlin / Java / C / C++ / Go / Rust / JS / TS / Python / SQL / Shell
        "fun", "val", "var", "class", "object", "interface", "enum", "sealed", "data", "override",
        "suspend", "inline", "private", "public", "protected", "internal", "open", "abstract",
        "companion", "package", "import", "return", "if", "else", "when", "for", "while", "do",
        "break", "continue", "try", "catch", "finally", "throw", "new", "this", "super", "null",
        "true", "false", "is", "in", "as", "by", "out", "reified", "where", "typealias",
        "def", "lambda", "from", "with", "yield", "async", "await", "pass", "elif", "and", "or",
        "not", "None", "True", "False", "self", "cls", "global", "nonlocal", "raise", "except",
        "function", "const", "let", "export", "default", "extends", "implements", "typeof",
        "instanceof", "undefined", "void", "fn", "mut", "pub", "impl", "struct", "trait", "match",
        "use", "mod", "crate", "unsafe", "move", "ref", "func", "chan", "defer", "select", "case",
        "switch", "int", "long", "double", "float", "boolean", "bool", "char", "byte", "short",
        "SELECT", "FROM", "WHERE", "INSERT", "UPDATE", "DELETE", "CREATE", "TABLE", "JOIN",
        "LEFT", "RIGHT", "INNER", "ON", "GROUP", "ORDER", "BY", "LIMIT", "AS", "AND", "OR", "NOT",
        "select", "where", "insert", "update", "delete", "create", "table", "join", "limit",
        "echo", "fi", "then", "done", "esac", "export", "local", "exit",
    )

    private val INLINE_CACHE = object : LinkedHashMap<String, AnnotatedString>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, AnnotatedString>?): Boolean = size > 128
    }

    fun highlight(code: String, language: String, isDark: Boolean): AnnotatedString {
        val lang = language.trim().lowercase()
        val cacheKey = "${if (isDark) 1 else 0}|$lang|$code"
        synchronized(INLINE_CACHE) {
            INLINE_CACHE[cacheKey]?.let { return it }
        }
        val p = if (isDark) DarkPalette else LightPalette
        val result = when {
            lang in setOf("xml", "html", "svg", "xhtml") -> highlightMarkup(code, p)
            lang == "json" || lang == "jsonc" -> highlightJson(code, p)
            else -> highlightGeneric(code, lang, p)
        }
        synchronized(INLINE_CACHE) {
            INLINE_CACHE[cacheKey] = result
        }
        return result
    }

    // Precompiled regexes to avoid allocating/compiling Regex objects on every pass during scroll/stream.
    private val XML_COMMENT_RE = Regex("""<!--[\s\S]*?-->""")
    private val XML_TAG_RE = Regex("""</?[A-Za-z][A-Za-z0-9:_-]*""")
    private val XML_ATTR_RE = Regex("""\s([A-Za-z_:][A-Za-z0-9._:-]*)(?==)""")
    private val XML_STRING_RE = Regex(""""[^"]*"|'[^']*'""")
    private val JSON_NUM_RE = Regex("""(?<=[:,\[\s])-?\d+(?:\.\d+)?(?:[eE][+-]?\d+)?""")
    private val JSON_BOOL_NULL_RE = Regex("""\b(true|false|null)\b""")
    private val JSON_STRING_RE = Regex(""""(?:\\.|[^"\\])*"""")

    private fun highlightMarkup(code: String, p: Palette): AnnotatedString = buildAnnotatedString {
        append(code)
        XML_COMMENT_RE.findAll(code).forEach {
            addStyle(SpanStyle(color = p.comment, fontStyle = FontStyle.Italic), it.range.first, it.range.last + 1)
        }
        XML_TAG_RE.findAll(code).forEach {
            addStyle(SpanStyle(color = p.typeOrTag), it.range.first, it.range.last + 1)
        }
        XML_ATTR_RE.findAll(code).forEach {
            val g = it.groups[1] ?: return@forEach
            addStyle(SpanStyle(color = p.annotation), g.range.first, g.range.last + 1)
        }
        XML_STRING_RE.findAll(code).forEach {
            addStyle(SpanStyle(color = p.string), it.range.first, it.range.last + 1)
        }
    }

    private fun highlightJson(code: String, p: Palette): AnnotatedString = buildAnnotatedString {
        append(code)
        JSON_NUM_RE.findAll(code).forEach {
            addStyle(SpanStyle(color = p.number), it.range.first, it.range.last + 1)
        }
        JSON_BOOL_NULL_RE.findAll(code).forEach {
            addStyle(SpanStyle(color = p.keyword), it.range.first, it.range.last + 1)
        }
        JSON_STRING_RE.findAll(code).forEach { m ->
            val after = code.substring((m.range.last + 1).coerceAtMost(code.length)).trimStart()
            val color = if (after.startsWith(":")) p.typeOrTag else p.string
            addStyle(SpanStyle(color = color), m.range.first, m.range.last + 1)
        }
    }

    private fun highlightGeneric(code: String, lang: String, p: Palette): AnnotatedString = buildAnnotatedString {
        append(code)
        val n = code.length
        var i = 0
        val hashComment = lang in setOf("python", "py", "sh", "bash", "zsh", "shell", "yaml", "yml", "toml", "rb", "ruby", "r")

        while (i < n) {
            val ch = code[i]
            when {
                // Line comment //
                ch == '/' && i + 1 < n && code[i + 1] == '/' -> {
                    val end = code.indexOf('\n', i).let { if (it < 0) n else it }
                    addStyle(SpanStyle(color = p.comment, fontStyle = FontStyle.Italic), i, end)
                    i = end
                }

                // Block comment /* ... */
                ch == '/' && i + 1 < n && code[i + 1] == '*' -> {
                    val end = code.indexOf("*/", i + 2).let { if (it < 0) n else it + 2 }
                    addStyle(SpanStyle(color = p.comment, fontStyle = FontStyle.Italic), i, end)
                    i = end
                }

                // Hash comment #
                hashComment && ch == '#' -> {
                    val end = code.indexOf('\n', i).let { if (it < 0) n else it }
                    addStyle(SpanStyle(color = p.comment, fontStyle = FontStyle.Italic), i, end)
                    i = end
                }

                // Strings
                ch == '"' || ch == '\'' || ch == '`' -> {
                    val quote = ch
                    var j = i + 1
                    while (j < n) {
                        if (code[j] == '\\') {
                            j += 2
                            continue
                        }
                        if (code[j] == quote) {
                            j++
                            break
                        }
                        j++
                    }
                    addStyle(SpanStyle(color = p.string), i, j.coerceAtMost(n))
                    i = j
                }

                // Annotation @Foo
                ch == '@' && i + 1 < n && code[i + 1].isLetter() -> {
                    var j = i + 1
                    while (j < n && (code[j].isLetterOrDigit() || code[j] == '_')) j++
                    addStyle(SpanStyle(color = p.annotation), i, j)
                    i = j
                }

                // Numbers
                ch.isDigit() -> {
                    var j = i
                    while (j < n && (code[j].isLetterOrDigit() || code[j] == '.' || code[j] == '_')) j++
                    addStyle(SpanStyle(color = p.number), i, j)
                    i = j
                }

                // Identifiers / keywords / PascalCase types
                ch.isLetter() || ch == '_' -> {
                    var j = i
                    while (j < n && (code[j].isLetterOrDigit() || code[j] == '_')) j++
                    val word = code.substring(i, j)
                    when {
                        word in KEYWORDS -> addStyle(SpanStyle(color = p.keyword), i, j)
                        word[0].isUpperCase() && word.any { it.isLowerCase() } -> addStyle(SpanStyle(color = p.typeOrTag), i, j)
                    }
                    i = j
                }

                else -> i++
            }
        }
    }
}
