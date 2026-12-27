package app.rho.core.protocol

/**
 * In-memory implementations of `sort`, `uniq`, `cut`, and `tr` for Rho's virtual CLI shell.
 */
internal object VirtualShellTextFilters {

    fun execSort(args: List<String>, stdin: String, workspace: ShellWorkspaceContext? = null): ShellStepResult {
        var reverse = false
        var numeric = false
        var unique = false
        var ignoreCase = false
        var delimiter: String? = null
        var keySpec: String? = null
        val operands = ArrayList<String>()

        var i = 0
        while (i < args.size) {
            val a = args[i]
            when {
                a == "--" -> {
                    operands.addAll(args.subList(i + 1, args.size))
                    break
                }
                a == "-t" -> delimiter = args.getOrNull(++i) ?: return VirtualShellBuiltins.err("sort: flag -t requires an argument.")
                a.startsWith("-t") && a.length > 2 -> delimiter = a.substring(2)
                a == "-k" -> keySpec = args.getOrNull(++i) ?: return VirtualShellBuiltins.err("sort: flag -k requires an argument.")
                a.startsWith("-k") && a.length > 2 -> keySpec = a.substring(2)
                a.startsWith("-") && a.length > 1 -> {
                    for (c in a.drop(1)) {
                        when (c) {
                            'r' -> reverse = true
                            'n' -> numeric = true
                            'u' -> unique = true
                            'f' -> ignoreCase = true
                            else -> return VirtualShellBuiltins.err("sort: unsupported flag `-$c`.")
                        }
                    }
                }
                else -> operands.add(a)
            }
            i++
        }
        val (resolvedInput, errRes) = VirtualShellBuiltins.resolveTextInput("sort", operands, stdin, workspace)
        if (errRes != null) return errRes
        val input = resolvedInput.orEmpty()

        var keyFieldStart: Int? = null
        var keyFieldEnd: Int? = null
        var keyNumeric = numeric
        var keyReverse = reverse
        var keyIgnoreCase = ignoreCase
        if (keySpec != null) {
            val parts = keySpec.split(',', limit = 2)
            val startSpec = parts[0]
            val digits = startSpec.takeWhile { it.isDigit() }
            keyFieldStart = digits.toIntOrNull()?.takeIf { it >= 1 }
                ?: return VirtualShellBuiltins.err("sort: invalid -k key `$keySpec`.")
            val mods = startSpec.substring(digits.length)
            if ('n' in mods) keyNumeric = true
            if ('r' in mods) keyReverse = true
            if ('f' in mods) keyIgnoreCase = true
            if (parts.size == 2) {
                val endSpec = parts[1]
                val endDigits = endSpec.takeWhile { it.isDigit() }
                keyFieldEnd = endDigits.toIntOrNull()?.takeIf { it >= 1 }
                val endMods = endSpec.substring(endDigits.length)
                if ('n' in endMods) keyNumeric = true
                if ('r' in endMods) keyReverse = true
                if ('f' in endMods) keyIgnoreCase = true
            }
        }

        fun extractKey(line: String): String {
            val start = keyFieldStart ?: return line
            val fields = if (delimiter != null) {
                line.split(delimiter)
            } else {
                line.trim().split(Regex("\\s+"))
            }
            val fromIdx = (start - 1).coerceAtLeast(0)
            if (fromIdx >= fields.size) return ""
            val toIdx = (keyFieldEnd?.minus(1) ?: fields.lastIndex).coerceAtMost(fields.lastIndex)
            return if (toIdx < fromIdx) "" else fields.subList(fromIdx, toIdx + 1).joinToString(delimiter ?: " ")
        }

        val comparator = Comparator<String> { a, b ->
            val ka = extractKey(a)
            val kb = extractKey(b)
            val cmp = if (keyNumeric) {
                extractLeadingNumber(ka).compareTo(extractLeadingNumber(kb))
            } else if (keyIgnoreCase) {
                ka.compareTo(kb, ignoreCase = true)
            } else {
                ka.compareTo(kb)
            }
            val directed = if (keyReverse) -cmp else cmp
            if (directed != 0) directed else a.compareTo(b)
        }

        val lines = VirtualShellBuiltins.splitLines(input).sortedWith(comparator)
        val finalLines = if (unique) {
            val dedup = ArrayList<String>()
            for (line in lines) {
                if (dedup.isEmpty() || comparator.compare(dedup.last(), line) != 0) {
                    dedup.add(line)
                }
            }
            dedup
        } else {
            lines
        }
        val out = if (finalLines.isEmpty()) "" else finalLines.joinToString("\n") + "\n"
        return ShellStepResult(stdout = out, exitCode = 0)
    }

    private fun extractLeadingNumber(s: String): Double {
        val m = Regex("""^\s*([+-]?(?:\d+\.?\d*|\.\d+))""").find(s) ?: return 0.0
        return m.groupValues[1].toDoubleOrNull() ?: 0.0
    }

