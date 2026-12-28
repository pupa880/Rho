package app.rho.shell.commands

import app.rho.shell.core.CliErrorCode
import app.rho.shell.core.CommandCategory
import app.rho.shell.core.CommandResult
import app.rho.shell.core.CommandSpec
import app.rho.shell.core.ParsedArgs
import app.rho.shell.core.commandSpec
import app.rho.shell.core.splitLinesPreserveEmpty

internal fun editCommands(): List<CommandSpec> = listOf(
    commandSpec(
        name = "sd",
        category = CommandCategory.EDIT,
        summary = "Modern find & replace (simpler alternative to sed)",
        usage = "Usage: sd [-F|-s] [-A] [-f FLAGS] [-n LIMIT] [-p] FIND REPLACE [FILE...]\n  -F, -s  Literal string match (no regex)\n  -A      Across lines (dot matches newline)\n  -f  Flags: i (ignore case), m (multiline), s (dotall)\n  -p  Preview to stdout without modifying files\n  -n  Max replacements per file",
    ) { ctx ->
        val parsed = ParsedArgs.parse(
            ctx.args,
            booleanFlags = setOf("h", "help", "F", "fixed-strings", "p", "preview", "s", "A", "across"),
            valueFlags = setOf("f", "flags", "n", "max-replacements"),
            shortAliases = mapOf("F" to "fixed-strings", "s" to "fixed-strings", "A" to "across", "p" to "preview", "f" to "flags", "n" to "max-replacements"),
        ).getOrElse { return@commandSpec CommandResult.err("sd: ${it.message}") }
        if (parsed.positionals.size < 2) {
            return@commandSpec CommandResult.err("sd: requires FIND and REPLACE arguments")
        }
        val find = parsed.positionals[0]
        val replace = parsed.positionals[1]
        val files = parsed.positionals.drop(2)
        val fixed = parsed.has("fixed-strings")
        val preview = parsed.has("preview")
        val across = parsed.has("across")
        val maxRepl = parsed.string("max-replacements")?.toIntOrNull()?.coerceAtLeast(1)
        val flagStr = parsed.string("flags").orEmpty()
        val rxOpts = buildSet {
            if ('i' in flagStr) add(RegexOption.IGNORE_CASE)
            if ('m' in flagStr || across) add(RegexOption.MULTILINE)
            if ('s' in flagStr || across) add(RegexOption.DOT_MATCHES_ALL)
        }
        val rx = if (fixed) {
            Regex(Regex.escape(find), rxOpts)
        } else {
            runCatching { Regex(find, rxOpts) }.getOrElse {
                return@commandSpec CommandResult.err("sd: invalid regex '$find': ${it.message}")
            }
        }

        fun applyReplace(input: String): String {
            var count = 0
            return rx.replace(input) { match ->
                if (maxRepl != null && count >= maxRepl) {
                    match.value
                } else {
                    count++
                    if (fixed) replace else expandCaptureGroups(replace, match)
                }
            }
        }

        if (files.isEmpty()) {
            return@commandSpec CommandResult.ok(applyReplace(ctx.stdin))
        }
        val previewOut = StringBuilder()
        for (p in files) {
            val orig = ctx.fs.readText(p, ctx.cwd)
            val updated = applyReplace(orig)
            if (preview) {
                previewOut.append(updated)
            } else {
                ctx.fs.writeText(p, updated, ctx.cwd, append = false)
            }
        }
        CommandResult.ok(if (preview) previewOut.toString() else "")
    },
    commandSpec(
        name = "diff",
        category = CommandCategory.EDIT,
        summary = "Compare files line by line (unified diff)",
        usage = "Usage: diff [-u] [-U N] [-q] [-i] FILE1 FILE2",
    ) { ctx ->
        val parsed = ParsedArgs.parse(
            ctx.args,
            booleanFlags = setOf("h", "help", "u", "unified", "q", "brief", "i", "ignore-case"),
            valueFlags = setOf("U"),
        ).getOrElse { return@commandSpec CommandResult.err("diff: ${it.message}") }
        if (parsed.positionals.size < 2) return@commandSpec CommandResult.err("diff: requires two files")
        val p1 = parsed.positionals[0]
        val p2 = parsed.positionals[1]
        val aText = if (p1 == "-") ctx.stdin else ctx.fs.readText(p1, ctx.cwd)
        val bText = if (p2 == "-") ctx.stdin else ctx.fs.readText(p2, ctx.cwd)
        val ignoreCase = parsed.has("i", "ignore-case")
        val brief = parsed.has("q", "brief")
        val ctxLines = parsed.int("U", default = 3, min = 0, max = 50).getOrElse { 3 }

        val aLines = splitLinesPreserveEmpty(aText)
        val bLines = splitLinesPreserveEmpty(bText)
        val same = aLines.size == bLines.size && aLines.indices.all {
            if (ignoreCase) aLines[it].equals(bLines[it], true) else aLines[it] == bLines[it]
        }
        if (same) return@commandSpec CommandResult.ok()
        if (brief) return@commandSpec CommandResult(stdout = "Files $p1 and $p2 differ\n", exitCode = 1)

        val diffOut = buildUnifiedDiff(p1, p2, aLines, bLines, ctxLines, ignoreCase)
        CommandResult(stdout = diffOut, exitCode = 1)
    },
    commandSpec(
        name = "patch",
        category = CommandCategory.EDIT,
        summary = "Apply a unified diff patch to a file",
        usage = "Usage: patch [-R] [TARGET_FILE] [PATCH_FILE]\nReads patch from PATCH_FILE or stdin.",
    ) { ctx ->
        val parsed = ParsedArgs.parse(
            ctx.args,
            booleanFlags = setOf("h", "help", "R", "reverse"),
            valueFlags = setOf("p", "i"),
        ).getOrElse { return@commandSpec CommandResult.err("patch: ${it.message}") }
        val patchText = when {
            parsed.string("i") != null -> ctx.fs.readText(parsed.string("i")!!, ctx.cwd)
            parsed.positionals.size >= 2 -> ctx.fs.readText(parsed.positionals[1], ctx.cwd)
            else -> ctx.stdin
        }
        if (patchText.isBlank()) return@commandSpec CommandResult.err("patch: empty patch input")
        val patchLines = splitLinesPreserveEmpty(patchText)
        val headerTarget = patchLines.firstOrNull { it.startsWith("+++ ") }
            ?.removePrefix("+++ ")?.substringBefore('\t')?.trim()
            ?.removePrefix("b/")
        val targetPath = parsed.positionals.firstOrNull() ?: headerTarget
            ?: return@commandSpec CommandResult.err("patch: could not determine target file")
        val reverse = parsed.has("R", "reverse")
        val strip = parsed.int("p", default = 0, min = 0, max = 10).getOrElse { 0 }
        val effectiveTarget = if (strip > 0 && '/' in targetPath) {
            targetPath.split('/').drop(strip).joinToString("/")
        } else targetPath

        val origLines = splitLinesPreserveEmpty(ctx.fs.readText(effectiveTarget, ctx.cwd)).toMutableList()
        val patched = applyUnifiedPatch(origLines, patchLines, reverse)
            .getOrElse { return@commandSpec CommandResult.err("patch: ${it.message}", CliErrorCode.IO_ERROR, 1) }
        val out = if (patched.isEmpty()) "" else patched.joinToString("\n") + "\n"
        ctx.fs.writeText(effectiveTarget, out, ctx.cwd)
        CommandResult.ok("patched $effectiveTarget\n")
    },
)

