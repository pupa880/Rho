package app.rho.core.protocol

import app.rho.core.model.CoreJson
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import kotlin.math.floor

/**
 * Lightweight pure-Kotlin `jq` subset built on `kotlinx.serialization.json`.
 *
 * Covers the high-frequency query patterns models emit after `--json`:
 * - Identity `.`, pipes `|`, commas `,`, parentheses `(...)`
 * - Field access `.a.b`, `."a b"`, `.["a"]`, optional `?`
 * - Indexing, slicing & iteration `.[]`, `.[0]`, `.[-1]`, `.[1:3]`, `.[:5]`
 * - Array/object construction `[...]`, `{k: .v, shorthand}`, string interpolation `"\(.a)"`
 * - Operators: `==`, `!=`, `<`, `<=`, `>`, `>=`, `+`, `-`, `*`, `/`, `%`, `and`, `or`, `not`, `//`
 * - Conditionals: `if ... then ... elif ... then ... else ... end`
 * - Functions: `length`, `keys`, `keys_unsorted`, `values`, `type`, `empty`, `has`, `contains`,
 *   `startswith`, `endswith`, `test`, `sub`, `gsub`, `split`, `join`, `tostring`, `tonumber`,
 *   `ascii_downcase`, `ascii_upcase`, `ltrimstr`, `rtrimstr`, `map`, `select`, `sort`, `sort_by`,
 *   `reverse`, `unique`, `unique_by`, `first`, `last`, `min`, `max`, `min_by`, `max_by`,
 *   `add`, `flatten`, `to_entries`, `from_entries`, `with_entries`, `group_by`, `limit`, `any`, `all`
 */
internal object VirtualShellJq {

    private data class JqOptions(
        val rawOutput: Boolean = false,
        val sortKeys: Boolean = false,
        val slurp: Boolean = false,
        val exitStatus: Boolean = false,
        val nullInput: Boolean = false,
        val filter: String = ".",
        val vars: Map<String, JsonElement> = emptyMap(),
        val fileOperands: List<String> = emptyList(),
    )

    fun execute(args: List<String>, stdin: String, workspace: ShellWorkspaceContext? = null): ShellStepResult {
        val opts = parseArgs(args, allowFiles = workspace != null).getOrElse { e ->
            return ShellStepResult(
                stdout = "ERR [INVALID_ARGS]: jq: ${e.message}",
                exitCode = 2,
                errorCode = CliErrorCode.INVALID_ARGS,
            )
        }
        val (resolvedInput, errRes) = if (opts.nullInput) {
            "" to null
        } else {
            VirtualShellBuiltins.resolveTextInput("jq", opts.fileOperands, stdin, workspace)
        }
        if (errRes != null) return errRes
        val effectiveStdin = resolvedInput.orEmpty()
        val expr = try {
            VirtualShellJqParser(opts.filter).parse()
        } catch (e: IllegalArgumentException) {
            return ShellStepResult(
                stdout = "ERR [INVALID_ARGS]: jq: ${e.message}",
                exitCode = 2,
                errorCode = CliErrorCode.INVALID_ARGS,
            )
        }

        val inputs = try {
            if (opts.nullInput) {
                listOf<JsonElement>(JsonNull)
            } else {
                val parsed = parseJsonStream(effectiveStdin)
                if (opts.slurp) listOf(JsonArray(parsed)) else parsed
            }
        } catch (e: IllegalArgumentException) {
            return ShellStepResult(
                stdout = "ERR [INVALID_ARGS]: jq: ${e.message}",
                exitCode = 4,
                errorCode = CliErrorCode.INVALID_ARGS,
            )
        }

        val results = ArrayList<JsonElement>()
        try {
            val env = JqEnv(opts.vars)
            for (input in inputs) {
                results.addAll(eval(expr, input, env))
            }
        } catch (e: IllegalArgumentException) {
            return ShellStepResult(
                stdout = "ERR [INVALID_ARGS]: jq: ${e.message}",
                exitCode = 5,
                errorCode = CliErrorCode.INVALID_ARGS,
            )
        }

        val outLines = results.map { formatElement(it, raw = opts.rawOutput, sortKeys = opts.sortKeys) }
        val stdout = if (outLines.isEmpty()) "" else outLines.joinToString("\n") + "\n"
        val exitCode = if (opts.exitStatus) {
            val last = results.lastOrNull()
            if (last == null || last == JsonNull || (last is JsonPrimitive && last.booleanOrNull == false)) 1 else 0
        } else {
            0
        }
        return ShellStepResult(stdout = stdout, exitCode = exitCode)
    }