    fun execUniq(args: List<String>, stdin: String, workspace: ShellWorkspaceContext? = null): ShellStepResult {
        var count = false
        var ignoreCase = false
        var onlyDuplicates = false
        var onlyUnique = false
        val operands = ArrayList<String>()
        for (a in args) {
            if (a.startsWith("-") && a.length > 1) {
                for (c in a.drop(1)) {
                    when (c) {
                        'c' -> count = true
                        'i' -> ignoreCase = true
                        'd' -> onlyDuplicates = true
                        'u' -> onlyUnique = true
                        else -> return VirtualShellBuiltins.err("uniq: unsupported flag `-$c`.")
                    }
                }
            } else {
                operands.add(a)
            }
        }
        val (resolvedInput, errRes) = VirtualShellBuiltins.resolveTextInput("uniq", operands, stdin, workspace)
        if (errRes != null) return errRes
        val lines = VirtualShellBuiltins.splitLines(resolvedInput.orEmpty())
        if (lines.isEmpty()) return ShellStepResult(stdout = "", exitCode = 0)

        val groups = ArrayList<Pair<String, Int>>()
        for (line in lines) {
            if (groups.isEmpty() || !groups.last().first.equals(line, ignoreCase = ignoreCase)) {
                groups.add(line to 1)
            } else {
                val last = groups.last()
                groups[groups.lastIndex] = last.first to (last.second + 1)
            }
        }
        val outLines = groups.mapNotNull { (line, n) ->
            if (onlyDuplicates && n < 2) return@mapNotNull null
            if (onlyUnique && n != 1) return@mapNotNull null
            if (count) "$n $line" else line
        }
        val out = if (outLines.isEmpty()) "" else outLines.joinToString("\n") + "\n"
        return ShellStepResult(stdout = out, exitCode = 0)
    }

    fun execCut(args: List<String>, stdin: String, workspace: ShellWorkspaceContext? = null): ShellStepResult {
        var delimiter = "\t"
        var fieldSpec: String? = null
        var charSpec: String? = null
        var suppressNoDelim = false
        val operands = ArrayList<String>()

        var i = 0
        while (i < args.size) {
            val a = args[i]
            when {
                a == "--" -> {
                    operands.addAll(args.subList(i + 1, args.size))
                    break
                }
                a == "-d" -> delimiter = args.getOrNull(++i) ?: return VirtualShellBuiltins.err("cut: flag -d requires an argument.")
                a.startsWith("-d") && a.length > 2 -> delimiter = a.substring(2)
                a == "-f" -> fieldSpec = args.getOrNull(++i) ?: return VirtualShellBuiltins.err("cut: flag -f requires an argument.")
                a.startsWith("-f") && a.length > 2 -> fieldSpec = a.substring(2)
                a == "-c" -> charSpec = args.getOrNull(++i) ?: return VirtualShellBuiltins.err("cut: flag -c requires an argument.")
                a.startsWith("-c") && a.length > 2 -> charSpec = a.substring(2)
                a == "-s" -> suppressNoDelim = true
                a.startsWith("-") && a != "-" -> return VirtualShellBuiltins.err("cut: unsupported flag `$a`.")
                else -> operands.add(a)
            }
            i++
        }
        val (resolvedInput, errRes) = VirtualShellBuiltins.resolveTextInput("cut", operands, stdin, workspace)
        if (errRes != null) return errRes
        val input = resolvedInput.orEmpty()
        if (fieldSpec == null && charSpec == null) {
            return VirtualShellBuiltins.err("cut: specify either -f or -c.")
        }

        val ranges = parseRangeList(fieldSpec ?: charSpec!!)
            ?: return VirtualShellBuiltins.err("cut: invalid range specification `${fieldSpec ?: charSpec}`.")

        val lines = VirtualShellBuiltins.splitLines(input)
        val outLines = ArrayList<String>(lines.size)
        for (line in lines) {
            if (charSpec != null) {
                val sb = StringBuilder()
                for (pos in 1..line.length) {
                    if (ranges.any { pos in it }) sb.append(line[pos - 1])
                }
                outLines.add(sb.toString())
            } else {
                if (!line.contains(delimiter)) {
                    if (!suppressNoDelim) outLines.add(line)
                } else {
                    val fields = line.split(delimiter)
                    val picked = ArrayList<String>()
                    for (pos in 1..fields.size) {
                        if (ranges.any { pos in it }) picked.add(fields[pos - 1])
                    }
                    outLines.add(picked.joinToString(delimiter))
                }
            }
        }
        val out = if (outLines.isEmpty()) "" else outLines.joinToString("\n") + "\n"
        return ShellStepResult(stdout = out, exitCode = 0)
    }

