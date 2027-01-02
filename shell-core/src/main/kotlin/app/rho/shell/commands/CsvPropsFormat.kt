package app.rho.shell.commands

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

internal object CsvCodec {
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

internal object PropsEmitter {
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
