package app.rho.shell.commands

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

private val tomlBareKeyRegex = Regex("""^[A-Za-z0-9_-]+$""")

internal class TomlParser(private val src: String) {
    fun parse(): JsonElement {
        val normalized = src.replace("\r\n", "\n").replace("\r", "\n")
        return TomlReader(normalized).read()
    }
}

private class TomlReader(private val s: String) {
    private var i = 0
    private val root = LinkedHashMap<String, Any?>()
    private var current: MutableMap<String, Any?> = root

    fun read(): JsonElement {
        while (i < s.length) {
            skipWsAndCommentsAndNewlines()
            if (i >= s.length) break
            when (s[i]) {
                '[' -> {
                    i++
                    val isArrayTable = peek() == '['
                    if (isArrayTable) i++
                    val path = parseDottedKey()
                    skipHorizontalWs()
                    if (isArrayTable) {
                        expect(']'); expect(']')
                        current = navigateArrayTable(path)
                    } else {
                        expect(']')
                        current = navigateTable(path)
                    }
                    skipHorizontalWs()
                    if (peek() == '#') skipToNewline()
                    expectNewlineOrEof()
                }
                else -> {
                    val path = parseDottedKey()
                    skipHorizontalWs()
                    expect('=')
                    skipHorizontalWs()
                    val value = parseValue()
                    assignPath(current, path, value)
                    skipHorizontalWs()
                    if (peek() == '#') skipToNewline()
                    expectNewlineOrEof()
                }
            }
        }
        return toJsonElement(root)
    }

    private fun peek(): Char? = s.getOrNull(i)

    private fun expect(ch: Char) {
        val actual = peek()
        if (actual != ch) {
            throw IllegalArgumentException("TOML parse error: expected '$ch', got ${actual?.let { "'$it'" } ?: "EOF"} at offset $i")
        }
        i++
    }

    private fun skipHorizontalWs() {
        while (i < s.length && (s[i] == ' ' || s[i] == '\t')) i++
    }

    private fun skipToNewline() {
        while (i < s.length && s[i] != '\n') i++
    }

    private fun skipWsAndCommentsAndNewlines() {
        while (i < s.length) {
            when (s[i]) {
                ' ', '\t', '\n' -> i++
                '#' -> skipToNewline()
                else -> return
            }
        }
    }

