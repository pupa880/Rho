package app.rho.shell.commands

import java.net.URI

internal sealed interface HtmlNode

internal class HtmlText(val text: String) : HtmlNode

internal class HtmlComment(val text: String) : HtmlNode

internal class HtmlElement(
    val tag: String,
    val attrs: LinkedHashMap<String, String> = LinkedHashMap(),
    val children: MutableList<HtmlNode> = ArrayList(),
    var parent: HtmlElement? = null,
) : HtmlNode {
    fun attr(name: String): String? = attrs[name.lowercase()]

    fun innerText(): String = HtmlDom.innerText(this)

    fun outerHtml(pretty: Boolean = false): String = HtmlDom.outerHtml(this, pretty)

    fun select(selector: String): List<HtmlElement> = HtmlDom.select(this, selector)

    fun remove(selector: String) = HtmlDom.remove(this, selector)
}

internal data class HtmlSelection(
    val element: HtmlElement,
    val pseudoAttr: String? = null,
    val pseudoText: Boolean = false,
)

internal object HtmlDom {

    private val voidTags = setOf(
        "area", "base", "br", "col", "embed", "hr", "img", "input",
        "link", "meta", "param", "source", "track", "wbr",
    )

    private val rawTextTags = setOf("script", "style")

    private val blockTags = setOf(
        "html", "head", "body", "article", "aside", "details", "dialog", "dd",
        "div", "dl", "dt", "fieldset", "figcaption", "figure", "footer", "form",
        "h1", "h2", "h3", "h4", "h5", "h6", "header", "hgroup", "hr", "li",
        "main", "nav", "ol", "p", "pre", "section", "table", "tbody", "td",
        "tfoot", "th", "thead", "tr", "ul", "script", "style", "meta", "link",
        "title", "head", "blockquote",
    )

    private val implicitCloseSameTag = setOf("p", "li", "tr", "td", "th", "option")

    private val namedEntities = mapOf(
        "amp" to "&",
        "lt" to "<",
        "gt" to ">",
        "quot" to "\"",
        "apos" to "'",
        "nbsp" to "\u00A0",
        "ndash" to "\u2013",
        "mdash" to "\u2014",
        "lsquo" to "\u2018",
        "rsquo" to "\u2019",
        "ldquo" to "\u201C",
        "rdquo" to "\u201D",
        "hellip" to "\u2026",
        "copy" to "\u00A9",
        "reg" to "\u00AE",
        "trade" to "\u2122",
    )

    fun parse(html: String): HtmlElement = HtmlParser(html).parse()

    fun select(root: HtmlElement, selector: String): List<HtmlElement> =
        selectExtended(root, selector).map { it.element }

    fun selectExtended(root: HtmlElement, selector: String): List<HtmlSelection> =
        HtmlSelector.selectExtended(root, selector)

    fun remove(root: HtmlElement, selector: String) {
        val targets = select(root, selector)
        for (el in targets) {
            el.parent?.children?.remove(el)
            el.parent = null
        }
    }

    fun innerText(node: HtmlNode): String = buildString {
        appendInnerText(node, this)
    }

    private fun appendInnerText(node: HtmlNode, sb: StringBuilder) {
        when (node) {
            is HtmlText -> sb.append(node.text)
            is HtmlComment -> Unit
            is HtmlElement -> {
                if (node.tag in rawTextTags) return
                for (child in node.children) {
                    appendInnerText(child, sb)
                }
            }
        }
    }

    fun outerHtml(node: HtmlNode, pretty: Boolean = false): String = buildString {
        if (node is HtmlElement && node.tag == "#document") {
            node.children.forEachIndexed { idx, child ->
                if (pretty && idx > 0) append('\n')
                renderNode(child, this, pretty, 0)
            }
        } else {
            renderNode(node, this, pretty, 0)
        }
    }

