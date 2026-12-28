package app.rho.shell.commands

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

internal object StructuredFormats {

    private val tomlSectionRegex = Regex("""^\s*\[\[?[A-Za-z0-9_.\-"`\s]+]]?\s*(?:#.*)?$""")
    private val tomlKeyValueRegex = Regex("""^\s*(?:"[^"]*"|'[^']*'|[A-Za-z0-9_.\-]+)\s*=\s*.+$""")
    private val yamlIntRegex = Regex("""^[+-]?(?:0|[1-9][0-9_]*)$""")
    private val yamlHexRegex = Regex("""^0[xX][0-9a-fA-F_]+$""")
    private val yamlOctRegex = Regex("""^0[oO][0-7_]+$""")
    private val yamlFloatRegex = Regex("""^[+-]?(?:[0-9][0-9_]*\.[0-9_]*|\.[0-9_]+|[0-9][0-9_]*[eE][+-]?[0-9_]+)$""")
    private val tomlBareKeyRegex = Regex("""^[A-Za-z0-9_-]+$""")
    private val yamlKeywords = setOf(
        "true", "false", "null", "~", "yes", "no", "on", "off", "y", "n",
        ".inf", "-.inf", "+.inf", ".nan",
    )

    fun detectFormat(path: String?, text: String): String {
        val ext = path?.substringAfterLast('/', path)?.substringAfterLast('.', "")?.lowercase().orEmpty()
        when (ext) {
            "json" -> return "json"
            "yaml", "yml" -> return "yaml"
            "toml" -> return "toml"
            "xml", "svg", "xhtml", "plist", "xsd", "pom" -> return "xml"
            "csv" -> return "csv"
            "props", "properties" -> return "props"
        }

        val trimmed = text.removePrefix("\uFEFF").trimStart()
        if (trimmed.isEmpty()) return "yaml"
        if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
            return try {
                Json.parseToJsonElement(trimmed)
                "json"
            } catch (_: Exception) {
                "yaml"
            }
        }
        if (trimmed.startsWith("<")) return "xml"
        if (trimmed.startsWith("---")) return "yaml"

