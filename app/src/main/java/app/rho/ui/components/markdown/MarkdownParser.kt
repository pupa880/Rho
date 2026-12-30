package app.rho.ui.components.markdown

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.BaselineShift
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.sp

enum class TableColumnAlign { START, CENTER, END }

internal sealed interface MdBlock {
    data class Heading(val level: Int, val text: String) : MdBlock
    data class Paragraph(val text: String) : MdBlock
    data class CodeBlock(val language: String, val code: String, val isClosed: Boolean = true) : MdBlock
    data class MathBlock(val latex: String) : MdBlock
    data class BlockQuote(val text: String) : MdBlock
    data class ListItem(val marker: String, val text: String, val indent: Int) : MdBlock
    data class Table(val rows: List<List<String>>, val alignments: List<TableColumnAlign>) : MdBlock
    data object Divider : MdBlock
}

private val MD_HR_RE = Regex("""^([-*_])(\s*\1){2,}$""")
private val MD_HEADING_RE = Regex("""^(#{1,6})\s+(.*)$""")
private val MD_TABLE_SEP_CELL_RE = Regex("""^:?-{1,}:?$""")
private val MD_BULLET_RE = Regex("""^(\s*)[-*+]\s+(.*)$""")
private val MD_NUM_LIST_RE = Regex("""^(\s*)(\d+\.)\s+(.*)$""")
private val MD_FENCE_OPEN_RE = Regex("""^(`{3,})(.*)$""")
private val MD_AUTO_URL_RE = Regex("""https?://[^\s<>]+""", RegexOption.IGNORE_CASE)

internal fun sanitizeHttpUrl(raw: String): String? {
    val trimmed = raw.trim()
    if (trimmed.isEmpty() || trimmed.any { it.isWhitespace() }) return null
    val hasScheme = trimmed.startsWith("https://", ignoreCase = true) ||
        trimmed.startsWith("http://", ignoreCase = true)
    if (!hasScheme) return null
    val schemeEnd = trimmed.indexOf("://") + 3
    return if (trimmed.length > schemeEnd) trimmed else null
}

private fun trimTrailingUrlPunctuation(raw: String): String {
    var end = raw.length
    while (end > 0) {
        val ch = raw[end - 1]
        when {
            ch in ".,;:!?'\"<>，。；：！？、》」』】" -> end--
            ch == ')' -> {
                val slice = raw.substring(0, end)
                if (slice.count { it == ')' } > slice.count { it == '(' }) end-- else break
            }
            ch == ']' -> {
                val slice = raw.substring(0, end)
                if (slice.count { it == ']' } > slice.count { it == '[' }) end-- else break
            }
            else -> break
        }
    }
    return raw.substring(0, end)
}

internal fun splitTableRow(line: String): List<String> {
    var trimmed = line.trim()
    if (trimmed.startsWith("|")) {
        trimmed = trimmed.substring(1)
    }
    if (trimmed.endsWith("|") && !isEscaped(trimmed, trimmed.lastIndex)) {
        trimmed = trimmed.substring(0, trimmed.length - 1)
    }

    val cells = ArrayList<String>()
    val current = StringBuilder()
    var inCode = false
    var i = 0
    while (i < trimmed.length) {
        val ch = trimmed[i]
        when {
            ch == '\\' && i + 1 < trimmed.length && trimmed[i + 1] == '|' -> {
                current.append('|')
                i += 2
            }
            ch == '`' && !isEscaped(trimmed, i) -> {
                inCode = !inCode
                current.append(ch)
                i++
            }
            ch == '|' && !inCode -> {
                cells.add(current.toString().trim())
                current.setLength(0)
                i++
            }
            else -> {
                current.append(ch)
                i++
            }
        }
    }
    cells.add(current.toString().trim())
    return cells
}

private fun isEscaped(text: String, index: Int): Boolean {
    var backslashes = 0
    var i = index - 1
    while (i >= 0 && text[i] == '\\') {
        backslashes++
        i--
    }
    return backslashes % 2 == 1
}

