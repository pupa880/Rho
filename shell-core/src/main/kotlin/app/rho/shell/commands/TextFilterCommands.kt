package app.rho.shell.commands

import app.rho.shell.core.CommandCategory
import app.rho.shell.core.CommandResult
import app.rho.shell.core.CommandSpec
import app.rho.shell.core.ParsedArgs
import app.rho.shell.core.commandSpec
import app.rho.shell.core.joinLinesWithTrailingNewline
import app.rho.shell.core.splitLinesPreserveEmpty

internal fun textFilterCommands(): List<CommandSpec> = listOf(
    commandSpec("wc", CommandCategory.TEXT, "Count lines, words, chars, and bytes", "Usage: wc [-l] [-w] [-m] [-c] [FILE...]") { ctx ->
        val parsed = ParsedArgs.parse(ctx.args, booleanFlags = setOf("h", "help", "l", "w", "m", "c")).getOrElse {
            return@commandSpec CommandResult.err("wc: ${it.message}")
        }
        val (text, err) = resolveTextOperands("wc", parsed.positionals, ctx.stdin, ctx)
        if (err != null) return@commandSpec err
        val input = text.orEmpty()
        val lines = splitLinesPreserveEmpty(input).size
        val words = input.trim().takeIf { it.isNotEmpty() }?.split(Regex("\\s+"))?.size ?: 0
        val chars = input.length
        val bytes = input.toByteArray(Charsets.UTF_8).size
        val any = parsed.has("l", "w", "m", "c")
        if (!any) return@commandSpec CommandResult.ok("$lines $words $bytes\n")
        val parts = buildList {
            if (parsed.has("l")) add(lines)
            if (parsed.has("w")) add(words)
            if (parsed.has("m")) add(chars)
            if (parsed.has("c")) add(bytes)
        }
        CommandResult.ok(parts.joinToString(" ") + "\n")
    },
    commandSpec("sort", CommandCategory.TEXT, "Sort lines of text", "Usage: sort [-r] [-n] [-u] [-f] [-t SEP] [-k KEY] [FILE...]") { ctx ->
        val parsed = ParsedArgs.parse(
            ctx.args,
            booleanFlags = setOf("h", "help", "r", "n", "u", "f"),
            valueFlags = setOf("t", "k"),
        ).getOrElse { return@commandSpec CommandResult.err("sort: ${it.message}") }
        val (text, err) = resolveTextOperands("sort", parsed.positionals, ctx.stdin, ctx)
        if (err != null) return@commandSpec err
        var reverse = parsed.has("r")
        var numeric = parsed.has("n")
        var ignoreCase = parsed.has("f")
        val delim = parsed.string("t")
        val keySpec = parsed.string("k")
        var keyStart: Int? = null
        var keyEnd: Int? = null
        if (keySpec != null) {
            val parts = keySpec.split(',', limit = 2)
            val d1 = parts[0].takeWhile { it.isDigit() }
            keyStart = d1.toIntOrNull()?.takeIf { it >= 1 } ?: return@commandSpec CommandResult.err("sort: invalid -k '$keySpec'")
            val m1 = parts[0].substring(d1.length)
            if ('n' in m1) numeric = true; if ('r' in m1) reverse = true; if ('f' in m1) ignoreCase = true
            if (parts.size == 2) {
                val d2 = parts[1].takeWhile { it.isDigit() }
                keyEnd = d2.toIntOrNull()?.takeIf { it >= 1 }
            }
        }
        val numRx = Regex("""^\s*([+-]?(?:\d+\.?\d*|\.\d+))""")
        fun extractKey(line: String): String {
            val start = keyStart ?: return line
            val fields = if (delim != null) line.split(delim) else line.trim().split(Regex("\\s+"))
            val from = start - 1
            if (from >= fields.size) return ""
            val to = (keyEnd?.minus(1) ?: fields.lastIndex).coerceAtMost(fields.lastIndex)
            return if (to < from) "" else fields.subList(from, to + 1).joinToString(delim ?: " ")
        }
        val cmp = Comparator<String> { a, b ->
            val ka = extractKey(a); val kb = extractKey(b)
            val c = when {
                numeric -> (numRx.find(ka)?.groupValues?.get(1)?.toDoubleOrNull() ?: 0.0)
                    .compareTo(numRx.find(kb)?.groupValues?.get(1)?.toDoubleOrNull() ?: 0.0)
                ignoreCase -> ka.compareTo(kb, ignoreCase = true)
                else -> ka.compareTo(kb)
            }
            val d = if (reverse) -c else c
            if (d != 0) d else a.compareTo(b)
        }
        val sorted = splitLinesPreserveEmpty(text.orEmpty()).sortedWith(cmp)
        val out = if (parsed.has("u")) {
            val dedup = ArrayList<String>()
            for (l in sorted) if (dedup.isEmpty() || cmp.compare(dedup.last(), l) != 0) dedup.add(l)
            dedup
        } else sorted
        CommandResult.ok(joinLinesWithTrailingNewline(out))
    },
    commandSpec("uniq", CommandCategory.TEXT, "Filter or count repeated adjacent lines", "Usage: uniq [-c] [-d] [-u] [-i] [FILE]") { ctx ->
        val parsed = ParsedArgs.parse(ctx.args, booleanFlags = setOf("h", "help", "c", "d", "u", "i")).getOrElse {
            return@commandSpec CommandResult.err("uniq: ${it.message}")
        }
        val (text, err) = resolveTextOperands("uniq", parsed.positionals, ctx.stdin, ctx)
        if (err != null) return@commandSpec err
        val lines = splitLinesPreserveEmpty(text.orEmpty())
        val ic = parsed.has("i")
        val showCount = parsed.has("c")
        val onlyDup = parsed.has("d")
        val onlyUniq = parsed.has("u")
        val out = ArrayList<String>()
        var i = 0
        while (i < lines.size) {
            val cur = lines[i]
            var count = 1
            while (i + count < lines.size && (if (ic) lines[i + count].equals(cur, true) else lines[i + count] == cur)) count++
            val keep = when {
                onlyDup -> count > 1
                onlyUniq -> count == 1
                else -> true
            }
            if (keep) out.add(if (showCount) "${count.toString().padStart(4)} $cur" else cur)
            i += count
        }
        CommandResult.ok(joinLinesWithTrailingNewline(out))
    },
    commandSpec("cut", CommandCategory.TEXT, "Select fields or characters from lines", "Usage: cut [-d SEP] [-f LIST | -c LIST] [FILE...]") { ctx ->
        val parsed = ParsedArgs.parse(
            ctx.args,
            booleanFlags = setOf("h", "help", "s"),
            valueFlags = setOf("d", "f", "c"),
        ).getOrElse { return@commandSpec CommandResult.err("cut: ${it.message}") }
        val (text, err) = resolveTextOperands("cut", parsed.positionals, ctx.stdin, ctx)
        if (err != null) return@commandSpec err
        val fieldSpec = parsed.string("f")
        val charSpec = parsed.string("c")
        if (fieldSpec == null && charSpec == null) return@commandSpec CommandResult.err("cut: specify -f or -c")
        val delim = parsed.string("d") ?: "\t"
        val skipNoDelim = parsed.has("s")
        val lines = splitLinesPreserveEmpty(text.orEmpty())
        val out = ArrayList<String>(lines.size)
        for (line in lines) {
            if (charSpec != null) {
                val indices = expandRangeList(charSpec, line.length)
                out.add(indices.mapNotNull { line.getOrNull(it - 1) }.joinToString(""))
            } else {
                if (!line.contains(delim)) {
                    if (!skipNoDelim) out.add(line)
                    continue
                }
                val fields = line.split(delim)
                val indices = expandRangeList(fieldSpec!!, fields.size)
                out.add(indices.mapNotNull { fields.getOrNull(it - 1) }.joinToString(delim))
            }
        }
        CommandResult.ok(joinLinesWithTrailingNewline(out))
    },
    commandSpec("tr", CommandCategory.TEXT, "Translate or delete characters", "Usage: tr [-d] [-s] SET1 [SET2]") { ctx ->
        val parsed = ParsedArgs.parse(ctx.args, booleanFlags = setOf("h", "help", "d", "s")).getOrElse {
            return@commandSpec CommandResult.err("tr: ${it.message}")
        }
        val set1Raw = parsed.positionals.getOrNull(0) ?: return@commandSpec CommandResult.err("tr: missing SET1")
        val set1 = expandTrSet(set1Raw)
        val delete = parsed.has("d")
        val squeeze = parsed.has("s")
        val set2Raw = parsed.positionals.getOrNull(1)
        val set2 = set2Raw?.let(::expandTrSet).orEmpty()
        val sb = StringBuilder(ctx.stdin.length)
        var lastSqueezed: Char? = null
        val set1Chars = set1.toSet()
        for (ch in ctx.stdin) {
            if (delete && ch in set1Chars) continue
            val mapped = if (!delete && set2.isNotEmpty()) {
                val idx = set1.indexOf(ch)
                if (idx >= 0) set2.getOrElse(idx) { set2.last() } else ch
            } else ch
            val squeezeSet = if (delete && set2.isNotEmpty()) set2.toSet() else set1Chars
            if (squeeze && mapped in squeezeSet && lastSqueezed == mapped) continue
            sb.append(mapped)
            lastSqueezed = mapped
        }
        CommandResult.ok(sb.toString())
    },
    commandSpec("nl", CommandCategory.TEXT, "Number non-blank lines", "Usage: nl [-ba] [FILE...]") { ctx ->
        val parsed = ParsedArgs.parse(
            ctx.args,
            booleanFlags = setOf("h", "help"),
            valueFlags = setOf("b"),
        ).getOrElse { return@commandSpec CommandResult.err("nl: ${it.message}") }
        val (text, err) = resolveTextOperands("nl", parsed.positionals, ctx.stdin, ctx)
        if (err != null) return@commandSpec err
        val all = parsed.string("b") == "a"
        var num = 1
        val out = splitLinesPreserveEmpty(text.orEmpty()).map { line ->
            if (all || line.isNotBlank()) "${(num++).toString().padStart(6)}\t$line" else "      \t$line"
        }
        CommandResult.ok(joinLinesWithTrailingNewline(out))
    },
    commandSpec("tac", CommandCategory.TEXT, "Print lines in reverse order", "Usage: tac [FILE...]") { ctx ->
        val (text, err) = resolveTextOperands("tac", ctx.args.filterNot { it == "--" }, ctx.stdin, ctx)
        if (err != null) return@commandSpec err
        CommandResult.ok(joinLinesWithTrailingNewline(splitLinesPreserveEmpty(text.orEmpty()).reversed()))
    },
    commandSpec("rev", CommandCategory.TEXT, "Reverse characters of each line", "Usage: rev [FILE...]") { ctx ->
        val (text, err) = resolveTextOperands("rev", ctx.args.filterNot { it == "--" }, ctx.stdin, ctx)
        if (err != null) return@commandSpec err
        CommandResult.ok(joinLinesWithTrailingNewline(splitLinesPreserveEmpty(text.orEmpty()).map { it.reversed() }))
    },
    commandSpec("paste", CommandCategory.TEXT, "Merge lines of files side by side", "Usage: paste [-d DELIM] [-s] FILE...") { ctx ->
        val parsed = ParsedArgs.parse(
            ctx.args,
            booleanFlags = setOf("h", "help", "s"),
            valueFlags = setOf("d"),
        ).getOrElse { return@commandSpec CommandResult.err("paste: ${it.message}") }
        val delim = parsed.string("d") ?: "\t"
        val files = parsed.positionals
        if (files.isEmpty()) return@commandSpec CommandResult.ok(ctx.stdin)
        val contents = files.map { p ->
            val t = if (p == "-") ctx.stdin else ctx.fs.readText(p, ctx.cwd)
            splitLinesPreserveEmpty(t)
        }
        val out = if (parsed.has("s")) {
            contents.map { it.joinToString(delim) }
        } else {
            val max = contents.maxOfOrNull { it.size } ?: 0
            (0 until max).map { row -> contents.joinToString(delim) { it.getOrElse(row) { "" } } }
        }
        CommandResult.ok(joinLinesWithTrailingNewline(out))
    },
    commandSpec("column", CommandCategory.TEXT, "Format text into aligned columns", "Usage: column [-t] [-s SEP] [FILE...]") { ctx ->
        val parsed = ParsedArgs.parse(
            ctx.args,
            booleanFlags = setOf("h", "help", "t"),
            valueFlags = setOf("s"),
        ).getOrElse { return@commandSpec CommandResult.err("column: ${it.message}") }
        val (text, err) = resolveTextOperands("column", parsed.positionals, ctx.stdin, ctx)
        if (err != null) return@commandSpec err
        val lines = splitLinesPreserveEmpty(text.orEmpty())
        if (!parsed.has("t") || lines.isEmpty()) return@commandSpec CommandResult.ok(joinLinesWithTrailingNewline(lines))
        val sep = parsed.string("s")
        val rows = lines.map { line ->
            if (sep != null) line.split(sep) else line.trim().split(Regex("\\s+"))
        }
        val cols = rows.maxOf { it.size }
        val widths = IntArray(cols) { c -> rows.maxOf { it.getOrElse(c) { "" }.length } }
        val out = rows.map { row ->
            row.mapIndexed { c, v -> if (c == row.lastIndex) v else v.padEnd(widths[c]) }.joinToString("  ")
        }
        CommandResult.ok(joinLinesWithTrailingNewline(out))
    },
)

