package app.rho.shell.commands

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

internal val yamlIntRegex = Regex("""^[+-]?(?:0|[1-9][0-9_]*)$""")
internal val yamlHexRegex = Regex("""^0[xX][0-9a-fA-F_]+$""")
internal val yamlOctRegex = Regex("""^0[oO][0-7_]+$""")
internal val yamlFloatRegex = Regex("""^[+-]?(?:[0-9][0-9_]*\.[0-9_]*|\.[0-9_]+|[0-9][0-9_]*[eE][+-]?[0-9_]+)$""")

internal class YamlParser(raw: String) {
    private val lines: List<String> = raw.replace("\r\n", "\n").replace("\r", "\n").split('\n')
    private var pos = 0

    fun parse(): JsonElement {
        skipBlankAndComments()
        if (pos < lines.size && isDocStart(lines[pos])) {
            val rest = lines[pos].trim().substring(3).trim()
            pos++
            if (rest.isNotEmpty() && !rest.startsWith("#")) {
                return parseInlineOrFlow(rest)
            }
        }
        skipBlankAndComments()
        if (pos >= lines.size || isDocEnd(lines[pos])) return JsonNull
        val result = parseNode(leadingIndent(lines[pos]))
        return result
    }

    private fun isDocStart(line: String): Boolean {
        val t = line.trimStart()
        return t == "---" || t.startsWith("--- ") || t.startsWith("---\t")
    }

    private fun isDocEnd(line: String): Boolean {
        val t = line.trim()
        return t == "..."
    }

    private fun leadingIndent(line: String): Int {
        var i = 0
        while (i < line.length && line[i] == ' ') i++
        return i
    }

    private fun skipBlankAndComments() {
        while (pos < lines.size) {
            val t = lines[pos].trim()
            if (t.isEmpty() || t.startsWith("#")) {
                pos++
            } else {
                break
            }
        }
    }

    private fun parseNode(minIndent: Int): JsonElement {
        skipBlankAndComments()
        if (pos >= lines.size || isDocEnd(lines[pos])) return JsonNull
        val line = lines[pos]
        val indent = leadingIndent(line)
        if (indent < minIndent) return JsonNull
        val content = line.substring(indent)
        return when {
            isSequenceLine(content) -> parseSequence(indent)
            isMappingLine(content) -> parseMapping(indent)
            else -> parseStandaloneValue(indent, content)
        }
    }

    private fun isSequenceLine(content: String): Boolean =
        content == "-" || content.startsWith("- ") || content.startsWith("-\t")

    private fun findMappingColon(content: String): Int {
        var i = 0
        var inSingle = false
        var inDouble = false
        var bracketDepth = 0
        var braceDepth = 0
        while (i < content.length) {
            val c = content[i]
            when {
                inSingle -> {
                    if (c == '\'') {
                        if (i + 1 < content.length && content[i + 1] == '\'') i++
                        else inSingle = false
                    }
                }
                inDouble -> {
                    if (c == '\\') i++
                    else if (c == '"') inDouble = false
                }
                c == '\'' -> inSingle = true
                c == '"' -> inDouble = true
                c == '[' -> bracketDepth++
                c == ']' -> if (bracketDepth > 0) bracketDepth--
                c == '{' -> braceDepth++
                c == '}' -> if (braceDepth > 0) braceDepth--
                c == '#' && bracketDepth == 0 && braceDepth == 0 && (i == 0 || content[i - 1].isWhitespace()) -> return -1
                c == ':' && bracketDepth == 0 && braceDepth == 0 -> {
                    val next = content.getOrNull(i + 1)
                    if (next == null || next.isWhitespace()) return i
                }
            }
            i++
        }
        return -1
    }

    private fun isMappingLine(content: String): Boolean =
        !content.startsWith("[") && !content.startsWith("{") && findMappingColon(content) >= 0

