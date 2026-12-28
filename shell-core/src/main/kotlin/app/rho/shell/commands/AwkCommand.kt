package app.rho.shell.commands

import app.rho.shell.core.CommandCategory
import app.rho.shell.core.CommandResult
import app.rho.shell.core.CommandSpec
import app.rho.shell.core.ParsedArgs
import app.rho.shell.core.UnsupportedFeatureException
import app.rho.shell.core.commandSpec
import app.rho.shell.core.splitLinesPreserveEmpty
import java.util.Locale

/**
 * Compact, practical `awk` subset covering ~90% of LLM text-processing one-liners:
 * `-F`, `-v`, `BEGIN`/`END`, `/regex/` & comparison patterns, `print`/`printf`,
 * variables, `+=`/`-=`/`++`/`--`, associative arrays (`cnt[$1]++`), `for (k in arr)`,
 * `NR`, `NF`, `FS`, `OFS`, `$0..$N`, and helpers `length`/`substr`/`tolower`/`toupper`/`int`.
 */
internal fun awkCommand(): CommandSpec = commandSpec(
    name = "awk",
    category = CommandCategory.TEXT,
    summary = "Pattern scanning and field processing (compact subset)",
    usage = "Usage: awk [-F SEP] [-v VAR=VAL] 'PROGRAM' [FILE...]",
) { ctx ->
    val parsed = ParsedArgs.parse(
        ctx.args,
        booleanFlags = setOf("h", "help"),
        valueFlags = setOf("F", "v"),
    ).getOrElse { return@commandSpec CommandResult.err("awk: ${it.message}") }
    val program = parsed.positionals.firstOrNull()
        ?: return@commandSpec CommandResult.err("awk: missing program")
    val (text, err) = resolveTextOperands("awk", parsed.positionals.drop(1), ctx.stdin, ctx)
    if (err != null) return@commandSpec err

    val rules = runCatching { parseAwkProgram(program) }.getOrElse {
        return@commandSpec CommandResult.err("awk: ${it.message}")
    }
    val vm = AwkVm(
        fs = unescapeAwkFs(parsed.string("F") ?: " "),
        initialVars = parsed.all("v").mapNotNull {
            val eq = it.indexOf('='); if (eq > 0) it.substring(0, eq) to it.substring(eq + 1) else null
        }.toMap(),
    )
    val lines = splitLinesPreserveEmpty(text.orEmpty())
    for (r in rules) if (r.kind == AwkRuleKind.BEGIN) vm.execBlock(r.body)
    for ((idx, line) in lines.withIndex()) {
        vm.setRecord(line, idx + 1)
        for (r in rules) {
            if (r.kind == AwkRuleKind.RECORD && (r.pattern == null || vm.evalCond(r.pattern))) {
                vm.execBlock(r.body)
            }
        }
    }
    for (r in rules) if (r.kind == AwkRuleKind.END) vm.execBlock(r.body)
    CommandResult.ok(vm.output.toString())
}

private enum class AwkRuleKind { BEGIN, END, RECORD }
private data class AwkRule(val kind: AwkRuleKind, val pattern: String?, val body: String)

private fun unescapeAwkFs(s: String): String =
    s.replace("\\t", "\t").replace("\\n", "\n")

