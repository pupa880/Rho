package app.rho.shell.commands

import app.rho.shell.core.CommandCategory
import app.rho.shell.core.CommandResult
import app.rho.shell.core.CommandSpec
import app.rho.shell.core.UnsupportedFeatureException
import app.rho.shell.core.commandSpec
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import java.net.URLEncoder
import java.util.Base64
import kotlin.math.abs
import kotlin.math.floor

/**
 * Shared pure-Kotlin `jq` engine reused by both `jq` and `yq`.
 */
internal object JqEngine {
    val compactJson = Json { ignoreUnknownKeys = true; isLenient = true; encodeDefaults = true }
    val prettyJson = Json { ignoreUnknownKeys = true; isLenient = true; prettyPrint = true; prettyPrintIndent = "  " }

    fun eval(
        filter: String,
        input: JsonElement,
        vars: Map<String, JsonElement> = emptyMap(),
    ): List<JsonElement> {
        val expr = JqParser(filter).parse()
        return evalExpr(expr, input, vars)
    }

    fun format(
        element: JsonElement,
        raw: Boolean = false,
        sortKeys: Boolean = false,
        compact: Boolean = false,
    ): String {
        if (raw && element is JsonPrimitive && element.isString) return element.content
        val normalized = if (sortKeys) sortKeysRecursive(element) else element
        val codec = if (compact) compactJson else prettyJson
        return codec.encodeToString(JsonElement.serializer(), normalized)
    }

    fun parseJsonStream(input: String): List<JsonElement> {
        val trimmed = input.trim()
        if (trimmed.isEmpty()) return emptyList()
        runCatching { compactJson.parseToJsonElement(trimmed) }.getOrNull()?.let { return listOf(it) }
        val out = ArrayList<JsonElement>()
        for (line in trimmed.lineSequence()) {
            val t = line.trim()
            if (t.isEmpty()) continue
            val el = runCatching { compactJson.parseToJsonElement(t) }.getOrNull()
                ?: throw IllegalArgumentException("parse error: invalid JSON input")
            out.add(el)
        }
        return out
    }

    private fun sortKeysRecursive(el: JsonElement): JsonElement = when (el) {
        is JsonObject -> JsonObject(el.entries.sortedBy { it.key }.associate { it.key to sortKeysRecursive(it.value) })
        is JsonArray -> JsonArray(el.map(::sortKeysRecursive))
        else -> el
    }

    private fun evalExpr(expr: JqExpr, input: JsonElement, vars: Map<String, JsonElement>): List<JsonElement> = when (expr) {
        JqExpr.Identity -> listOf(input)
        is JqExpr.Lit -> listOf(expr.value)
        is JqExpr.Var -> listOf(vars[expr.name] ?: throw IllegalArgumentException("undefined variable \$${expr.name}"))
        is JqExpr.Pipe -> evalExpr(expr.left, input, vars).flatMap { evalExpr(expr.right, it, vars) }
        is JqExpr.Comma -> evalExpr(expr.left, input, vars) + evalExpr(expr.right, input, vars)
        is JqExpr.TryOpt -> runCatching { evalExpr(expr.inner, input, vars) }.getOrDefault(emptyList())
        is JqExpr.Field -> evalExpr(expr.target, input, vars).flatMap { target ->
            when (target) {
                is JsonObject -> listOf(target[expr.key] ?: JsonNull)
                JsonNull -> listOf(JsonNull)
                else -> if (expr.optional) emptyList() else throw IllegalArgumentException("cannot index ${typeName(target)} with '${expr.key}'")
            }
        }
        is JqExpr.Iterate -> evalExpr(expr.target, input, vars).flatMap { target ->
            when (target) {
                is JsonArray -> target.toList()
                is JsonObject -> target.values.toList()
                else -> if (expr.optional) emptyList() else throw IllegalArgumentException("cannot iterate over ${typeName(target)}")
            }
        }
        is JqExpr.Index -> evalExpr(expr.target, input, vars).flatMap { target ->
            evalExpr(expr.indexExpr, input, vars).flatMap { idxEl -> evalIndex(target, idxEl, expr.optional) }
        }
        is JqExpr.Slice -> evalExpr(expr.target, input, vars).flatMap { target ->
            val s = expr.startExpr?.let { evalExpr(it, input, vars).firstOrNull()?.asIntOrNull() }
            val e = expr.endExpr?.let { evalExpr(it, input, vars).firstOrNull()?.asIntOrNull() }
            evalSlice(target, s, e, expr.optional)
        }
        is JqExpr.ArrayCtor -> listOf(JsonArray(expr.inner?.let { evalExpr(it, input, vars) } ?: emptyList()))
        is JqExpr.ObjectCtor -> evalObjectCtor(expr.entries, input, vars)
        is JqExpr.StrInterp -> evalStrInterp(expr.parts, input, vars)
        is JqExpr.Unary -> evalExpr(expr.operand, input, vars).map { v ->
            toJsonNumber(-(v.asDoubleOrNull() ?: throw IllegalArgumentException("cannot negate ${typeName(v)}")))
        }
        is JqExpr.Binary -> evalBinary(expr, input, vars)
        is JqExpr.IfElse -> evalIfElse(expr, input, vars)
        is JqExpr.Call -> evalCall(expr.name, expr.args, input, vars)
        is JqExpr.Format -> listOf(evalFormat(expr.name, input))
        is JqExpr.Assign -> listOf(evalAssign(expr, input, vars))
    }

