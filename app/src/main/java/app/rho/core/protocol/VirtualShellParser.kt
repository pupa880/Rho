package app.rho.core.protocol

/**
 * AST and parser for Rho's sandboxed virtual shell subset.
 *
 * Supported syntax:
 * - Command chaining: `;`, newlines, `&&`, `||`, `\` line continuations, `#` comments
 * - Pipelines: `cmd1 | cmd2 | ...`, optional leading `!` negation
 * - Quoting & escapes: `'...'`, `"..."`, `$'...'`, backslash escapes
 * - Variables & command substitution: `NAME=value`, `$VAR`, `${VAR}`, `${VAR:-default}`, `${#VAR}`, `$?`, `$(...)`, `` `...` ``
 * - Safe redirections: `2>&1`, `1>&2`, `>/dev/null`, `1>/dev/null`, `2>/dev/null`, `&>/dev/null`, `<<< word`
 *
 * File I/O redirections, backgrounding, subshells, and shell control-flow keywords are rejected
 * with clear English errors so execution stays strictly in-memory.
 */
internal enum class ShellListOp {
    SEQ,
    AND,
    OR,
}

internal data class ShellScript(
    val entries: List<ShellListEntry>,
)

internal data class ShellListEntry(
    val pipeline: ShellPipeline,
    val nextOperator: ShellListOp?,
)

internal data class ShellPipeline(
    val negated: Boolean = false,
    val commands: List<ShellSimpleCommand>,
)

internal data class ShellSimpleCommand(
    val assignments: List<ShellAssignment>,
    val words: List<ShellWord>,
    val redirects: List<ShellRedirect>,
)

internal data class ShellAssignment(
    val name: String,
    val value: ShellWord,
)

internal data class ShellWord(
    val parts: List<ShellWordPart>,
) {
    /** True when the word is a single plain literal with no expansions. */
    fun plainLiteralOrNull(): String? =
        if (parts.all { it is ShellWordPart.Literal }) {
            parts.joinToString("") { (it as ShellWordPart.Literal).text }
        } else {
            null
        }
}

internal sealed interface ShellWordPart {
    data class Literal(val text: String, val quoted: Boolean) : ShellWordPart
    data class VarRef(
        val name: String,
        val defaultValue: ShellWord? = null,
        val defaultOnEmpty: Boolean = true,
        val lengthOnly: Boolean = false,
        val quoted: Boolean = false,
    ) : ShellWordPart
    data class CommandSubst(val script: String, val quoted: Boolean = false) : ShellWordPart
}

internal sealed interface ShellRedirect {
    data object MergeStderrToStdout : ShellRedirect
    data object DiscardStdout : ShellRedirect
    data object DiscardStderr : ShellRedirect
    data object DiscardAll : ShellRedirect
    data class HereString(val word: ShellWord) : ShellRedirect
    data class HereDoc(val body: String, val expandVars: Boolean) : ShellRedirect
    data class WriteStdout(val target: ShellWord, val append: Boolean) : ShellRedirect
    data class WriteAll(val target: ShellWord, val append: Boolean) : ShellRedirect
    data class ReadStdin(val target: ShellWord) : ShellRedirect
}

internal object VirtualShellParser {

    private val UNSUPPORTED_KEYWORDS = setOf(
        "for", "while", "until", "if", "then", "elif", "else", "fi",
        "case", "esac", "select", "function", "do", "done", "{", "}", "[[",
    )

    private sealed interface Token {
        data class Word(val word: ShellWord, val startsWithUnquotedLiteral: Boolean) : Token
        data class Op(val text: String) : Token
        data class Redir(val kind: RedirKind) : Token
        data class HereDocBody(val body: String, val expandVars: Boolean) : Token
        data object Newline : Token
    }

    private enum class RedirKind {
        MERGE_ERR_TO_OUT,
        DISCARD_OUT,
        DISCARD_ERR,
        DISCARD_ALL,
        OUT_STDOUT,
        OUT_STDOUT_APPEND,
        OUT_STDERR,
        OUT_ALL,
        OUT_ALL_APPEND,
        IN_STDIN,
        HERE_STRING,
        HERE_DOC,
    }