        val lines = trimmed.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .take(10)
            .toList()
        if (lines.any { tomlSectionRegex.matches(it) } ||
            (lines.isNotEmpty() && lines.count { tomlKeyValueRegex.matches(it) } == lines.size)
        ) {
            return "toml"
        }
        if (lines.size >= 2 && looksLikeCsv(lines)) {
            return "csv"
        }
        return "yaml"
    }

    private fun looksLikeCsv(lines: List<String>): Boolean {
        val first = lines[0]
        if (',' !in first || ": " in first || " = " in first) return false
        val headerCols = countCsvColumns(first)
        if (headerCols < 2) return false
        return lines.drop(1).all { countCsvColumns(it) == headerCols }
    }

    private fun countCsvColumns(line: String): Int {
        var count = 1
        var inQuotes = false
        var i = 0
        while (i < line.length) {
            val c = line[i]
            if (c == '"') {
                if (inQuotes && i + 1 < line.length && line[i + 1] == '"') {
                    i += 2
                    continue
                }
                inQuotes = !inQuotes
            } else if (c == ',' && !inQuotes) {
                count++
            }
            i++
        }
        return count
    }

    fun normalizeFormat(format: String): String = when (format.lowercase().trim()) {
        "yml", "yaml" -> "yaml"
        "json" -> "json"
        "toml" -> "toml"
        "xml" -> "xml"
        "csv" -> "csv"
        "props", "properties" -> "props"
        else -> throw IllegalArgumentException("Unsupported format: '$format'")
    }

    fun parse(text: String, format: String): JsonElement {
        val cleaned = text.removePrefix("\uFEFF")
        return when (normalizeFormat(format)) {
            "json" -> Json.parseToJsonElement(cleaned)
            "yaml" -> YamlParser(cleaned).parse()
            "toml" -> TomlParser(cleaned).parse()
            "xml" -> XmlParser(cleaned).parse()
            "csv" -> CsvCodec.parse(cleaned)
            else -> throw IllegalArgumentException("Unsupported input format: '$format'")
        }
    }

    fun emit(element: JsonElement, format: String): String = when (normalizeFormat(format)) {
        "json" -> prettyJson.encodeToString(JsonElement.serializer(), element)
        "yaml" -> YamlEmitter.emit(element)
        "toml" -> TomlEmitter.emit(element)
        "xml" -> XmlEmitter.emit(element)
        "csv" -> CsvCodec.emit(element)
        "props" -> PropsEmitter.emit(element)
        else -> throw IllegalArgumentException("Unsupported output format: '$format'")
    }

    private val prettyJson = Json { prettyPrint = true }

    // -----------------------------------------------------------------------
    // YAML Parser
    // -----------------------------------------------------------------------

    private class YamlParser(raw: String) {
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

    private fun escapeDoubleQuoted(s: String): String = buildString(s.length + 2) {
        append('"')
        for (c in s) {
            when (c) {
                '\\' -> append("\\\\")
                '"' -> append("\\\"")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                '\b' -> append("\\b")
                '\u000C' -> append("\\f")
                else -> if (c.code < 0x20) {
                    append("\\u").append(c.code.toString(16).padStart(4, '0'))
                } else {
                    append(c)
                }
            }
        }
        append('"')
    }

    // -----------------------------------------------------------------------
    // YAML Emitter
    // -----------------------------------------------------------------------

    private object YamlEmitter {
        fun emit(element: JsonElement): String = buildString {
            writeElement(this, element, 0, isBlockValue = false)
        }

        private fun writeElement(sb: StringBuilder, el: JsonElement, indent: Int, isBlockValue: Boolean) {
            when (el) {
                is JsonNull -> sb.append("null")
                is JsonPrimitive -> writePrimitive(sb, el, indent)
                is JsonArray -> {
                    if (el.isEmpty()) {
                        sb.append("[]")
                        return
                    }
                    val pad = " ".repeat(indent)
                    el.forEachIndexed { idx, item ->
                        if (idx > 0 || isBlockValue) sb.append('\n')
                        sb.append(pad).append("- ")
                        when {
                            item is JsonObject && item.isNotEmpty() -> {
                                val entries = item.entries.toList()
                                val first = entries[0]
                                sb.append(formatKey(first.key)).append(':')
                                writeMappingEntryValue(sb, first.value, indent + 2)
                                for (k in 1 until entries.size) {
                                    sb.append('\n').append(" ".repeat(indent + 2))
                                    sb.append(formatKey(entries[k].key)).append(':')
                                    writeMappingEntryValue(sb, entries[k].value, indent + 2)
                                }
                            }
                            item is JsonArray && item.isNotEmpty() -> {
                                writeElement(sb, item, indent + 2, isBlockValue = true)
                            }
                            else -> writeElement(sb, item, indent + 2, isBlockValue = false)
                        }
                    }
                }
                is JsonObject -> {
                    if (el.isEmpty()) {
                        sb.append("{}")
                        return
                    }
                    val pad = " ".repeat(indent)
                    var first = true
                    for ((k, v) in el) {
                        if (!first || isBlockValue) sb.append('\n')
                        first = false
                        sb.append(pad).append(formatKey(k)).append(':')
                        writeMappingEntryValue(sb, v, indent)
                    }
                }
            }
        }

        private fun writeMappingEntryValue(sb: StringBuilder, value: JsonElement, keyIndent: Int) {
            when {
                value is JsonObject && value.isNotEmpty() -> writeElement(sb, value, keyIndent + 2, isBlockValue = true)
                value is JsonArray && value.isNotEmpty() -> writeElement(sb, value, keyIndent + 2, isBlockValue = true)
                value is JsonPrimitive && value.isString && '\n' in value.content -> {
                    val s = value.content
                    val hasTrailing = s.endsWith('\n')
                    val body = if (hasTrailing) s.dropLast(1) else s
                    sb.append(if (hasTrailing) " |" else " |-")
                    val pad = " ".repeat(keyIndent + 2)
                    for (line in body.split('\n')) {
                        sb.append('\n')
                        if (line.isNotEmpty()) sb.append(pad).append(line)
                    }
                }
                else -> {
                    sb.append(' ')
                    writeElement(sb, value, keyIndent + 2, isBlockValue = false)
                }
            }
        }

        private fun writePrimitive(sb: StringBuilder, p: JsonPrimitive, indent: Int) {
            if (!p.isString) {
                sb.append(p.content)
                return
            }
            val s = p.content
            if ('\n' in s) {
                val hasTrailing = s.endsWith('\n')
                val body = if (hasTrailing) s.dropLast(1) else s
                sb.append(if (hasTrailing) "|" else "|-")
                val pad = " ".repeat(indent)
                for (line in body.split('\n')) {
                    sb.append('\n')
                    if (line.isNotEmpty()) sb.append(pad).append(line)
                }
                return
            }
            sb.append(formatScalar(s))
        }

        private fun formatKey(k: String): String =
            if (needsQuoting(k) || ':' in k) escapeDoubleQuoted(k) else k

        private fun formatScalar(s: String): String =
            if (needsQuoting(s)) escapeDoubleQuoted(s) else s

        private fun needsQuoting(s: String): Boolean {
            if (s.isEmpty()) return true
            if (s.first().isWhitespace() || s.last().isWhitespace()) return true
            if (s.lowercase() in yamlKeywords) return true
            if (yamlIntRegex.matches(s) || yamlFloatRegex.matches(s) || yamlHexRegex.matches(s) || yamlOctRegex.matches(s)) return true
            val first = s[0]
            if (first in "-?:,[]{}#&*!|>'" + "\"%@`") return true
            if (": " in s || " #" in s || s.endsWith(':') || '\t' in s || '\r' in s || '\n' in s) return true
            return false
        }
    }

    // -----------------------------------------------------------------------
    // TOML Parser
    // -----------------------------------------------------------------------

    private class TomlParser(private val src: String) {
        fun parse(): JsonElement {
            val normalized = src.replace("\r\n", "\n").replace("\r", "\n")
            return TomlReader(normalized).read()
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
    }

    // -----------------------------------------------------------------------
    // TOML Emitter
    // -----------------------------------------------------------------------

    private object TomlEmitter {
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

    // -----------------------------------------------------------------------
    // XML Parser
    // -----------------------------------------------------------------------

    private class XmlParser(private val s: String) {
        private var i = 0

        fun parse(): JsonElement {
            skipPrologAndMisc()
            if (i >= s.length) return JsonObject(emptyMap())
            val (tag, el) = parseElement()
            return JsonObject(mapOf(tag to el))
        }

        private fun skipWs() {
            while (i < s.length && s[i].isWhitespace()) i++
        }

        private fun skipPrologAndMisc() {
            while (i < s.length) {
                skipWs()
                when {
                    s.startsWith("<?", i) -> {
                        val end = s.indexOf("?>", i + 2)
                        i = if (end < 0) s.length else end + 2
                    }
                    s.startsWith("<!--", i) -> {
                        val end = s.indexOf("-->", i + 4)
                        i = if (end < 0) s.length else end + 3
                    }
                    s.startsWith("<!DOCTYPE", i, ignoreCase = true) -> {
                        skipDoctype()
                    }
                    else -> return
                }
            }
        }

        private fun skipDoctype() {
            i += 9
            var bracketDepth = 0
            while (i < s.length) {
                val c = s[i++]
                when (c) {
                    '[' -> bracketDepth++
                    ']' -> if (bracketDepth > 0) bracketDepth--
                    '>' -> if (bracketDepth == 0) return
                }
            }
        }

        private fun parseElement(): Pair<String, JsonElement> {
            if (i >= s.length || s[i] != '<') {
                throw IllegalArgumentException("XML parse error: expected '<' at offset $i")
            }
            i++ // '<'
            val tag = readName()
            val attrs = LinkedHashMap<String, String>()
            while (i < s.length) {
                skipWs()
                if (s.startsWith("/>", i)) {
                    i += 2
                    return tag to nodeToJson(attrs, emptyList(), "")
                }
                if (i < s.length && s[i] == '>') {
                    i++
                    break
                }
                val attrName = readName()
                skipWs()
                val attrVal = if (i < s.length && s[i] == '=') {
                    i++
                    skipWs()
                    readAttrValue()
                } else {
                    ""
                }
                if (attrName.isNotEmpty()) attrs[attrName] = attrVal
            }

            val children = ArrayList<Pair<String, JsonElement>>()
            val textBuf = StringBuilder()

            while (i < s.length) {
                when {
                    s.startsWith("</", i) -> {
                        i += 2
                        readName()
                        val closeGt = s.indexOf('>', i)
                        i = if (closeGt < 0) s.length else closeGt + 1
                        break
                    }
                    s.startsWith("<!--", i) -> {
                        val end = s.indexOf("-->", i + 4)
                        i = if (end < 0) s.length else end + 3
                    }
                    s.startsWith("<![CDATA[", i) -> {
                        val end = s.indexOf("]]>", i + 9)
                        if (end < 0) {
                            textBuf.append(s.substring(i + 9))
                            i = s.length
                        } else {
                            textBuf.append(s.substring(i + 9, end))
                            i = end + 3
                        }
                    }
                    s.startsWith("<?", i) -> {
                        val end = s.indexOf("?>", i + 2)
                        i = if (end < 0) s.length else end + 2
                    }
                    s[i] == '<' -> {
                        children.add(parseElement())
                    }
                    else -> {
                        val nextLt = s.indexOf('<', i)
                        val chunk = if (nextLt < 0) {
                            s.substring(i).also { i = s.length }
                        } else {
                            s.substring(i, nextLt).also { i = nextLt }
                        }
                        textBuf.append(decodeXmlEntities(chunk))
                    }
                }
            }

            return tag to nodeToJson(attrs, children, textBuf.toString().trim())
        }

        private fun nodeToJson(
            attrs: Map<String, String>,
            children: List<Pair<String, JsonElement>>,
            text: String,
        ): JsonElement {
            if (attrs.isEmpty() && children.isEmpty()) {
                return JsonPrimitive(text)
            }
            val map = LinkedHashMap<String, JsonElement>()
            for ((k, v) in attrs) {
                map["@$k"] = JsonPrimitive(v)
            }
            if (text.isNotEmpty()) {
                map["#text"] = JsonPrimitive(text)
            }
            val grouped = LinkedHashMap<String, MutableList<JsonElement>>()
            for ((tag, el) in children) {
                grouped.getOrPut(tag) { ArrayList() }.add(el)
            }
            for ((tag, list) in grouped) {
                map[tag] = if (list.size == 1) list[0] else JsonArray(list)
            }
            return JsonObject(map)
        }

        private fun readName(): String {
            val start = i
            while (i < s.length && !s[i].isWhitespace() && s[i] != '>' && s[i] != '/' && s[i] != '=') i++
            return s.substring(start, i)
        }

        private fun readAttrValue(): String {
            if (i >= s.length) return ""
            val quote = s[i]
            if (quote == '"' || quote == '\'') {
                i++
                val start = i
                val end = s.indexOf(quote, i)
                val raw = if (end < 0) s.substring(start).also { i = s.length } else s.substring(start, end).also { i = end + 1 }
                return decodeXmlEntities(raw)
            }
            val start = i
            while (i < s.length && !s[i].isWhitespace() && s[i] != '>' && s[i] != '/') i++
            return decodeXmlEntities(s.substring(start, i))
        }
    }

    private fun decodeXmlEntities(s: String): String {
        if ('&' !in s) return s
        val sb = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            if (s[i] == '&') {
                val semi = s.indexOf(';', i + 1)
                if (semi in (i + 2)..(i + 12)) {
                    val entity = s.substring(i + 1, semi)
                    val decoded = when {
                        entity == "amp" -> "&"
                        entity == "lt" -> "<"
                        entity == "gt" -> ">"
                        entity == "quot" -> "\""
                        entity == "apos" -> "'"
                        entity.startsWith("#x") || entity.startsWith("#X") ->
                            entity.substring(2).toIntOrNull(16)
                                ?.takeIf { Character.isValidCodePoint(it) }
                                ?.let { String(Character.toChars(it)) }
                        entity.startsWith("#") ->
                            entity.substring(1).toIntOrNull()
                                ?.takeIf { Character.isValidCodePoint(it) }
                                ?.let { String(Character.toChars(it)) }
                        else -> null
                    }
                    if (decoded != null) {
                        sb.append(decoded)
                        i = semi + 1
                        continue
                    }
                }
            }
            sb.append(s[i++])
        }
        return sb.toString()
    }

    private fun escapeXmlText(s: String): String =
        s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

    private fun escapeXmlAttr(s: String): String =
        escapeXmlText(s).replace("\"", "&quot;")

    // -----------------------------------------------------------------------
    // XML Emitter
    // -----------------------------------------------------------------------

    private object XmlEmitter {
        fun emit(element: JsonElement): String = buildString {
            if (element is JsonObject && element.size == 1) {
                val (tag, value) = element.entries.first()
                writeNode(this, tag, value, 0)
            } else {
                writeNode(this, "root", element, 0)
            }
        }

        private fun writeNode(sb: StringBuilder, tag: String, el: JsonElement, indent: Int) {
            val pad = " ".repeat(indent)
            when (el) {
                is JsonNull -> sb.append(pad).append('<').append(tag).append("/>")
                is JsonPrimitive -> sb.append(pad).append('<').append(tag).append('>')
                    .append(escapeXmlText(el.content))
                    .append("</").append(tag).append('>')
                is JsonArray -> {
                    el.forEachIndexed { idx, item ->
                        if (idx > 0) sb.append('\n')
                        writeNode(sb, tag, item, indent)
                    }
                }
                is JsonObject -> {
                    val attrs = ArrayList<Pair<String, String>>()
                    var text: String? = null
                    val children = ArrayList<Pair<String, JsonElement>>()
                    for ((k, v) in el) {
                        when {
                            k.startsWith("@") -> attrs.add(k.substring(1) to (if (v is JsonPrimitive) v.content else v.toString()))
                            k == "#text" -> text = if (v is JsonPrimitive) v.content else v.toString()
                            else -> children.add(k to v)
                        }
                    }
                    sb.append(pad).append('<').append(tag)
                    for ((ak, av) in attrs) {
                        sb.append(' ').append(ak).append("=\"").append(escapeXmlAttr(av)).append('"')
                    }
                    if (text == null && children.isEmpty()) {
                        sb.append("/>")
                        return
                    }
                    sb.append('>')
                    if (children.isEmpty()) {
                        sb.append(escapeXmlText(text.orEmpty())).append("</").append(tag).append('>')
                    } else {
                        if (text != null) {
                            sb.append('\n').append(" ".repeat(indent + 2)).append(escapeXmlText(text))
                        }
                        for ((ck, cv) in children) {
                            sb.append('\n')
                            writeNode(sb, ck, cv, indent + 2)
                        }
                        sb.append('\n').append(pad).append("</").append(tag).append('>')
                    }
                }
            }
        }
    }

    // -----------------------------------------------------------------------
    // CSV Parser & Emitter (RFC 4180)
    // -----------------------------------------------------------------------

    private object CsvCodec {
        fun parse(raw: String): JsonArray {
            val normalized = raw.replace("\r\n", "\n").replace("\r", "\n")
            if (normalized.isEmpty()) return JsonArray(emptyList())
            val rows = parseRows(normalized)
            if (rows.isEmpty()) return JsonArray(emptyList())
            val headers = rows[0]
            val objects = ArrayList<JsonElement>(maxOf(0, rows.size - 1))
            for (r in 1 until rows.size) {
                val row = rows[r]
                val obj = LinkedHashMap<String, JsonElement>()
                for (c in headers.indices) {
                    obj[headers[c]] = JsonPrimitive(row.getOrElse(c) { "" })
                }
                objects.add(JsonObject(obj))
            }
            return JsonArray(objects)
        }

        private fun parseRows(s: String): List<List<String>> {
            val rows = ArrayList<List<String>>()
            var row = ArrayList<String>()
            val field = StringBuilder()
            var inQuotes = false
            var i = 0
            while (i < s.length) {
                val c = s[i]
                if (inQuotes) {
                    if (c == '"') {
                        if (i + 1 < s.length && s[i + 1] == '"') {
                            field.append('"')
                            i += 2
                            continue
                        } else {
                            inQuotes = false
                        }
                    } else {
                        field.append(c)
                    }
                } else {
                    when (c) {
                        '"' -> inQuotes = true
                        ',' -> {
                            row.add(field.toString())
                            field.setLength(0)
                        }
                        '\n' -> {
                            row.add(field.toString())
                            field.setLength(0)
                            rows.add(row)
                            row = ArrayList()
                        }
                        else -> field.append(c)
                    }
                }
                i++
            }
            if (field.isNotEmpty() || row.isNotEmpty()) {
                row.add(field.toString())
                rows.add(row)
            }
            return rows
        }

        fun emit(element: JsonElement): String = when (element) {
            is JsonArray -> {
                if (element.isEmpty()) ""
                else if (element.all { it is JsonObject }) {
                    val headers = LinkedHashSet<String>()
                    for (item in element) {
                        headers.addAll((item as JsonObject).keys)
                    }
                    val headerList = headers.toList()
                    val lines = ArrayList<String>(element.size + 1)
                    lines.add(headerList.joinToString(",") { escapeField(it) })
                    for (item in element) {
                        val obj = item as JsonObject
                        lines.add(headerList.joinToString(",") { h -> escapeField(cellString(obj[h])) })
                    }
                    lines.joinToString("\n")
                } else if (element.all { it is JsonArray }) {
                    element.joinToString("\n") { row ->
                        (row as JsonArray).joinToString(",") { escapeField(cellString(it)) }
                    }
                } else {
                    element.joinToString("\n") { escapeField(cellString(it)) }
                }
            }
            is JsonObject -> {
                val header = element.keys.joinToString(",") { escapeField(it) }
                val values = element.values.joinToString(",") { escapeField(cellString(it)) }
                "$header\n$values"
            }
            else -> escapeField(cellString(element))
        }

        private fun cellString(el: JsonElement?): String = when (el) {
            null, is JsonNull -> ""
            is JsonPrimitive -> el.content
            else -> el.toString()
        }

        private fun escapeField(value: String): String =
            if (',' in value || '"' in value || '\n' in value || '\r' in value) {
                "\"${value.replace("\"", "\"\"")}\""
            } else {
                value
            }
    }

    // -----------------------------------------------------------------------
    // Props Emitter
    // -----------------------------------------------------------------------

    private object PropsEmitter {
        fun emit(element: JsonElement): String {
            val lines = ArrayList<String>()
            flatten("", element, lines)
            return lines.joinToString("\n")
        }

        private fun flatten(prefix: String, el: JsonElement, out: MutableList<String>) {
            when (el) {
                is JsonNull -> if (prefix.isNotEmpty()) out.add("$prefix = ")
                is JsonPrimitive -> {
                    val v = el.content.replace("\\", "\\\\").replace("\n", "\\n").replace("\r", "\\r")
                    if (prefix.isEmpty()) out.add(v) else out.add("$prefix = $v")
                }
                is JsonObject -> {
                    for ((k, v) in el) {
                        val key = if (prefix.isEmpty()) k else "$prefix.$k"
                        flatten(key, v, out)
                    }
                }
                is JsonArray -> {
                    el.forEachIndexed { idx, v ->
                        val key = if (prefix.isEmpty()) idx.toString() else "$prefix.$idx"
                        flatten(key, v, out)
                    }
                }
            }
        }
    }
}
