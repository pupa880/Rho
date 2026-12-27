package app.rho.core.protocol

/**
 * In-memory `sed` implementation for Rho's virtual CLI shell.
 * Supports `-n`, `-e`, `-E`/`-r`, line/range/pattern addresses, `p`, `d`, `q`,
 * and `s<delim><pattern><delim><replacement><delim>[g|i|p|N]` with `&` and `\1..\9`.
 */
internal object VirtualShellSed {

    private sealed interface SedAddr {
        data class Line(val number: Int) : SedAddr
        data object Last : SedAddr
        data class Pattern(val regex: Regex) : SedAddr
    }

    private sealed interface SedCmd {
        val startAddr: SedAddr?
        val endAddr: SedAddr?
        val negated: Boolean

        data class Print(override val startAddr: SedAddr?, override val endAddr: SedAddr?, override val negated: Boolean) : SedCmd
        data class Delete(override val startAddr: SedAddr?, override val endAddr: SedAddr?, override val negated: Boolean) : SedCmd
        data class Quit(override val startAddr: SedAddr?, override val endAddr: SedAddr?, override val negated: Boolean) : SedCmd
        data class Substitute(
            override val startAddr: SedAddr?,
            override val endAddr: SedAddr?,
            override val negated: Boolean,
            val pattern: Regex,
            val replacement: String,
            val global: Boolean,
            val occurrence: Int?,
            val printOnSub: Boolean,
        ) : SedCmd
    }

    fun execute(args: List<String>, stdin: String, workspace: ShellWorkspaceContext? = null): ShellStepResult {
        var quiet = false
        val scripts = ArrayList<String>()
        val positionals = ArrayList<String>()
        var i = 0
        var endOpts = false
        while (i < args.size) {
            val a = args[i]
            if (!endOpts && a == "--") {
                endOpts = true
                i++
                continue
            }
            if (!endOpts && a.startsWith("-") && a.length > 1) {
                when {
                    a == "-n" || a == "--quiet" || a == "--silent" -> quiet = true
                    a == "-E" || a == "-r" || a == "--regexp-extended" -> Unit
                    a == "-e" -> {
                        scripts.add(args.getOrNull(++i) ?: return VirtualShellBuiltins.err("sed: flag -e requires a script."))
                    }
                    a.startsWith("-e") -> scripts.add(a.substring(2))
                    a.drop(1).all { it == 'n' || it == 'E' || it == 'r' } -> {
                        if ('n' in a) quiet = true
                    }
                    else -> return VirtualShellBuiltins.err("sed: unsupported flag `$a`.")
                }
                i++
                continue
            }
            positionals.add(a)
            i++
        }

        val fileOperands = if (scripts.isEmpty()) {
            if (positionals.isEmpty()) return VirtualShellBuiltins.err("sed: missing script.")
            scripts.add(positionals.first())
            positionals.drop(1)
        } else {
            positionals
        }
        val (resolvedInput, errRes) = VirtualShellBuiltins.resolveTextInput("sed", fileOperands, stdin, workspace)
        if (errRes != null) return errRes
        val effectiveStdin = resolvedInput.orEmpty()

        val commands = try {
            scripts.flatMap(::parseSedScript)
        } catch (e: IllegalArgumentException) {
            return VirtualShellBuiltins.err("sed: ${e.message}")
        }

        val lines = VirtualShellBuiltins.splitLines(effectiveStdin)
        val outLines = ArrayList<String>()
        val rangeActive = BooleanArray(commands.size)

        for (idx in lines.indices) {
            val lineNum = idx + 1
            val isLast = idx == lines.lastIndex
            var current = lines[idx]
            var deleted = false
            var shouldQuit = false

            for (cIdx in commands.indices) {
                val cmd = commands[cIdx]
                val matched = matchesSedAddress(cmd, lineNum, isLast, current, rangeActive, cIdx)
                val effective = if (cmd.negated) !matched else matched
                if (!effective) continue

                when (cmd) {
                    is SedCmd.Print -> outLines.add(current)
                    is SedCmd.Delete -> {
                        deleted = true
                        break
                    }
                    is SedCmd.Quit -> {
                        shouldQuit = true
                        break
                    }
                    is SedCmd.Substitute -> {
                        val (updated, didSub) = applySedSubstitute(current, cmd)
                        current = updated
                        if (didSub && cmd.printOnSub) outLines.add(current)
                    }
                }
            }

            if (!deleted && !quiet) {
                outLines.add(current)
            }
            if (shouldQuit) break
        }

        val out = if (outLines.isEmpty()) "" else outLines.joinToString("\n") + "\n"
        return ShellStepResult(stdout = out, exitCode = 0)
    }