    private fun renderNode(node: HtmlNode, sb: StringBuilder, pretty: Boolean, depth: Int) {
        when (node) {
            is HtmlComment -> {
                if (pretty) sb.append("  ".repeat(depth))
                sb.append("<!--").append(node.text).append("-->")
            }
            is HtmlText -> {
                sb.append(escapeText(node.text))
            }
            is HtmlElement -> {
                val pad = if (pretty) "  ".repeat(depth) else ""
                sb.append(pad).append('<').append(node.tag)
                for ((k, v) in node.attrs) {
                    if (v.isEmpty()) {
                        sb.append(' ').append(k)
                    } else {
                        sb.append(' ').append(k).append("=\"").append(escapeAttr(v)).append('"')
                    }
                }
                sb.append('>')
                if (node.tag in voidTags) return

                if (!pretty || node.tag in rawTextTags) {
                    for (child in node.children) {
                        if (child is HtmlText && node.tag in rawTextTags) {
                            sb.append(child.text)
                        } else {
                            renderNode(child, sb, false, 0)
                        }
                    }
                    sb.append("</").append(node.tag).append('>')
                    return
                }

                val hasElementChild = node.children.any { it is HtmlElement && it.tag in blockTags }
                if (!hasElementChild) {
                    for (child in node.children) {
                        renderNode(child, sb, false, 0)
                    }
                    sb.append("</").append(node.tag).append('>')
                    return
                }

                for (child in node.children) {
                    if (child is HtmlText && child.text.isBlank()) continue
                    sb.append('\n')
                    if (child is HtmlText) {
                        sb.append("  ".repeat(depth + 1)).append(escapeText(child.text.trim()))
                    } else {
                        renderNode(child, sb, true, depth + 1)
                    }
                }
                sb.append('\n').append(pad).append("</").append(node.tag).append('>')
            }
        }
    }

    fun resolveUrl(base: String, href: String): String {
        val trimmed = href.trim()
        if (trimmed.isEmpty()) return href
        val lower = trimmed.lowercase()
        if (lower.startsWith("http://") || lower.startsWith("https://") ||
            lower.startsWith("mailto:") || lower.startsWith("tel:") ||
            lower.startsWith("javascript:") || lower.startsWith("data:")
        ) {
            return trimmed
        }
        return try {
            URI(base).resolve(trimmed).toString()
        } catch (_: Exception) {
            href
        }
    }

    private fun escapeText(s: String): String =
        s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

    private fun escapeAttr(s: String): String =
        escapeText(s).replace("\"", "&quot;")

