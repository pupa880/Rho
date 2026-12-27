package app.rho.core.protocol

import java.util.Locale

/**
 * Pure Kotlin in-memory implementations of common POSIX text-processing built-ins
 * for Rho's virtual CLI shell.
 *
 * Operates strictly on stdin and arguments — never touches the local filesystem.
 */
internal object VirtualShellBuiltins {

    private val BUILTIN_NAMES = setOf(
        "echo", "printf", "cat", "true", "false",
        "grep", "egrep", "fgrep",
        "head", "tail", "wc", "sort", "uniq", "cut", "tr", "sed", "jq",
    )

    fun isBuiltin(name: String, hasWorkspace: Boolean = false): Boolean =
        name in BUILTIN_NAMES || (hasWorkspace && (VirtualShellWorkspaceBuiltins.isBuiltin(name) || VirtualShellDocumentBuiltins.isBuiltin(name)))

    fun execute(
        name: String,
        args: List<String>,
        stdin: String,
        workspace: ShellWorkspaceContext? = null,
    ): ShellStepResult {
        if (workspace != null) {
            if (VirtualShellWorkspaceBuiltins.isBuiltin(name)) {
                return VirtualShellWorkspaceBuiltins.execute(name, args, stdin, workspace)
            }
            if (VirtualShellDocumentBuiltins.isBuiltin(name)) {
                return VirtualShellDocumentBuiltins.execute(name, args, workspace)
            }
        }
        return when (name) {
            "true" -> ShellStepResult(stdout = "", exitCode = 0)
            "false" -> ShellStepResult(stdout = "", exitCode = 1)
            "echo" -> execEcho(args)
            "printf" -> execPrintf(args)
            "cat" -> execCat(args, stdin, workspace)
            "grep" -> execGrep(args, stdin, defaultFixed = false, workspace = workspace)
            "egrep" -> execGrep(args, stdin, defaultFixed = false, workspace = workspace)
            "fgrep" -> execGrep(args, stdin, defaultFixed = true, workspace = workspace)
            "head" -> execHead(args, stdin, workspace)
            "tail" -> execTail(args, stdin, workspace)
            "wc" -> execWc(args, stdin, workspace)
            "sort" -> VirtualShellTextFilters.execSort(args, stdin, workspace)
            "uniq" -> VirtualShellTextFilters.execUniq(args, stdin, workspace)
            "cut" -> VirtualShellTextFilters.execCut(args, stdin, workspace)
            "tr" -> VirtualShellTextFilters.execTr(args, stdin)
            "sed" -> VirtualShellSed.execute(args, stdin, workspace)
            "jq" -> VirtualShellJq.execute(args, stdin, workspace)
            else -> err("Unknown built-in `$name`.")
        }
    }

    internal fun err(message: String, exitCode: Int = 2): ShellStepResult = ShellStepResult(
        stdout = "ERR [INVALID_ARGS]: $message",
        exitCode = exitCode,
        errorCode = CliErrorCode.INVALID_ARGS,
    )

    internal fun splitLines(input: String): List<String> {
        if (input.isEmpty()) return emptyList()
        val normalized = input.replace("\r\n", "\n")
        val trimmed = if (normalized.endsWith('\n')) normalized.dropLast(1) else normalized
        return if (trimmed.isEmpty() && input == "\n") listOf("") else trimmed.split('\n')
    }

    internal fun rejectFileOperands(cmd: String, operands: List<String>): ShellStepResult? {
        val bad = operands.firstOrNull { it != "-" }
        if (bad != null) {
            return err("$cmd: file operand `$bad` is not supported in virtual CLI; pipe input via stdin.")
        }
        return null
    }

    internal fun resolveTextInput(
        cmd: String,
        operands: List<String>,
        stdin: String,
        workspace: ShellWorkspaceContext?,
    ): Pair<String?, ShellStepResult?> {
        if (operands.isEmpty()) return stdin to null
        if (workspace == null) {
            rejectFileOperands(cmd, operands)?.let { return null to it }
            return stdin to null
        }
        val sb = StringBuilder()
        for (op in operands) {
            if (op == "-") {
                sb.append(stdin)
                continue
            }
            val text = try {
                workspace.fs.readText(op, workspace.cwdRelative)
            } catch (e: SecurityException) {
                return null to VirtualShellWorkspaceBuiltins.errWithCode(CliErrorCode.PERMISSION_DENIED, "$cmd: ${e.message}")
            } catch (e: NoSuchFileException) {
                return null to VirtualShellWorkspaceBuiltins.errWithCode(CliErrorCode.NOT_FOUND, "$cmd: ${e.reason ?: "No such file: `$op`."}")
            } catch (e: BinaryFileException) {
                return null to VirtualShellWorkspaceBuiltins.errWithCode(CliErrorCode.INVALID_ARGS, "$cmd: ${e.message}")
            } catch (e: Exception) {
                return null to VirtualShellWorkspaceBuiltins.errWithCode(CliErrorCode.INVALID_ARGS, "$cmd: ${e.message ?: "Cannot read `$op`."}")
            }
            sb.append(text)
        }
        return sb.toString() to null
    }