    private fun parseSequence(seqIndent: Int): JsonArray {
        val items = ArrayList<JsonElement>()
        while (true) {
            skipBlankAndComments()
            if (pos >= lines.size || isDocEnd(lines[pos])) break
            val line = lines[pos]
            val indent = leadingIndent(line)
            if (indent != seqIndent) break
            val content = line.substring(indent)
            if (!isSequenceLine(content)) break

            val afterDashRaw = if (content.length == 1) "" else content.substring(2)
            val extraSpaces = afterDashRaw.takeWhile { it == ' ' }.length
            val afterDash = afterDashRaw.substring(extraSpaces)
            val itemIndent = seqIndent + 2 + extraSpaces
            pos++

            val afterTrimmed = stripInlineComment(afterDash).trim()
            val item = when {
                afterTrimmed.isEmpty() -> {
                    skipBlankAndComments()
                    if (pos < lines.size && !isDocEnd(lines[pos]) && leadingIndent(lines[pos]) > seqIndent) {
                        parseNode(leadingIndent(lines[pos]))
                    } else {
                        JsonNull
                    }
                }
                isBlockScalarHeader(afterTrimmed) -> parseBlockScalar(seqIndent, afterTrimmed)
                isMappingLine(afterDash) -> parseMappingWithFirstLine(itemIndent, afterDash)
                isSequenceLine(afterDash) -> parseSequenceItemNested(itemIndent, afterDash)
                else -> parseInlineValueContinuing(afterDash)
            }
            items.add(item)
        }
        return JsonArray(items)
    }

    private fun parseSequenceItemNested(itemIndent: Int, firstContent: String): JsonElement {
        // Re-synthesize line so nested `- - x` works seamlessly
        val synthetic = " ".repeat(itemIndent) + firstContent
        val savedLines = lines
        val remaining = ArrayList<String>()
        remaining.add(synthetic)
        var idx = pos
        while (idx < savedLines.size) {
            val l = savedLines[idx]
            if (l.trim().isNotEmpty() && !l.trim().startsWith("#") && leadingIndent(l) < itemIndent) break
            remaining.add(l)
            idx++
        }
        pos = idx
        return YamlParser(remaining.joinToString("\n")).parse()
    }

    private fun parseMapping(mapIndent: Int): JsonObject {
        val map = LinkedHashMap<String, JsonElement>()
        while (true) {
            skipBlankAndComments()
            if (pos >= lines.size || isDocEnd(lines[pos])) break
            val line = lines[pos]
            val indent = leadingIndent(line)
            if (indent != mapIndent) break
            val content = line.substring(indent)
            if (isSequenceLine(content)) break
            val colonIdx = findMappingColon(content)
            if (colonIdx < 0) break
            val rawKey = content.substring(0, colonIdx).trim()
            val key = unquoteKey(rawKey)
            val rawValue = content.substring(colonIdx + 1).trimStart()
            pos++
            map[key] = parseMappingValue(mapIndent, rawValue)
        }
        return JsonObject(map)
    }

    private fun parseMappingWithFirstLine(mapIndent: Int, firstContent: String): JsonObject {
        val map = LinkedHashMap<String, JsonElement>()
        val colonIdx = findMappingColon(firstContent)
        val key = unquoteKey(firstContent.substring(0, colonIdx).trim())
        if (key == "<<") {
            throw app.rho.shell.core.UnsupportedFeatureException("YAML merge key '<<:' is not supported")
        }
        val rawValue = firstContent.substring(colonIdx + 1).trimStart()
        map[key] = parseMappingValue(mapIndent, rawValue)

        while (true) {
            skipBlankAndComments()
            if (pos >= lines.size || isDocEnd(lines[pos])) break
            val line = lines[pos]
            val indent = leadingIndent(line)
            if (indent != mapIndent) break
            val content = line.substring(indent)
            if (isSequenceLine(content)) break
            val nextColon = findMappingColon(content)
            if (nextColon < 0) break
            val nextKey = unquoteKey(content.substring(0, nextColon).trim())
            val nextRawVal = content.substring(nextColon + 1).trimStart()
            pos++
            map[nextKey] = parseMappingValue(mapIndent, nextRawVal)
        }
        return JsonObject(map)
    }

