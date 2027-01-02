package app.rho.ui.components.markdown

import app.rho.core.protocol.widget.WIDGET_FENCE_LANGUAGE
import app.rho.core.protocol.widget.parseWidgetFenceMeta
import org.intellij.markdown.MarkdownElementTypes
import org.intellij.markdown.MarkdownTokenTypes

private val REF_LINK_DEF_RE = Regex("""^\s{0,3}\[[^\]\r\n]+\]:\s+\S+.*$""")

internal sealed interface MarkdownRenderChunk {
    data class Prose(val markdown: String) : MarkdownRenderChunk
    data class ImageBlock(
        val url: String,
        val alt: String,
        val referer: String? = null,
    ) : MarkdownRenderChunk
    data class LatexBlock(
        val code: String,
        val languageLabel: String,
        val isClosed: Boolean,
    ) : MarkdownRenderChunk
    data class SvgBlock(
        val code: String,
        val isClosed: Boolean,
    ) : MarkdownRenderChunk
    data class WidgetBlock(
        val code: String,
        val title: String,
        val heightHintDp: Int?,
        val isClosed: Boolean,
    ) : MarkdownRenderChunk
    data class CodeBlock(
        val language: String,
        val code: String,
        val isClosed: Boolean,
    ) : MarkdownRenderChunk
}

private val CHUNK_CACHE = object : LinkedHashMap<String, List<MarkdownRenderChunk>>(128, 0.75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<MarkdownRenderChunk>>?): Boolean =
        size > 128
}

/**
 * Splits a markdown message into top-level virtualizable chunks for `LazyColumn` so long
 * responses with many LaTeX formulas, code blocks, or paragraphs compose and render
 * progressively on demand instead of all at once in a single giant list item.
 */