    fun decodeEntities(s: String): String {
        if ('&' !in s) return s
        val sb = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            if (s[i] == '&') {
                val semi = s.indexOf(';', i + 1)
                if (semi in (i + 2)..(i + 12)) {
                    val entity = s.substring(i + 1, semi)
                    val decoded = when {
                        entity.startsWith("#x") || entity.startsWith("#X") ->
                            entity.substring(2).toIntOrNull(16)
                                ?.takeIf { Character.isValidCodePoint(it) }
                                ?.let { String(Character.toChars(it)) }
                        entity.startsWith("#") ->
                            entity.substring(1).toIntOrNull()
                                ?.takeIf { Character.isValidCodePoint(it) }
                                ?.let { String(Character.toChars(it)) }
                        else -> namedEntities[entity]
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

    // -----------------------------------------------------------------------
    // Tolerant HTML Parser
    // -----------------------------------------------------------------------

    private class HtmlParser(private val s: String) {
        private var i = 0
        private val root = HtmlElement("#document")
        private val stack = ArrayList<HtmlElement>().apply { add(root) }

        fun parse(): HtmlElement {
            while (i < s.length) {
                val lt = s.indexOf('<', i)
                if (lt < 0) {
                    appendText(s.substring(i))
                    break
                }
                if (lt > i) {
                    appendText(s.substring(i, lt))
                    i = lt
                }
                when {
                    s.startsWith("<!--", i) -> {
                        val end = s.indexOf("-->", i + 4)
                        val body = if (end < 0) s.substring(i + 4).also { i = s.length }
                        else s.substring(i + 4, end).also { i = end + 3 }
                        stack.last().children.add(HtmlComment(body))
                    }
                    s.startsWith("<!", i) || s.startsWith("<?", i) -> {
                        val end = s.indexOf('>', i + 2)
                        i = if (end < 0) s.length else end + 1
                    }
                    s.startsWith("</", i) -> {
                        parseEndTag()
                    }
                    else -> {
                        parseStartTag()
                    }
                }
            }
            return root
        }

        private fun appendText(raw: String) {
            if (raw.isEmpty()) return
            stack.last().children.add(HtmlText(decodeEntities(raw)))
        }

        private fun parseEndTag() {
            i += 2
            val tag = readTagName().lowercase()
            val gt = s.indexOf('>', i)
            i = if (gt < 0) s.length else gt + 1
            if (tag.isEmpty()) return
            for (idx in stack.lastIndex downTo 1) {
                if (stack[idx].tag == tag) {
                    while (stack.size > idx) stack.removeAt(stack.lastIndex)
                    return
                }
            }
        }

        private fun parseStartTag() {
            i++ // '<'
            if (i >= s.length || !s[i].isLetter()) {
                appendText("<")
                return
            }
            val tag = readTagName().lowercase()
            val attrs = LinkedHashMap<String, String>()
            var selfClosing = false

            while (i < s.length) {
                skipWs()
                if (i >= s.length) break
                if (s.startsWith("/>", i)) {
                    selfClosing = true
                    i += 2
                    break
                }
                if (s[i] == '>') {
                    i++
                    break
                }
                val attrName = readAttrName().lowercase()
                if (attrName.isEmpty()) {
                    i++
                    continue
                }
                skipWs()
                val value = if (i < s.length && s[i] == '=') {
                    i++
                    skipWs()
                    readAttrValue()
                } else {
                    ""
                }
                attrs.putIfAbsent(attrName, value)
            }

            if (tag in implicitCloseSameTag && stack.size > 1) {
                val top = stack.last().tag
                if (top == tag || (tag == "th" && top == "td") || (tag == "td" && top == "th")) {
                    stack.removeAt(stack.lastIndex)
                }
            }

            val parent = stack.last()
            val el = HtmlElement(tag, attrs, parent = parent)
            parent.children.add(el)

            if (selfClosing || tag in voidTags) return

            if (tag in rawTextTags) {
                val closeMatch = findRawClose(tag, i)
                if (closeMatch < 0) {
                    val raw = s.substring(i)
                    if (raw.isNotEmpty()) el.children.add(HtmlText(raw))
                    i = s.length
                } else {
                    val raw = s.substring(i, closeMatch)
                    if (raw.isNotEmpty()) el.children.add(HtmlText(raw))
                    val gt = s.indexOf('>', closeMatch + 2 + tag.length)
                    i = if (gt < 0) s.length else gt + 1
                }
                return
            }

            stack.add(el)
        }

        private fun findRawClose(tag: String, from: Int): Int {
            val needle = "</$tag"
            var idx = from
            while (idx < s.length) {
                val hit = s.indexOf(needle, idx, ignoreCase = true)
                if (hit < 0) return -1
                val after = s.getOrNull(hit + needle.length)
                if (after == null || after == '>' || after.isWhitespace() || after == '/') return hit
                idx = hit + needle.length
            }
            return -1
        }

        private fun skipWs() {
            while (i < s.length && s[i].isWhitespace()) i++
        }

        private fun readTagName(): String {
            val start = i
            while (i < s.length && (s[i].isLetterOrDigit() || s[i] == '-' || s[i] == '_' || s[i] == ':')) i++
            return s.substring(start, i)
        }

        private fun readAttrName(): String {
            val start = i
            while (i < s.length && !s[i].isWhitespace() && s[i] != '=' && s[i] != '>' && s[i] != '/') i++
            return s.substring(start, i)
        }

        private fun readAttrValue(): String {
            if (i >= s.length) return ""
            val q = s[i]
            if (q == '"' || q == '\'') {
                i++
                val start = i
                val end = s.indexOf(q, i)
                val raw = if (end < 0) s.substring(start).also { i = s.length }
                else s.substring(start, end).also { i = end + 1 }
                return decodeEntities(raw)
            }
            val start = i
            while (i < s.length && !s[i].isWhitespace() && s[i] != '>' && !(s[i] == '/' && s.getOrNull(i + 1) == '>')) i++
            return decodeEntities(s.substring(start, i))
        }
    }
}