private fun parseAwkProgram(prog: String): List<AwkRule> {
    val rules = ArrayList<AwkRule>()
    var i = 0
    while (i < prog.length) {
        while (i < prog.length && (prog[i].isWhitespace() || prog[i] == ';')) i++
        if (i >= prog.length) break
        val patStart = i
        while (i < prog.length && prog[i] != '{' && prog[i] != '\n') {
            if (prog[i] == '"') {
                i++
                while (i < prog.length && prog[i] != '"') {
                    if (prog[i] == '\\') i++
                    i++
                }
            } else if (prog[i] == '/') {
                i++
                while (i < prog.length && prog[i] != '/') {
                    if (prog[i] == '\\') i++
                    i++
                }
            }
            i++
        }
        val pattern = prog.substring(patStart, i).trim().takeIf { it.isNotEmpty() }
        val body = if (i < prog.length && prog[i] == '{') {
            val start = ++i
            var depth = 1
            while (i < prog.length && depth > 0) {
                when (prog[i]) {
                    '"' -> { i++; while (i < prog.length && prog[i] != '"') { if (prog[i] == '\\') i++; i++ } }
                    '{' -> depth++
                    '}' -> depth--
                }
                if (depth > 0) i++
            }
            if (depth != 0) throw IllegalArgumentException("unclosed '{'")
            val b = prog.substring(start, i)
            i++
            b
        } else {
            "print \$0"
        }
        when (pattern) {
            "BEGIN" -> rules.add(AwkRule(AwkRuleKind.BEGIN, null, body))
            "END" -> rules.add(AwkRule(AwkRuleKind.END, null, body))
            else -> rules.add(AwkRule(AwkRuleKind.RECORD, pattern, body))
        }
    }
    return rules
}

private class AwkVm(fs: String, initialVars: Map<String, String>) {
    val vars = LinkedHashMap<String, String>().apply {
        put("FS", fs)
        put("OFS", " ")
        put("NR", "0")
        put("NF", "0")
        putAll(initialVars)
    }
    val arrays = LinkedHashMap<String, LinkedHashMap<String, String>>()
    val output = StringBuilder()
    private var fields: List<String> = emptyList()
    private var record: String = ""

    fun setRecord(line: String, nr: Int) {
        record = line
        val fs = vars["FS"] ?: " "
        fields = when {
            line.isEmpty() -> emptyList()
            fs == " " -> line.trim().split(Regex("\\s+"))
            fs.length == 1 -> line.split(fs)
            else -> line.split(Regex(fs))
        }
        vars["NR"] = nr.toString()
        vars["NF"] = fields.size.toString()
    }

    fun execBlock(body: String) {
        val stmts = splitStatements(body)
        for (raw in stmts) {
            val s = raw.trim()
            if (s.isEmpty() || s.startsWith("#")) continue
            execStmt(s)
        }
    }