    private fun parseMappingValue(parentIndent: Int, rawValue: String): JsonElement {
        val withoutComment = stripInlineComment(rawValue).trim()
        if (withoutComment.startsWith("&") || withoutComment.startsWith("*")) {
            throw app.rho.shell.core.UnsupportedFeatureException("YAML anchors/aliases ('$withoutComment') are not supported")
        }
        return when {
            withoutComment.isEmpty() -> {
                skipBlankAndComments()
                if (pos >= lines.size || isDocEnd(lines[pos])) {
                    JsonNull
                } else {
                    val nextIndent = leadingIndent(lines[pos])
                    val nextContent = lines[pos].substring(nextIndent)
                    when {
                        nextIndent > parentIndent -> parseNode(nextIndent)
                        nextIndent == parentIndent && isSequenceLine(nextContent) -> parseSequence(nextIndent)
                        else -> JsonNull
                    }
                }
            }
            isBlockScalarHeader(withoutComment) -> parseBlockScalar(parentIndent, withoutComment)
            else -> parseInlineValueContinuing(rawValue)
        }
    }

    private fun isBlockScalarHeader(s: String): Boolean {
        if (s.isEmpty() || (s[0] != '|' && s[0] != '>')) return false
        val rest = s.substring(1)
        return rest.all { it == '-' || it == '+' || it in '1'..'9' }
    }

    private fun parseBlockScalar(parentIndent: Int, header: String): JsonPrimitive {
        val folded = header[0] == '>'
        val chomp = when {
            '-' in header -> '-'
            '+' in header -> '+'
            else -> 'c' // clip
        }
        val explicitIndent = header.firstOrNull { it in '1'..'9' }?.digitToInt()
        var blockIndent = explicitIndent?.let { parentIndent + it } ?: -1

        val collected = ArrayList<String>()
        while (pos < lines.size) {
            val line = lines[pos]
            if (line.trim().isEmpty()) {
                collected.add("")
                pos++
                continue
            }
            val indent = leadingIndent(line)
            if (blockIndent < 0) {
                if (indent <= parentIndent) break
                blockIndent = indent
            } else if (indent < blockIndent) {
                break
            }
            collected.add(if (line.length >= blockIndent) line.substring(blockIndent) else "")
            pos++
        }

        // Determine trailing empty lines for chomping
        var trailingEmpty = 0
        while (collected.isNotEmpty() && collected.last().isEmpty()) {
            collected.removeAt(collected.lastIndex)
            trailingEmpty++
        }

        val body = if (collected.isEmpty()) {
            ""
        } else if (!folded) {
            collected.joinToString("\n")
        } else {
            val sb = StringBuilder()
            for (i in collected.indices) {
                val cur = collected[i]
                if (cur.isEmpty()) {
                    sb.append('\n')
                } else {
                    if (i > 0 && collected[i - 1].isNotEmpty()) sb.append(' ')
                    sb.append(cur)
                }
            }
            sb.toString()
        }

        val result = when (chomp) {
            '-' -> body
            '+' -> if (collected.isEmpty()) "\n".repeat(trailingEmpty) else body + "\n".repeat(trailingEmpty + 1)
            else -> if (collected.isEmpty()) "" else "$body\n"
        }
        return JsonPrimitive(result)
    }

    private fun parseStandaloneValue(indent: Int, content: String): JsonElement {
        pos++
        return parseInlineValueContinuing(content)
    }

    private fun parseInlineValueContinuing(raw: String): JsonElement {
        val trimmedStart = raw.trimStart()
        if (trimmedStart.startsWith("[") || trimmedStart.startsWith("{")) {
            val sb = StringBuilder(trimmedStart)
            while (!hasBalancedFlow(sb.toString()) && pos < lines.size) {
                sb.append('\n').append(lines[pos++])
            }
            return parseInlineOrFlow(sb.toString())
        }
        return parseScalar(stripInlineComment(trimmedStart).trim())
    }

    private fun hasBalancedFlow(s: String): Boolean {
        var depth = 0
        var inSingle = false
        var inDouble = false
        var i = 0
        while (i < s.length) {
            val c = s[i]
            when {
                inSingle -> {
                    if (c == '\'') {
                        if (i + 1 < s.length && s[i + 1] == '\'') i++ else inSingle = false
                    }
                }
                inDouble -> {
                    if (c == '\\') i++ else if (c == '"') inDouble = false
                }
                c == '\'' -> inSingle = true
                c == '"' -> inDouble = true
                c == '[' || c == '{' -> depth++
                c == ']' || c == '}' -> {
                    depth--
                    if (depth <= 0) return true
                }
            }
            i++
        }
        return depth <= 0
    }