internal fun splitMarkdownIntoRenderChunks(
    raw: String,
    useCache: Boolean = true,
): List<MarkdownRenderChunk> {
    if (raw.isEmpty()) return emptyList()
    if (useCache) {
        synchronized(CHUNK_CACHE) { CHUNK_CACHE[raw] }?.let { return it }
    }

    val normalized = raw.replace("\r\n", "\n")
    val lines = normalized.split("\n")

    // Collect top-level reference-style link definitions outside code fences so split prose
    // chunks can still resolve `[text][ref]` links if a message uses them.
    val refLinkDefs = collectTopLevelRefLinkDefs(lines)
    var parsedRefLinks: MarkdownReferenceLinks? = null
    fun getRefLinks(): MarkdownReferenceLinks? {
        if (refLinkDefs.isEmpty()) return null
        parsedRefLinks?.let { return it }
        val root = RHO_MARKDOWN_PARSER.buildMarkdownTreeFromString(refLinkDefs as CharSequence)
        return markdownReferenceLinks(refLinkDefs, root).also { parsedRefLinks = it }
    }

    val chunks = ArrayList<MarkdownRenderChunk>()
    val proseBuf = ArrayList<String>()

    fun flushProse() {
        if (proseBuf.isEmpty()) return
        val trimmedLines = proseBuf.dropLastWhile { it.isBlank() }
        proseBuf.clear()
        if (trimmedLines.isEmpty()) return
        val text = trimmedLines.joinToString("\n")
        if (text.isBlank()) return
        // Pure reference-link-definition chunks render no visible blocks; their definitions
        // are already collected in `refLinkDefs` and appended to visible chunks.
        if (trimmedLines.all { it.isBlank() || REF_LINK_DEF_RE.matches(it) }) return
        val withRefs = if (refLinkDefs.isEmpty() || text.contains(refLinkDefs)) {
            text
        } else {
            "$text\n\n$refLinkDefs"
        }
        chunks.add(MarkdownRenderChunk.Prose(withRefs))
    }

    var i = 0
    while (i < lines.size) {
        val line = lines[i]
        val trimmed = line.trim()

        // 1. Fenced code block (``` or ~~~)
        val fenceMatch = MARKDOWN_FENCE_OPEN_RE.matchEntire(trimmed)
        if (fenceMatch != null) {
            val fence = fenceMatch.groupValues[1]
            val info = fenceMatch.groupValues[2]
            val fenceCh = fence[0]
            if (fenceCh == '~' || !info.contains('`')) {
                flushProse()
                val rawLang = info.trim().substringBefore(' ').substringBefore('\t')
                val langLower = rawLang.lowercase()
                val codeLines = ArrayList<String>()
                var isClosed = false
                i++
                while (i < lines.size) {
                    val curTrimmed = lines[i].trim()
                    if (isClosingCodeFence(curTrimmed, fenceCh, fence.length)) {
                        isClosed = true
                        i++
                        break
                    }
                    codeLines.add(lines[i])
                    i++
                }
                val code = codeLines.joinToString("\n")
                chunks.add(classifyCodeFenceChunk(info, rawLang, langLower, code, isClosed))
                continue
            }
        }

        // 2. Display math: $$ ... $$
        if (trimmed.startsWith("$$")) {
            flushProse()
            val afterOpen = trimmed.removePrefix("$$")
            val mathBody: String
            val isClosed: Boolean
            if (afterOpen.trimEnd().endsWith("$$") && afterOpen.trimEnd().length >= 2) {
                mathBody = afterOpen.trimEnd().removeSuffix("$$").trim()
                isClosed = true
                i++
            } else {
                val buf = ArrayList<String>()
                if (afterOpen.isNotBlank()) buf.add(afterOpen)
                i++
                var foundClose = false
                while (i < lines.size) {
                    if (lines[i].trimEnd().endsWith("$$")) {
                        val endPart = lines[i].trimEnd().removeSuffix("$$")
                        if (endPart.isNotBlank()) buf.add(endPart)
                        foundClose = true
                        i++
                        break
                    }
                    buf.add(lines[i])
                    i++
                }
                mathBody = buf.joinToString("\n").trim()
                isClosed = foundClose
            }
            chunks.add(
                MarkdownRenderChunk.LatexBlock(
                    code = mathBody,
                    languageLabel = "latex",
                    isClosed = isClosed,
                )
            )
            continue
        }

        // 3. Display math: \[ ... \]
        if (trimmed.startsWith("""\[""")) {
            flushProse()
            val afterOpen = trimmed.removePrefix("""\[""")
            val mathBody: String
            val isClosed: Boolean
            if (afterOpen.trimEnd().endsWith("""\]""")) {
                mathBody = afterOpen.trimEnd().removeSuffix("""\]""").trim()
                isClosed = true
                i++
            } else {
                val buf = ArrayList<String>()
                if (afterOpen.isNotBlank()) buf.add(afterOpen)
                i++
                var foundClose = false
                while (i < lines.size) {
                    if (lines[i].trimEnd().endsWith("""\]""")) {
                        val endPart = lines[i].trimEnd().removeSuffix("""\]""")
                        if (endPart.isNotBlank()) buf.add(endPart)
                        foundClose = true
                        i++
                        break
                    }
                    buf.add(lines[i])
                    i++
                }
                mathBody = buf.joinToString("\n").trim()
                isClosed = foundClose
            }
            chunks.add(
                MarkdownRenderChunk.LatexBlock(
                    code = mathBody,
                    languageLabel = "latex",
                    isClosed = isClosed,
                )
            )
            continue
        }

        // 4. Standalone top-level image / workspace media line (`![alt](url)` or `![alt][ref]`).
        // Virtualized as its own LazyColumn item so responses with dozens of images only compose,
        // fetch, and decode images near the viewport while keeping consecutive prose blocks
        // merged for cross-block text selection.
        val imageTarget = tryParseStandaloneImageLine(
            line = line,
            hasActiveProseLine = proseBuf.lastOrNull()?.isNotBlank() == true,
            refLinksProvider = ::getRefLinks,
        )
        if (imageTarget != null) {
            flushProse()
            chunks.add(
                MarkdownRenderChunk.ImageBlock(
                    url = imageTarget.url,
                    alt = imageTarget.alt,
                    referer = imageTarget.referer,
                ),
            )
            i++
            continue
        }

        // 5. Keep consecutive prose blocks (paragraphs, headings, lists, quotes, tables, dividers)
        // in a single chunk so SelectionContainer allows cross-block text selection and copy in
        // both main chat and agent IM bubbles. Only split at code/math/svg/widget/image boundaries.
        if (trimmed.isEmpty() && proseBuf.isEmpty()) {
            i++
            continue
        }

        proseBuf.add(line)
        i++
    }

    flushProse()

    if (useCache) {
        synchronized(CHUNK_CACHE) { CHUNK_CACHE[raw] = chunks }
    }
    return chunks
}