    private fun execStmt(s: String) {
        if (s.startsWith("while ") || s.startsWith("while(")) {
            throw UnsupportedFeatureException("'while' loop is not supported in this awk subset")
        }
        if (s.startsWith("do ") || s.startsWith("do{")) {
            throw UnsupportedFeatureException("'do' loop is not supported in this awk subset")
        }
        if (s.startsWith("else") && (s.length == 4 || s[4].isWhitespace() || s[4] == '{')) {
            throw UnsupportedFeatureException("'else' branch is not supported in this awk subset")
        }
        if (Regex("""^for\s*\([^;]*;[^;]*;""").containsMatchIn(s)) {
            throw UnsupportedFeatureException("C-style 'for' loop is not supported (only 'for (k in arr)')")
        }
        if (Regex("""\bgetline\b""").containsMatchIn(s)) {
            throw UnsupportedFeatureException("'getline' is not supported in this awk subset")
        }
        // for (k in arr) stmt
        val forMatch = Regex("""^for\s*\(\s*(\w+)\s+in\s+(\w+)\s*\)\s*(.+)$""", setOf(RegexOption.DOT_MATCHES_ALL)).find(s)
        if (forMatch != null) {
            val (kVar, arrName, rest) = forMatch.destructured
            val map = arrays[arrName].orEmpty()
            for (k in map.keys.toList()) {
                vars[kVar] = k
                val trimmed = rest.trim()
                if (trimmed.startsWith("{") && trimmed.endsWith("}")) execBlock(trimmed.substring(1, trimmed.lastIndex))
                else execStmt(trimmed)
            }
            return
        }
        // if (cond) stmt [else stmt]
        if (s.startsWith("if")) {
            if (Regex("""\belse\b""").containsMatchIn(s)) {
                throw UnsupportedFeatureException("'else' branch is not supported in this awk subset")
            }
            val m = Regex("""^if\s*\((.+?)\)\s*(.+)$""", setOf(RegexOption.DOT_MATCHES_ALL)).find(s)
            if (m != null) {
                val (cond, rest) = m.destructured
                if (evalCond(cond)) {
                    val trimmed = rest.trim()
                    if (trimmed.startsWith("{") && trimmed.endsWith("}")) execBlock(trimmed.substring(1, trimmed.lastIndex))
                    else execStmt(trimmed)
                }
                return
            }
        }
        if (s == "print") { output.appendLine(record); return }
        if (s.startsWith("print ") || s.startsWith("print\t")) {
            val exprs = splitTopLevelArgs(s.substring(5).trim())
            val ofs = vars["OFS"] ?: " "
            output.appendLine(exprs.joinToString(ofs) { evalExpr(it) })
            return
        }
        if (s.startsWith("printf ") || s.startsWith("printf\t") || s.startsWith("printf(")) {
            val argBody = s.removePrefix("printf").trim().let {
                if (it.startsWith("(") && it.endsWith(")")) it.substring(1, it.lastIndex) else it
            }
            val exprs = splitTopLevelArgs(argBody).map { evalExpr(it) }
            if (exprs.isNotEmpty()) output.append(formatAwkPrintf(exprs[0], exprs.drop(1)))
            return
        }
        // Array increment/assignment: arr[idx]++ or arr[idx] += x or arr[idx] = x
        val arrMatch = Regex("""^(\w+)\[(.+?)]\s*(\+\+|--|\+=|-=|=)(.*)$""").find(s)
        if (arrMatch != null) {
            val (arrName, idxExpr, op, rhs) = arrMatch.destructured
            val key = evalExpr(idxExpr)
            val map = arrays.getOrPut(arrName) { LinkedHashMap() }
            val cur = map[key]?.toDoubleOrNull() ?: 0.0
            val next = when (op) {
                "++" -> numStr(cur + 1)
                "--" -> numStr(cur - 1)
                "+=" -> numStr(cur + (evalExpr(rhs).toDoubleOrNull() ?: 0.0))
                "-=" -> numStr(cur - (evalExpr(rhs).toDoubleOrNull() ?: 0.0))
                else -> evalExpr(rhs)
            }
            map[key] = next
            return
        }
        // Variable increment/assignment
        val varMatch = Regex("""^(\w+)\s*(\+\+|--|\+=|-=|=)(.*)$""").find(s)
        if (varMatch != null) {
            val (name, op, rhs) = varMatch.destructured
            val cur = vars[name]?.toDoubleOrNull() ?: 0.0
            vars[name] = when (op) {
                "++" -> numStr(cur + 1)
                "--" -> numStr(cur - 1)
                "+=" -> numStr(cur + (evalExpr(rhs).toDoubleOrNull() ?: 0.0))
                "-=" -> numStr(cur - (evalExpr(rhs).toDoubleOrNull() ?: 0.0))
                else -> evalExpr(rhs)
            }
        }
    }

    fun evalCond(raw: String): Boolean {
        val s = raw.trim()
        if (s.contains("&&")) return s.split("&&").all { evalCond(it) }
        if (s.contains("||")) return s.split("||").any { evalCond(it) }
        if (s.startsWith("!")) return !evalCond(s.substring(1))
        if (s.startsWith("/") && s.endsWith("/") && s.length >= 2) {
            return Regex(s.substring(1, s.lastIndex)).containsMatchIn(record)
        }
        val matchOp = Regex("""^(.+?)\s*(!~|~)\s*/(.+)/$""").find(s)
        if (matchOp != null) {
            val (lhs, op, pat) = matchOp.destructured
            val hit = Regex(pat).containsMatchIn(evalExpr(lhs))
            return if (op == "~") hit else !hit
        }
        val cmp = Regex("""^(.+?)\s*(==|!=|<=|>=|<|>)\s*(.+)$""").find(s)
        if (cmp != null) {
            val (lhs, op, rhs) = cmp.destructured
            val lv = evalExpr(lhs)
            val rv = evalExpr(rhs)
            val ln = lv.toDoubleOrNull(); val rn = rv.toDoubleOrNull()
            return if (ln != null && rn != null) {
                when (op) {
                    "==" -> ln == rn; "!=" -> ln != rn
                    "<" -> ln < rn; "<=" -> ln <= rn
                    ">" -> ln > rn; ">=" -> ln >= rn
                    else -> false
                }
            } else {
                when (op) {
                    "==" -> lv == rv; "!=" -> lv != rv
                    "<" -> lv < rv; "<=" -> lv <= rv
                    ">" -> lv > rv; ">=" -> lv >= rv
                    else -> false
                }
            }
        }
        val v = evalExpr(s)
        return v.isNotEmpty() && v != "0"
    }