    private fun expectNewlineOrEof() {
        if (i >= s.length) return
        if (s[i] == '\n') {
            i++
        } else {
            throw IllegalArgumentException("TOML parse error: expected newline at offset $i, got '${s[i]}'")
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun navigateTable(path: List<String>): MutableMap<String, Any?> {
        var node: MutableMap<String, Any?> = root
        for (seg in path) {
            val existing = node[seg]
            node = when (existing) {
                null -> LinkedHashMap<String, Any?>().also { node[seg] = it }
                is MutableMap<*, *> -> existing as MutableMap<String, Any?>
                is MutableList<*> -> {
                    val last = existing.lastOrNull() as? MutableMap<String, Any?>
                        ?: throw IllegalArgumentException("TOML key '$seg' is not a table")
                    last
                }
                else -> throw IllegalArgumentException("TOML key '$seg' already defined as non-table")
            }
        }
        return node
    }

    @Suppress("UNCHECKED_CAST")
    private fun navigateArrayTable(path: List<String>): MutableMap<String, Any?> {
        var node: MutableMap<String, Any?> = root
        for (idx in 0 until path.lastIndex) {
            val seg = path[idx]
            val existing = node[seg]
            node = when (existing) {
                null -> LinkedHashMap<String, Any?>().also { node[seg] = it }
                is MutableMap<*, *> -> existing as MutableMap<String, Any?>
                is MutableList<*> -> existing.lastOrNull() as? MutableMap<String, Any?>
                    ?: throw IllegalArgumentException("TOML key '$seg' is not a table array")
                else -> throw IllegalArgumentException("TOML key '$seg' already defined as non-table")
            }
        }
        val lastKey = path.last()
        val list = when (val existing = node[lastKey]) {
            null -> ArrayList<Any?>().also { node[lastKey] = it }
            is MutableList<*> -> existing as MutableList<Any?>
            else -> throw IllegalArgumentException("TOML key '$lastKey' already defined as non-array-table")
        }
        val fresh = LinkedHashMap<String, Any?>()
        list.add(fresh)
        return fresh
    }

    @Suppress("UNCHECKED_CAST")
    private fun assignPath(base: MutableMap<String, Any?>, path: List<String>, value: Any?) {
        var node = base
        for (idx in 0 until path.lastIndex) {
            val seg = path[idx]
            val existing = node[seg]
            node = when (existing) {
                null -> LinkedHashMap<String, Any?>().also { node[seg] = it }
                is MutableMap<*, *> -> existing as MutableMap<String, Any?>
                else -> throw IllegalArgumentException("TOML dotted key conflict at '$seg'")
            }
        }
        node[path.last()] = value
    }

    private fun parseDottedKey(): List<String> {
        val parts = ArrayList<String>()
        while (true) {
            skipHorizontalWs()
            val key = when (peek()) {
                '"' -> parseBasicString()
                '\'' -> parseLiteralString()
                else -> {
                    val start = i
                    while (i < s.length && (s[i].isLetterOrDigit() || s[i] == '_' || s[i] == '-')) i++
                    if (i == start) throw IllegalArgumentException("TOML expected key at offset $i")
                    s.substring(start, i)
                }
            }
            parts.add(key)
            skipHorizontalWs()
            if (peek() == '.') {
                i++
            } else {
                break
            }
        }
        return parts
    }

    private fun parseValue(): Any? = when {
        s.startsWith("\"\"\"", i) -> parseMultilineBasicString()
        s.startsWith("'''", i) -> parseMultilineLiteralString()
        peek() == '"' -> JsonPrimitive(parseBasicString())
        peek() == '\'' -> JsonPrimitive(parseLiteralString())
        peek() == '[' -> parseArray()
        peek() == '{' -> parseInlineTable()
        else -> parseBareValue()
    }

    private fun parseBasicString(): String {
        expect('"')
        val sb = StringBuilder()
        while (i < s.length) {
            val c = s[i++]
            when (c) {
                '"' -> return sb.toString()
                '\\' -> sb.append(readTomlEscape())
                '\n' -> throw IllegalArgumentException("Unterminated TOML basic string")
                else -> sb.append(c)
            }
        }
        throw IllegalArgumentException("Unterminated TOML basic string")
    }

    private fun parseMultilineBasicString(): String {
        i += 3 // """
        if (peek() == '\n') i++
        val sb = StringBuilder()
        while (i < s.length) {
            if (s.startsWith("\"\"\"", i)) {
                i += 3
                return sb.toString()
            }
            val c = s[i++]
            if (c == '\\') {
                if (peek() == '\n' || peek() == ' ' || peek() == '\t') {
                    var j = i
                    while (j < s.length && (s[j] == ' ' || s[j] == '\t')) j++
                    if (j < s.length && s[j] == '\n') {
                        i = j + 1
                        while (i < s.length && (s[i] == ' ' || s[i] == '\t' || s[i] == '\n')) i++
                        continue
                    }
                }
                sb.append(readTomlEscape())
            } else {
                sb.append(c)
            }
        }
        throw IllegalArgumentException("Unterminated TOML multiline basic string")
    }

    private fun readTomlEscape(): String {
        if (i >= s.length) throw IllegalArgumentException("Incomplete escape in TOML string")
        return when (val esc = s[i++]) {
            'b' -> "\b"
            't' -> "\t"
            'n' -> "\n"
            'f' -> "\u000C"
            'r' -> "\r"
            '"' -> "\""
            '\\' -> "\\"
            'u' -> {
                val hex = s.substring(i, minOf(i + 4, s.length))
                i += 4
                hex.toInt(16).toChar().toString()
            }
            'U' -> {
                val hex = s.substring(i, minOf(i + 8, s.length))
                i += 8
                String(Character.toChars(hex.toInt(16)))
            }
            else -> throw IllegalArgumentException("Invalid TOML escape '\\$esc'")
        }
    }

    private fun parseLiteralString(): String {
        expect('\'')
        val start = i
        while (i < s.length) {
            if (s[i] == '\'') return s.substring(start, i++)
            if (s[i] == '\n') throw IllegalArgumentException("Unterminated TOML literal string")
            i++
        }
        throw IllegalArgumentException("Unterminated TOML literal string")
    }

    private fun parseMultilineLiteralString(): String {
        i += 3 // '''
        if (peek() == '\n') i++
        val start = i
        val end = s.indexOf("'''", i)
        if (end < 0) throw IllegalArgumentException("Unterminated TOML multiline literal string")
        i = end + 3
        return s.substring(start, end)
    }

    private fun parseArray(): MutableList<Any?> {
        expect('[')
        val list = ArrayList<Any?>()
        while (true) {
            skipWsAndCommentsAndNewlines()
            if (peek() == ']') {
                i++
                return list
            }
            list.add(parseValue())
            skipWsAndCommentsAndNewlines()
            when (peek()) {
                ',' -> i++
                ']' -> {
                    i++
                    return list
                }
                else -> throw IllegalArgumentException("Expected ',' or ']' in TOML array at offset $i")
            }
        }
    }

    private fun parseInlineTable(): MutableMap<String, Any?> {
        expect('{')
        val map = LinkedHashMap<String, Any?>()
        skipHorizontalWs()
        if (peek() == '}') {
            i++
            return map
        }
        while (true) {
            skipHorizontalWs()
            if (peek() == '}') {
                i++
                return map
            }
            val path = parseDottedKey()
            skipHorizontalWs()
            expect('=')
            skipHorizontalWs()
            val v = parseValue()
            assignPath(map, path, v)
            skipHorizontalWs()
            when (peek()) {
                ',' -> i++
                '}' -> {
                    i++
                    return map
                }
                else -> throw IllegalArgumentException("Expected ',' or '}' in TOML inline table at offset $i")
            }
        }
    }

    private fun parseBareValue(): JsonElement {
        val start = i
        while (i < s.length) {
            val c = s[i]
            if (c == '\n' || c == '#' || c == ',' || c == ']' || c == '}') break
            i++
        }
        val raw = s.substring(start, i).trim()
        if (raw.isEmpty()) throw IllegalArgumentException("Empty TOML value at offset $start")
        return when (raw) {
            "true" -> JsonPrimitive(true)
            "false" -> JsonPrimitive(false)
            "inf", "+inf" -> JsonPrimitive(Double.POSITIVE_INFINITY)
            "-inf" -> JsonPrimitive(Double.NEGATIVE_INFINITY)
            "nan", "+nan", "-nan" -> JsonPrimitive(Double.NaN)
            else -> {
                val clean = raw.replace("_", "")
                when {
                    clean.startsWith("0x") || clean.startsWith("0X") ->
                        clean.substring(2).toLongOrNull(16)?.let { JsonPrimitive(it) } ?: JsonPrimitive(raw)
                    clean.startsWith("0o") || clean.startsWith("0O") ->
                        clean.substring(2).toLongOrNull(8)?.let { JsonPrimitive(it) } ?: JsonPrimitive(raw)
                    clean.startsWith("0b") || clean.startsWith("0B") ->
                        clean.substring(2).toLongOrNull(2)?.let { JsonPrimitive(it) } ?: JsonPrimitive(raw)
                    Regex("""^[+-]?\d+$""").matches(clean) ->
                        clean.toLongOrNull()?.let { JsonPrimitive(it) } ?: JsonPrimitive(raw)
                    Regex("""^[+-]?(?:\d+\.\d*|\.\d+|\d+)(?:[eE][+-]?\d+)?$""").matches(clean) ->
                        clean.toDoubleOrNull()?.let { JsonPrimitive(it) } ?: JsonPrimitive(raw)
                    else -> JsonPrimitive(raw) // dates/times preserved as strings
                }
            }
        }
    }

    private fun toJsonElement(value: Any?): JsonElement = when (value) {
        null -> JsonNull
        is JsonElement -> value
        is Map<*, *> -> JsonObject(value.entries.associate { (k, v) -> k.toString() to toJsonElement(v) })
        is List<*> -> JsonArray(value.map { toJsonElement(it) })
        else -> JsonPrimitive(value.toString())
    }
}

internal object TomlEmitter {
    fun emit(element: JsonElement): String {
        if (element !is JsonObject) {
            throw IllegalArgumentException("TOML output requires a JSON object at root")
        }
        val sections = ArrayList<String>()
        writeTable(emptyList(), element, sections)
        return sections.joinToString("\n\n")
    }

    private fun writeTable(path: List<String>, obj: JsonObject, sections: MutableList<String>) {
        val scalarLines = ArrayList<String>()
        val childTables = ArrayList<Pair<String, JsonObject>>()
        val childArrayTables = ArrayList<Pair<String, JsonArray>>()

        for ((k, v) in obj) {
            when {
                v is JsonNull -> continue // TOML has no null type
                v is JsonObject -> childTables.add(k to v)
                v is JsonArray && v.isNotEmpty() && v.all { it is JsonObject } -> childArrayTables.add(k to v)
                else -> scalarLines.add("${formatKey(k)} = ${formatInline(v)}")
            }
        }

        if (path.isEmpty()) {
            if (scalarLines.isNotEmpty()) sections.add(scalarLines.joinToString("\n"))
        } else if (scalarLines.isNotEmpty() || (childTables.isEmpty() && childArrayTables.isEmpty())) {
            val header = "[${path.joinToString(".") { formatKey(it) }}]"
            sections.add(if (scalarLines.isEmpty()) header else "$header\n${scalarLines.joinToString("\n")}")
        }

        for ((k, sub) in childTables) {
            writeTable(path + k, sub, sections)
        }
        for ((k, arr) in childArrayTables) {
            val subPath = path + k
            val header = "[[${subPath.joinToString(".") { formatKey(it) }}]]"
            for (item in arr) {
                val subObj = item as JsonObject
                val subScalars = ArrayList<String>()
                val subNestedTables = ArrayList<Pair<String, JsonObject>>()
                val subNestedArrays = ArrayList<Pair<String, JsonArray>>()
                for ((sk, sv) in subObj) {
                    when {
                        sv is JsonNull -> continue
                        sv is JsonObject -> subNestedTables.add(sk to sv)
                        sv is JsonArray && sv.isNotEmpty() && sv.all { it is JsonObject } -> subNestedArrays.add(sk to sv)
                        else -> subScalars.add("${formatKey(sk)} = ${formatInline(sv)}")
                    }
                }
                sections.add(if (subScalars.isEmpty()) header else "$header\n${subScalars.joinToString("\n")}")
                for ((nk, nv) in subNestedTables) writeTable(subPath + nk, nv, sections)
                for ((nk, nv) in subNestedArrays) {
                    val nestedPath = subPath + nk
                    val nestedHeader = "[[${nestedPath.joinToString(".") { formatKey(it) }}]]"
                    for (ni in nv) {
                        val lines = (ni as JsonObject).entries
                            .filter { it.value !is JsonNull }
                            .map { (kk, vv) -> "${formatKey(kk)} = ${formatInline(vv)}" }
                        sections.add(if (lines.isEmpty()) nestedHeader else "$nestedHeader\n${lines.joinToString("\n")}")
                    }
                }
            }
        }
    }

    private fun formatKey(k: String): String =
        if (tomlBareKeyRegex.matches(k)) k else escapeDoubleQuoted(k)

    private fun formatInline(el: JsonElement): String = when (el) {
        is JsonNull -> "\"\""
        is JsonPrimitive -> if (el.isString) escapeDoubleQuoted(el.content) else el.content
        is JsonArray -> "[${el.joinToString(", ") { formatInline(it) }}]"
        is JsonObject -> {
            val entries = el.entries
                .filter { it.value !is JsonNull }
                .joinToString(", ") { (k, v) -> "${formatKey(k)} = ${formatInline(v)}" }
            "{ $entries }"
        }
    }
}