    private fun matchesSedAddress(
        cmd: SedCmd,
        lineNum: Int,
        isLast: Boolean,
        line: String,
        rangeActive: BooleanArray,
        cIdx: Int,
    ): Boolean {
        val start = cmd.startAddr ?: return true
        val end = cmd.endAddr
        if (end == null) {
            return matchSingleSedAddr(start, lineNum, isLast, line)
        }
        if (rangeActive[cIdx]) {
            if (matchSingleSedAddr(end, lineNum, isLast, line)) {
                rangeActive[cIdx] = false
            }
            return true
        }
        if (matchSingleSedAddr(start, lineNum, isLast, line)) {
            if (!matchSingleSedAddr(end, lineNum, isLast, line)) {
                rangeActive[cIdx] = true
            }
            return true
        }
        return false
    }

    private fun matchSingleSedAddr(addr: SedAddr, lineNum: Int, isLast: Boolean, line: String): Boolean =
        when (addr) {
            is SedAddr.Line -> lineNum == addr.number
            SedAddr.Last -> isLast
            is SedAddr.Pattern -> addr.regex.containsMatchIn(line)
        }

    private fun parseSedScript(script: String): List<SedCmd> {
        val out = ArrayList<SedCmd>()
        var pos = 0

        fun skipWsAndSep() {
            while (pos < script.length && (script[pos] == ' ' || script[pos] == '\t' || script[pos] == '\n' || script[pos] == ';')) {
                pos++
            }
        }

        fun parseAddr(): SedAddr? {
            while (pos < script.length && (script[pos] == ' ' || script[pos] == '\t')) pos++
            if (pos >= script.length) return null
            val ch = script[pos]
            if (ch == '$') {
                pos++
                return SedAddr.Last
            }
            if (ch.isDigit()) {
                val start = pos
                while (pos < script.length && script[pos].isDigit()) pos++
                return SedAddr.Line(script.substring(start, pos).toInt())
            }
            if (ch == '/') {
                pos++
                val pat = readSedDelimited(script, pos, '/')
                pos = pat.second
                return SedAddr.Pattern(Regex(pat.first))
            }
            return null
        }

        while (true) {
            skipWsAndSep()
            if (pos >= script.length) break
            val startAddr = parseAddr()
            var endAddr: SedAddr? = null
            if (startAddr != null && pos < script.length && script[pos] == ',') {
                pos++
                endAddr = parseAddr() ?: throw IllegalArgumentException("missing end address after `,`.")
            }
            while (pos < script.length && (script[pos] == ' ' || script[pos] == '\t')) pos++
            var negated = false
            if (pos < script.length && script[pos] == '!') {
                negated = true
                pos++
                while (pos < script.length && (script[pos] == ' ' || script[pos] == '\t')) pos++
            }
            if (pos >= script.length) throw IllegalArgumentException("unexpected end of sed command.")
            when (val cmdChar = script[pos++]) {
                'p' -> out.add(SedCmd.Print(startAddr, endAddr, negated))
                'd' -> out.add(SedCmd.Delete(startAddr, endAddr, negated))
                'q' -> out.add(SedCmd.Quit(startAddr, endAddr, negated))
                's' -> {
                    if (pos >= script.length) throw IllegalArgumentException("incomplete substitute command.")
                    val delim = script[pos++]
                    val (patText, afterPat) = readSedDelimited(script, pos, delim)
                    val (replText, afterRepl) = readSedDelimited(script, afterPat, delim)
                    pos = afterRepl
                    var global = false
                    var ignoreCase = false
                    var printOnSub = false
                    var occurrence: Int? = null
                    while (pos < script.length && script[pos] != ';' && script[pos] != '\n' && script[pos] != ' ' && script[pos] != '\t') {
                        val f = script[pos++]
                        when {
                            f == 'g' -> global = true
                            f == 'i' || f == 'I' -> ignoreCase = true
                            f == 'p' -> printOnSub = true
                            f.isDigit() -> occurrence = (occurrence ?: 0) * 10 + (f - '0')
                            else -> throw IllegalArgumentException("unsupported sed substitute flag `$f`.")
                        }
                    }
                    val opts = if (ignoreCase) setOf(RegexOption.IGNORE_CASE) else emptySet()
                    val regex = try {
                        Regex(patText, opts)
                    } catch (e: Exception) {
                        throw IllegalArgumentException("invalid regex `$patText`: ${e.message}")
                    }
                    out.add(SedCmd.Substitute(startAddr, endAddr, negated, regex, replText, global, occurrence, printOnSub))
                }
                else -> throw IllegalArgumentException("unsupported sed command `$cmdChar`.")
            }
        }
        return out
    }