internal fun parseTableSeparator(line: String): List<TableColumnAlign>? {
    val trimmed = line.trim()
    if (!trimmed.startsWith("|") || !trimmed.endsWith("|")) return null
    val cells = splitTableRow(trimmed)
    if (cells.isEmpty()) return null
    val alignments = ArrayList<TableColumnAlign>(cells.size)
    for (cell in cells) {
        if (!MD_TABLE_SEP_CELL_RE.matches(cell)) return null
        val left = cell.startsWith(":")
        val right = cell.endsWith(":")
        alignments.add(
            when {
                left && right -> TableColumnAlign.CENTER
                right -> TableColumnAlign.END
                else -> TableColumnAlign.START
            }
        )
    }
    return alignments
}

private fun isClosingFence(line: String, openFenceLen: Int): Boolean {
    val trimmed = line.trim()
    if (trimmed.length < openFenceLen) return false
    var backticks = 0
    while (backticks < trimmed.length && trimmed[backticks] == '`') {
        backticks++
    }
    if (backticks < openFenceLen) return false
    // A valid CommonMark closing fence contains only backticks and optional trailing whitespace.
    return backticks == trimmed.length
}

internal fun parseMarkdownBlocks(raw: String): List<MdBlock> {
    val lines = raw.replace("\r\n", "\n").split("\n")
    val blocks = ArrayList<MdBlock>()
    val paraBuffer = ArrayList<String>()

    fun flushPara() {
        if (paraBuffer.isNotEmpty()) {
            blocks.add(MdBlock.Paragraph(paraBuffer.joinToString("\n")))
            paraBuffer.clear()
        }
    }

    var i = 0
    while (i < lines.size) {
        val line = lines[i]
        val trimmed = line.trim()

        // Fenced code block (supports 3+ backticks so nested ``` markdown examples stay intact)
        val fenceMatch = MD_FENCE_OPEN_RE.matchEntire(trimmed)
        if (fenceMatch != null) {
            val openFenceLen = fenceMatch.groupValues[1].length
            val infoStr = fenceMatch.groupValues[2].trim()
            if (!infoStr.contains('`')) {
                flushPara()
                val codeLines = ArrayList<String>()
                i++
                while (i < lines.size && !isClosingFence(lines[i], openFenceLen)) {
                    codeLines.add(lines[i])
                    i++
                }
                val isClosed = i < lines.size
                blocks.add(MdBlock.CodeBlock(infoStr, codeLines.joinToString("\n"), isClosed = isClosed))
                i++
                continue
            }
        }

        // Display math: $$ ... $$
        if (trimmed.startsWith("$$")) {
            flushPara()
            val afterOpen = trimmed.removePrefix("$$")
            if (afterOpen.trimEnd().endsWith("$$") && afterOpen.length >= 2) {
                blocks.add(MdBlock.MathBlock(afterOpen.trimEnd().removeSuffix("$$").trim()))
                i++
                continue
            }
            val mathLines = ArrayList<String>()
            if (afterOpen.isNotBlank()) mathLines.add(afterOpen)
            i++
            while (i < lines.size && !lines[i].trim().endsWith("$$")) {
                mathLines.add(lines[i])
                i++
            }
            if (i < lines.size) {
                val endPart = lines[i].trim().removeSuffix("$$")
                if (endPart.isNotBlank()) mathLines.add(endPart)
            }
            blocks.add(MdBlock.MathBlock(mathLines.joinToString("\n").trim()))
            i++
            continue
        }

        // Display math: \[ ... \]
        if (trimmed.startsWith("\\[")) {
            flushPara()
            val afterOpen = trimmed.removePrefix("\\[")
            if (afterOpen.trimEnd().endsWith("\\]")) {
                blocks.add(MdBlock.MathBlock(afterOpen.trimEnd().removeSuffix("\\]").trim()))
                i++
                continue
            }
            val mathLines = ArrayList<String>()
            if (afterOpen.isNotBlank()) mathLines.add(afterOpen)
            i++
            while (i < lines.size && !lines[i].trim().endsWith("\\]")) {
                mathLines.add(lines[i])
                i++
            }
            if (i < lines.size) {
                val endPart = lines[i].trim().removeSuffix("\\]")
                if (endPart.isNotBlank()) mathLines.add(endPart)
            }
            blocks.add(MdBlock.MathBlock(mathLines.joinToString("\n").trim()))
            i++
            continue
        }

        if (trimmed.isEmpty()) {
            flushPara()
            i++
            continue
        }

        if (MD_HR_RE.matches(trimmed)) {
            flushPara()
            blocks.add(MdBlock.Divider)
            i++
            continue
        }

        val headingMatch = MD_HEADING_RE.matchEntire(trimmed)
        if (headingMatch != null) {
            flushPara()
            blocks.add(MdBlock.Heading(headingMatch.groupValues[1].length, headingMatch.groupValues[2]))
            i++
            continue
        }

        if (trimmed.startsWith(">")) {
            flushPara()
            val quoteLines = ArrayList<String>()
            while (i < lines.size && lines[i].trim().startsWith(">")) {
                quoteLines.add(lines[i].trim().removePrefix(">").trimStart())
                i++
            }
            blocks.add(MdBlock.BlockQuote(quoteLines.joinToString("\n")))
            continue
        }

        if (trimmed.startsWith("|") && trimmed.endsWith("|") && i + 1 < lines.size) {
            val sepAlignments = parseTableSeparator(lines[i + 1])
            if (sepAlignments != null) {
                flushPara()
                val rawRows = ArrayList<List<String>>()
                rawRows.add(splitTableRow(trimmed))
                i += 2
                while (i < lines.size) {
                    val rowTrimmed = lines[i].trim()
                    if (rowTrimmed.startsWith("|") && rowTrimmed.endsWith("|")) {
                        rawRows.add(splitTableRow(rowTrimmed))
                        i++
                    } else {
                        break
                    }
                }
                val colCount = maxOf(sepAlignments.size, rawRows.maxOfOrNull { it.size } ?: 0)
                val normalizedRows = rawRows.map { row ->
                    if (row.size == colCount) row else List(colCount) { c -> row.getOrElse(c) { "" } }
                }
                val normalizedAligns = List(colCount) { c ->
                    sepAlignments.getOrElse(c) { TableColumnAlign.START }
                }
                blocks.add(MdBlock.Table(normalizedRows, normalizedAligns))
                continue
            }
        }

        val bulletMatch = MD_BULLET_RE.matchEntire(line)
        if (bulletMatch != null) {
            flushPara()
            blocks.add(MdBlock.ListItem("•", bulletMatch.groupValues[2], bulletMatch.groupValues[1].length / 2))
            i++
            continue
        }
        val numMatch = MD_NUM_LIST_RE.matchEntire(line)
        if (numMatch != null) {
            flushPara()
            blocks.add(MdBlock.ListItem(numMatch.groupValues[2], numMatch.groupValues[3], numMatch.groupValues[1].length / 2))
            i++
            continue
        }

        paraBuffer.add(line)
        i++
    }
    flushPara()
    return blocks
}