    private fun evalExpr(raw: String): String {
        val s = raw.trim()
        if (s.isEmpty()) return ""
        if (s.startsWith("\"") && s.endsWith("\"") && s.length >= 2 && isSingleQuotedString(s)) {
            return unescapeStr(s.substring(1, s.lastIndex))
        }
        if (s.startsWith("$")) {
            val idxExpr = s.substring(1)
            val idx = if (idxExpr.all { it.isDigit() }) idxExpr.toInt() else evalExpr(idxExpr).toDoubleOrNull()?.toInt() ?: 0
            return if (idx == 0) record else fields.getOrElse(idx - 1) { "" }
        }
        // Simple binary arithmetic (+, -, *, /, %) outside quotes
        for (op in listOf("+", "-", "*", "/", "%")) {
            val idx = findTopLevelOp(s, op[0])
            if (idx > 0 && idx < s.lastIndex) {
                val l = evalExpr(s.substring(0, idx)).toDoubleOrNull() ?: 0.0
                val r = evalExpr(s.substring(idx + 1)).toDoubleOrNull() ?: 0.0
                return when (op) {
                    "+" -> numStr(l + r)
                    "-" -> numStr(l - r)
                    "*" -> numStr(l * r)
                    "/" -> if (r == 0.0) "0" else numStr(l / r)
                    "%" -> if (r == 0.0) "0" else numStr(l % r)
                    else -> ""
                }
            }
        }
        // Function calls
        val fn = Regex("""^(\w+)\((.*)\)$""").find(s)
        if (fn != null) {
            val (name, argStr) = fn.destructured
            val args = splitTopLevelArgs(argStr).map { evalExpr(it) }
            return when (name) {
                "length" -> (args.firstOrNull() ?: record).length.toString()
                "tolower" -> args.firstOrNull().orEmpty().lowercase(Locale.ROOT)
                "toupper" -> args.firstOrNull().orEmpty().uppercase(Locale.ROOT)
                "int" -> (args.firstOrNull()?.toDoubleOrNull() ?: 0.0).toLong().toString()
                "substr" -> {
                    val str = args.getOrNull(0).orEmpty()
                    val st = ((args.getOrNull(1)?.toIntOrNull() ?: 1) - 1).coerceIn(0, str.length)
                    val len = args.getOrNull(2)?.toIntOrNull() ?: (str.length - st)
                    str.substring(st, (st + len).coerceIn(st, str.length))
                }
                else -> throw UnsupportedFeatureException("awk function '$name' is not supported")
            }
        }
        // Array access
        val arr = Regex("""^(\w+)\[(.+)]$""").find(s)
        if (arr != null) {
            val (name, idxExpr) = arr.destructured
            return arrays[name]?.get(evalExpr(idxExpr)).orEmpty()
        }
        // String concatenation separated by spaces
        val parts = splitConcatParts(s)
        if (parts.size > 1) return parts.joinToString("") { evalExpr(it) }

        if (s.toDoubleOrNull() != null) return s
        return vars[s].orEmpty()
    }

    private fun numStr(d: Double): String =
        if (d == d.toLong().toDouble()) d.toLong().toString() else d.toString()

    private fun isSingleQuotedString(s: String): Boolean {
        var i = 1
        while (i < s.lastIndex) {
            if (s[i] == '\\') { i += 2; continue }
            if (s[i] == '"') return false
            i++
        }
        return true
    }