    private fun execEcho(args: List<String>): ShellStepResult {
        var noNewline = false
        var interpretEscapes = false
        var i = 0
        while (i < args.size) {
            val a = args[i]
            if (a.length >= 2 && a[0] == '-' && a.drop(1).all { it == 'n' || it == 'e' || it == 'E' }) {
                for (c in a.drop(1)) {
                    when (c) {
                        'n' -> noNewline = true
                        'e' -> interpretEscapes = true
                        'E' -> interpretEscapes = false
                    }
                }
                i++
            } else {
                break
            }
        }
        val joined = args.subList(i, args.size).joinToString(" ")
        val text = if (interpretEscapes) unescapeBackslashes(joined) else joined
        val out = if (noNewline) text else "$text\n"
        return ShellStepResult(stdout = out, exitCode = 0)
    }

    private fun execPrintf(args: List<String>): ShellStepResult {
        if (args.isEmpty()) return err("printf: missing format string.")
        val fmt = args[0]
        val params = args.drop(1)
        val out = StringBuilder()
        var pIdx = 0
        var i = 0
        while (i < fmt.length) {
            val ch = fmt[i]
            if (ch == '\\' && i + 1 < fmt.length) {
                when (fmt[i + 1]) {
                    'n' -> out.append('\n')
                    't' -> out.append('\t')
                    'r' -> out.append('\r')
                    '\\' -> out.append('\\')
                    else -> {
                        out.append('\\')
                        out.append(fmt[i + 1])
                    }
                }
                i += 2
                continue
            }
            if (ch == '%' && i + 1 < fmt.length) {
                if (fmt[i + 1] == '%') {
                    out.append('%')
                    i += 2
                    continue
                }
                val specStart = i + 1
                var specEnd = specStart
                while (specEnd < fmt.length && fmt[specEnd] in "-+0123456789. ") specEnd++
                if (specEnd < fmt.length) {
                    val conv = fmt[specEnd]
                    val mod = fmt.substring(specStart, specEnd)
                    val rawVal = params.getOrNull(pIdx++).orEmpty()
                    val formatted = when (conv) {
                        's' -> if (mod.isEmpty()) rawVal else String.format(Locale.US, "%${mod}s", rawVal)
                        'd', 'i' -> {
                            val num = rawVal.toLongOrNull() ?: 0L
                            String.format(Locale.US, "%${mod}d", num)
                        }
                        'f' -> {
                            val num = rawVal.toDoubleOrNull() ?: 0.0
                            String.format(Locale.US, "%${mod}f", num)
                        }
                        else -> "%$mod$conv"
                    }
                    out.append(formatted)
                    i = specEnd + 1
                    continue
                }
            }
            out.append(ch)
            i++
        }
        return ShellStepResult(stdout = out.toString(), exitCode = 0)
    }

    private fun execCat(args: List<String>, stdin: String, workspace: ShellWorkspaceContext?): ShellStepResult {
        var numberLines = false
        val operands = ArrayList<String>()
        var endOpts = false
        for (arg in args) {
            if (!endOpts && arg == "--") {
                endOpts = true
            } else if (!endOpts && arg == "-n") {
                numberLines = true
            } else if (!endOpts && arg.startsWith("-") && arg != "-") {
                return err("cat: unsupported flag `$arg`.")
            } else {
                operands.add(arg)
            }
        }
        val (resolvedInput, errRes) = resolveTextInput("cat", operands, stdin, workspace)
        if (errRes != null) return errRes
        val input = resolvedInput.orEmpty()
        if (!numberLines) return ShellStepResult(stdout = input, exitCode = 0)
        val lines = splitLines(input)
        val numbered = lines.mapIndexed { idx, line -> "${idx + 1}\t$line" }.joinToString("\n")
        return ShellStepResult(stdout = if (numbered.isEmpty()) "" else "$numbered\n", exitCode = 0)
    }