    private fun parseInlineOrFlow(raw: String): JsonElement {
        val t = raw.trim()
        if (t.startsWith("[") || t.startsWith("{")) {
            return FlowParser(t).parse()
        }
        return parseScalar(stripInlineComment(t).trim())
    }

    private fun unquoteKey(raw: String): String = when {
        raw.length >= 2 && raw.startsWith('"') && raw.endsWith('"') -> unescapeDoubleQuoted(raw.substring(1, raw.length - 1))
        raw.length >= 2 && raw.startsWith('\'') && raw.endsWith('\'') -> raw.substring(1, raw.length - 1).replace("''", "'")
        else -> raw
    }

    private fun stripInlineComment(raw: String): String {
        var inSingle = false
        var inDouble = false
        var i = 0
        while (i < raw.length) {
            val c = raw[i]
            when {
                inSingle -> {
                    if (c == '\'') {
                        if (i + 1 < raw.length && raw[i + 1] == '\'') i++ else inSingle = false
                    }
                }
                inDouble -> {
                    if (c == '\\') i++ else if (c == '"') inDouble = false
                }
                c == '\'' -> inSingle = true
                c == '"' -> inDouble = true
                c == '#' && (i == 0 || raw[i - 1].isWhitespace()) -> return raw.substring(0, i)
            }
            i++
        }
        return raw
    }
}

private class FlowParser(private val src: String) {
    private var i = 0

    fun parse(): JsonElement {
        skipWs()
        return when (peek()) {
            '[' -> parseArray()
            '{' -> parseObject()
            else -> parseFlowScalar()
        }
    }

    private fun peek(): Char? = src.getOrNull(i)

    private fun skipWs() {
        while (i < src.length) {
            val c = src[i]
            if (c.isWhitespace()) {
                i++
            } else if (c == '#') {
                while (i < src.length && src[i] != '\n') i++
            } else {
                break
            }
        }
    }

    private fun parseArray(): JsonArray {
        i++ // '['
        val items = ArrayList<JsonElement>()
        skipWs()
        if (peek() == ']') {
            i++
            return JsonArray(items)
        }
        while (i < src.length) {
            skipWs()
            if (peek() == ']') {
                i++
                break
            }
            items.add(parse())
            skipWs()
            when (peek()) {
                ',' -> i++
                ']' -> {
                    i++
                    break
                }
                null -> break
                else -> throw IllegalArgumentException("Expected ',' or ']' in YAML flow sequence")
            }
        }
        return JsonArray(items)
    }

    private fun parseObject(): JsonObject {
        i++ // '{'
        val map = LinkedHashMap<String, JsonElement>()
        skipWs()
        if (peek() == '}') {
            i++
            return JsonObject(map)
        }
        while (i < src.length) {
            skipWs()
            if (peek() == '}') {
                i++
                break
            }
            val key = parseKey()
            skipWs()
            val value = if (peek() == ':') {
                i++
                skipWs()
                if (peek() == ',' || peek() == '}') JsonNull else parse()
            } else {
                JsonNull
            }
            map[key] = value
            skipWs()
            when (peek()) {
                ',' -> i++
                '}' -> {
                    i++
                    break
                }
                null -> break
                else -> throw IllegalArgumentException("Expected ',' or '}' in YAML flow mapping")
            }
        }
        return JsonObject(map)
    }

    private fun parseKey(): String {
        skipWs()
        return when (peek()) {
            '"' -> readDoubleQuoted()
            '\'' -> readSingleQuoted()
            else -> {
                val start = i
                while (i < src.length && src[i] != ':' && src[i] != ',' && src[i] != '}') i++
                src.substring(start, i).trim()
            }
        }
    }

    private fun parseFlowScalar(): JsonElement {
        skipWs()
        return when (peek()) {
            '"' -> JsonPrimitive(readDoubleQuoted())
            '\'' -> JsonPrimitive(readSingleQuoted())
            else -> {
                val start = i
                while (i < src.length && src[i] != ',' && src[i] != ']' && src[i] != '}') i++
                parseScalar(src.substring(start, i).trim())
            }
        }
    }