internal fun parseInlineMarkdown(
    text: String,
    codeBg: Color,
    linkColor: Color,
    mutedColor: Color,
    onLinkClick: ((String) -> Unit)? = null,
    codeColor: Color = Color.Unspecified,
): AnnotatedString = buildAnnotatedString {
    var i = 0
    while (i < text.length) {
        when {
            text[i] == '`' -> {
                val end = text.indexOf('`', i + 1)
                if (end > i) {
                    pushStyle(
                        SpanStyle(
                            fontFamily = FontFamily.Monospace,
                            color = codeColor,
                            background = codeBg,
                            fontSize = 14.sp,
                        ),
                    )
                    append(text.substring(i + 1, end))
                    pop()
                    i = end + 1
                } else {
                    append(text[i++])
                }
            }

            text.startsWith("\\(", i) -> {
                val end = text.indexOf("\\)", i + 2)
                if (end > i) {
                    appendMathSpan(text.substring(i + 2, end), codeBg)
                    i = end + 2
                } else {
                    append(text[i++])
                }
            }

            text[i] == '$' && (i + 1 < text.length && text[i + 1] != '$') -> {
                val end = findClosingDollar(text, i + 1)
                if (end > i + 1) {
                    appendMathSpan(text.substring(i + 1, end), codeBg)
                    i = end + 1
                } else {
                    append(text[i++])
                }
            }

            text.startsWith("**", i) -> {
                val end = text.indexOf("**", i + 2)
                if (end > i) {
                    pushStyle(SpanStyle(fontWeight = FontWeight.Bold))
                    append(parseInlineMarkdown(text.substring(i + 2, end), codeBg, linkColor, mutedColor, onLinkClick, codeColor))
                    pop()
                    i = end + 2
                } else {
                    append("**")
                    i += 2
                }
            }

            text.startsWith("~~", i) -> {
                val end = text.indexOf("~~", i + 2)
                if (end > i) {
                    pushStyle(SpanStyle(textDecoration = TextDecoration.LineThrough, color = mutedColor))
                    append(text.substring(i + 2, end))
                    pop()
                    i = end + 2
                } else {
                    append("~~")
                    i += 2
                }
            }

            text[i] == '*' && !text.startsWith("**", i) -> {
                val end = text.indexOf('*', i + 1)
                if (end > i) {
                    pushStyle(SpanStyle(fontStyle = FontStyle.Italic))
                    append(text.substring(i + 1, end))
                    pop()
                    i = end + 1
                } else {
                    append(text[i++])
                }
            }

            text[i] == '[' -> {
                val closeBracket = text.indexOf(']', i + 1)
                if (closeBracket > i && closeBracket + 1 < text.length && text[closeBracket + 1] == '(') {
                    val closeParen = text.indexOf(')', closeBracket + 2)
                    if (closeParen > closeBracket) {
                        val label = text.substring(i + 1, closeBracket)
                        val rawUrl = text.substring(closeBracket + 2, closeParen)
                        appendLink(label, rawUrl, linkColor, onLinkClick)
                        i = closeParen + 1
                        continue
                    }
                }
                append(text[i++])
            }

            (text[i] == 'h' || text[i] == 'H') &&
                (i == 0 || !text[i - 1].isLetterOrDigit()) &&
                (text.startsWith("https://", i, ignoreCase = true) || text.startsWith("http://", i, ignoreCase = true)) -> {
                val match = MD_AUTO_URL_RE.matchAt(text, i)
                val url = match?.value?.let(::trimTrailingUrlPunctuation)
                if (url != null && sanitizeHttpUrl(url) != null) {
                    appendLink(url, url, linkColor, onLinkClick)
                    i += url.length
                } else {
                    append(text[i++])
                }
            }

            else -> append(text[i++])
        }
    }
}

