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

    fun selectExtended(root: HtmlElement, selector: String): List<HtmlSelection> {
        val branches = SelectorParser.parseList(selector)
        if (branches.isEmpty()) return emptyList()
        val allElements = ArrayList<HtmlElement>()
        collectElements(root, allElements)

        val seen = LinkedHashSet<HtmlElement>()
        val result = ArrayList<HtmlSelection>()
        for (branch in branches) {
            for (el in allElements) {
                if (matchesChain(el, branch.chain)) {
                    if (branch.pseudoAttr != null || branch.pseudoText) {
                        result.add(HtmlSelection(el, branch.pseudoAttr, branch.pseudoText))
                    } else if (seen.add(el)) {
                        result.add(HtmlSelection(el))
                    }
                }
            }
        }
        return result
    }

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

    private fun collectElements(root: HtmlElement, out: MutableList<HtmlElement>) {
        for (child in root.children) {
            if (child is HtmlElement) {
                out.add(child)
                collectElements(child, out)
            }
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

    // -----------------------------------------------------------------------
    // CSS Selector Parser & Matcher
    // -----------------------------------------------------------------------

    private enum class Combinator { DESCENDANT, CHILD, ADJACENT, SIBLING }

    private enum class AttrOp { EXISTS, EQUALS, PREFIX, SUFFIX, CONTAINS, WORD }

    private data class AttrMatcher(val name: String, val op: AttrOp, val value: String, val ignoreCase: Boolean)

    private sealed interface PseudoMatcher {
        data object FirstChild : PseudoMatcher
        data object LastChild : PseudoMatcher
        data class NthChild(val a: Int, val b: Int) : PseudoMatcher
    }

    private data class CompoundSelector(
        var tag: String? = null,
        var id: String? = null,
        val classes: MutableList<String> = ArrayList(),
        val attrs: MutableList<AttrMatcher> = ArrayList(),
        val pseudos: MutableList<PseudoMatcher> = ArrayList(),
    )

    private data class ChainStep(val combinator: Combinator?, val compound: CompoundSelector)

    private data class SelectorBranch(
        val chain: List<ChainStep>,
        val pseudoAttr: String? = null,
        val pseudoText: Boolean = false,
    )

    private fun matchesChain(el: HtmlElement, chain: List<ChainStep>): Boolean {
        if (chain.isEmpty()) return false
        return matchAt(el, chain, chain.lastIndex)
    }

    private fun matchAt(el: HtmlElement, chain: List<ChainStep>, idx: Int): Boolean {
        val step = chain[idx]
        if (!matchesCompound(el, step.compound)) return false
        if (idx == 0) return true
        return when (step.combinator) {
            Combinator.DESCENDANT -> {
                var p = el.parent
                while (p != null && p.tag != "#document") {
                    if (matchAt(p, chain, idx - 1)) return true
                    p = p.parent
                }
                false
            }
            Combinator.CHILD -> {
                val p = el.parent
                p != null && p.tag != "#document" && matchAt(p, chain, idx - 1)
            }
            Combinator.ADJACENT -> {
                val prev = previousElementSibling(el)
                prev != null && matchAt(prev, chain, idx - 1)
            }
            Combinator.SIBLING -> {
                var prev = previousElementSibling(el)
                while (prev != null) {
                    if (matchAt(prev, chain, idx - 1)) return true
                    prev = previousElementSibling(prev)
                }
                false
            }
            null -> true
        }
    }

    private fun previousElementSibling(el: HtmlElement): HtmlElement? {
        val siblings = el.parent?.children ?: return null
        val idx = siblings.indexOf(el)
        if (idx <= 0) return null
        for (k in idx - 1 downTo 0) {
            val s = siblings[k]
            if (s is HtmlElement) return s
        }
        return null
    }

    private fun matchesCompound(el: HtmlElement, sel: CompoundSelector): Boolean {
        if (sel.tag != null && sel.tag != "*" && el.tag != sel.tag) return false
        if (sel.id != null && el.attrs["id"] != sel.id) return false
        if (sel.classes.isNotEmpty()) {
            val elClasses = el.attrs["class"]?.split(Regex("\\s+"))?.filter { it.isNotEmpty() }?.toSet().orEmpty()
            for (cls in sel.classes) {
                if (cls !in elClasses) return false
            }
        }
        for (am in sel.attrs) {
            val actual = el.attrs[am.name] ?: return false
            val ok = when (am.op) {
                AttrOp.EXISTS -> true
                AttrOp.EQUALS -> actual.equals(am.value, ignoreCase = am.ignoreCase)
                AttrOp.PREFIX -> actual.startsWith(am.value, ignoreCase = am.ignoreCase)
                AttrOp.SUFFIX -> actual.endsWith(am.value, ignoreCase = am.ignoreCase)
                AttrOp.CONTAINS -> actual.contains(am.value, ignoreCase = am.ignoreCase)
                AttrOp.WORD -> actual.split(Regex("\\s+")).any { it.equals(am.value, ignoreCase = am.ignoreCase) }
            }
            if (!ok) return false
        }
        for (pm in sel.pseudos) {
            val siblings = el.parent?.children?.filterIsInstance<HtmlElement>() ?: return false
            val index = siblings.indexOf(el) + 1 // 1-based
            if (index <= 0) return false
            val ok = when (pm) {
                PseudoMatcher.FirstChild -> index == 1
                PseudoMatcher.LastChild -> index == siblings.size
                is PseudoMatcher.NthChild -> matchesNth(index, pm.a, pm.b)
            }
            if (!ok) return false
        }
        return true
    }

    private fun matchesNth(index: Int, a: Int, b: Int): Boolean {
        if (a == 0) return index == b
        val diff = index - b
        return diff % a == 0 && diff / a >= 0
    }

    private object SelectorParser {
        fun parseList(raw: String): List<SelectorBranch> {
            val parts = splitTopLevelComma(raw)
            return parts.mapNotNull { part ->
                val trimmed = part.trim()
                if (trimmed.isEmpty()) null else parseBranch(trimmed)
            }
        }

        private fun splitTopLevelComma(s: String): List<String> {
            val result = ArrayList<String>()
            var start = 0
            var parenDepth = 0
            var bracketDepth = 0
            var inSingle = false
            var inDouble = false
            for (i in s.indices) {
                val c = s[i]
                when {
                    inSingle -> if (c == '\'') inSingle = false
                    inDouble -> if (c == '"') inDouble = false
                    c == '\'' -> inSingle = true
                    c == '"' -> inDouble = true
                    c == '(' -> parenDepth++
                    c == ')' -> if (parenDepth > 0) parenDepth--
                    c == '[' -> bracketDepth++
                    c == ']' -> if (bracketDepth > 0) bracketDepth--
                    c == ',' && parenDepth == 0 && bracketDepth == 0 -> {
                        result.add(s.substring(start, i))
                        start = i + 1
                    }
                }
            }
            result.add(s.substring(start))
            return result
        }

        private val pseudoAttrRegex = Regex("""^(.*?)::attr\(\s*([A-Za-z0-9_:\-]+)\s*\)\s*$""", RegexOption.IGNORE_CASE)
        private val pseudoTextRegex = Regex("""^(.*?)::text\s*$""", RegexOption.IGNORE_CASE)

        private fun parseBranch(input: String): SelectorBranch {
            var selector = input
            var pseudoAttr: String? = null
            var pseudoText = false

            val attrMatch = pseudoAttrRegex.matchEntire(selector)
            if (attrMatch != null) {
                selector = attrMatch.groupValues[1].trim()
                pseudoAttr = attrMatch.groupValues[2].lowercase()
            } else {
                val textMatch = pseudoTextRegex.matchEntire(selector)
                if (textMatch != null) {
                    selector = textMatch.groupValues[1].trim()
                    pseudoText = true
                }
            }

            if (selector.isEmpty()) selector = "*"

            val chain = ArrayList<ChainStep>()
            var i = 0
            var pendingCombinator: Combinator? = null

            while (i < selector.length) {
                var sawWs = false
                while (i < selector.length && selector[i].isWhitespace()) {
                    sawWs = true
                    i++
                }
                if (i >= selector.length) break

                when (selector[i]) {
                    '>' -> { pendingCombinator = Combinator.CHILD; i++; continue }
                    '+' -> { pendingCombinator = Combinator.ADJACENT; i++; continue }
                    '~' -> { pendingCombinator = Combinator.SIBLING; i++; continue }
                }

                if (chain.isNotEmpty() && pendingCombinator == null && sawWs) {
                    pendingCombinator = Combinator.DESCENDANT
                }

                val (compound, nextIdx) = parseCompound(selector, i)
                chain.add(ChainStep(if (chain.isEmpty()) null else pendingCombinator ?: Combinator.DESCENDANT, compound))
                pendingCombinator = null
                i = nextIdx
            }

            return SelectorBranch(chain, pseudoAttr, pseudoText)
        }

        private fun parseCompound(s: String, start: Int): Pair<CompoundSelector, Int> {
            val compound = CompoundSelector()
            var i = start
            while (i < s.length) {
                val c = s[i]
                if (c.isWhitespace() || c == '>' || c == '+' || c == '~') break
                when (c) {
                    '*' -> { compound.tag = "*"; i++ }
                    '#' -> {
                        i++
                        val nameStart = i
                        while (i < s.length && isIdentChar(s[i])) i++
                        compound.id = s.substring(nameStart, i)
                    }
                    '.' -> {
                        i++
                        val nameStart = i
                        while (i < s.length && isIdentChar(s[i])) i++
                        compound.classes.add(s.substring(nameStart, i))
                    }
                    '[' -> {
                        val (attr, next) = parseAttr(s, i + 1)
                        if (attr != null) compound.attrs.add(attr)
                        i = next
                    }
                    ':' -> {
                        val (pseudo, next) = parsePseudo(s, i + 1)
                        if (pseudo != null) compound.pseudos.add(pseudo)
                        i = next
                    }
                    else -> {
                        val nameStart = i
                        while (i < s.length && isIdentChar(s[i])) i++
                        if (i == nameStart) {
                            i++
                        } else {
                            compound.tag = s.substring(nameStart, i).lowercase()
                        }
                    }
                }
            }
            return compound to i
        }

        private fun isIdentChar(c: Char): Boolean =
            c.isLetterOrDigit() || c == '-' || c == '_' || c == ':'

        private fun parseAttr(s: String, start: Int): Pair<AttrMatcher?, Int> {
            var i = start
            while (i < s.length && s[i].isWhitespace()) i++
            val nameStart = i
            while (i < s.length && !s[i].isWhitespace() && s[i] !in "]=^$*~") i++
            val name = s.substring(nameStart, i).lowercase()
            while (i < s.length && s[i].isWhitespace()) i++

            if (i >= s.length || s[i] == ']') {
                val end = if (i < s.length) i + 1 else i
                return AttrMatcher(name, AttrOp.EXISTS, "", false) to end
            }

            val op = when {
                s.startsWith("^=", i) -> { i += 2; AttrOp.PREFIX }
                s.startsWith("$=", i) -> { i += 2; AttrOp.SUFFIX }
                s.startsWith("*=", i) -> { i += 2; AttrOp.CONTAINS }
                s.startsWith("~=", i) -> { i += 2; AttrOp.WORD }
                s[i] == '=' -> { i += 1; AttrOp.EQUALS }
                else -> {
                    val close = s.indexOf(']', i)
                    return AttrMatcher(name, AttrOp.EXISTS, "", false) to (if (close < 0) s.length else close + 1)
                }
            }
            while (i < s.length && s[i].isWhitespace()) i++

            val value = if (i < s.length && (s[i] == '"' || s[i] == '\'')) {
                val q = s[i++]
                val vs = i
                val end = s.indexOf(q, i)
                if (end < 0) s.substring(vs).also { i = s.length }
                else s.substring(vs, end).also { i = end + 1 }
            } else {
                val vs = i
                while (i < s.length && !s[i].isWhitespace() && s[i] != ']') i++
                s.substring(vs, i)
            }

            while (i < s.length && s[i].isWhitespace()) i++
            var ignoreCase = false
            if (i < s.length && (s[i] == 'i' || s[i] == 'I') && s.getOrNull(i + 1)?.let { it == ']' || it.isWhitespace() } == true) {
                ignoreCase = true
                i++
            }
            val close = s.indexOf(']', i)
            return AttrMatcher(name, op, value, ignoreCase) to (if (close < 0) s.length else close + 1)
        }

        private fun parsePseudo(s: String, start: Int): Pair<PseudoMatcher?, Int> {
            var i = start
            val nameStart = i
            while (i < s.length && (s[i].isLetterOrDigit() || s[i] == '-')) i++
            val name = s.substring(nameStart, i).lowercase()
            var arg: String? = null
            if (i < s.length && s[i] == '(') {
                val close = s.indexOf(')', i + 1)
                if (close >= 0) {
                    arg = s.substring(i + 1, close).trim()
                    i = close + 1
                } else {
                    i = s.length
                }
            }
            val matcher = when (name) {
                "first-child" -> PseudoMatcher.FirstChild
                "last-child" -> PseudoMatcher.LastChild
                "nth-child" -> arg?.let { parseNth(it) }
                else -> throw app.rho.shell.core.UnsupportedFeatureException("pseudo-class ':$name' is not supported")
            }
            return matcher to i
        }

        private fun parseNth(raw: String): PseudoMatcher.NthChild? {
            val s = raw.lowercase().replace(" ", "")
            return when (s) {
                "odd" -> PseudoMatcher.NthChild(2, 1)
                "even" -> PseudoMatcher.NthChild(2, 0)
                else -> {
                    s.toIntOrNull()?.let { return PseudoMatcher.NthChild(0, it) }
                    val m = Regex("""^([+-]?\d*)n([+-]\d+)?$""").matchEntire(s) ?: return null
                    val aStr = m.groupValues[1]
                    val a = when (aStr) {
                        "", "+" -> 1
                        "-" -> -1
                        else -> aStr.toIntOrNull() ?: return null
                    }
                    val b = m.groupValues[2].takeIf { it.isNotEmpty() }?.toIntOrNull() ?: 0
                    PseudoMatcher.NthChild(a, b)
                }
            }
        }
    }
}