private fun expandCaptureGroups(template: String, match: MatchResult): String {
    val sb = StringBuilder(template.length)
    var i = 0
    while (i < template.length) {
        val ch = template[i]
        if (ch == '\\' && i + 1 < template.length && template[i + 1] == '$') {
            sb.append('$'); i += 2; continue
        }
        if (ch == '$' && i + 1 < template.length) {
            val next = template[i + 1]
            if (next.isDigit()) {
                val idx = next - '0'
                sb.append(match.groupValues.getOrNull(idx).orEmpty())
                i += 2; continue
            }
            if (next == '{') {
                val close = template.indexOf('}', i + 2)
                if (close > i + 2) {
                    val key = template.substring(i + 2, close)
                    val idx = key.toIntOrNull()
                    if (idx != null) {
                        sb.append(match.groupValues.getOrNull(idx).orEmpty())
                    } else {
                        sb.append(runCatching { match.groups[key]?.value }.getOrNull().orEmpty())
                    }
                    i = close + 1; continue
                }
            }
        }
        sb.append(ch); i++
    }
    return sb.toString()
}

private enum class DiffOpKind { EQUAL, DELETE, INSERT }
private data class DiffOp(val kind: DiffOpKind, val line: String)

private fun buildUnifiedDiff(
    nameA: String,
    nameB: String,
    a: List<String>,
    b: List<String>,
    context: Int,
    ignoreCase: Boolean,
): String {
    fun eq(x: String, y: String) = if (ignoreCase) x.equals(y, true) else x == y
    val m = a.size
    val n = b.size
    // Compact LCS DP (fall back to prefix/suffix diff for huge inputs to stay fast).
    val ops: List<DiffOp> = if (m.toLong() * n.toLong() <= 400_000L) {
        val dp = Array(m + 1) { IntArray(n + 1) }
        for (i in m - 1 downTo 0) {
            for (j in n - 1 downTo 0) {
                dp[i][j] = if (eq(a[i], b[j])) dp[i + 1][j + 1] + 1 else maxOf(dp[i + 1][j], dp[i][j + 1])
            }
        }
        val list = ArrayList<DiffOp>(m + n)
        var i = 0; var j = 0
        while (i < m && j < n) {
            when {
                eq(a[i], b[j]) -> { list.add(DiffOp(DiffOpKind.EQUAL, a[i])); i++; j++ }
                dp[i + 1][j] >= dp[i][j + 1] -> { list.add(DiffOp(DiffOpKind.DELETE, a[i])); i++ }
                else -> { list.add(DiffOp(DiffOpKind.INSERT, b[j])); j++ }
            }
        }
        while (i < m) list.add(DiffOp(DiffOpKind.DELETE, a[i++]))
        while (j < n) list.add(DiffOp(DiffOpKind.INSERT, b[j++]))
        list
    } else {
        var pre = 0
        while (pre < m && pre < n && eq(a[pre], b[pre])) pre++
        var suf = 0
        while (suf < m - pre && suf < n - pre && eq(a[m - 1 - suf], b[n - 1 - suf])) suf++
        buildList {
            for (k in 0 until pre) add(DiffOp(DiffOpKind.EQUAL, a[k]))
            for (k in pre until m - suf) add(DiffOp(DiffOpKind.DELETE, a[k]))
            for (k in pre until n - suf) add(DiffOp(DiffOpKind.INSERT, b[k]))
            for (k in m - suf until m) add(DiffOp(DiffOpKind.EQUAL, a[k]))
        }
    }

    val sb = StringBuilder()
    sb.appendLine("--- $nameA")
    sb.appendLine("+++ $nameB")

    // Group changes into hunks with surrounding context.
    val changedIndices = ops.indices.filter { ops[it].kind != DiffOpKind.EQUAL }
    if (changedIndices.isEmpty()) return sb.toString()

    val aPos = IntArray(ops.size + 1)
    val bPos = IntArray(ops.size + 1)
    for (k in ops.indices) {
        aPos[k + 1] = aPos[k] + if (ops[k].kind != DiffOpKind.INSERT) 1 else 0
        bPos[k + 1] = bPos[k] + if (ops[k].kind != DiffOpKind.DELETE) 1 else 0
    }

    var idx = 0
    while (idx < changedIndices.size) {
        val hStart = (changedIndices[idx] - context).coerceAtLeast(0)
        var hEnd = (changedIndices[idx] + context).coerceAtMost(ops.lastIndex)
        while (idx + 1 < changedIndices.size && changedIndices[idx + 1] - context <= hEnd + 1) {
            idx++
            hEnd = (changedIndices[idx] + context).coerceAtMost(ops.lastIndex)
        }
        val oldStart = aPos[hStart] + 1
        val oldLen = aPos[hEnd + 1] - aPos[hStart]
        val newStart = bPos[hStart] + 1
        val newLen = bPos[hEnd + 1] - bPos[hStart]
        sb.appendLine("@@ -$oldStart,$oldLen +$newStart,$newLen @@")
        for (k in hStart..hEnd) {
            val op = ops[k]
            val prefix = when (op.kind) {
                DiffOpKind.EQUAL -> " "
                DiffOpKind.DELETE -> "-"
                DiffOpKind.INSERT -> "+"
            }
            sb.appendLine("$prefix${op.line}")
        }
        idx++
    }
    return sb.toString()
}