private fun AnnotatedString.Builder.appendLink(
    label: String,
    rawUrl: String,
    linkColor: Color,
    onLinkClick: ((String) -> Unit)?,
) {
    val safeUrl = sanitizeHttpUrl(rawUrl)
    if (safeUrl != null) {
        val linkStyle = TextLinkStyles(
            style = SpanStyle(color = linkColor, textDecoration = TextDecoration.Underline),
        )
        pushLink(
            LinkAnnotation.Url(
                url = safeUrl,
                styles = linkStyle,
                linkInteractionListener = onLinkClick?.let { handler -> { _ -> handler(safeUrl) } },
            ),
        )
        append(label)
        pop()
    } else {
        pushStyle(SpanStyle(color = linkColor, textDecoration = TextDecoration.Underline))
        append(label)
        pop()
    }
}

private fun AnnotatedString.Builder.appendMathSpan(latex: String, bg: Color) {
    val rendered = renderLatexToUnicode(latex)
    pushStyle(
        SpanStyle(
            fontFamily = FontFamily.Serif,
            fontStyle = FontStyle.Italic,
            background = bg.copy(alpha = 0.45f),
            baselineShift = BaselineShift.None,
        )
    )
    append(rendered)
    pop()
}

private fun findClosingDollar(text: String, start: Int): Int {
    if (start >= text.length || text[start].isWhitespace()) return -1
    var i = start
    while (i < text.length) {
        if (text[i] == '\n') return -1
        if (text[i] == '$' && text[i - 1] != '\\' && !text[i - 1].isWhitespace()) return i
        i++
    }
    return -1
}