private fun classifyCodeFenceChunk(
    info: String,
    rawLang: String,
    langLower: String,
    code: String,
    isClosed: Boolean,
): MarkdownRenderChunk = when {
    langLower == WIDGET_FENCE_LANGUAGE -> {
        val meta = parseWidgetFenceMeta(info)
        MarkdownRenderChunk.WidgetBlock(
            code = code,
            title = meta.title,
            heightHintDp = meta.heightHintDp,
            isClosed = isClosed,
        )
    }

    langLower == MATH_FENCE_LANGUAGE ||
        langLower == "latex" ||
        langLower == "tex" ||
        langLower == "math" -> MarkdownRenderChunk.LatexBlock(
        code = code,
        languageLabel = if (langLower == MATH_FENCE_LANGUAGE) "latex" else langLower,
        isClosed = isClosed,
    )

    langLower == "svg" ||
        (langLower == "xml" && code.trimStart().startsWith("<svg", ignoreCase = true)) ->
        MarkdownRenderChunk.SvgBlock(
            code = code,
            isClosed = isClosed,
        )

    else -> MarkdownRenderChunk.CodeBlock(
        language = rawLang,
        code = code,
        isClosed = isClosed,
    )
}

private fun collectTopLevelRefLinkDefs(lines: List<String>): String {
    var activeFenceChar: Char? = null
    var activeFenceLen = 0
    val defs = ArrayList<String>()
    for (line in lines) {
        val trimmed = line.trim()
        if (activeFenceChar != null) {
            if (isClosingCodeFence(trimmed, activeFenceChar, activeFenceLen)) {
                activeFenceChar = null
                activeFenceLen = 0
            }
            continue
        }
        val m = MARKDOWN_FENCE_OPEN_RE.matchEntire(trimmed)
        if (m != null) {
            val fence = m.groupValues[1]
            val info = m.groupValues[2]
            if (fence[0] == '~' || !info.contains('`')) {
                activeFenceChar = fence[0]
                activeFenceLen = fence.length
                continue
            }
        }
        if (REF_LINK_DEF_RE.matches(line)) {
            defs.add(line)
        }
    }
    return if (defs.isEmpty()) "" else defs.joinToString("\n")
}

private val EMPTY_IMAGE_REF_LINKS = MarkdownReferenceLinks()

private fun tryParseStandaloneImageLine(
    line: String,
    hasActiveProseLine: Boolean,
    refLinksProvider: () -> MarkdownReferenceLinks?,
): MarkdownImageTarget? {
    var leadingSpaces = 0
    while (leadingSpaces < line.length && line[leadingSpaces] == ' ') leadingSpaces++
    if (leadingSpaces > 3 || leadingSpaces >= line.length) return null
    if (line[leadingSpaces] == '\t') return null
    // Indented continuation line inside an active list item / paragraph stays in prose.
    if (leadingSpaces > 0 && hasActiveProseLine) return null

    val trimmed = line.substring(leadingSpaces).trimEnd()
    if (!trimmed.startsWith("![")) return null
    val endsWithParen = trimmed.endsWith(')')
    val endsWithBracket = trimmed.endsWith(']')
    if (!endsWithParen && !endsWithBracket) return null

    val tree = RHO_MARKDOWN_PARSER.buildMarkdownTreeFromString(trimmed as CharSequence)
    var singleParagraph: org.intellij.markdown.ast.ASTNode? = null
    for (child in tree.children) {
        val type = child.type
        if (type == MarkdownTokenTypes.EOL || type == MarkdownTokenTypes.WHITE_SPACE) continue
        if (singleParagraph != null || type != MarkdownElementTypes.PARAGRAPH) return null
        singleParagraph = child
    }
    val paragraph = singleParagraph ?: return null
    val imageNode = standaloneImageNode(paragraph) ?: return null
    val refLinks = if (endsWithBracket) {
        refLinksProvider() ?: EMPTY_IMAGE_REF_LINKS
    } else {
        EMPTY_IMAGE_REF_LINKS
    }
    return extractMarkdownImageTarget(trimmed, imageNode, refLinks)
}