    fun parse(input: String, allowFileRedirections: Boolean = false): Result<ShellScript> = runCatching {
        val tokens = Lexer(input, allowFileRedirections).tokenize()
        Parser(tokens, allowFileRedirections).parseScript()
    }

    /**
     * Returns true when a parsed script is a single plain command with no shell operators,
     * assignments, expansions, or redirections — suitable for direct connector fast-path.
     */
    fun isSinglePlainCommand(script: ShellScript): Boolean {
        if (script.entries.size != 1) return false
        val pipeline = script.entries.first().pipeline
        if (pipeline.negated || pipeline.commands.size != 1) return false
        val cmd = pipeline.commands.first()
        if (cmd.assignments.isNotEmpty() || cmd.redirects.isNotEmpty() || cmd.words.isEmpty()) return false
        return cmd.words.all { it.plainLiteralOrNull() != null }
    }

    private class Lexer(
        private val src: String,
        private val allowFileRedirections: Boolean = false,
    ) {
        private var pos = 0

        private data class PendingHereDoc(
            val tokenIndex: Int,
            val delimiter: String,
            val stripTabs: Boolean,
            val expandVars: Boolean,
        )

        fun tokenize(): List<Token> {
            val tokens = ArrayList<Token>()
            val pendingHereDocs = ArrayList<PendingHereDoc>()
            while (pos < src.length) {
                skipHorizontalWhitespace()
                if (pos >= src.length) break

                val ch = src[pos]
                if (ch == '#') {
                    skipToEndOfLine()
                    continue
                }
                if (ch == '\n' || ch == '\r') {
                    consumeSingleNewline()
                    if (pendingHereDocs.isNotEmpty()) {
                        for (hd in pendingHereDocs) {
                            val body = readHereDocBody(hd.delimiter, hd.stripTabs)
                            tokens[hd.tokenIndex] = Token.HereDocBody(body = body, expandVars = hd.expandVars)
                        }
                        pendingHereDocs.clear()
                    }
                    consumeNewlines()
                    tokens.add(Token.Newline)
                    continue
                }

                // Multi-char and single-char operators.
                if (startsWith("&&")) {
                    pos += 2
                    tokens.add(Token.Op("&&"))
                    continue
                }
                if (startsWith("||")) {
                    pos += 2
                    tokens.add(Token.Op("||"))
                    continue
                }
                if (startsWith(";;")) {
                    throw IllegalArgumentException("Shell syntax `;;` is not supported in virtual CLI.")
                }
                if (startsWith("<<<")) {
                    pos += 3
                    tokens.add(Token.Redir(RedirKind.HERE_STRING))
                    continue
                }
                if (startsWith("<<")) {
                    if (!allowFileRedirections) {
                        throw IllegalArgumentException("Heredoc (`<<`) is not supported in virtual CLI; use quotes or `<<<`.")
                    }
                    pos += 2
                    val stripTabs = if (pos < src.length && src[pos] == '-') {
                        pos++
                        true
                    } else {
                        false
                    }
                    skipHorizontalWhitespace()
                    if (pos >= src.length || src[pos] == '\n' || src[pos] == '\r') {
                        throw IllegalArgumentException("Expected heredoc delimiter after `<<`.")
                    }
                    val rawDelimWord = readWord(stopAtNewline = true)
                    val delimText = rawDelimWord.plainLiteralOrNull()?.takeIf { it.isNotEmpty() }
                        ?: throw IllegalArgumentException("Heredoc delimiter must be a literal word.")
                    val wasQuoted = rawDelimWord.parts.any { it is ShellWordPart.Literal && it.quoted }
                    tokens.add(Token.Redir(RedirKind.HERE_DOC))
                    val placeholderIdx = tokens.size
                    tokens.add(Token.HereDocBody(body = "", expandVars = !wasQuoted))
                    pendingHereDocs.add(
                        PendingHereDoc(
                            tokenIndex = placeholderIdx,
                            delimiter = delimText,
                            stripTabs = stripTabs,
                            expandVars = !wasQuoted,
                        )
                    )
                    continue
                }
                if (startsWith("&>>")) {
                    if (!allowFileRedirections) {
                        throw IllegalArgumentException("File append redirection (`>>`) is not supported in virtual CLI.")
                    }
                    pos += 3
                    tokens.add(Token.Redir(RedirKind.OUT_ALL_APPEND))
                    continue
                }
                if (startsWith("1>>") && isFdRedirStart(pos)) {
                    if (!allowFileRedirections) {
                        throw IllegalArgumentException("File append redirection (`>>`) is not supported in virtual CLI.")
                    }
                    pos += 3
                    tokens.add(Token.Redir(RedirKind.OUT_STDOUT_APPEND))
                    continue
                }
                if (startsWith(">>")) {
                    if (!allowFileRedirections) {
                        throw IllegalArgumentException("File append redirection (`>>`) is not supported in virtual CLI.")
                    }
                    pos += 2
                    tokens.add(Token.Redir(RedirKind.OUT_STDOUT_APPEND))
                    continue
                }
                if (startsWith("2>&1") || startsWith("1>&2")) {
                    pos += 4
                    tokens.add(Token.Redir(RedirKind.MERGE_ERR_TO_OUT))
                    continue
                }
                if (startsWith("&>") || startsWith(">&")) {
                    pos += 2
                    tokens.add(Token.Redir(RedirKind.OUT_ALL))
                    continue
                }
                if (startsWith("2>") && isFdRedirStart(pos)) {
                    pos += 2
                    tokens.add(Token.Redir(RedirKind.OUT_STDERR))
                    continue
                }
                if (startsWith("1>") && isFdRedirStart(pos)) {
                    pos += 2
                    tokens.add(Token.Redir(RedirKind.OUT_STDOUT))
                    continue
                }
                when (ch) {
                    ';' -> {
                        pos++
                        tokens.add(Token.Op(";"))
                        continue
                    }
                    '|' -> {
                        pos++
                        tokens.add(Token.Op("|"))
                        continue
                    }
                    '&' -> throw IllegalArgumentException("Background execution (`&`) is not supported in virtual CLI.")
                    '(', ')' -> throw IllegalArgumentException("Subshell grouping (`(...)`) is not supported in virtual CLI.")
                    '>' -> {
                        pos++
                        tokens.add(Token.Redir(RedirKind.OUT_STDOUT))
                        continue
                    }
                    '<' -> {
                        if (!allowFileRedirections) {
                            throw IllegalArgumentException("File input redirection (`<`) is not supported in virtual CLI; pipe input or use `<<<`.")
                        }
                        pos++
                        tokens.add(Token.Redir(RedirKind.IN_STDIN))
                        continue
                    }
                }

                // Read a shell word.
                val wordStart = pos
                val startsUnquoted = src[wordStart] != '\'' && src[wordStart] != '"' && !startsWith("$'")
                val word = readWord(stopAtNewline = true)
                tokens.add(Token.Word(word, startsUnquoted))
            }
            if (pendingHereDocs.isNotEmpty()) {
                throw IllegalArgumentException("Unterminated heredoc (missing `${pendingHereDocs.first().delimiter}`).")
            }
            return tokens
        }

        private fun consumeSingleNewline() {
            if (pos < src.length && src[pos] == '\r') pos++
            if (pos < src.length && src[pos] == '\n') pos++
        }

        private fun readHereDocBody(delimiter: String, stripTabs: Boolean): String {
            val sb = StringBuilder()
            while (pos < src.length) {
                val lineStart = pos
                while (pos < src.length && src[pos] != '\n' && src[pos] != '\r') pos++
                val rawLine = src.substring(lineStart, pos)
                val line = if (stripTabs) rawLine.trimStart('\t') else rawLine
                val hadNewline = pos < src.length
                if (hadNewline) consumeSingleNewline()
                if (line == delimiter) {
                    return sb.toString()
                }
                sb.append(line)
                if (hadNewline) sb.append('\n')
            }
            throw IllegalArgumentException("Unterminated heredoc (missing `$delimiter`).")
        }

        private fun isFdRedirStart(index: Int): Boolean {
            if (index == 0) return true
            val prev = src[index - 1]
            return prev == ' ' || prev == '\t' || prev == ';' || prev == '|' || prev == '&' || prev == '\n' || prev == '\r'
        }

        private fun skipHorizontalWhitespace() {
            while (pos < src.length) {
                val c = src[pos]
                if (c == ' ' || c == '\t') {
                    pos++
                } else if (c == '\\' && isLineContinuation(pos)) {
                    consumeLineContinuation()
                } else {
                    break
                }
            }
        }

        private fun isLineContinuation(index: Int): Boolean {
            if (index + 1 >= src.length) return false
            return src[index + 1] == '\n' ||
                (src[index + 1] == '\r' && index + 2 < src.length && src[index + 2] == '\n')
        }

        private fun consumeLineContinuation() {
            pos++ // '\'
            if (pos < src.length && src[pos] == '\r') pos++
            if (pos < src.length && src[pos] == '\n') pos++
        }

        private fun consumeNewlines() {
            while (pos < src.length && (src[pos] == '\n' || src[pos] == '\r')) {
                pos++
            }
        }

        private fun skipToEndOfLine() {
            while (pos < src.length && src[pos] != '\n' && src[pos] != '\r') {
                pos++
            }
        }

        private fun startsWith(prefix: String): Boolean = src.startsWith(prefix, pos)

        private fun readWord(stopAtNewline: Boolean): ShellWord {
            val parts = ArrayList<ShellWordPart>()
            val literalBuf = StringBuilder()

            fun flushLiteral(quoted: Boolean) {
                if (literalBuf.isNotEmpty()) {
                    parts.add(ShellWordPart.Literal(literalBuf.toString(), quoted))
                    literalBuf.setLength(0)
                }
            }

            while (pos < src.length) {
                val ch = src[pos]
                if (ch == ' ' || ch == '\t') break
                if (stopAtNewline && (ch == '\n' || ch == '\r')) break
                if (ch == ';' || ch == '|' || ch == '&' || ch == '>' || ch == '<' || ch == '(' || ch == ')') break

                if (ch == '\\') {
                    if (isLineContinuation(pos)) {
                        consumeLineContinuation()
                        continue
                    }
                    if (pos + 1 >= src.length) {
                        throw IllegalArgumentException("Unclosed trailing backslash escape in command.")
                    }
                    flushLiteral(quoted = false)
                    pos++
                    parts.add(ShellWordPart.Literal(src[pos].toString(), quoted = true))
                    pos++
                    continue
                }

                if (ch == '\'') {
                    flushLiteral(quoted = false)
                    parts.add(ShellWordPart.Literal(readSingleQuoted(), quoted = true))
                    continue
                }

                if (ch == '"') {
                    flushLiteral(quoted = false)
                    readDoubleQuotedInto(parts)
                    continue
                }

                if (ch == '$' && pos + 1 < src.length && src[pos + 1] == '\'') {
                    flushLiteral(quoted = false)
                    parts.add(ShellWordPart.Literal(readAnsiCQuoted(), quoted = true))
                    continue
                }

                if (ch == '$') {
                    flushLiteral(quoted = false)
                    parts.add(readDollarExpansion(quoted = false))
                    continue
                }

                if (ch == '`') {
                    flushLiteral(quoted = false)
                    parts.add(ShellWordPart.CommandSubst(readBacktickSubstitution(), quoted = false))
                    continue
                }

                literalBuf.append(ch)
                pos++
            }
            flushLiteral(quoted = false)
            return ShellWord(parts)
        }

        private fun readSingleQuoted(): String {
            pos++ // opening '\''
            val sb = StringBuilder()
            while (pos < src.length) {
                val ch = src[pos++]
                if (ch == '\'') return sb.toString()
                sb.append(ch)
            }
            throw IllegalArgumentException("Unclosed single quote in command.")
        }

        private fun readAnsiCQuoted(): String {
            pos += 2 // "$'"
            val sb = StringBuilder()
            while (pos < src.length) {
                val ch = src[pos++]
                if (ch == '\'') return sb.toString()
                if (ch == '\\') {
                    if (pos >= src.length) throw IllegalArgumentException("Unclosed ANSI-C quote in command.")
                    val esc = src[pos++]
                    when (esc) {
                        'n' -> sb.append('\n')
                        't' -> sb.append('\t')
                        'r' -> sb.append('\r')
                        '\\' -> sb.append('\\')
                        '\'' -> sb.append('\'')
                        '"' -> sb.append('"')
                        '0' -> sb.append('\u0000')
                        else -> {
                            sb.append('\\')
                            sb.append(esc)
                        }
                    }
                } else {
                    sb.append(ch)
                }
            }
            throw IllegalArgumentException("Unclosed ANSI-C quote in command.")
        }

        private fun readDoubleQuotedInto(out: MutableList<ShellWordPart>) {
            pos++ // opening '"'
            val buf = StringBuilder()
            var emittedAny = false

            fun flush() {
                if (buf.isNotEmpty()) {
                    out.add(ShellWordPart.Literal(buf.toString(), quoted = true))
                    buf.setLength(0)
                    emittedAny = true
                }
            }

            while (pos < src.length) {
                val ch = src[pos]
                if (ch == '"') {
                    pos++
                    flush()
                    if (!emittedAny) {
                        out.add(ShellWordPart.Literal("", quoted = true))
                    }
                    return
                }
                if (ch == '\\') {
                    if (isLineContinuation(pos)) {
                        consumeLineContinuation()
                        continue
                    }
                    if (pos + 1 >= src.length) {
                        throw IllegalArgumentException("Unclosed double quote in command.")
                    }
                    val next = src[pos + 1]
                    if (next == '"' || next == '\\' || next == '$' || next == '`') {
                        buf.append(next)
                        pos += 2
                    } else {
                        buf.append('\\')
                        pos++
                    }
                    continue
                }
                if (ch == '$') {
                    flush()
                    out.add(readDollarExpansion(quoted = true))
                    emittedAny = true
                    continue
                }
                if (ch == '`') {
                    flush()
                    out.add(ShellWordPart.CommandSubst(readBacktickSubstitution(), quoted = true))
                    emittedAny = true
                    continue
                }
                buf.append(ch)
                pos++
            }
            throw IllegalArgumentException("Unclosed double quote in command.")
        }

        private fun readDollarExpansion(quoted: Boolean): ShellWordPart {
            pos++ // '$'
            if (pos >= src.length) {
                return ShellWordPart.Literal("$", quoted = quoted)
            }
            val next = src[pos]
            if (next == '(') {
                if (pos + 1 < src.length && src[pos + 1] == '(') {
                    throw IllegalArgumentException("Arithmetic expansion (`$((...))`) is not supported in virtual CLI.")
                }
                return ShellWordPart.CommandSubst(readCommandSubstitution(), quoted = quoted)
            }
            if (next == '{') {
                return readBracedVarExpansion(quoted = quoted)
            }
            if (next == '?') {
                pos++
                return ShellWordPart.VarRef(name = "?", quoted = quoted)
            }
            if (isVarNameStart(next)) {
                val start = pos
                pos++
                while (pos < src.length && isVarNamePart(src[pos])) pos++
                return ShellWordPart.VarRef(name = src.substring(start, pos), quoted = quoted)
            }
            return ShellWordPart.Literal("$", quoted = quoted)
        }

        private fun readBracedVarExpansion(quoted: Boolean): ShellWordPart {
            pos++ // '{'
            if (pos >= src.length) throw IllegalArgumentException("Unclosed `${'$'}{...}` variable expansion.")

            var lengthOnly = false
            if (src[pos] == '#') {
                lengthOnly = true
                pos++
            }
            val nameStart = pos
            if (pos < src.length && src[pos] == '?') {
                pos++
            } else {
                if (pos >= src.length || !isVarNameStart(src[pos])) {
                    throw IllegalArgumentException("Invalid variable name in `${'$'}{...}` expansion.")
                }
                pos++
                while (pos < src.length && isVarNamePart(src[pos])) pos++
            }
            val name = src.substring(nameStart, pos)
            if (pos >= src.length) throw IllegalArgumentException("Unclosed `${'$'}{...}` variable expansion.")

            if (src[pos] == '}') {
                pos++
                return ShellWordPart.VarRef(name = name, lengthOnly = lengthOnly, quoted = quoted)
            }
            if (!lengthOnly && (startsWith(":-") || src[pos] == '-')) {
                val onEmpty = startsWith(":-")
                pos += if (onEmpty) 2 else 1
                val defaultText = readUntilMatchingBrace()
                val defaultWord = parseSimpleFallbackWord(defaultText)
                return ShellWordPart.VarRef(
                    name = name,
                    defaultValue = defaultWord,
                    defaultOnEmpty = onEmpty,
                    quoted = quoted,
                )
            }
            throw IllegalArgumentException("Unsupported parameter expansion modifier in `${'$'}{$name...}`.")
        }

        private fun readUntilMatchingBrace(): String {
            val sb = StringBuilder()
            var depth = 1
            var inSingle = false
            var inDouble = false
            while (pos < src.length) {
                val ch = src[pos++]
                if (inSingle) {
                    if (ch == '\'') inSingle = false
                    sb.append(ch)
                    continue
                }
                if (ch == '\\' && pos < src.length) {
                    sb.append(ch)
                    sb.append(src[pos++])
                    continue
                }
                if (ch == '"' && !inSingle) {
                    inDouble = !inDouble
                    sb.append(ch)
                    continue
                }
                if (!inDouble && ch == '\'') {
                    inSingle = true
                    sb.append(ch)
                    continue
                }
                if (ch == '{') depth++
                if (ch == '}') {
                    depth--
                    if (depth == 0) return sb.toString()
                }
                sb.append(ch)
            }
            throw IllegalArgumentException("Unclosed `${'$'}{...}` variable expansion.")
        }

        private fun parseSimpleFallbackWord(text: String): ShellWord {
            if (text.isEmpty()) return ShellWord(listOf(ShellWordPart.Literal("", quoted = true)))
            // Re-lex as a single word if no unquoted operators; fallback to literal.
            val lexer = Lexer(text)
            val word = runCatching { lexer.readWord(stopAtNewline = false) }.getOrNull()
            return if (word != null && lexer.pos == text.length) {
                word
            } else {
                ShellWord(listOf(ShellWordPart.Literal(text, quoted = true)))
            }
        }

        private fun readCommandSubstitution(): String {
            pos++ // '('
            val sb = StringBuilder()
            var depth = 1
            var inSingle = false
            var inDouble = false
            while (pos < src.length) {
                val ch = src[pos++]
                if (inSingle) {
                    if (ch == '\'') inSingle = false
                    sb.append(ch)
                    continue
                }
                if (ch == '\\' && pos < src.length) {
                    sb.append(ch)
                    sb.append(src[pos++])
                    continue
                }
                if (ch == '$' && pos < src.length && src[pos] == '(') {
                    val nested = readCommandSubstitution()
                    sb.append("$(").append(nested).append(')')
                    continue
                }
                if (ch == '"') {
                    inDouble = !inDouble
                    sb.append(ch)
                    continue
                }
                if (!inDouble && ch == '\'') {
                    inSingle = true
                    sb.append(ch)
                    continue
                }
                if (!inDouble) {
                    if (ch == '(') depth++
                    if (ch == ')') {
                        depth--
                        if (depth == 0) return sb.toString()
                    }
                }
                sb.append(ch)
            }
            throw IllegalArgumentException("Unclosed command substitution `$(...)`.")
        }

        private fun readBacktickSubstitution(): String {
            pos++ // '`'
            val sb = StringBuilder()
            while (pos < src.length) {
                val ch = src[pos++]
                if (ch == '`') return sb.toString()
                if (ch == '\\' && pos < src.length) {
                    val next = src[pos]
                    if (next == '$' || next == '`' || next == '\\') {
                        sb.append(next)
                        pos++
                    } else {
                        sb.append('\\')
                    }
                    continue
                }
                sb.append(ch)
            }
            throw IllegalArgumentException("Unclosed backtick command substitution.")
        }
    }

