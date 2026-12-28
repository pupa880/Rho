package app.rho.shell.core

/**
 * Recursive-descent parser for Rho's sandboxed POSIX-like shell subset.
 */
internal object ShellParser {

    fun parse(input: String): Result<ShellScript> = runCatching {
        Parser(normalizeContinuations(input)).parseScript()
    }

    fun isValidVarName(name: String): Boolean {
        if (name.isEmpty()) return false
        val first = name[0]
        if (first != '_' && first !in 'a'..'z' && first !in 'A'..'Z') return false
        return name.all { it == '_' || it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' }
    }

    private fun normalizeContinuations(input: String): String {
        val sb = StringBuilder(input.length)
        var i = 0
        var inSingle = false
        while (i < input.length) {
            val ch = input[i]
            if (ch == '\'' && (i == 0 || input[i - 1] != '\\')) {
                inSingle = !inSingle
                sb.append(ch)
                i++
                continue
            }
            if (!inSingle && ch == '\\' && i + 1 < input.length && input[i + 1] == '\n') {
                i += 2
                continue
            }
            if (!inSingle && ch == '\\' && i + 2 < input.length && input[i + 1] == '\r' && input[i + 2] == '\n') {
                i += 3
                continue
            }
            sb.append(ch)
            i++
        }
        return sb.toString()
    }

    private class Parser(private val src: String) {
        private var pos = 0

        fun parseScript(): ShellScript {
            val entries = ArrayList<ShellListEntry>()
            val pendingHereDocs = ArrayList<PendingHereDoc>()

            while (true) {
                skipSpacesAndComments()
                while (pos < src.length && (src[pos] == '\n' || src[pos] == '\r')) {
                    consumeNewlineWithHereDocs(pendingHereDocs)
                    skipSpacesAndComments()
                }
                if (pos >= src.length) break
                if (src[pos] == ';') {
                    pos++
                    continue
                }

                val pipeline = parsePipeline(pendingHereDocs)
                skipSpacesAndComments()
                val op = when {
                    match("&&") -> ShellListOp.AND
                    match("||") -> ShellListOp.OR
                    pos < src.length && src[pos] == ';' -> {
                        pos++
                        ShellListOp.SEQ
                    }
                    pos < src.length && (src[pos] == '\n' || src[pos] == '\r') -> {
                        consumeNewlineWithHereDocs(pendingHereDocs)
                        ShellListOp.SEQ
                    }
                    else -> null
                }
                entries.add(ShellListEntry(pipeline, op))
                if (op == null) break
            }

            if (pendingHereDocs.isNotEmpty()) {
                val missing = pendingHereDocs.first().delimiter
                throw IllegalArgumentException("Unterminated heredoc expecting '$missing'")
            }
            return ShellScript(entries)
        }

        private class PendingHereDoc(
            val delimiter: String,
            val expandVars: Boolean,
            val stripTabs: Boolean,
            val assign: (String) -> Unit,
        )

        private fun consumeNewlineWithHereDocs(pending: MutableList<PendingHereDoc>) {
            if (pos < src.length && src[pos] == '\r') pos++
            if (pos < src.length && src[pos] == '\n') pos++
            if (pending.isEmpty()) return
            val queue = ArrayList(pending)
            pending.clear()
            for (hd in queue) {
                val body = StringBuilder()
                var closed = false
                while (pos < src.length) {
                    val lineStart = pos
                    while (pos < src.length && src[pos] != '\n' && src[pos] != '\r') pos++
                    val rawLine = src.substring(lineStart, pos)
                    if (pos < src.length && src[pos] == '\r') pos++
                    if (pos < src.length && src[pos] == '\n') pos++
                    val check = if (hd.stripTabs) rawLine.trimStart('\t') else rawLine
                    if (check == hd.delimiter) {
                        closed = true
                        break
                    }
                    body.append(if (hd.stripTabs) rawLine.trimStart('\t') else rawLine).append('\n')
                }
                if (!closed) {
                    throw IllegalArgumentException("Unterminated heredoc expecting '${hd.delimiter}'")
                }
                hd.assign(body.toString())
            }
        }

        private fun parsePipeline(pendingHereDocs: MutableList<PendingHereDoc>): ShellPipeline {
            skipSpacesAndComments()
            var negated = false
            if (pos < src.length && src[pos] == '!' && (pos + 1 >= src.length || src[pos + 1].isWhitespace())) {
                negated = true
                pos++
                skipSpacesAndComments()
            }
            val commands = ArrayList<ShellSimpleCommand>()
            commands.add(parseSimpleCommand(pendingHereDocs))
            while (true) {
                skipSpacesAndComments()
                if (pos < src.length && src[pos] == '|' && (pos + 1 >= src.length || src[pos + 1] != '|')) {
                    pos++
                    skipSpacesAndComments()
                    while (pos < src.length && (src[pos] == '\n' || src[pos] == '\r')) {
                        consumeNewlineWithHereDocs(pendingHereDocs)
                        skipSpacesAndComments()
                    }
                    if (pos >= src.length) throw IllegalArgumentException("Expected command after '|'")
                    commands.add(parseSimpleCommand(pendingHereDocs))
                } else {
                    break
                }
            }
            return ShellPipeline(negated, commands)
        }

        private fun parseSimpleCommand(pendingHereDocs: MutableList<PendingHereDoc>): ShellSimpleCommand {
            val assignments = ArrayList<ShellAssignment>()
            val words = ArrayList<ShellWord>()
            val redirects = ArrayList<ShellRedirect>()

            while (true) {
                skipSpaces()
                if (pos >= src.length) break
                val ch = src[pos]
                if (ch == '#' && words.isEmpty() && assignments.isEmpty() && redirects.isEmpty()) {
                    skipToEndOfLine()
                    break
                }
                if (ch == '#' && pos > 0 && src[pos - 1].isWhitespace()) {
                    skipToEndOfLine()
                    break
                }
                if (ch == ';' || ch == '\n' || ch == '\r' || ch == '|') break
                if (ch == '&' && pos + 1 < src.length && src[pos + 1] == '&') break

                val redir = tryParseRedirect(pendingHereDocs)
                if (redir != null) {
                    redirects.add(redir)
                    continue
                }
                if (ch == '&') {
                    throw IllegalArgumentException("Background execution '&' is not supported")
                }
                if (ch == '(' || ch == ')') {
                    throw IllegalArgumentException("Subshell syntax '$ch' is not supported; use '\$(...)'")
                }

                if (words.isEmpty()) {
                    val assign = tryParseAssignment()
                    if (assign != null) {
                        assignments.add(assign)
                        continue
                    }
                }
                words.add(parseWord())
            }
            return ShellSimpleCommand(assignments, words, redirects)
        }

        private fun tryParseRedirect(pendingHereDocs: MutableList<PendingHereDoc>): ShellRedirect? {
            val saved = pos
            // Special fd merges & /dev/null shortcuts
            if (match("2>&1")) return ShellRedirect.MergeStderrToStdout
            if (match("1>&2")) return ShellRedirect.MergeStdoutToStderr
            if (match("&>>")) {
                val target = parseRedirectTarget()
                return if (isDevNull(target)) ShellRedirect.DiscardAll else ShellRedirect.WriteAll(target, append = true)
            }
            if (match("&>")) {
                val target = parseRedirectTarget()
                return if (isDevNull(target)) ShellRedirect.DiscardAll else ShellRedirect.WriteAll(target, append = false)
            }
            if (match("2>>")) {
                val target = parseRedirectTarget()
                return if (isDevNull(target)) ShellRedirect.DiscardStderr else ShellRedirect.WriteStderr(target, append = true)
            }
            if (match("2>")) {
                val target = parseRedirectTarget()
                return if (isDevNull(target)) ShellRedirect.DiscardStderr else ShellRedirect.WriteStderr(target, append = false)
            }
            if (match("1>>") || match(">>")) {
                val target = parseRedirectTarget()
                return if (isDevNull(target)) ShellRedirect.DiscardStdout else ShellRedirect.WriteStdout(target, append = true)
            }
            if (match("1>") || match(">")) {
                val target = parseRedirectTarget()
                return if (isDevNull(target)) ShellRedirect.DiscardStdout else ShellRedirect.WriteStdout(target, append = false)
            }
            if (match("<<<")) {
                skipSpaces()
                val word = parseWord()
                return ShellRedirect.HereString(word)
            }
            if (match("<<")) {
                val stripTabs = match("-")
                skipSpaces()
                val (delim, quoted) = parseHereDocDelimiter()
                if (delim.isEmpty()) throw IllegalArgumentException("Missing heredoc delimiter")
                var holder = ShellRedirect.HereDoc("", expandVars = !quoted)
                pendingHereDocs.add(
                    PendingHereDoc(delim, expandVars = !quoted, stripTabs = stripTabs) { body ->
                        holder = ShellRedirect.HereDoc(body, expandVars = !quoted)
                    },
                )
                return RedirectSlot { holder }
            }
            if (match("<")) {
                val target = parseRedirectTarget()
                return ShellRedirect.ReadStdin(target)
            }
            pos = saved
            return null
        }

        private fun parseHereDocDelimiter(): Pair<String, Boolean> {
            val sb = StringBuilder()
            var quoted = false
            while (pos < src.length && !src[pos].isWhitespace() && src[pos] !in ";|&<>") {
                val ch = src[pos]
                if (ch == '\'' || ch == '"') {
                    quoted = true
                    pos++
                    while (pos < src.length && src[pos] != ch) {
                        sb.append(src[pos++])
                    }
                    if (pos >= src.length) throw IllegalArgumentException("Unclosed quote in heredoc delimiter")
                    pos++
                } else if (ch == '\\' && pos + 1 < src.length) {
                    quoted = true
                    pos++
                    sb.append(src[pos++])
                } else {
                    sb.append(ch)
                    pos++
                }
            }
            return sb.toString() to quoted
        }

        private fun parseRedirectTarget(): ShellWord {
            skipSpaces()
            if (pos >= src.length || src[pos] in "\n\r;|") {
                throw IllegalArgumentException("Missing redirection target")
            }
            return parseWord()
        }

        private fun isDevNull(word: ShellWord): Boolean =
            word.parts.size == 1 && (word.parts[0] as? ShellWordPart.Literal)?.text == "/dev/null"

        private fun tryParseAssignment(): ShellAssignment? {
            val saved = pos
            val start = pos
            while (pos < src.length && (src[pos] == '_' || src[pos] in 'a'..'z' || src[pos] in 'A'..'Z' || src[pos] in '0'..'9')) {
                pos++
            }
            if (pos == start || pos >= src.length || src[pos] != '=') {
                pos = saved
                return null
            }
            val name = src.substring(start, pos)
            if (!isValidVarName(name)) {
                pos = saved
                return null
            }
            pos++ // consume '='
            val value = if (pos >= src.length || src[pos].isWhitespace() || src[pos] in ";|&<>") {
                ShellWord(emptyList())
            } else {
                parseWord()
            }
            return ShellAssignment(name, value)
        }

        private fun parseWord(): ShellWord {
            val parts = ArrayList<ShellWordPart>()
            val lit = StringBuilder()
            var litAllowGlob = true

            fun flushLit() {
                if (lit.isNotEmpty()) {
                    parts.add(ShellWordPart.Literal(lit.toString(), allowGlob = litAllowGlob))
                    lit.setLength(0)
                }
                litAllowGlob = true
            }

            while (pos < src.length) {
                val ch = src[pos]
                if (ch.isWhitespace() || ch in ";|&<>") break
                when (ch) {
                    '\'' -> {
                        flushLit()
                        pos++
                        val sb = StringBuilder()
                        while (pos < src.length && src[pos] != '\'') sb.append(src[pos++])
                        if (pos >= src.length) throw IllegalArgumentException("Unclosed single quote")
                        pos++
                        parts.add(ShellWordPart.Literal(sb.toString(), allowGlob = false))
                    }
                    '"' -> {
                        flushLit()
                        pos++
                        parseDoubleQuoted(parts)
                    }
                    '\\' -> {
                        if (pos + 1 < src.length) {
                            val next = src[pos + 1]
                            if (next == '*' || next == '?' || next == '[') {
                                flushLit()
                                parts.add(ShellWordPart.Literal(next.toString(), allowGlob = false))
                            } else {
                                lit.append(next)
                            }
                            pos += 2
                        } else {
                            throw IllegalArgumentException("Trailing backslash escape")
                        }
                    }
                    '$' -> {
                        if (pos + 1 < src.length && src[pos + 1] == '\'') {
                            flushLit()
                            pos += 2
                            parts.add(ShellWordPart.Literal(parseAnsiCQuoted(), allowGlob = false))
                        } else {
                            flushLit()
                            parts.add(parseDollarExpr(quoted = false))
                        }
                    }
                    '`' -> {
                        flushLit()
                        parts.add(ShellWordPart.CommandSubst(parseBacktick(), quoted = false))
                    }
                    else -> {
                        lit.append(ch)
                        pos++
                    }
                }
            }
            flushLit()
            return ShellWord(parts)
        }

        private fun parseDoubleQuoted(out: MutableList<ShellWordPart>) {
            val lit = StringBuilder()
            fun flushLit() {
                if (lit.isNotEmpty()) {
                    out.add(ShellWordPart.Literal(lit.toString(), allowGlob = false))
                    lit.setLength(0)
                }
            }
            while (pos < src.length) {
                val ch = src[pos]
                when (ch) {
                    '"' -> {
                        flushLit()
                        pos++
                        return
                    }
                    '\\' -> {
                        if (pos + 1 >= src.length) throw IllegalArgumentException("Unclosed double quote")
                        val next = src[pos + 1]
                        if (next in "\"\\$`") {
                            lit.append(next)
                        } else {
                            lit.append('\\').append(next)
                        }
                        pos += 2
                    }
                    '$' -> {
                        flushLit()
                        out.add(parseDollarExpr(quoted = true))
                    }
                    '`' -> {
                        flushLit()
                        out.add(ShellWordPart.CommandSubst(parseBacktick(), quoted = true))
                    }
                    else -> {
                        lit.append(ch)
                        pos++
                    }
                }
            }
            throw IllegalArgumentException("Unclosed double quote")
        }

        private fun parseAnsiCQuoted(): String {
            val sb = StringBuilder()
            while (pos < src.length) {
                val ch = src[pos++]
                if (ch == '\'') return sb.toString()
                if (ch == '\\' && pos < src.length) {
                    when (val esc = src[pos++]) {
                        'n' -> sb.append('\n')
                        't' -> sb.append('\t')
                        'r' -> sb.append('\r')
                        '\\' -> sb.append('\\')
                        '\'' -> sb.append('\'')
                        '0' -> sb.append('\u0000')
                        else -> sb.append('\\').append(esc)
                    }
                } else {
                    sb.append(ch)
                }
            }
            throw IllegalArgumentException("Unclosed \$'...' quote")
        }

        private fun parseDollarExpr(quoted: Boolean): ShellWordPart {
            pos++ // consume '$'
            if (pos >= src.length) return ShellWordPart.Literal("$", allowGlob = false)
            val next = src[pos]
            if (next == '?') {
                pos++
                return ShellWordPart.VarRef("?", quoted = quoted)
            }
            if (next == '(') {
                pos++
                val body = readBalancedParens()
                return ShellWordPart.CommandSubst(body, quoted = quoted)
            }
            if (next == '{') {
                pos++
                return parseBracedVar(quoted)
            }
            if (next == '_' || next in 'a'..'z' || next in 'A'..'Z') {
                val start = pos
                while (pos < src.length && (src[pos] == '_' || src[pos] in 'a'..'z' || src[pos] in 'A'..'Z' || src[pos] in '0'..'9')) {
                    pos++
                }
                return ShellWordPart.VarRef(src.substring(start, pos), quoted = quoted)
            }
            return ShellWordPart.Literal("$", allowGlob = false)
        }

        private fun parseBracedVar(quoted: Boolean): ShellWordPart {
            val lengthOnly = if (pos < src.length && src[pos] == '#') {
                pos++
                true
            } else {
                false
            }
            val start = pos
            if (pos < src.length && src[pos] == '?') {
                pos++
            } else {
                while (pos < src.length && (src[pos] == '_' || src[pos] in 'a'..'z' || src[pos] in 'A'..'Z' || src[pos] in '0'..'9')) {
                    pos++
                }
            }
            val name = src.substring(start, pos)
            if (name.isEmpty()) throw IllegalArgumentException("Empty variable substitution '\${}'")
            if (pos < src.length && src[pos] == '}') {
                pos++
                return ShellWordPart.VarRef(name, quoted = quoted, lengthOnly = lengthOnly)
            }
            var defaultOnEmpty = false
            if (match(":-")) {
                defaultOnEmpty = true
            } else if (!match("-")) {
                throw IllegalArgumentException("Unsupported parameter expansion for '\${$name}'")
            }
            val defStart = pos
            var depth = 1
            while (pos < src.length && depth > 0) {
                when (src[pos]) {
                    '{' -> depth++
                    '}' -> depth--
                }
                if (depth > 0) pos++
            }
            if (depth != 0) throw IllegalArgumentException("Unclosed '\${...}' substitution")
            val defText = src.substring(defStart, pos)
            pos++ // consume '}'
            val defWord = if (defText.isEmpty()) ShellWord(emptyList()) else ShellWord(listOf(ShellWordPart.Literal(defText)))
            return ShellWordPart.VarRef(
                name = name,
                quoted = quoted,
                defaultOnEmpty = defaultOnEmpty,
                defaultValue = defWord,
            )
        }

        private fun readBalancedParens(): String {
            val start = pos
            var depth = 1
            var inSingle = false
            var inDouble = false
            while (pos < src.length && depth > 0) {
                val ch = src[pos]
                if (ch == '\\' && !inSingle && pos + 1 < src.length) {
                    pos += 2
                    continue
                }
                if (ch == '\'' && !inDouble) {
                    inSingle = !inSingle
                } else if (ch == '"' && !inSingle) {
                    inDouble = !inDouble
                } else if (!inSingle && !inDouble) {
                    if (ch == '(') depth++
                    else if (ch == ')') {
                        depth--
                        if (depth == 0) {
                            val body = src.substring(start, pos)
                            pos++
                            return body
                        }
                    }
                }
                pos++
            }
            throw IllegalArgumentException("Unclosed '\$(...)' command substitution")
        }

        private fun parseBacktick(): String {
            pos++ // consume opening `
            val sb = StringBuilder()
            while (pos < src.length) {
                val ch = src[pos++]
                if (ch == '\\' && pos < src.length && src[pos] in "`\\$") {
                    sb.append(src[pos++])
                } else if (ch == '`') {
                    return sb.toString()
                } else {
                    sb.append(ch)
                }
            }
            throw IllegalArgumentException("Unclosed backtick command substitution")
        }

        private fun skipSpaces() {
            while (pos < src.length && (src[pos] == ' ' || src[pos] == '\t')) pos++
        }

        private fun skipSpacesAndComments() {
            while (pos < src.length) {
                if (src[pos] == ' ' || src[pos] == '\t') {
                    pos++
                } else if (src[pos] == '#') {
                    skipToEndOfLine()
                } else {
                    break
                }
            }
        }

        private fun skipToEndOfLine() {
            while (pos < src.length && src[pos] != '\n' && src[pos] != '\r') pos++
        }

        private fun match(token: String): Boolean {
            if (src.startsWith(token, pos)) {
                pos += token.length
                return true
            }
            return false
        }
    }
}

/** Internal wrapper allowing heredoc bodies (parsed after newline) to be resolved before execution. */
internal class RedirectSlot(val resolve: () -> ShellRedirect.HereDoc) : ShellRedirect