private fun expandRangeList(spec: String, maxLen: Int): List<Int> {
    val result = ArrayList<Int>()
    for (part in spec.split(',')) {
        val p = part.trim()
        if (p.isEmpty()) continue
        if ('-' in p) {
            val (a, b) = p.split('-', limit = 2)
            val start = a.toIntOrNull() ?: 1
            val end = b.toIntOrNull() ?: maxLen
            for (k in start.coerceAtLeast(1)..end.coerceAtMost(maxLen)) result.add(k)
        } else {
            p.toIntOrNull()?.takeIf { it in 1..maxLen }?.let(result::add)
        }
    }
    return result
}

private fun expandTrSet(raw: String): String {
    val expanded = raw
        .replace("[:lower:]", "a-z")
        .replace("[:upper:]", "A-Z")
        .replace("[:digit:]", "0-9")
        .replace("[:space:]", " \t\n\r")
        .replace("[:alpha:]", "a-zA-Z")
        .replace("[:alnum:]", "a-zA-Z0-9")
    val sb = StringBuilder()
    var i = 0
    while (i < expanded.length) {
        if (expanded[i] == '\\' && i + 1 < expanded.length) {
            sb.append(when (expanded[i + 1]) {
                'n' -> '\n'; 't' -> '\t'; 'r' -> '\r'; else -> expanded[i + 1]
            })
            i += 2; continue
        }
        if (i + 2 < expanded.length && expanded[i + 1] == '-') {
            val a = expanded[i]; val b = expanded[i + 2]
            if (a <= b) for (c in a..b) sb.append(c)
            i += 3; continue
        }
        sb.append(expanded[i++])
    }
    return sb.toString()
}
