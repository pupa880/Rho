package app.rho.shell.commands

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

internal object YamlEmitter {
    private val yamlKeywords = setOf(
        "true", "false", "null", "~", "yes", "no", "on", "off", "y", "n",
        ".inf", "-.inf", "+.inf", ".nan",
    )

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