    private fun readDoubleQuoted(): String {
        i++ // opening '"'
        val sb = StringBuilder()
        while (i < src.length) {
            val c = src[i++]
            if (c == '\\' && i < src.length) {
                sb.append('\\').append(src[i++])
            } else if (c == '"') {
                break
            } else {
                sb.append(c)
            }
        }
        return unescapeDoubleQuoted(sb.toString())
    }

    private fun readSingleQuoted(): String {
        i++ // opening '\''
        val sb = StringBuilder()
        while (i < src.length) {
            val c = src[i++]
            if (c == '\'') {
                if (i < src.length && src[i] == '\'') {
                    sb.append('\'')
                    i++
                } else {
                    break
                }
            } else {
                sb.append(c)
            }
        }
        return sb.toString()
    }
}

private fun parseScalar(token: String): JsonElement {
    if (token.isEmpty()) return JsonNull
    if (token.length >= 2 && token.startsWith('"') && token.endsWith('"')) {
        return JsonPrimitive(unescapeDoubleQuoted(token.substring(1, token.length - 1)))
    }
    if (token.length >= 2 && token.startsWith('\'') && token.endsWith('\'')) {
        return JsonPrimitive(token.substring(1, token.length - 1).replace("''", "'"))
    }
    return when (token) {
        "null", "Null", "NULL", "~" -> JsonNull
        "true", "True", "TRUE" -> JsonPrimitive(true)
        "false", "False", "FALSE" -> JsonPrimitive(false)
        ".inf", "+.inf", ".Inf", ".INF" -> JsonPrimitive(Double.POSITIVE_INFINITY)
        "-.inf", "-.Inf", "-.INF" -> JsonPrimitive(Double.NEGATIVE_INFINITY)
        ".nan", ".NaN", ".NAN" -> JsonPrimitive(Double.NaN)
        else -> when {
            yamlIntRegex.matches(token) -> {
                val clean = token.replace("_", "")
                clean.toLongOrNull()?.let { JsonPrimitive(it) } ?: JsonPrimitive(token)
            }
            yamlHexRegex.matches(token) -> {
                val clean = token.substring(2).replace("_", "")
                clean.toLongOrNull(16)?.let { JsonPrimitive(it) } ?: JsonPrimitive(token)
            }
            yamlOctRegex.matches(token) -> {
                val clean = token.substring(2).replace("_", "")
                clean.toLongOrNull(8)?.let { JsonPrimitive(it) } ?: JsonPrimitive(token)
            }
            yamlFloatRegex.matches(token) -> {
                val clean = token.replace("_", "")
                clean.toDoubleOrNull()?.let { JsonPrimitive(it) } ?: JsonPrimitive(token)
            }
            else -> JsonPrimitive(token)
        }
    }
}

private fun unescapeDoubleQuoted(s: String): String {
    val sb = StringBuilder(s.length)
    var i = 0
    while (i < s.length) {
        val c = s[i++]
        if (c == '\\' && i < s.length) {
            when (val esc = s[i++]) {
                'n' -> sb.append('\n')
                'r' -> sb.append('\r')
                't' -> sb.append('\t')
                'b' -> sb.append('\b')
                'f' -> sb.append('\u000C')
                '0' -> sb.append('\u0000')
                '\\' -> sb.append('\\')
                '"' -> sb.append('"')
                '/' -> sb.append('/')
                'u' -> {
                    if (i + 4 <= s.length) {
                        val hex = s.substring(i, i + 4)
                        val code = hex.toIntOrNull(16)
                        if (code != null) {
                            sb.append(code.toChar())
                            i += 4
                        } else {
                            sb.append("\\u")
                        }
                    } else {
                        sb.append("\\u")
                    }
                }
                'U' -> {
                    if (i + 8 <= s.length) {
                        val hex = s.substring(i, i + 8)
                        val code = hex.toIntOrNull(16)
                        if (code != null && Character.isValidCodePoint(code)) {
                            sb.append(String(Character.toChars(code)))
                            i += 8
                        } else {
                            sb.append("\\U")
                        }
                    } else {
                        sb.append("\\U")
                    }
                }
                else -> sb.append(esc)
            }
        } else {
            sb.append(c)
        }
    }
    return sb.toString()
}
