package app.rho.shell.commands

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

internal class XmlParser(private val s: String) {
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

internal object XmlEmitter {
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
