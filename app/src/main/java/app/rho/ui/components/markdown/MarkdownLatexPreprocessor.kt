package app.rho.ui.components.markdown

internal const val MATH_FENCE_LANGUAGE = "rho-math"

internal val MARKDOWN_FENCE_OPEN_RE = Regex("""^(`{3,}|~{3,})(.*)$""")

/**
 * Streaming-safe preprocessor that converts LaTeX math into structures rendered cleanly by
 * mikepenz/multiplatform-markdown-renderer while leaving fenced/inline code untouched:
 * - Display math (`$$...$$`, `\[...\]`) -> fenced `rho-math` code block
 * - Inline math (`$...$`, `\(...\)`) -> Unicode-rendered math text
 */
internal fun preprocessLatexForMarkdown(raw: String): String {
    if (!raw.contains('$') && !raw.contains("""\[""") && !raw.contains("""\(""")) {
        return raw
    }

    val lines = raw.replace("\r\n", "\n").split("\n")
    val out = ArrayList<String>(lines.size)

    var i = 0
    var activeFenceChar: Char? = null
    var activeFenceLen = 0

    while (i < lines.size) {
        val line = lines[i]
        val trimmed = line.trim()

        if (activeFenceChar != null) {
            out.add(line)
            if (isClosingCodeFence(trimmed, activeFenceChar, activeFenceLen)) {
                activeFenceChar = null
                activeFenceLen = 0
            }
            i++
            continue
        }

        val fenceMatch = MARKDOWN_FENCE_OPEN_RE.matchEntire(trimmed)
        if (fenceMatch != null) {
            val fence = fenceMatch.groupValues[1]
            val info = fenceMatch.groupValues[2]
            val fenceCh = fence[0]
            if (fenceCh == '~' || !info.contains('`')) {
                activeFenceChar = fenceCh
                activeFenceLen = fence.length
                out.add(line)
                i++
                continue
            }
        }

        // Display math: $$ ... $$
        if (trimmed.startsWith("$$")) {
            val afterOpen = trimmed.removePrefix("$$")
            val mathBody: String
            if (afterOpen.trimEnd().endsWith("$$") && afterOpen.trimEnd().length >= 2) {
                mathBody = afterOpen.trimEnd().removeSuffix("$$").trim()
                i++
            } else {
                val buf = ArrayList<String>()
                if (afterOpen.isNotBlank()) buf.add(afterOpen)
                i++
                while (i < lines.size && !lines[i].trimEnd().endsWith("$$")) {
                    buf.add(lines[i])
                    i++
                }
                if (i < lines.size) {
                    val endPart = lines[i].trimEnd().removeSuffix("$$")
                    if (endPart.isNotBlank()) buf.add(endPart)
                    i++
                }
                mathBody = buf.joinToString("\n").trim()
            }
            appendMathFence(out, mathBody)
            continue
        }

        // Display math: \[ ... \]
        if (trimmed.startsWith("""\[""")) {
            val afterOpen = trimmed.removePrefix("""\[""")
            val mathBody: String
            if (afterOpen.trimEnd().endsWith("""\]""")) {
                mathBody = afterOpen.trimEnd().removeSuffix("""\]""").trim()
                i++
            } else {
                val buf = ArrayList<String>()
                if (afterOpen.isNotBlank()) buf.add(afterOpen)
                i++
                while (i < lines.size && !lines[i].trimEnd().endsWith("""\]""")) {
                    buf.add(lines[i])
                    i++
                }
                if (i < lines.size) {
                    val endPart = lines[i].trimEnd().removeSuffix("""\]""")
                    if (endPart.isNotBlank()) buf.add(endPart)
                    i++
                }
                mathBody = buf.joinToString("\n").trim()
            }
            appendMathFence(out, mathBody)
            continue
        }

        val isTableRow = trimmed.startsWith("|") && trimmed.endsWith("|")
        out.add(replaceInlineLatex(line, escapePipes = isTableRow))
        i++
    }

    return out.joinToString("\n")
}