    private fun readSedDelimited(src: String, startPos: Int, delim: Char): Pair<String, Int> {
        val sb = StringBuilder()
        var p = startPos
        while (p < src.length) {
            val ch = src[p++]
            if (ch == delim) return sb.toString() to p
            if (ch == '\\' && p < src.length) {
                val next = src[p++]
                if (next == delim) {
                    sb.append(delim)
                } else {
                    sb.append('\\')
                    sb.append(next)
                }
                continue
            }
            sb.append(ch)
        }
        throw IllegalArgumentException("unterminated sed delimiter `$delim`.")
    }

    private fun applySedSubstitute(line: String, cmd: SedCmd.Substitute): Pair<String, Boolean> {
        val matches = cmd.pattern.findAll(line).toList()
        if (matches.isEmpty()) return line to false
        val targetIndices = when {
            cmd.global -> matches.indices.toSet()
            cmd.occurrence != null -> setOf(cmd.occurrence - 1)
            else -> setOf(0)
        }
        val sb = StringBuilder(line.length)
        var cursor = 0
        var substituted = false
        for ((idx, m) in matches.withIndex()) {
            if (idx !in targetIndices) continue
            sb.append(line, cursor, m.range.first)
            sb.append(expandSedReplacement(cmd.replacement, m))
            cursor = m.range.last + 1
            substituted = true
        }
        sb.append(line, cursor, line.length)
        return sb.toString() to substituted
    }

    private fun expandSedReplacement(repl: String, match: MatchResult): String {
        val sb = StringBuilder(repl.length)
        var i = 0
        while (i < repl.length) {
            val ch = repl[i]
            if (ch == '&') {
                sb.append(match.value)
                i++
                continue
            }
            if (ch == '\\' && i + 1 < repl.length) {
                val next = repl[i + 1]
                when {
                    next in '1'..'9' -> {
                        val grp = next - '0'
                        sb.append(match.groupValues.getOrNull(grp).orEmpty())
                    }
                    next == 'n' -> sb.append('\n')
                    next == 't' -> sb.append('\t')
                    next == 'r' -> sb.append('\r')
                    else -> sb.append(next)
                }
                i += 2
                continue
            }
            sb.append(ch)
            i++
        }
        return sb.toString()
    }
}