private fun applyUnifiedPatch(orig: List<String>, patchLines: List<String>, reverse: Boolean): Result<List<String>> = runCatching {
    val hunkHeader = Regex("""^@@ -(\d+)(?:,(\d+))? \+(\d+)(?:,(\d+))? @@""")
    val result = ArrayList<String>()
    var srcIdx = 0
    var i = 0
    var hunksApplied = 0
    while (i < patchLines.size) {
        val m = hunkHeader.find(patchLines[i])
        if (m == null) { i++; continue }
        val startLine = (if (reverse) m.groupValues[3] else m.groupValues[1]).toInt()
        val hintedIdx = (startLine - 1).coerceAtLeast(0)
        i++
        val hunkBody = ArrayList<String>()
        while (i < patchLines.size && !patchLines[i].startsWith("@@ ") && !patchLines[i].startsWith("--- ")) {
            hunkBody.add(patchLines[i])
            i++
        }
        val expectedOld = hunkBody.mapNotNull { line ->
            when {
                line.startsWith("\\ No newline") -> null
                line.isEmpty() || line.startsWith(" ") -> line.removePrefix(" ")
                line.startsWith("-") && !reverse || line.startsWith("+") && reverse -> line.drop(1)
                else -> null
            }
        }
        val resolvedIdx = findFuzzyHunkStart(orig, expectedOld, hintedIdx, srcIdx, maxOffset = 50)
            ?: throw IllegalStateException("hunk ${hunksApplied + 1} context mismatch near line $startLine")
        while (srcIdx < resolvedIdx) result.add(orig[srcIdx++])
        for (line in hunkBody) {
            when {
                line.startsWith("\\ No newline") -> Unit
                line.isEmpty() || line.startsWith(" ") -> result.add(orig[srcIdx++])
                line.startsWith("-") && !reverse || line.startsWith("+") && reverse -> srcIdx++
                line.startsWith("+") && !reverse || line.startsWith("-") && reverse -> result.add(line.drop(1))
            }
        }
        hunksApplied++
    }
    if (hunksApplied == 0) throw IllegalStateException("no unified diff hunks found")
    while (srcIdx < orig.size) result.add(orig[srcIdx++])
    result
}

private fun findFuzzyHunkStart(
    orig: List<String>,
    expectedOld: List<String>,
    hintedIdx: Int,
    minIdx: Int,
    maxOffset: Int,
): Int? {
    fun matchesAt(pos: Int): Boolean {
        if (pos < minIdx || pos + expectedOld.size > orig.size) return false
        for (k in expectedOld.indices) if (orig[pos + k] != expectedOld[k]) return false
        return true
    }
    if (matchesAt(hintedIdx)) return hintedIdx
    for (delta in 1..maxOffset) {
        if (matchesAt(hintedIdx - delta)) return hintedIdx - delta
        if (matchesAt(hintedIdx + delta)) return hintedIdx + delta
    }
    return null
}