internal fun isClosingCodeFence(trimmed: String, fenceChar: Char, openLen: Int): Boolean {
    if (trimmed.length < openLen) return false
    var count = 0
    while (count < trimmed.length && trimmed[count] == fenceChar) count++
    return count >= openLen && count == trimmed.length
}

private fun appendMathFence(out: MutableList<String>, mathBody: String) {
    val fence = chooseFence(mathBody)
    out.add("$fence$MATH_FENCE_LANGUAGE")
    if (mathBody.isNotEmpty()) {
        out.add(mathBody)
    }
    out.add(fence)
}

private fun chooseFence(body: String): String {
    var maxRun = 0
    var current = 0
    for (ch in body) {
        if (ch == '`') {
            current++
            if (current > maxRun) maxRun = current
        } else {
            current = 0
        }
    }
    return "`".repeat(maxOf(3, maxRun + 1))
}

private fun replaceInlineLatex(line: String, escapePipes: Boolean): String {
    if (!line.contains('$') && !line.contains("""\(""")) return line
    val sb = StringBuilder(line.length)
    var i = 0
    while (i < line.length) {
        val ch = line[i]
        // Preserve inline code spans verbatim (supporting multi-backtick delimiters).
        if (ch == '`') {
            var tickLen = 0
            while (i + tickLen < line.length && line[i + tickLen] == '`') tickLen++
            val delim = line.substring(i, i + tickLen)
            val close = findClosingBackticks(line, i + tickLen, tickLen)
            if (close >= 0) {
                sb.append(line, i, close + tickLen)
                i = close + tickLen
            } else {
                sb.append(delim)
                i += tickLen
            }
            continue
        }

        // Inline math: \( ... \)
        if (ch == '\\' && i + 1 < line.length && line[i + 1] == '(') {
            val end = line.indexOf("""\)""", i + 2)
            if (end > i + 2) {
                val rendered = renderLatexToUnicode(line.substring(i + 2, end))
                sb.append(if (escapePipes) rendered.replace("|", """\|""") else rendered)
                i = end + 2
                continue
            }
        }

        // Inline math: $ ... $ (avoids currency like "$100" or "$$")
        if (ch == '$' && (i == 0 || line[i - 1] != '\\') && i + 1 < line.length && line[i + 1] != '$') {
            val end = findClosingInlineDollar(line, i + 1)
            if (end > i + 1) {
                val rendered = renderLatexToUnicode(line.substring(i + 1, end))
                sb.append(if (escapePipes) rendered.replace("|", """\|""") else rendered)
                i = end + 1
                continue
            }
        }

        sb.append(ch)
        i++
    }
    return sb.toString()
}

private fun findClosingBackticks(text: String, start: Int, tickLen: Int): Int {
    var i = start
    while (i <= text.length - tickLen) {
        if (text[i] == '`') {
            var run = 0
            while (i + run < text.length && text[i + run] == '`') run++
            if (run == tickLen) return i
            i += run
        } else {
            i++
        }
    }
    return -1
}

private fun findClosingInlineDollar(text: String, start: Int): Int {
    if (start >= text.length || text[start].isWhitespace()) return -1
    var i = start
    while (i < text.length) {
        val ch = text[i]
        if (ch == '`' && text[i - 1] != '\\') {
            // Do not match inline math across inline code delimiters.
            return -1
        }
        if (ch == '$') {
            val prev = text[i - 1]
            if (prev == '\\') {
                i++
                continue
            }
            if (prev.isWhitespace()) {
                // Bare " $" starts a new currency/math token rather than closing this span.
                return -1
            }
            val nextIsDigit = i + 1 < text.length && text[i + 1].isDigit()
            if (!nextIsDigit) {
                return i
            }
        }
        i++
    }
    return -1
}