    private class Parser(
        private val tokens: List<Token>,
        private val allowFileRedirections: Boolean = false,
    ) {
        private var idx = 0

        fun parseScript(): ShellScript {
            val entries = ArrayList<ShellListEntry>()
            skipNewlines()
            while (idx < tokens.size) {
                val pipeline = parsePipeline()
                var op: ShellListOp? = null
                if (idx < tokens.size) {
                    when (val tok = tokens[idx]) {
                        is Token.Op -> {
                            op = when (tok.text) {
                                ";" -> ShellListOp.SEQ
                                "&&" -> ShellListOp.AND
                                "||" -> ShellListOp.OR
                                else -> throw IllegalArgumentException("Unexpected operator `${tok.text}`.")
                            }
                            idx++
                            skipNewlines()
                            if ((op == ShellListOp.AND || op == ShellListOp.OR) && idx >= tokens.size) {
                                throw IllegalArgumentException("Expected command after `${tok.text}`.")
                            }
                        }
                        is Token.Newline -> {
                            skipNewlines()
                            if (idx < tokens.size) {
                                op = ShellListOp.SEQ
                            }
                        }
                        else -> throw IllegalArgumentException("Unexpected token while parsing command list.")
                    }
                }
                entries.add(ShellListEntry(pipeline = pipeline, nextOperator = op))
            }
            return ShellScript(entries)
        }

        private fun parsePipeline(): ShellPipeline {
            var negated = false
            val firstWord = (tokens.getOrNull(idx) as? Token.Word)
            if (firstWord != null && firstWord.startsWithUnquotedLiteral && firstWord.word.plainLiteralOrNull() == "!") {
                negated = true
                idx++
            }
            val commands = ArrayList<ShellSimpleCommand>()
            commands.add(parseSimpleCommand())
            while (idx < tokens.size) {
                val tok = tokens[idx]
                if (tok is Token.Op && tok.text == "|") {
                    idx++
                    skipNewlines()
                    if (idx >= tokens.size) {
                        throw IllegalArgumentException("Expected command after `|`.")
                    }
                    commands.add(parseSimpleCommand())
                } else {
                    break
                }
            }
            return ShellPipeline(negated = negated, commands = commands)
        }

        private fun parseSimpleCommand(): ShellSimpleCommand {
            val assignments = ArrayList<ShellAssignment>()
            val words = ArrayList<ShellWord>()
            val redirects = ArrayList<ShellRedirect>()

            while (idx < tokens.size) {
                when (val tok = tokens[idx]) {
                    is Token.Op, is Token.Newline -> break
                    is Token.Redir -> {
                        idx++
                        redirects.add(parseRedirect(tok.kind))
                    }
                    is Token.HereDocBody -> {
                        // Consumed by parseRedirect(HERE_DOC)
                        idx++
                    }
                    is Token.Word -> {
                        if (words.isEmpty()) {
                            val plain = tok.word.plainLiteralOrNull()
                            if (tok.startsWithUnquotedLiteral && plain != null && plain in UNSUPPORTED_KEYWORDS) {
                                throw IllegalArgumentException(
                                    "Shell control-flow keyword `$plain` is not supported in virtual CLI.",
                                )
                            }
                            val assignment = trySplitAssignment(tok)
                            if (assignment != null) {
                                assignments.add(assignment)
                                idx++
                                continue
                            }
                        }
                        words.add(tok.word)
                        idx++
                    }
                }
            }

            if (assignments.isEmpty() && words.isEmpty() && redirects.isEmpty()) {
                throw IllegalArgumentException("Expected command.")
            }
            return ShellSimpleCommand(assignments = assignments, words = words, redirects = redirects)
        }

        private fun parseRedirect(kind: RedirKind): ShellRedirect {
            return when (kind) {
                RedirKind.MERGE_ERR_TO_OUT -> ShellRedirect.MergeStderrToStdout
                RedirKind.DISCARD_OUT -> ShellRedirect.DiscardStdout
                RedirKind.DISCARD_ERR -> ShellRedirect.DiscardStderr
                RedirKind.DISCARD_ALL -> ShellRedirect.DiscardAll
                RedirKind.HERE_STRING -> {
                    val wordTok = tokens.getOrNull(idx) as? Token.Word
                        ?: throw IllegalArgumentException("Expected word after `<<<`.")
                    idx++
                    ShellRedirect.HereString(wordTok.word)
                }
                RedirKind.HERE_DOC -> {
                    val bodyTok = tokens.getOrNull(idx) as? Token.HereDocBody
                        ?: throw IllegalArgumentException("Expected heredoc body after `<<`.")
                    idx++
                    ShellRedirect.HereDoc(body = bodyTok.body, expandVars = bodyTok.expandVars)
                }
                RedirKind.IN_STDIN -> {
                    val targetTok = tokens.getOrNull(idx) as? Token.Word
                        ?: throw IllegalArgumentException("Expected input file path after `<`.")
                    idx++
                    ShellRedirect.ReadStdin(targetTok.word)
                }
                RedirKind.OUT_STDOUT,
                RedirKind.OUT_STDOUT_APPEND,
                RedirKind.OUT_STDERR,
                RedirKind.OUT_ALL,
                RedirKind.OUT_ALL_APPEND,
                -> {
                    val targetTok = tokens.getOrNull(idx) as? Token.Word
                        ?: throw IllegalArgumentException("Expected redirection target.")
                    idx++
                    val target = targetTok.word.plainLiteralOrNull()
                    if (target == "/dev/null") {
                        when (kind) {
                            RedirKind.OUT_STDOUT, RedirKind.OUT_STDOUT_APPEND -> ShellRedirect.DiscardStdout
                            RedirKind.OUT_STDERR -> ShellRedirect.DiscardStderr
                            RedirKind.OUT_ALL, RedirKind.OUT_ALL_APPEND -> ShellRedirect.DiscardAll
                        }
                    } else if (allowFileRedirections) {
                        when (kind) {
                            RedirKind.OUT_STDOUT -> ShellRedirect.WriteStdout(targetTok.word, append = false)
                            RedirKind.OUT_STDOUT_APPEND -> ShellRedirect.WriteStdout(targetTok.word, append = true)
                            RedirKind.OUT_ALL -> ShellRedirect.WriteAll(targetTok.word, append = false)
                            RedirKind.OUT_ALL_APPEND -> ShellRedirect.WriteAll(targetTok.word, append = true)
                            RedirKind.OUT_STDERR -> throw IllegalArgumentException(
                                "Stderr file redirection (`2>`) is only supported for `/dev/null`; use `2>&1` or `&>` instead.",
                            )
                        }
                    } else {
                        throw IllegalArgumentException(
                            "File redirection to `${target ?: "<dynamic>"}` is not supported in virtual CLI (only `/dev/null` and `2>&1`).",
                        )
                    }
                }
            }
        }

        private fun trySplitAssignment(tok: Token.Word): ShellAssignment? {
            if (!tok.startsWithUnquotedLiteral) return null
            val firstPart = tok.word.parts.firstOrNull() as? ShellWordPart.Literal ?: return null
            if (firstPart.quoted) return null
            val eqIdx = firstPart.text.indexOf('=')
            if (eqIdx <= 0) return null
            val name = firstPart.text.substring(0, eqIdx)
            if (!isValidVarName(name)) return null

            val restFirst = firstPart.text.substring(eqIdx + 1)
            val valueParts = ArrayList<ShellWordPart>()
            if (restFirst.isNotEmpty() || tok.word.parts.size == 1) {
                valueParts.add(ShellWordPart.Literal(restFirst, quoted = false))
            }
            for (i in 1 until tok.word.parts.size) {
                valueParts.add(tok.word.parts[i])
            }
            return ShellAssignment(name = name, value = ShellWord(valueParts))
        }

        private fun skipNewlines() {
            while (idx < tokens.size && tokens[idx] is Token.Newline) {
                idx++
            }
        }
    }

    private fun isVarNameStart(ch: Char): Boolean = ch == '_' || ch in 'a'..'z' || ch in 'A'..'Z'
    private fun isVarNamePart(ch: Char): Boolean = isVarNameStart(ch) || ch in '0'..'9'
    internal fun isValidVarName(name: String): Boolean =
        name.isNotEmpty() && isVarNameStart(name[0]) && name.all(::isVarNamePart)
}