    private fun evalFormat(name: String, input: JsonElement): JsonElement = when (name) {
        "uri" -> JsonPrimitive(URLEncoder.encode(asRawString(input), "UTF-8").replace("+", "%20"))
        "base64" -> JsonPrimitive(Base64.getEncoder().encodeToString(asRawString(input).toByteArray(Charsets.UTF_8)))
        "base64d" -> JsonPrimitive(String(Base64.getDecoder().decode(asRawString(input).filterNot { it.isWhitespace() }), Charsets.UTF_8))
        "json" -> JsonPrimitive(compactJson.encodeToString(JsonElement.serializer(), input))
        "text" -> JsonPrimitive(asRawString(input))
        "csv" -> JsonPrimitive(reqArr(input).joinToString(",") { formatCsvCell(it) })
        "tsv" -> JsonPrimitive(reqArr(input).joinToString("\t") { el ->
            asRawString(el).replace("\\", "\\\\").replace("\t", "\\t").replace("\n", "\\n").replace("\r", "\\r")
        })
        else -> throw UnsupportedFeatureException("formatter '@$name' is not supported")
    }

    private fun asRawString(el: JsonElement): String = when {
        el == JsonNull -> "null"
        el is JsonPrimitive && el.isString -> el.content
        el is JsonPrimitive -> el.content
        else -> compactJson.encodeToString(JsonElement.serializer(), el)
    }