    private fun execGrep(
        args: List<String>,
        stdin: String,
        defaultFixed: Boolean,
        workspace: ShellWorkspaceContext?,
    ): ShellStepResult {
        var ignoreCase = false
        var invertMatch = false
        var fixedStrings = defaultFixed
        var lineNumbers = false
        var countOnly = false
        var onlyMatching = false
        var quiet = false
        var wordRegexp = false
        var maxCount: Int? = null
        var beforeCtx = 0
        var afterCtx = 0
        val patterns = ArrayList<String>()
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
            if (!endOpts && a.startsWith("--")) {
                when {
                    a == "--ignore-case" -> ignoreCase = true
                    a == "--invert-match" -> invertMatch = true
                    a == "--extended-regexp" -> fixedStrings = false
                    a == "--fixed-strings" -> fixedStrings = true
                    a == "--line-number" -> lineNumbers = true
                    a == "--count" -> countOnly = true
                    a == "--only-matching" -> onlyMatching = true
                    a == "--quiet" || a == "--silent" -> quiet = true
                    a == "--word-regexp" -> wordRegexp = true
                    a.startsWith("--max-count=") -> {
                        maxCount = a.substringAfter('=').toIntOrNull()
                            ?: return err("grep: invalid --max-count value.")
                    }
                    a.startsWith("--regexp=") -> patterns.add(a.substringAfter('='))
                    else -> return err("grep: unsupported flag `$a`.")
                }
                i++
                continue
            }
            if (!endOpts && a.startsWith("-") && a.length > 1) {
                var j = 1
                while (j < a.length) {
                    val c = a[j]
                    when (c) {
                        'i' -> ignoreCase = true
                        'v' -> invertMatch = true
                        'E', 'P' -> fixedStrings = false
                        'F' -> fixedStrings = true
                        'n' -> lineNumbers = true
                        'c' -> countOnly = true
                        'o' -> onlyMatching = true
                        'q' -> quiet = true
                        'w' -> wordRegexp = true
                        'e', 'm', 'A', 'B', 'C' -> {
                            val inlineVal = if (j + 1 < a.length) a.substring(j + 1) else null
                            val value = inlineVal ?: args.getOrNull(++i)
                                ?: return err("grep: flag -$c requires an argument.")
                            when (c) {
                                'e' -> patterns.add(value)
                                'm' -> maxCount = value.toIntOrNull() ?: return err("grep: invalid -m value `$value`.")
                                'A' -> afterCtx = value.toIntOrNull()?.coerceAtLeast(0)
                                    ?: return err("grep: invalid -A value `$value`.")
                                'B' -> beforeCtx = value.toIntOrNull()?.coerceAtLeast(0)
                                    ?: return err("grep: invalid -B value `$value`.")
                                'C' -> {
                                    val n = value.toIntOrNull()?.coerceAtLeast(0)
                                        ?: return err("grep: invalid -C value `$value`.")
                                    beforeCtx = n
                                    afterCtx = n
                                }
                            }
                            break
                        }
                        else -> return err("grep: unsupported flag `-$c`.")
                    }
                    j++
                }
                i++
                continue
            }
            positionals.add(a)
            i++
        }

        val fileOperands = if (patterns.isEmpty()) {
            if (positionals.isEmpty()) return err("grep: missing pattern.")
            patterns.add(positionals.first())
            positionals.drop(1)
        } else {
            positionals
        }
        val (resolvedInput, errRes) = resolveTextInput("grep", fileOperands, stdin, workspace)
        if (errRes != null) return errRes
        val effectiveInput = resolvedInput.orEmpty()

        val regexes = try {
            val opts = if (ignoreCase) setOf(RegexOption.IGNORE_CASE) else emptySet()
            patterns.map { pat ->
                val base = if (fixedStrings) Regex.escape(pat) else pat
                val finalPat = if (wordRegexp) "\\b(?:$base)\\b" else base
                Regex(finalPat, opts)
            }
        } catch (e: Exception) {
            return err("grep: invalid regex: ${e.message}")
        }

        val lines = splitLines(effectiveInput)
        val matchedIndices = LinkedHashSet<Int>()
        val onlyMatchesOut = ArrayList<String>()
        var matchCount = 0

        for (idx in lines.indices) {
            if (maxCount != null && matchCount >= maxCount) break
            val line = lines[idx]
            val rawMatched = regexes.any { it.containsMatchIn(line) }
            val isMatch = if (invertMatch) !rawMatched else rawMatched
            if (isMatch) {
                matchCount++
                matchedIndices.add(idx)
                if (onlyMatching && !invertMatch) {
                    for (rx in regexes) {
                        for (m in rx.findAll(line)) {
                            val prefix = if (lineNumbers) "${idx + 1}:" else ""
                            onlyMatchesOut.add("$prefix${m.value}")
                        }
                    }
                }
            }
        }