    private fun parseArgs(args: List<String>, allowFiles: Boolean): Result<JqOptions> = runCatching {
        var rawOutput = false
        var sortKeys = false
        var slurp = false
        var exitStatus = false
        var nullInput = false
        val vars = LinkedHashMap<String, JsonElement>()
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
                when (a) {
                    "--raw-output" -> rawOutput = true
                    "--compact-output" -> Unit
                    "--sort-keys" -> sortKeys = true
                    "--slurp" -> slurp = true
                    "--exit-status" -> exitStatus = true
                    "--null-input" -> nullInput = true
                    "--arg" -> {
                        val name = args.getOrNull(++i) ?: throw IllegalArgumentException("--arg requires NAME VALUE.")
                        val value = args.getOrNull(++i) ?: throw IllegalArgumentException("--arg requires NAME VALUE.")
                        vars[name] = JsonPrimitive(value)
                    }
                    "--argjson" -> {
                        val name = args.getOrNull(++i) ?: throw IllegalArgumentException("--argjson requires NAME JSON.")
                        val value = args.getOrNull(++i) ?: throw IllegalArgumentException("--argjson requires NAME JSON.")
                        vars[name] = CoreJson.parseElementOrNull(value)
                            ?: throw IllegalArgumentException("invalid JSON for --argjson $name.")
                    }
                    else -> throw IllegalArgumentException("unsupported flag `$a`.")
                }
                i++
                continue
            }
            if (!endOpts && a.startsWith("-") && a.length > 1) {
                for (c in a.drop(1)) {
                    when (c) {
                        'r' -> rawOutput = true
                        'c', 'M' -> Unit
                        'S' -> sortKeys = true
                        's' -> slurp = true
                        'e' -> exitStatus = true
                        'n' -> nullInput = true
                        else -> throw IllegalArgumentException("unsupported flag `-$c`.")
                    }
                }
                i++
                continue
            }
            positionals.add(a)
            i++
        }

        val filter = positionals.firstOrNull() ?: "."
        val files = positionals.drop(1)
        val nonStdinFiles = files.filter { it != "-" }
        if (!allowFiles && nonStdinFiles.isNotEmpty()) {
            throw IllegalArgumentException("file operand `${nonStdinFiles.first()}` is not supported in virtual CLI; pipe input via stdin.")
        }
        JqOptions(rawOutput, sortKeys, slurp, exitStatus, nullInput, filter, vars, files)
    }

    private fun parseJsonStream(input: String): List<JsonElement> {
        val trimmed = input.trim()
        if (trimmed.isEmpty()) return emptyList()
        CoreJson.parseElementOrNull(trimmed)?.let { return listOf(it) }

        // Fallback: parse NDJSON / concatenated whitespace-separated JSON values.
        val out = ArrayList<JsonElement>()
        for (line in trimmed.lineSequence()) {
            val t = line.trim()
            if (t.isEmpty()) continue
            val elem = CoreJson.parseElementOrNull(t)
                ?: throw IllegalArgumentException("parse error: invalid JSON input.")
            out.add(elem)
        }
        return out
    }

    private fun formatElement(el: JsonElement, raw: Boolean, sortKeys: Boolean): String {
        if (raw && el is JsonPrimitive && el.isString) return el.content
        val normalized = if (sortKeys) sortKeysRecursive(el) else el
        return CoreJson.Default.encodeToString(JsonElement.serializer(), normalized)
    }

    private fun sortKeysRecursive(el: JsonElement): JsonElement = when (el) {
        is JsonObject -> JsonObject(el.entries.sortedBy { it.key }.associate { it.key to sortKeysRecursive(it.value) })
        is JsonArray -> JsonArray(el.map(::sortKeysRecursive))
        else -> el
    }

    // --- Evaluator ---

    private data class JqEnv(val vars: Map<String, JsonElement>)

    private fun eval(expr: JqExpr, input: JsonElement, env: JqEnv): List<JsonElement> = when (expr) {
        JqExpr.Identity -> listOf(input)
        is JqExpr.Lit -> listOf(expr.value)
        is JqExpr.Var -> listOf(env.vars[expr.name] ?: throw IllegalArgumentException("undefined variable \$${expr.name}."))
        is JqExpr.Pipe -> eval(expr.left, input, env).flatMap { eval(expr.right, it, env) }
        is JqExpr.Comma -> eval(expr.left, input, env) + eval(expr.right, input, env)
        is JqExpr.TryOpt -> runCatching { eval(expr.inner, input, env) }.getOrDefault(emptyList())
        is JqExpr.Field -> eval(expr.target, input, env).flatMap { target ->
            when (target) {
                is JsonObject -> listOf(target[expr.key] ?: JsonNull)
                JsonNull -> listOf(JsonNull)
                else -> if (expr.optional) emptyList() else throw IllegalArgumentException("cannot index ${typeName(target)} with string \"${expr.key}\".")
            }
        }
        is JqExpr.Iterate -> eval(expr.target, input, env).flatMap { target ->
            when (target) {
                is JsonArray -> target.toList()
                is JsonObject -> target.values.toList()
                else -> if (expr.optional) emptyList() else throw IllegalArgumentException("cannot iterate over ${typeName(target)}.")
            }
        }
        is JqExpr.Index -> eval(expr.target, input, env).flatMap { target ->
            eval(expr.indexExpr, input, env).flatMap { idxEl ->
                evalIndex(target, idxEl, expr.optional)
            }
        }
        is JqExpr.Slice -> eval(expr.target, input, env).flatMap { target ->
            val startIdx = expr.startExpr?.let { eval(it, input, env).firstOrNull()?.asIntOrNull() }
            val endIdx = expr.endExpr?.let { eval(it, input, env).firstOrNull()?.asIntOrNull() }
            evalSlice(target, startIdx, endIdx, expr.optional)
        }
        is JqExpr.ArrayCtor -> {
            val items = expr.inner?.let { eval(it, input, env) } ?: emptyList()
            listOf(JsonArray(items))
        }
        is JqExpr.ObjectCtor -> evalObjectCtor(expr.entries, input, env)
        is JqExpr.StrInterp -> evalStrInterp(expr.parts, input, env)
        is JqExpr.Unary -> eval(expr.operand, input, env).map { v ->
            val n = v.asDoubleOrNull() ?: throw IllegalArgumentException("cannot negate ${typeName(v)}.")
            toJsonNumber(-n)
        }
        is JqExpr.Binary -> evalBinary(expr, input, env)
        is JqExpr.IfElse -> evalIfElse(expr, input, env)
        is JqExpr.Call -> evalCall(expr.name, expr.args, input, env)
    }

    private fun evalIndex(target: JsonElement, idxEl: JsonElement, optional: Boolean): List<JsonElement> = when {
        target == JsonNull -> listOf(JsonNull)
        target is JsonObject && idxEl is JsonPrimitive && idxEl.isString -> listOf(target[idxEl.content] ?: JsonNull)
        target is JsonArray && idxEl.asIntOrNull() != null -> {
            val raw = idxEl.asIntOrNull()!!
            val resolved = if (raw < 0) target.size + raw else raw
            listOf(target.getOrNull(resolved) ?: JsonNull)
        }
        optional -> emptyList()
        else -> throw IllegalArgumentException("cannot index ${typeName(target)} with ${typeName(idxEl)}.")
    }

    private fun evalSlice(target: JsonElement, start: Int?, end: Int?, optional: Boolean): List<JsonElement> = when (target) {
        is JsonArray -> {
            val len = target.size
            val s = normalizeSliceIdx(start ?: 0, len)
            val e = normalizeSliceIdx(end ?: len, len)
            listOf(JsonArray(if (s >= e) emptyList() else target.subList(s, e)))
        }
        is JsonPrimitive -> if (target.isString) {
            val str = target.content
            val s = normalizeSliceIdx(start ?: 0, str.length)
            val e = normalizeSliceIdx(end ?: str.length, str.length)
            listOf(JsonPrimitive(if (s >= e) "" else str.substring(s, e)))
        } else if (optional) emptyList() else throw IllegalArgumentException("cannot slice ${typeName(target)}.")
        JsonNull -> listOf(JsonNull)
        else -> if (optional) emptyList() else throw IllegalArgumentException("cannot slice ${typeName(target)}.")
    }

    private fun normalizeSliceIdx(raw: Int, len: Int): Int {
        val adj = if (raw < 0) len + raw else raw
        return adj.coerceIn(0, len)
    }

    private fun evalObjectCtor(entries: List<Pair<JqExpr, JqExpr>>, input: JsonElement, env: JqEnv): List<JsonElement> {
        var objects = listOf(LinkedHashMap<String, JsonElement>())
        for ((kExpr, vExpr) in entries) {
            val keys = eval(kExpr, input, env).map {
                (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content
                    ?: throw IllegalArgumentException("object key must be a string.")
            }
            val vals = eval(vExpr, input, env)
            val next = ArrayList<LinkedHashMap<String, JsonElement>>()
            for (obj in objects) {
                for (k in keys) {
                    for (v in vals) {
                        val copy = LinkedHashMap(obj)
                        copy[k] = v
                        next.add(copy)
                    }
                }
            }
            objects = next
        }
        return objects.map { JsonObject(it) }
    }

    private fun evalStrInterp(parts: List<JqStrPart>, input: JsonElement, env: JqEnv): List<JsonElement> {
        var acc = listOf("")
        for (part in parts) {
            when (part) {
                is JqStrPart.Str -> acc = acc.map { it + part.value }
                is JqStrPart.Sub -> {
                    val vals = eval(part.expr, input, env).map {
                        if (it is JsonPrimitive && it.isString) it.content
                        else CoreJson.Default.encodeToString(JsonElement.serializer(), it)
                    }
                    acc = acc.flatMap { prefix -> vals.map { prefix + it } }
                }
            }
        }
        return acc.map { JsonPrimitive(it) }
    }

    private fun evalBinary(expr: JqExpr.Binary, input: JsonElement, env: JqEnv): List<JsonElement> {
        if (expr.op == "//") {
            val leftVals = eval(expr.left, input, env).filter(::isTruthy)
            return if (leftVals.isNotEmpty()) leftVals else eval(expr.right, input, env)
        }
        if (expr.op == "and") {
            return eval(expr.left, input, env).flatMap { lv ->
                if (!isTruthy(lv)) listOf(JsonPrimitive(false))
                else eval(expr.right, input, env).map { rv -> JsonPrimitive(isTruthy(rv)) }
            }
        }
        if (expr.op == "or") {
            return eval(expr.left, input, env).flatMap { lv ->
                if (isTruthy(lv)) listOf(JsonPrimitive(true))
                else eval(expr.right, input, env).map { rv -> JsonPrimitive(isTruthy(rv)) }
            }
        }
        val leftVals = eval(expr.left, input, env)
        val rightVals = eval(expr.right, input, env)
        val out = ArrayList<JsonElement>(leftVals.size * rightVals.size)
        for (l in leftVals) {
            for (r in rightVals) {
                out.add(applyBinaryOp(expr.op, l, r))
            }
        }
        return out
    }

    private fun applyBinaryOp(op: String, l: JsonElement, r: JsonElement): JsonElement = when (op) {
        "==" -> JsonPrimitive(compareJson(l, r) == 0)
        "!=" -> JsonPrimitive(compareJson(l, r) != 0)
        "<" -> JsonPrimitive(compareJson(l, r) < 0)
        "<=" -> JsonPrimitive(compareJson(l, r) <= 0)
        ">" -> JsonPrimitive(compareJson(l, r) > 0)
        ">=" -> JsonPrimitive(compareJson(l, r) >= 0)
        "+" -> addJson(l, r)
        "-" -> {
            if (l is JsonArray && r is JsonArray) {
                JsonArray(l.filter { item -> r.none { compareJson(item, it) == 0 } })
            } else {
                toJsonNumber(requireNum(l) - requireNum(r))
            }
        }
        "*" -> toJsonNumber(requireNum(l) * requireNum(r))
        "/" -> {
            val denom = requireNum(r)
            if (denom == 0.0) throw IllegalArgumentException("division by zero.")
            toJsonNumber(requireNum(l) / denom)
        }
        "%" -> {
            val denom = requireNum(r).toLong()
            if (denom == 0L) throw IllegalArgumentException("modulo by zero.")
            JsonPrimitive(requireNum(l).toLong() % denom)
        }
        else -> throw IllegalArgumentException("unsupported operator `$op`.")
    }

    private fun addJson(l: JsonElement, r: JsonElement): JsonElement = when {
        l == JsonNull -> r
        r == JsonNull -> l
        l is JsonArray && r is JsonArray -> JsonArray(l + r)
        l is JsonObject && r is JsonObject -> JsonObject(LinkedHashMap(l).apply { putAll(r) })
        l is JsonPrimitive && l.isString && r is JsonPrimitive && r.isString -> JsonPrimitive(l.content + r.content)
        l.asDoubleOrNull() != null && r.asDoubleOrNull() != null -> toJsonNumber(l.asDoubleOrNull()!! + r.asDoubleOrNull()!!)
        else -> throw IllegalArgumentException("cannot add ${typeName(l)} and ${typeName(r)}.")
    }

    private fun evalIfElse(expr: JqExpr.IfElse, input: JsonElement, env: JqEnv): List<JsonElement> {
        fun evalBranch(idx: Int): List<JsonElement> {
            if (idx >= expr.branches.size) {
                return expr.elseBranch?.let { eval(it, input, env) } ?: listOf(input)
            }
            val (cond, thenExpr) = expr.branches[idx]
            return eval(cond, input, env).flatMap { cv ->
                if (isTruthy(cv)) eval(thenExpr, input, env) else evalBranch(idx + 1)
            }
        }
        return evalBranch(0)
    }

    private fun evalCall(name: String, args: List<JqExpr>, input: JsonElement, env: JqEnv): List<JsonElement> = when (name) {
        "empty" -> emptyList()
        "not" -> listOf(JsonPrimitive(!isTruthy(input)))
        "type" -> listOf(JsonPrimitive(typeName(input)))
        "values" -> if (input == JsonNull) emptyList() else listOf(input)
        "length" -> listOf(
            when (input) {
                JsonNull -> JsonPrimitive(0)
                is JsonArray -> JsonPrimitive(input.size)
                is JsonObject -> JsonPrimitive(input.size)
                is JsonPrimitive -> if (input.isString) JsonPrimitive(input.content.length)
                else toJsonNumber(kotlin.math.abs(input.asDoubleOrNull() ?: 0.0))
            },
        )
        "keys" -> listOf(
            when (input) {
                is JsonObject -> JsonArray(input.keys.sorted().map { JsonPrimitive(it) })
                is JsonArray -> JsonArray(input.indices.map { JsonPrimitive(it) })
                else -> throw IllegalArgumentException("${typeName(input)} has no keys.")
            },
        )
        "keys_unsorted" -> listOf(
            when (input) {
                is JsonObject -> JsonArray(input.keys.map { JsonPrimitive(it) })
                is JsonArray -> JsonArray(input.indices.map { JsonPrimitive(it) })
                else -> throw IllegalArgumentException("${typeName(input)} has no keys.")
            },
        )
        "tostring" -> listOf(
            if (input is JsonPrimitive && input.isString) input
            else JsonPrimitive(CoreJson.Default.encodeToString(JsonElement.serializer(), input)),
        )
        "tonumber" -> listOf(
            when {
                input.asDoubleOrNull() != null -> input
                input is JsonPrimitive && input.isString -> {
                    val s = input.content.trim()
                    s.toLongOrNull()?.let { JsonPrimitive(it) }
                        ?: s.toDoubleOrNull()?.let { JsonPrimitive(it) }
                        ?: throw IllegalArgumentException("cannot convert \"$s\" to number.")
                }
                else -> throw IllegalArgumentException("cannot convert ${typeName(input)} to number.")
            },
        )
        "ascii_downcase" -> listOf(JsonPrimitive(requireStr(input).lowercase()))
        "ascii_upcase" -> listOf(JsonPrimitive(requireStr(input).uppercase()))
        "select" -> {
            val pred = args.singleOrNull() ?: throw IllegalArgumentException("select/1 requires 1 argument.")
            if (eval(pred, input, env).any(::isTruthy)) listOf(input) else emptyList()
        }
        "map" -> {
            val fn = args.singleOrNull() ?: throw IllegalArgumentException("map/1 requires 1 argument.")
            val items = when (input) {
                is JsonArray -> input.toList()
                is JsonObject -> input.values.toList()
                else -> throw IllegalArgumentException("cannot map over ${typeName(input)}.")
            }
            listOf(JsonArray(items.flatMap { eval(fn, it, env) }))
        }
        "has" -> {
            val keyExpr = args.singleOrNull() ?: throw IllegalArgumentException("has/1 requires 1 argument.")
            eval(keyExpr, input, env).map { k ->
                val result = when {
                    input is JsonObject && k is JsonPrimitive && k.isString -> k.content in input
                    input is JsonArray && k.asIntOrNull() != null -> k.asIntOrNull()!! in input.indices
                    else -> false
                }
                JsonPrimitive(result)
            }
        }
        "contains" -> {
            val arg = args.singleOrNull() ?: throw IllegalArgumentException("contains/1 requires 1 argument.")
            eval(arg, input, env).map { JsonPrimitive(jsonContains(input, it)) }
        }
        "startswith" -> {
            val arg = args.singleOrNull() ?: throw IllegalArgumentException("startswith/1 requires 1 argument.")
            val s = requireStr(input)
            eval(arg, input, env).map { JsonPrimitive(s.startsWith(requireStr(it))) }
        }
        "endswith" -> {
            val arg = args.singleOrNull() ?: throw IllegalArgumentException("endswith/1 requires 1 argument.")
            val s = requireStr(input)
            eval(arg, input, env).map { JsonPrimitive(s.endsWith(requireStr(it))) }
        }
        "ltrimstr" -> {
            val arg = args.singleOrNull() ?: throw IllegalArgumentException("ltrimstr/1 requires 1 argument.")
            val s = requireStr(input)
            eval(arg, input, env).map { JsonPrimitive(s.removePrefix(requireStr(it))) }
        }
        "rtrimstr" -> {
            val arg = args.singleOrNull() ?: throw IllegalArgumentException("rtrimstr/1 requires 1 argument.")
            val s = requireStr(input)
            eval(arg, input, env).map { JsonPrimitive(s.removeSuffix(requireStr(it))) }
        }
        "test" -> {
            if (args.isEmpty() || args.size > 2) throw IllegalArgumentException("test requires 1 or 2 arguments.")
            val s = requireStr(input)
            val pat = requireStr(eval(args[0], input, env).first())
            val flags = if (args.size == 2) requireStr(eval(args[1], input, env).first()) else ""
            val rx = buildJqRegex(pat, flags)
            listOf(JsonPrimitive(rx.containsMatchIn(s)))
        }
        "sub", "gsub" -> {
            if (args.size !in 2..3) throw IllegalArgumentException("$name requires 2 or 3 arguments.")
            val s = requireStr(input)
            val pat = requireStr(eval(args[0], input, env).first())
            val repl = requireStr(eval(args[1], input, env).first())
            val flags = if (args.size == 3) requireStr(eval(args[2], input, env).first()) else ""
            val rx = buildJqRegex(pat, flags)
            val out = if (name == "gsub") rx.replace(s, repl) else rx.replaceFirst(s, repl)
            listOf(JsonPrimitive(out))
        }
        "split" -> {
            val sepExpr = args.singleOrNull() ?: throw IllegalArgumentException("split/1 requires 1 argument.")
            val s = requireStr(input)
            eval(sepExpr, input, env).map { sep ->
                JsonArray(s.split(requireStr(sep)).map { JsonPrimitive(it) })
            }
        }
        "join" -> {
            val sepExpr = args.singleOrNull() ?: throw IllegalArgumentException("join/1 requires 1 argument.")
            val arr = requireArray(input)
            eval(sepExpr, input, env).map { sep ->
                val delim = requireStr(sep)
                val joined = arr.joinToString(delim) { el ->
                    when {
                        el == JsonNull -> ""
                        el is JsonPrimitive && el.isString -> el.content
                        el is JsonPrimitive -> el.content
                        else -> throw IllegalArgumentException("cannot join ${typeName(el)}.")
                    }
                }
                JsonPrimitive(joined)
            }
        }
        "sort" -> listOf(JsonArray(requireArray(input).sortedWith(::compareJson)))
        "sort_by" -> {
            val fn = args.singleOrNull() ?: throw IllegalArgumentException("sort_by/1 requires 1 argument.")
            val arr = requireArray(input)
            listOf(JsonArray(arr.sortedWith { a, b ->
                compareJson(
                    eval(fn, a, env).firstOrNull() ?: JsonNull,
                    eval(fn, b, env).firstOrNull() ?: JsonNull,
                )
            }))
        }
        "reverse" -> listOf(JsonArray(requireArray(input).reversed()))
        "unique" -> {
            val sorted = requireArray(input).sortedWith(::compareJson)
            val out = ArrayList<JsonElement>()
            for (el in sorted) {
                if (out.isEmpty() || compareJson(out.last(), el) != 0) out.add(el)
            }
            listOf(JsonArray(out))
        }
        "unique_by" -> {
            val fn = args.singleOrNull() ?: throw IllegalArgumentException("unique_by/1 requires 1 argument.")
            val keyed = requireArray(input).map { it to (eval(fn, it, env).firstOrNull() ?: JsonNull) }
                .sortedWith { a, b -> compareJson(a.second, b.second) }
            val out = ArrayList<JsonElement>()
            var prevKey: JsonElement? = null
            for ((el, key) in keyed) {
                if (prevKey == null || compareJson(prevKey, key) != 0) {
                    out.add(el)
                    prevKey = key
                }
            }
            listOf(JsonArray(out))
        }
        "group_by" -> {
            val fn = args.singleOrNull() ?: throw IllegalArgumentException("group_by/1 requires 1 argument.")
            val keyed = requireArray(input).map { it to (eval(fn, it, env).firstOrNull() ?: JsonNull) }
                .sortedWith { a, b -> compareJson(a.second, b.second) }
            val groups = ArrayList<MutableList<JsonElement>>()
            var prevKey: JsonElement? = null
            for ((el, key) in keyed) {
                if (prevKey == null || compareJson(prevKey, key) != 0) {
                    groups.add(mutableListOf(el))
                    prevKey = key
                } else {
                    groups.last().add(el)
                }
            }
            listOf(JsonArray(groups.map { JsonArray(it) }))
        }
        "first" -> if (args.isEmpty()) {
            listOf(requireArray(input).firstOrNull() ?: JsonNull)
        } else {
            eval(args[0], input, env).take(1)
        }
        "last" -> if (args.isEmpty()) {
            listOf(requireArray(input).lastOrNull() ?: JsonNull)
        } else {
            eval(args[0], input, env).takeLast(1)
        }
        "min" -> listOf(requireArray(input).minWithOrNull(::compareJson) ?: JsonNull)
        "max" -> listOf(requireArray(input).maxWithOrNull(::compareJson) ?: JsonNull)
        "min_by" -> {
            val fn = args.singleOrNull() ?: throw IllegalArgumentException("min_by/1 requires 1 argument.")
            listOf(requireArray(input).minWithOrNull { a, b ->
                compareJson(eval(fn, a, env).firstOrNull() ?: JsonNull, eval(fn, b, env).firstOrNull() ?: JsonNull)
            } ?: JsonNull)
        }
        "max_by" -> {
            val fn = args.singleOrNull() ?: throw IllegalArgumentException("max_by/1 requires 1 argument.")
            listOf(requireArray(input).maxWithOrNull { a, b ->
                compareJson(eval(fn, a, env).firstOrNull() ?: JsonNull, eval(fn, b, env).firstOrNull() ?: JsonNull)
            } ?: JsonNull)
        }
        "add" -> {
            val arr = requireArray(input)
            if (arr.isEmpty()) listOf(JsonNull)
            else listOf(arr.reduce(::addJson))
        }
        "flatten" -> {
            val depth = if (args.isEmpty()) Int.MAX_VALUE else eval(args[0], input, env).first().asIntOrNull()
                ?: throw IllegalArgumentException("flatten depth must be an integer.")
            listOf(JsonArray(flattenArray(requireArray(input), depth)))
        }
        "to_entries" -> {
            val entries = when (input) {
                is JsonObject -> input.entries.map { (k, v) -> JsonObject(mapOf("key" to JsonPrimitive(k), "value" to v)) }
                is JsonArray -> input.mapIndexed { i, v -> JsonObject(mapOf("key" to JsonPrimitive(i), "value" to v)) }
                else -> throw IllegalArgumentException("cannot run to_entries on ${typeName(input)}.")
            }
            listOf(JsonArray(entries))
        }
        "from_entries" -> {
            val arr = requireArray(input)
            val map = LinkedHashMap<String, JsonElement>()
            for (item in arr) {
                val obj = item as? JsonObject ?: throw IllegalArgumentException("from_entries expects objects.")
                val k = (obj["key"] ?: obj["Key"] ?: obj["name"] ?: obj["Name"])?.let {
                    (it as? JsonPrimitive)?.contentOrNull
                } ?: throw IllegalArgumentException("from_entries entry missing key.")
                val v = obj["value"] ?: obj["Value"] ?: JsonNull
                map[k] = v
            }
            listOf(JsonObject(map))
        }
        "with_entries" -> {
            val fn = args.singleOrNull() ?: throw IllegalArgumentException("with_entries/1 requires 1 argument.")
            val asEntries = evalCall("to_entries", emptyList(), input, env).first()
            val mapped = evalCall("map", listOf(fn), asEntries, env).first()
            evalCall("from_entries", emptyList(), mapped, env)
        }
        "limit" -> {
            if (args.size != 2) throw IllegalArgumentException("limit/2 requires 2 arguments.")
            val n = eval(args[0], input, env).first().asIntOrNull()?.coerceAtLeast(0)
                ?: throw IllegalArgumentException("limit count must be an integer.")
            eval(args[1], input, env).take(n)
        }
        "any" -> {
            val arr = requireArray(input)
            val res = if (args.isEmpty()) arr.any(::isTruthy) else arr.any { eval(args[0], it, env).any(::isTruthy) }
            listOf(JsonPrimitive(res))
        }
        "all" -> {
            val arr = requireArray(input)
            val res = if (args.isEmpty()) arr.all(::isTruthy) else arr.all { eval(args[0], it, env).any(::isTruthy) }
            listOf(JsonPrimitive(res))
        }
        else -> throw IllegalArgumentException("unsupported jq function `$name`.")
    }

    private fun flattenArray(arr: JsonArray, depth: Int): List<JsonElement> {
        if (depth <= 0) return arr.toList()
        val out = ArrayList<JsonElement>()
        for (el in arr) {
            if (el is JsonArray) out.addAll(flattenArray(el, depth - 1)) else out.add(el)
        }
        return out
    }

    private fun buildJqRegex(pat: String, flags: String): Regex {
        val opts = HashSet<RegexOption>()
        if ('i' in flags) opts.add(RegexOption.IGNORE_CASE)
        if ('m' in flags) opts.add(RegexOption.MULTILINE)
        if ('s' in flags) opts.add(RegexOption.DOT_MATCHES_ALL)
        return try {
            Regex(pat, opts)
        } catch (e: Exception) {
            throw IllegalArgumentException("invalid regex `$pat`: ${e.message}")
        }
    }

    private fun jsonContains(a: JsonElement, b: JsonElement): Boolean = when {
        a is JsonPrimitive && a.isString && b is JsonPrimitive && b.isString -> a.content.contains(b.content)
        a is JsonArray && b is JsonArray -> b.all { bi -> a.any { ai -> jsonContains(ai, bi) } }
        a is JsonObject && b is JsonObject -> b.entries.all { (k, v) -> a[k]?.let { jsonContains(it, v) } == true }
        else -> compareJson(a, b) == 0
    }

    private fun isTruthy(el: JsonElement): Boolean = when (el) {
        JsonNull -> false
        is JsonPrimitive -> el.booleanOrNull != false
        else -> true
    }

    private fun typeName(el: JsonElement): String = when (el) {
        JsonNull -> "null"
        is JsonArray -> "array"
        is JsonObject -> "object"
        is JsonPrimitive -> when {
            el.isString -> "string"
            el.booleanOrNull != null -> "boolean"
            else -> "number"
        }
    }

    private fun typeOrder(el: JsonElement): Int = when (el) {
        JsonNull -> 0
        is JsonPrimitive -> when {
            el.booleanOrNull == false -> 1
            el.booleanOrNull == true -> 2
            !el.isString -> 3
            else -> 4
        }
        is JsonArray -> 5
        is JsonObject -> 6
    }

    private fun compareJson(a: JsonElement, b: JsonElement): Int {
        val oa = typeOrder(a)
        val ob = typeOrder(b)
        if (oa != ob) return oa.compareTo(ob)
        return when {
            a is JsonPrimitive && b is JsonPrimitive -> when {
                a.isString -> a.content.compareTo(b.content)
                a.asDoubleOrNull() != null && b.asDoubleOrNull() != null -> a.asDoubleOrNull()!!.compareTo(b.asDoubleOrNull()!!)
                else -> 0
            }
            a is JsonArray && b is JsonArray -> {
                val n = minOf(a.size, b.size)
                for (i in 0 until n) {
                    val c = compareJson(a[i], b[i])
                    if (c != 0) return c
                }
                a.size.compareTo(b.size)
            }
            a is JsonObject && b is JsonObject -> {
                val ka = a.keys.sorted()
                val kb = b.keys.sorted()
                val n = minOf(ka.size, kb.size)
                for (i in 0 until n) {
                    val c = ka[i].compareTo(kb[i])
                    if (c != 0) return c
                }
                if (ka.size != kb.size) return ka.size.compareTo(kb.size)
                for (k in ka) {
                    val c = compareJson(a[k]!!, b[k]!!)
                    if (c != 0) return c
                }
                0
            }
            else -> 0
        }
    }

    private fun JsonElement.asDoubleOrNull(): Double? =
        (this as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull

    private fun JsonElement.asIntOrNull(): Int? =
        (this as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull?.toInt()

    private fun requireNum(el: JsonElement): Double =
        el.asDoubleOrNull() ?: throw IllegalArgumentException("expected number, got ${typeName(el)}.")

    private fun requireStr(el: JsonElement): String =
        (el as? JsonPrimitive)?.takeIf { it.isString }?.content
            ?: throw IllegalArgumentException("expected string, got ${typeName(el)}.")

    private fun requireArray(el: JsonElement): JsonArray =
        el as? JsonArray ?: throw IllegalArgumentException("expected array, got ${typeName(el)}.")

    private fun toJsonNumber(v: Double): JsonPrimitive =
        if (v.isFinite() && floor(v) == v && v >= Long.MIN_VALUE.toDouble() && v <= Long.MAX_VALUE.toDouble()) {
            JsonPrimitive(v.toLong())
        } else {
            JsonPrimitive(v)
        }
}
