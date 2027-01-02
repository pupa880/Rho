package app.rho.shell.commands

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement

internal object StructuredFormats {

    private val tomlSectionRegex = Regex("""^\s*\[\[?[A-Za-z0-9_.\-"`\s]+]]?\s*(?:#.*)?$""")
    private val tomlKeyValueRegex = Regex("""^\s*(?:"[^"]*"|'[^']*'|[A-Za-z0-9_.\-]+)\s*=\s*.+$""")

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
}

internal fun escapeDoubleQuoted(s: String): String = buildString(s.length + 2) {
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