    private fun parseRangeList(spec: String): List<IntRange>? {
        val parts = spec.split(',')
        val ranges = ArrayList<IntRange>(parts.size)
        for (part in parts) {
            val trimmed = part.trim()
            if (trimmed.isEmpty()) return null
            val dash = trimmed.indexOf('-')
            if (dash < 0) {
                val n = trimmed.toIntOrNull()?.takeIf { it >= 1 } ?: return null
                ranges.add(n..n)
            } else {
                val left = trimmed.substring(0, dash)
                val right = trimmed.substring(dash + 1)
                val start = if (left.isEmpty()) 1 else left.toIntOrNull()?.takeIf { it >= 1 } ?: return null
                val end = if (right.isEmpty()) Int.MAX_VALUE else right.toIntOrNull()?.takeIf { it >= start } ?: return null
                ranges.add(start..end)
            }
        }
        return ranges
    }

    fun execTr(args: List<String>, stdin: String): ShellStepResult {
        var delete = false
        var squeeze = false
        var complement = false
        val sets = ArrayList<String>()
        var endOpts = false
        for (a in args) {
            if (!endOpts && a == "--") {
                endOpts = true
            } else if (!endOpts && a.startsWith("-") && a.length > 1) {
                for (c in a.drop(1)) {
                    when (c) {
                        'd' -> delete = true
                        's' -> squeeze = true
                        'c', 'C' -> complement = true
                        else -> return VirtualShellBuiltins.err("tr: unsupported flag `-$c`.")
                    }
                }
            } else {
                sets.add(a)
            }
        }
        if (sets.isEmpty()) return VirtualShellBuiltins.err("tr: missing SET1.")
        val set1 = expandTrSet(sets[0])
        val set1Lookup = set1.toHashSet()

        fun matchesSet1(c: Char): Boolean = if (complement) c !in set1Lookup else c in set1Lookup

        val transformed = when {
            delete -> {
                val filtered = buildString(stdin.length) {
                    for (c in stdin) if (!matchesSet1(c)) append(c)
                }
                if (squeeze && sets.size >= 2) {
                    squeezeChars(filtered, expandTrSet(sets[1]).toHashSet())
                } else {
                    filtered
                }
            }
            sets.size >= 2 -> {
                val set2 = expandTrSet(sets[1])
                if (set2.isEmpty()) return VirtualShellBuiltins.err("tr: SET2 cannot be empty.")
                val mapped = buildString(stdin.length) {
                    for (c in stdin) {
                        if (complement) {
                            append(if (c !in set1Lookup) set2.last() else c)
                        } else {
                            val idx = set1.indexOf(c)
                            if (idx >= 0) {
                                append(set2[idx.coerceAtMost(set2.lastIndex)])
                            } else {
                                append(c)
                            }
                        }
                    }
                }
                if (squeeze) squeezeChars(mapped, set2.toHashSet()) else mapped
            }
            squeeze -> squeezeChars(stdin, set1Lookup, complement = complement)
            else -> return VirtualShellBuiltins.err("tr: missing SET2.")
        }
        return ShellStepResult(stdout = transformed, exitCode = 0)
    }

    private fun squeezeChars(text: String, targets: Set<Char>, complement: Boolean = false): String {
        val sb = StringBuilder(text.length)
        var prev: Char? = null
        for (c in text) {
            val isTarget = if (complement) c !in targets else c in targets
            if (isTarget && prev == c) continue
            sb.append(c)
            prev = c
        }
        return sb.toString()
    }

    private fun expandTrSet(spec: String): List<Char> {
        val chars = ArrayList<Char>()
        var i = 0
        while (i < spec.length) {
            if (spec.startsWith("[:", i)) {
                val end = spec.indexOf(":]", i + 2)
                if (end > i) {
                    val cls = spec.substring(i + 2, end)
                    when (cls) {
                        "lower" -> chars.addAll('a'..'z')
                        "upper" -> chars.addAll('A'..'Z')
                        "digit" -> chars.addAll('0'..'9')
                        "alpha" -> {
                            chars.addAll('a'..'z')
                            chars.addAll('A'..'Z')
                        }
                        "alnum" -> {
                            chars.addAll('a'..'z')
                            chars.addAll('A'..'Z')
                            chars.addAll('0'..'9')
                        }
                        "space" -> chars.addAll(listOf(' ', '\t', '\n', '\r'))
                    }
                    i = end + 2
                    continue
                }
            }
            val ch = if (spec[i] == '\\' && i + 1 < spec.length) {
                val esc = spec[i + 1]
                i += 2
                when (esc) {
                    'n' -> '\n'
                    't' -> '\t'
                    'r' -> '\r'
                    '\\' -> '\\'
                    else -> esc
                }
            } else {
                spec[i++]
            }
            if (i + 1 < spec.length && spec[i] == '-') {
                i++ // '-'
                val endChar = if (spec[i] == '\\' && i + 1 < spec.length) {
                    val esc = spec[i + 1]
                    i += 2
                    when (esc) {
                        'n' -> '\n'
                        't' -> '\t'
                        'r' -> '\r'
                        '\\' -> '\\'
                        else -> esc
                    }
                } else {
                    spec[i++]
                }
                if (ch <= endChar) {
                    for (c in ch..endChar) chars.add(c)
                } else {
                    chars.add(ch)
                    chars.add('-')
                    chars.add(endChar)
                }
            } else {
                chars.add(ch)
            }
        }
        return chars
    }
}