    private fun formatCsvCell(el: JsonElement): String {
        if (el == JsonNull) return ""
        if (el is JsonPrimitive && !el.isString) return el.content
        val s = asRawString(el)
        return "\"${s.replace("\"", "\"\"")}\""
    }

    private sealed interface PathStep {
        data class Key(val name: String) : PathStep
        data class Index(val idx: Int) : PathStep
    }

    private fun extractStaticPath(expr: JqExpr, input: JsonElement, vars: Map<String, JsonElement>): List<PathStep> = when (expr) {
        JqExpr.Identity -> emptyList()
        is JqExpr.Field -> extractStaticPath(expr.target, input, vars) + PathStep.Key(expr.key)
        is JqExpr.Index -> {
            val idxEl = evalExpr(expr.indexExpr, input, vars).firstOrNull()
                ?: throw IllegalArgumentException("empty index expression")
            val step = when {
                idxEl is JsonPrimitive && idxEl.isString -> PathStep.Key(idxEl.content)
                idxEl.asIntOrNull() != null -> PathStep.Index(idxEl.asIntOrNull()!!)
                else -> throw IllegalArgumentException("unsupported path index ${typeName(idxEl)}")
            }
            extractStaticPath(expr.target, input, vars) + step
        }
        else -> throw UnsupportedFeatureException("update/del only supports static field/index paths")
    }

    private fun evalAssign(expr: JqExpr.Assign, input: JsonElement, vars: Map<String, JsonElement>): JsonElement {
        val steps = extractStaticPath(expr.path, input, vars)
        return updateAtPath(input, steps, 0) { current ->
            val targetInput = if (expr.op == "|=") current else input
            evalExpr(expr.value, targetInput, vars).firstOrNull() ?: JsonNull
        }
    }

    private fun updateAtPath(node: JsonElement, steps: List<PathStep>, i: Int, updater: (JsonElement) -> JsonElement): JsonElement {
        if (i >= steps.size) return updater(node)
        val step = steps[i]
        return when (step) {
            is PathStep.Key -> {
                val base = if (node is JsonObject) LinkedHashMap(node) else if (node == JsonNull) LinkedHashMap() else {
                    throw IllegalArgumentException("cannot update field '${step.name}' on ${typeName(node)}")
                }
                val child = base[step.name] ?: JsonNull
                base[step.name] = updateAtPath(child, steps, i + 1, updater)
                JsonObject(base)
            }
            is PathStep.Index -> {
                val arr = node as? JsonArray ?: throw IllegalArgumentException("cannot update index on ${typeName(node)}")
                val idx = if (step.idx < 0) arr.size + step.idx else step.idx
                if (idx !in arr.indices) throw IllegalArgumentException("index ${step.idx} out of bounds")
                val copy = arr.toMutableList()
                copy[idx] = updateAtPath(copy[idx], steps, i + 1, updater)
                JsonArray(copy)
            }
        }
    }

    private fun deleteAtPath(node: JsonElement, steps: List<PathStep>, i: Int): JsonElement {
        if (steps.isEmpty()) return JsonNull
        val step = steps[i]
        val isLast = i == steps.lastIndex
        return when (step) {
            is PathStep.Key -> {
                if (node !is JsonObject) return node
                val copy = LinkedHashMap(node)
                if (isLast) copy.remove(step.name)
                else copy[step.name]?.let { copy[step.name] = deleteAtPath(it, steps, i + 1) }
                JsonObject(copy)
            }
            is PathStep.Index -> {
                if (node !is JsonArray) return node
                val idx = if (step.idx < 0) node.size + step.idx else step.idx
                if (idx !in node.indices) return node
                val copy = node.toMutableList()
                if (isLast) copy.removeAt(idx)
                else copy[idx] = deleteAtPath(copy[idx], steps, i + 1)
                JsonArray(copy)
            }
        }
    }

    private fun evalIndex(target: JsonElement, idx: JsonElement, optional: Boolean): List<JsonElement> = when {
        target == JsonNull -> listOf(JsonNull)
        target is JsonObject && idx is JsonPrimitive && idx.isString -> listOf(target[idx.content] ?: JsonNull)
        target is JsonArray && idx.asIntOrNull() != null -> {
            val raw = idx.asIntOrNull()!!
            val resolved = if (raw < 0) target.size + raw else raw
            listOf(target.getOrNull(resolved) ?: JsonNull)
        }
        optional -> emptyList()
        else -> throw IllegalArgumentException("cannot index ${typeName(target)} with ${typeName(idx)}")
    }

    private fun evalSlice(target: JsonElement, start: Int?, end: Int?, optional: Boolean): List<JsonElement> = when (target) {
        is JsonArray -> {
            val s = normIdx(start ?: 0, target.size); val e = normIdx(end ?: target.size, target.size)
            listOf(JsonArray(if (s >= e) emptyList() else target.subList(s, e)))
        }
        is JsonPrimitive -> if (target.isString) {
            val str = target.content
            val s = normIdx(start ?: 0, str.length); val e = normIdx(end ?: str.length, str.length)
            listOf(JsonPrimitive(if (s >= e) "" else str.substring(s, e)))
        } else if (optional) emptyList() else throw IllegalArgumentException("cannot slice ${typeName(target)}")
        JsonNull -> listOf(JsonNull)
        else -> if (optional) emptyList() else throw IllegalArgumentException("cannot slice ${typeName(target)}")
    }

    private fun normIdx(raw: Int, len: Int): Int = (if (raw < 0) len + raw else raw).coerceIn(0, len)

    private fun evalObjectCtor(entries: List<Pair<JqExpr, JqExpr>>, input: JsonElement, vars: Map<String, JsonElement>): List<JsonElement> {
        var objects = listOf(LinkedHashMap<String, JsonElement>())
        for ((kExpr, vExpr) in entries) {
            val keys = evalExpr(kExpr, input, vars).map {
                (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content
                    ?: throw IllegalArgumentException("object key must be a string")
            }
            val vals = evalExpr(vExpr, input, vars)
            val next = ArrayList<LinkedHashMap<String, JsonElement>>()
            for (obj in objects) for (k in keys) for (v in vals) {
                next.add(LinkedHashMap(obj).apply { put(k, v) })
            }
            objects = next
        }
        return objects.map { JsonObject(it) }
    }

    private fun evalStrInterp(parts: List<JqStrPart>, input: JsonElement, vars: Map<String, JsonElement>): List<JsonElement> {
        var acc = listOf("")
        for (part in parts) {
            when (part) {
                is JqStrPart.Str -> acc = acc.map { it + part.value }
                is JqStrPart.Sub -> {
                    val vals = evalExpr(part.expr, input, vars).map {
                        if (it is JsonPrimitive && it.isString) it.content
                        else compactJson.encodeToString(JsonElement.serializer(), it)
                    }
                    acc = acc.flatMap { pre -> vals.map { pre + it } }
                }
            }
        }
        return acc.map { JsonPrimitive(it) }
    }

    private fun evalBinary(expr: JqExpr.Binary, input: JsonElement, vars: Map<String, JsonElement>): List<JsonElement> {
        if (expr.op == "//") {
            val left = evalExpr(expr.left, input, vars).filter(::isTruthy)
            return if (left.isNotEmpty()) left else evalExpr(expr.right, input, vars)
        }
        if (expr.op == "and") return evalExpr(expr.left, input, vars).flatMap { l ->
            if (!isTruthy(l)) listOf(JsonPrimitive(false)) else evalExpr(expr.right, input, vars).map { r -> JsonPrimitive(isTruthy(r)) }
        }
        if (expr.op == "or") return evalExpr(expr.left, input, vars).flatMap { l ->
            if (isTruthy(l)) listOf(JsonPrimitive(true)) else evalExpr(expr.right, input, vars).map { r -> JsonPrimitive(isTruthy(r)) }
        }
        val lv = evalExpr(expr.left, input, vars)
        val rv = evalExpr(expr.right, input, vars)
        return buildList { for (l in lv) for (r in rv) add(applyOp(expr.op, l, r)) }
    }

    private fun applyOp(op: String, l: JsonElement, r: JsonElement): JsonElement = when (op) {
        "==" -> JsonPrimitive(compareJson(l, r) == 0)
        "!=" -> JsonPrimitive(compareJson(l, r) != 0)
        "<" -> JsonPrimitive(compareJson(l, r) < 0)
        "<=" -> JsonPrimitive(compareJson(l, r) <= 0)
        ">" -> JsonPrimitive(compareJson(l, r) > 0)
        ">=" -> JsonPrimitive(compareJson(l, r) >= 0)
        "+" -> addJson(l, r)
        "-" -> if (l is JsonArray && r is JsonArray) JsonArray(l.filter { item -> r.none { compareJson(item, it) == 0 } }) else toJsonNumber(reqNum(l) - reqNum(r))
        "*" -> toJsonNumber(reqNum(l) * reqNum(r))
        "/" -> { val d = reqNum(r); if (d == 0.0) throw IllegalArgumentException("division by zero"); toJsonNumber(reqNum(l) / d) }
        "%" -> { val d = reqNum(r).toLong(); if (d == 0L) throw IllegalArgumentException("modulo by zero"); JsonPrimitive(reqNum(l).toLong() % d) }
        else -> throw IllegalArgumentException("unsupported operator '$op'")
    }

    private fun addJson(l: JsonElement, r: JsonElement): JsonElement = when {
        l == JsonNull -> r
        r == JsonNull -> l
        l is JsonArray && r is JsonArray -> JsonArray(l + r)
        l is JsonObject && r is JsonObject -> JsonObject(LinkedHashMap(l).apply { putAll(r) })
        l is JsonPrimitive && l.isString && r is JsonPrimitive && r.isString -> JsonPrimitive(l.content + r.content)
        l.asDoubleOrNull() != null && r.asDoubleOrNull() != null -> toJsonNumber(l.asDoubleOrNull()!! + r.asDoubleOrNull()!!)
        else -> throw IllegalArgumentException("cannot add ${typeName(l)} and ${typeName(r)}")
    }

    private fun evalIfElse(expr: JqExpr.IfElse, input: JsonElement, vars: Map<String, JsonElement>): List<JsonElement> {
        fun branch(idx: Int): List<JsonElement> {
            if (idx >= expr.branches.size) return expr.elseBranch?.let { evalExpr(it, input, vars) } ?: listOf(input)
            val (cond, thenE) = expr.branches[idx]
            return evalExpr(cond, input, vars).flatMap { cv -> if (isTruthy(cv)) evalExpr(thenE, input, vars) else branch(idx + 1) }
        }
        return branch(0)
    }

    private fun evalCall(name: String, args: List<JqExpr>, input: JsonElement, vars: Map<String, JsonElement>): List<JsonElement> = when (name) {
        "empty" -> emptyList()
        "not" -> listOf(JsonPrimitive(!isTruthy(input)))
        "type" -> listOf(JsonPrimitive(typeName(input)))
        "values" -> if (input == JsonNull) emptyList() else listOf(input)
        "length" -> listOf(when (input) {
            JsonNull -> JsonPrimitive(0)
            is JsonArray -> JsonPrimitive(input.size)
            is JsonObject -> JsonPrimitive(input.size)
            is JsonPrimitive -> if (input.isString) JsonPrimitive(input.content.length) else toJsonNumber(abs(input.asDoubleOrNull() ?: 0.0))
        })
        "keys" -> listOf(when (input) {
            is JsonObject -> JsonArray(input.keys.sorted().map(::JsonPrimitive))
            is JsonArray -> JsonArray(input.indices.map(::JsonPrimitive))
            else -> throw IllegalArgumentException("${typeName(input)} has no keys")
        })
        "keys_unsorted" -> listOf(when (input) {
            is JsonObject -> JsonArray(input.keys.map(::JsonPrimitive))
            is JsonArray -> JsonArray(input.indices.map(::JsonPrimitive))
            else -> throw IllegalArgumentException("${typeName(input)} has no keys")
        })
        "tostring" -> listOf(if (input is JsonPrimitive && input.isString) input else JsonPrimitive(compactJson.encodeToString(JsonElement.serializer(), input)))
        "tonumber" -> listOf(when {
            input.asDoubleOrNull() != null -> input
            input is JsonPrimitive && input.isString -> {
                val s = input.content.trim()
                s.toLongOrNull()?.let(::JsonPrimitive) ?: s.toDoubleOrNull()?.let(::JsonPrimitive)
                    ?: throw IllegalArgumentException("cannot convert '$s' to number")
            }
            else -> throw IllegalArgumentException("cannot convert ${typeName(input)} to number")
        })
        "ascii_downcase" -> listOf(JsonPrimitive(reqStr(input).lowercase()))
        "ascii_upcase" -> listOf(JsonPrimitive(reqStr(input).uppercase()))
        "select" -> {
            val pred = args.singleOrNull() ?: throw IllegalArgumentException("select/1 requires 1 argument")
            if (evalExpr(pred, input, vars).any(::isTruthy)) listOf(input) else emptyList()
        }
        "map" -> {
            val fn = args.singleOrNull() ?: throw IllegalArgumentException("map/1 requires 1 argument")
            val items = when (input) {
                is JsonArray -> input.toList()
                is JsonObject -> input.values.toList()
                else -> throw IllegalArgumentException("cannot map over ${typeName(input)}")
            }
            listOf(JsonArray(items.flatMap { evalExpr(fn, it, vars) }))
        }
        "has" -> {
            val keyExpr = args.singleOrNull() ?: throw IllegalArgumentException("has/1 requires 1 argument")
            evalExpr(keyExpr, input, vars).map { k ->
                JsonPrimitive(when {
                    input is JsonObject && k is JsonPrimitive && k.isString -> k.content in input
                    input is JsonArray && k.asIntOrNull() != null -> k.asIntOrNull()!! in input.indices
                    else -> false
                })
            }
        }
        "contains" -> {
            val a = args.singleOrNull() ?: throw IllegalArgumentException("contains/1 requires 1 argument")
            evalExpr(a, input, vars).map { JsonPrimitive(jsonContains(input, it)) }
        }
        "startswith" -> evalExpr(args.single(), input, vars).map { JsonPrimitive(reqStr(input).startsWith(reqStr(it))) }
        "endswith" -> evalExpr(args.single(), input, vars).map { JsonPrimitive(reqStr(input).endsWith(reqStr(it))) }
        "ltrimstr" -> evalExpr(args.single(), input, vars).map { JsonPrimitive(reqStr(input).removePrefix(reqStr(it))) }
        "rtrimstr" -> evalExpr(args.single(), input, vars).map { JsonPrimitive(reqStr(input).removeSuffix(reqStr(it))) }
        "test" -> {
            val pat = reqStr(evalExpr(args[0], input, vars).first())
            val flags = if (args.size >= 2) reqStr(evalExpr(args[1], input, vars).first()) else ""
            listOf(JsonPrimitive(buildRegex(pat, flags).containsMatchIn(reqStr(input))))
        }
        "sub", "gsub" -> {
            val pat = reqStr(evalExpr(args[0], input, vars).first())
            val repl = reqStr(evalExpr(args[1], input, vars).first())
            val flags = if (args.size >= 3) reqStr(evalExpr(args[2], input, vars).first()) else ""
            val rx = buildRegex(pat, flags)
            listOf(JsonPrimitive(if (name == "gsub") rx.replace(reqStr(input), repl) else rx.replaceFirst(reqStr(input), repl)))
        }
        "split" -> evalExpr(args.single(), input, vars).map { JsonArray(reqStr(input).split(reqStr(it)).map(::JsonPrimitive)) }
        "join" -> evalExpr(args.single(), input, vars).map { sep ->
            JsonPrimitive(reqArr(input).joinToString(reqStr(sep)) { el ->
                when { el == JsonNull -> ""; el is JsonPrimitive -> el.content; else -> throw IllegalArgumentException("cannot join ${typeName(el)}") }
            })
        }
        "sort" -> listOf(JsonArray(reqArr(input).sortedWith(::compareJson)))
        "sort_by" -> {
            val fn = args.single()
            listOf(JsonArray(reqArr(input).sortedWith { a, b -> compareJson(evalExpr(fn, a, vars).firstOrNull() ?: JsonNull, evalExpr(fn, b, vars).firstOrNull() ?: JsonNull) }))
        }
        "reverse" -> listOf(JsonArray(reqArr(input).reversed()))
        "unique" -> {
            val out = ArrayList<JsonElement>()
            for (el in reqArr(input).sortedWith(::compareJson)) if (out.isEmpty() || compareJson(out.last(), el) != 0) out.add(el)
            listOf(JsonArray(out))
        }
        "unique_by" -> {
            val fn = args.single()
            val keyed = reqArr(input).map { it to (evalExpr(fn, it, vars).firstOrNull() ?: JsonNull) }.sortedWith { a, b -> compareJson(a.second, b.second) }
            val out = ArrayList<JsonElement>(); var prev: JsonElement? = null
            for ((el, k) in keyed) if (prev == null || compareJson(prev, k) != 0) { out.add(el); prev = k }
            listOf(JsonArray(out))
        }
        "group_by" -> {
            val fn = args.single()
            val keyed = reqArr(input).map { it to (evalExpr(fn, it, vars).firstOrNull() ?: JsonNull) }.sortedWith { a, b -> compareJson(a.second, b.second) }
            val groups = ArrayList<MutableList<JsonElement>>(); var prev: JsonElement? = null
            for ((el, k) in keyed) {
                if (prev == null || compareJson(prev, k) != 0) { groups.add(mutableListOf(el)); prev = k } else groups.last().add(el)
            }
            listOf(JsonArray(groups.map(::JsonArray)))
        }
        "first" -> if (args.isEmpty()) listOf(reqArr(input).firstOrNull() ?: JsonNull) else evalExpr(args[0], input, vars).take(1)
        "last" -> if (args.isEmpty()) listOf(reqArr(input).lastOrNull() ?: JsonNull) else evalExpr(args[0], input, vars).takeLast(1)
        "min" -> listOf(reqArr(input).minWithOrNull(::compareJson) ?: JsonNull)
        "max" -> listOf(reqArr(input).maxWithOrNull(::compareJson) ?: JsonNull)
        "min_by" -> { val fn = args.single(); listOf(reqArr(input).minWithOrNull { a, b -> compareJson(evalExpr(fn, a, vars).firstOrNull() ?: JsonNull, evalExpr(fn, b, vars).firstOrNull() ?: JsonNull) } ?: JsonNull) }
        "max_by" -> { val fn = args.single(); listOf(reqArr(input).maxWithOrNull { a, b -> compareJson(evalExpr(fn, a, vars).firstOrNull() ?: JsonNull, evalExpr(fn, b, vars).firstOrNull() ?: JsonNull) } ?: JsonNull) }
        "add" -> listOf(reqArr(input).let { if (it.isEmpty()) JsonNull else it.reduce(::addJson) })
        "flatten" -> {
            val depth = if (args.isEmpty()) Int.MAX_VALUE else evalExpr(args[0], input, vars).first().asIntOrNull() ?: Int.MAX_VALUE
            listOf(JsonArray(flatten(reqArr(input), depth)))
        }
        "to_entries" -> listOf(JsonArray(when (input) {
            is JsonObject -> input.entries.map { (k, v) -> JsonObject(mapOf("key" to JsonPrimitive(k), "value" to v)) }
            is JsonArray -> input.mapIndexed { i, v -> JsonObject(mapOf("key" to JsonPrimitive(i), "value" to v)) }
            else -> throw IllegalArgumentException("cannot run to_entries on ${typeName(input)}")
        }))
        "from_entries" -> {
            val map = LinkedHashMap<String, JsonElement>()
            for (item in reqArr(input)) {
                val obj = item as? JsonObject ?: throw IllegalArgumentException("from_entries expects objects")
                val k = (obj["key"] ?: obj["Key"] ?: obj["name"] ?: obj["Name"])?.let { (it as? JsonPrimitive)?.contentOrNull }
                    ?: throw IllegalArgumentException("from_entries entry missing key")
                map[k] = obj["value"] ?: obj["Value"] ?: JsonNull
            }
            listOf(JsonObject(map))
        }
        "with_entries" -> {
            val fn = args.single()
            val asEntries = evalCall("to_entries", emptyList(), input, vars).first()
            val mapped = evalCall("map", listOf(fn), asEntries, vars).first()
            evalCall("from_entries", emptyList(), mapped, vars)
        }
        "limit" -> {
            val n = evalExpr(args[0], input, vars).first().asIntOrNull()?.coerceAtLeast(0) ?: 0
            evalExpr(args[1], input, vars).take(n)
        }
        "any" -> listOf(JsonPrimitive(if (args.isEmpty()) reqArr(input).any(::isTruthy) else reqArr(input).any { evalExpr(args[0], it, vars).any(::isTruthy) }))
        "all" -> listOf(JsonPrimitive(if (args.isEmpty()) reqArr(input).all(::isTruthy) else reqArr(input).all { evalExpr(args[0], it, vars).any(::isTruthy) }))
        "del" -> {
            val targetExpr = args.singleOrNull() ?: throw IllegalArgumentException("del/1 requires 1 argument")
            val steps = extractStaticPath(targetExpr, input, vars)
            listOf(deleteAtPath(input, steps, 0))
        }
        else -> throw UnsupportedFeatureException("jq function '$name' is not supported")
    }

    private fun flatten(arr: JsonArray, depth: Int): List<JsonElement> {
        if (depth <= 0) return arr.toList()
        return buildList { for (el in arr) if (el is JsonArray) addAll(flatten(el, depth - 1)) else add(el) }
    }

    private fun buildRegex(pat: String, flags: String): Regex {
        val opts = buildSet {
            if ('i' in flags) add(RegexOption.IGNORE_CASE)
            if ('m' in flags) add(RegexOption.MULTILINE)
            if ('s' in flags) add(RegexOption.DOT_MATCHES_ALL)
        }
        return Regex(pat, opts)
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
        JsonNull -> "null"; is JsonArray -> "array"; is JsonObject -> "object"
        is JsonPrimitive -> if (el.isString) "string" else if (el.booleanOrNull != null) "boolean" else "number"
    }

    private fun typeOrder(el: JsonElement): Int = when (el) {
        JsonNull -> 0
        is JsonPrimitive -> when { el.booleanOrNull == false -> 1; el.booleanOrNull == true -> 2; !el.isString -> 3; else -> 4 }
        is JsonArray -> 5; is JsonObject -> 6
    }

    private fun compareJson(a: JsonElement, b: JsonElement): Int {
        val oa = typeOrder(a); val ob = typeOrder(b)
        if (oa != ob) return oa.compareTo(ob)
        return when {
            a is JsonPrimitive && b is JsonPrimitive -> when {
                a.isString -> a.content.compareTo(b.content)
                a.asDoubleOrNull() != null && b.asDoubleOrNull() != null -> a.asDoubleOrNull()!!.compareTo(b.asDoubleOrNull()!!)
                else -> 0
            }
            a is JsonArray && b is JsonArray -> {
                for (i in 0 until minOf(a.size, b.size)) { val c = compareJson(a[i], b[i]); if (c != 0) return c }
                a.size.compareTo(b.size)
            }
            a is JsonObject && b is JsonObject -> {
                val ka = a.keys.sorted(); val kb = b.keys.sorted()
                for (i in 0 until minOf(ka.size, kb.size)) { val c = ka[i].compareTo(kb[i]); if (c != 0) return c }
                if (ka.size != kb.size) return ka.size.compareTo(kb.size)
                for (k in ka) { val c = compareJson(a[k]!!, b[k]!!); if (c != 0) return c }
                0
            }
            else -> 0
        }
    }

    private fun JsonElement.asDoubleOrNull(): Double? = (this as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull
    private fun JsonElement.asIntOrNull(): Int? = (this as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull?.toInt()
    private fun reqNum(el: JsonElement): Double = el.asDoubleOrNull() ?: throw IllegalArgumentException("expected number, got ${typeName(el)}")
    private fun reqStr(el: JsonElement): String = (el as? JsonPrimitive)?.takeIf { it.isString }?.content ?: throw IllegalArgumentException("expected string, got ${typeName(el)}")
    private fun reqArr(el: JsonElement): JsonArray = el as? JsonArray ?: throw IllegalArgumentException("expected array, got ${typeName(el)}")
    private fun toJsonNumber(v: Double): JsonPrimitive =
        if (v.isFinite() && floor(v) == v && v >= Long.MIN_VALUE.toDouble() && v <= Long.MAX_VALUE.toDouble()) JsonPrimitive(v.toLong()) else JsonPrimitive(v)
}

internal fun jqCommand(): CommandSpec = commandSpec(
    name = "jq",
    category = CommandCategory.DATA,
    summary = "Query, filter, and transform JSON",
    usage = "Usage: jq [-r] [-c] [-S] [-s] [-e] [-n] [--arg K V] [--argjson K JSON] [FILTER] [FILE...]",
) { ctx ->
    var raw = false; var compact = false; var sortKeys = false; var slurp = false; var exitStatus = false; var nullInput = false
    val vars = LinkedHashMap<String, JsonElement>()
    val positionals = ArrayList<String>()
    var i = 0; var endOpts = false
    while (i < ctx.args.size) {
        val a = ctx.args[i]
        if (!endOpts && a == "--") { endOpts = true; i++; continue }
        if (!endOpts && a.startsWith("--")) {
            when (a) {
                "--raw-output" -> raw = true
                "--compact-output" -> compact = true
                "--sort-keys" -> sortKeys = true
                "--slurp" -> slurp = true
                "--exit-status" -> exitStatus = true
                "--null-input" -> nullInput = true
                "--arg" -> {
                    val k = ctx.args.getOrNull(++i) ?: return@commandSpec CommandResult.err("jq: --arg requires NAME VALUE")
                    val v = ctx.args.getOrNull(++i) ?: return@commandSpec CommandResult.err("jq: --arg requires NAME VALUE")
                    vars[k] = JsonPrimitive(v)
                }
                "--argjson" -> {
                    val k = ctx.args.getOrNull(++i) ?: return@commandSpec CommandResult.err("jq: --argjson requires NAME JSON")
                    val v = ctx.args.getOrNull(++i) ?: return@commandSpec CommandResult.err("jq: --argjson requires NAME JSON")
                    vars[k] = runCatching { JqEngine.compactJson.parseToJsonElement(v) }.getOrElse {
                        return@commandSpec CommandResult.err("jq: invalid JSON for --argjson $k")
                    }
                }
                else -> return@commandSpec CommandResult.err("jq: unsupported flag '$a'")
            }
            i++; continue
        }
        if (!endOpts && a.startsWith("-") && a.length > 1) {
            for (c in a.drop(1)) when (c) {
                'r' -> raw = true; 'c' -> compact = true; 'S' -> sortKeys = true
                's' -> slurp = true; 'e' -> exitStatus = true; 'n' -> nullInput = true; 'M' -> Unit
                else -> return@commandSpec CommandResult.err("jq: unsupported flag '-$c'")
            }
            i++; continue
        }
        positionals.add(a); i++
    }

    val filter = positionals.firstOrNull() ?: "."
    val files = positionals.drop(1)
    val (text, err) = if (nullInput) "" to null else resolveTextOperands("jq", files, ctx.stdin, ctx)
    if (err != null) return@commandSpec err

    val inputs = runCatching {
        if (nullInput) listOf<JsonElement>(JsonNull)
        else JqEngine.parseJsonStream(text.orEmpty()).let { if (slurp) listOf(JsonArray(it)) else it }
    }.getOrElse { return@commandSpec CommandResult.err("jq: ${it.message}", exitCode = 4) }

    val results = ArrayList<JsonElement>()
    try {
        for (input in inputs) results.addAll(JqEngine.eval(filter, input, vars))
    } catch (e: UnsupportedFeatureException) {
        return@commandSpec CommandResult.unsupported("jq", e.message ?: "feature is not supported")
    } catch (e: Exception) {
        return@commandSpec CommandResult.err("jq: ${e.message}", exitCode = 5)
    }

    val out = results.joinToString("\n") { JqEngine.format(it, raw = raw, sortKeys = sortKeys, compact = compact) }
    val exit = if (exitStatus) {
        val last = results.lastOrNull()
        if (last == null || last == JsonNull || (last is JsonPrimitive && last.booleanOrNull == false)) 1 else 0
    } else 0
    CommandResult(stdout = if (out.isEmpty()) "" else "$out\n", exitCode = exit)
}