        if (quiet) return ShellStepResult(stdout = "", exitCode = if (matchCount > 0) 0 else 1)
        if (countOnly) return ShellStepResult(stdout = "$matchCount\n", exitCode = if (matchCount > 0) 0 else 1)
        if (onlyMatching && !invertMatch) {
            val out = if (onlyMatchesOut.isEmpty()) "" else onlyMatchesOut.joinToString("\n") + "\n"
            return ShellStepResult(stdout = out, exitCode = if (matchCount > 0) 0 else 1)
        }

        val outputIndices = LinkedHashSet<Int>()
        for (mIdx in matchedIndices) {
            val start = (mIdx - beforeCtx).coerceAtLeast(0)
            val end = (mIdx + afterCtx).coerceAtMost(lines.lastIndex)
            for (k in start..end) outputIndices.add(k)
        }
        val sortedIndices = outputIndices.sorted()
        val outLines = ArrayList<String>(sortedIndices.size)
        var prevIdx = -2
        for (idx in sortedIndices) {
            if ((beforeCtx > 0 || afterCtx > 0) && prevIdx >= 0 && idx > prevIdx + 1) {
                outLines.add("--")
            }
            val sep = if (idx in matchedIndices) ":" else "-"
            val prefix = if (lineNumbers) "${idx + 1}$sep" else ""
            outLines.add("$prefix${lines[idx]}")
            prevIdx = idx
        }
        val out = if (outLines.isEmpty()) "" else outLines.joinToString("\n") + "\n"
        return ShellStepResult(stdout = out, exitCode = if (matchCount > 0) 0 else 1)
    }

    private fun execHead(args: List<String>, stdin: String, workspace: ShellWorkspaceContext?): ShellStepResult {
        var lineSpec: String? = null
        var byteCount: Int? = null
        val operands = ArrayList<String>()
        var i = 0
        while (i < args.size) {
            val a = args[i]
            when {
                a == "--" -> {
                    operands.addAll(args.subList(i + 1, args.size))
                    break
                }
                a == "-n" -> {
                    lineSpec = args.getOrNull(++i) ?: return err("head: flag -n requires an argument.")
                }
                a.startsWith("-n") && a.length > 2 -> lineSpec = a.substring(2)
                a.startsWith("--lines=") -> lineSpec = a.substringAfter('=')
                a == "-c" -> {
                    val v = args.getOrNull(++i) ?: return err("head: flag -c requires an argument.")
                    byteCount = v.toIntOrNull()?.coerceAtLeast(0) ?: return err("head: invalid -c value `$v`.")
                }
                a.startsWith("-c") && a.length > 2 -> {
                    val v = a.substring(2)
                    byteCount = v.toIntOrNull()?.coerceAtLeast(0) ?: return err("head: invalid -c value `$v`.")
                }
                a.length >= 2 && a[0] == '-' && a[1].isDigit() -> lineSpec = a.substring(1)
                a.startsWith("-") && a != "-" -> return err("head: unsupported flag `$a`.")
                else -> operands.add(a)
            }
            i++
        }
        val (resolvedInput, errRes) = resolveTextInput("head", operands, stdin, workspace)
        if (errRes != null) return errRes
        val input = resolvedInput.orEmpty()

        if (byteCount != null) {
            return ShellStepResult(stdout = input.take(byteCount), exitCode = 0)
        }
        val spec = lineSpec ?: "10"
        val lines = splitLines(input)
        val resultLines = if (spec.startsWith("-")) {
            val dropCount = spec.substring(1).toIntOrNull()?.coerceAtLeast(0)
                ?: return err("head: invalid line count `$spec`.")
            lines.dropLast(dropCount)
        } else {
            val n = spec.removePrefix("+").toIntOrNull()?.coerceAtLeast(0)
                ?: return err("head: invalid line count `$spec`.")
            lines.take(n)
        }
        val out = if (resultLines.isEmpty()) "" else resultLines.joinToString("\n") + "\n"
        return ShellStepResult(stdout = out, exitCode = 0)
    }

    private fun execTail(args: List<String>, stdin: String, workspace: ShellWorkspaceContext?): ShellStepResult {
        var lineSpec: String? = null
        var byteSpec: String? = null
        val operands = ArrayList<String>()
        var i = 0
        while (i < args.size) {
            val a = args[i]
            when {
                a == "--" -> {
                    operands.addAll(args.subList(i + 1, args.size))
                    break
                }
                a == "-n" -> {
                    lineSpec = args.getOrNull(++i) ?: return err("tail: flag -n requires an argument.")
                }
                a.startsWith("-n") && a.length > 2 -> lineSpec = a.substring(2)
                a.startsWith("--lines=") -> lineSpec = a.substringAfter('=')
                a == "-c" -> {
                    byteSpec = args.getOrNull(++i) ?: return err("tail: flag -c requires an argument.")
                }
                a.startsWith("-c") && a.length > 2 -> {
                    byteSpec = a.substring(2)
                }
                a.length >= 2 && a[0] == '-' && a[1].isDigit() -> lineSpec = a.substring(1)
                a.startsWith("-") && a != "-" -> return err("tail: unsupported flag `$a`.")
                else -> operands.add(a)
            }
            i++
        }
        val (resolvedInput, errRes) = resolveTextInput("tail", operands, stdin, workspace)
        if (errRes != null) return errRes
        val input = resolvedInput.orEmpty()

        if (byteSpec != null) {
            val out = if (byteSpec.startsWith("+")) {
                val startPos = byteSpec.substring(1).toIntOrNull()?.coerceAtLeast(1)
                    ?: return err("tail: invalid -c value `$byteSpec`.")
                input.drop(startPos - 1)
            } else {
                val n = byteSpec.removePrefix("-").toIntOrNull()?.coerceAtLeast(0)
                    ?: return err("tail: invalid -c value `$byteSpec`.")
                input.takeLast(n)
            }
            return ShellStepResult(stdout = out, exitCode = 0)
        }
        val spec = lineSpec ?: "10"
        val lines = splitLines(input)
        val resultLines = if (spec.startsWith("+")) {
            val startLine = spec.substring(1).toIntOrNull()?.coerceAtLeast(1)
                ?: return err("tail: invalid line count `$spec`.")
            lines.drop(startLine - 1)
        } else {
            val n = spec.removePrefix("-").toIntOrNull()?.coerceAtLeast(0)
                ?: return err("tail: invalid line count `$spec`.")
            lines.takeLast(n)
        }
        val out = if (resultLines.isEmpty()) "" else resultLines.joinToString("\n") + "\n"
        return ShellStepResult(stdout = out, exitCode = 0)
    }

    private fun execWc(args: List<String>, stdin: String, workspace: ShellWorkspaceContext?): ShellStepResult {
        var showLines = false
        var showWords = false
        var showChars = false
        var showBytes = false
        val operands = ArrayList<String>()
        for (a in args) {
            if (a.startsWith("-") && a.length > 1) {
                for (c in a.drop(1)) {
                    when (c) {
                        'l' -> showLines = true
                        'w' -> showWords = true
                        'm' -> showChars = true
                        'c' -> showBytes = true
                        else -> return err("wc: unsupported flag `-$c`.")
                    }
                }
            } else {
                operands.add(a)
            }
        }
        val (resolvedInput, errRes) = resolveTextInput("wc", operands, stdin, workspace)
        if (errRes != null) return errRes
        val input = resolvedInput.orEmpty()

        val lineCount = splitLines(input).size
        val wordCount = input.trim().takeIf { it.isNotEmpty() }?.split(Regex("\\s+"))?.size ?: 0
        val byteCount = input.toByteArray(Charsets.UTF_8).size
        val charCount = input.length

        if (!showLines && !showWords && !showChars && !showBytes) {
            return ShellStepResult(stdout = "$lineCount $wordCount $byteCount\n", exitCode = 0)
        }
        val parts = ArrayList<String>()
        if (showLines) parts.add(lineCount.toString())
        if (showWords) parts.add(wordCount.toString())
        if (showChars) parts.add(charCount.toString())
        if (showBytes) parts.add(byteCount.toString())
        return ShellStepResult(stdout = parts.joinToString(" ") + "\n", exitCode = 0)
    }

    private fun unescapeBackslashes(text: String): String {
        val sb = StringBuilder(text.length)
        var i = 0
        while (i < text.length) {
            val ch = text[i]
            if (ch == '\\' && i + 1 < text.length) {
                when (text[i + 1]) {
                    'n' -> sb.append('\n')
                    't' -> sb.append('\t')
                    'r' -> sb.append('\r')
                    '\\' -> sb.append('\\')
                    else -> {
                        sb.append('\\')
                        sb.append(text[i + 1])
                    }
                }
                i += 2
            } else {
                sb.append(ch)
                i++
            }
        }
        return sb.toString()
    }
}