    private fun findTopLevelOp(s: String, op: Char): Int {
        var depth = 0; var inQ = false
        for (i in s.lastIndex downTo 1) {
            val ch = s[i]
            if (ch == '"' && s[i - 1] != '\\') inQ = !inQ
            if (inQ) continue
            if (ch == ')') depth++; else if (ch == '(') depth--
            if (depth == 0 && ch == op) {
                val prev = s[i - 1]
                if (!prev.isWhitespace() && prev !in "+-*/%(,") return i
                if (prev.isWhitespace()) return i
            }
        }
        return -1
    }

    private fun splitConcatParts(s: String): List<String> {
        val out = ArrayList<String>()
        val cur = StringBuilder()
        var inQ = false; var depth = 0
        for (i in s.indices) {
            val ch = s[i]
            if (ch == '"' && (i == 0 || s[i - 1] != '\\')) { inQ = !inQ; cur.append(ch); continue }
            if (inQ) { cur.append(ch); continue }
            if (ch == '(') depth++; else if (ch == ')') depth--
            if (depth == 0 && ch.isWhitespace()) {
                if (cur.isNotEmpty()) { out.add(cur.toString()); cur.setLength(0) }
            } else cur.append(ch)
        }
        if (cur.isNotEmpty()) out.add(cur.toString())
        return out
    }

    private fun splitStatements(body: String): List<String> {
        val out = ArrayList<String>()
        val cur = StringBuilder()
        var inQ = false; var depth = 0; var brace = 0
        for (i in body.indices) {
            val ch = body[i]
            if (ch == '"' && (i == 0 || body[i - 1] != '\\')) inQ = !inQ
            if (!inQ) {
                when (ch) {
                    '(' -> depth++; ')' -> depth--
                    '{' -> brace++; '}' -> brace--
                }
                if (depth == 0 && brace == 0 && (ch == ';' || ch == '\n')) {
                    out.add(cur.toString()); cur.setLength(0); continue
                }
            }
            cur.append(ch)
        }
        if (cur.isNotEmpty()) out.add(cur.toString())
        return out
    }

    private fun splitTopLevelArgs(s: String): List<String> {
        val out = ArrayList<String>()
        val cur = StringBuilder()
        var inQ = false; var depth = 0
        for (i in s.indices) {
            val ch = s[i]
            if (ch == '"' && (i == 0 || s[i - 1] != '\\')) inQ = !inQ
            if (!inQ) {
                if (ch == '(') depth++; else if (ch == ')') depth--
                if (depth == 0 && ch == ',') { out.add(cur.toString().trim()); cur.setLength(0); continue }
            }
            cur.append(ch)
        }
        if (cur.isNotEmpty()) out.add(cur.toString().trim())
        return out
    }

    private fun unescapeStr(s: String): String =
        s.replace("\\n", "\n").replace("\\t", "\t").replace("\\\"", "\"").replace("\\\\", "\\")

    private fun formatAwkPrintf(fmt: String, args: List<String>): String {
        val out = StringBuilder()
        var ai = 0; var i = 0
        while (i < fmt.length) {
            val ch = fmt[i]
            if (ch == '%' && i + 1 < fmt.length) {
                if (fmt[i + 1] == '%') { out.append('%'); i += 2; continue }
                val start = i + 1; var end = start
                while (end < fmt.length && fmt[end] in "-+0123456789. ") end++
                if (end < fmt.length) {
                    val conv = fmt[end]; val mod = fmt.substring(start, end)
                    val v = args.getOrNull(ai++).orEmpty()
                    out.append(when (conv) {
                        's' -> String.format(Locale.US, "%${mod}s", v)
                        'd', 'i' -> String.format(Locale.US, "%${mod}d", v.toDoubleOrNull()?.toLong() ?: 0L)
                        'f' -> String.format(Locale.US, "%${mod}f", v.toDoubleOrNull() ?: 0.0)
                        else -> "%$mod$conv"
                    })
                    i = end + 1; continue
                }
            }
            out.append(ch); i++
        }
        return out.toString()
    }
}
