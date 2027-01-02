package app.rho.ui.components

import androidx.compose.foundation.text.input.OutputTransformation
import androidx.compose.foundation.text.input.TextFieldBuffer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.sp
import app.rho.core.model.ContentBlock
import java.util.UUID

/**
 * Sentinel character occupying a single index in [TextFieldValue.text] for each inline quote block.
 * Backspace / Delete removes the single placeholder char so the entire quote deletes atomically.
 */
const val QUOTE_PLACEHOLDER_CHAR: Char = '\uFFFC'

data class ComposerQuote(
    val id: String = UUID.randomUUID().toString(),
    val text: String,
)

data class QuoteVisualSpan(
    val quoteId: String,
    val transformedStart: Int,
    val transformedEnd: Int,
)

data class ComposerChangeResult(
    val value: TextFieldValue,
    val quotes: List<ComposerQuote>,
)

interface QuoteOffsetMapping {
    fun originalToTransformed(offset: Int): Int
    fun transformedToOriginal(offset: Int): Int

    companion object {
        val Identity: QuoteOffsetMapping = object : QuoteOffsetMapping {
            override fun originalToTransformed(offset: Int): Int = offset
            override fun transformedToOriginal(offset: Int): Int = offset
        }
    }
}

data class TransformedQuote(
    val text: AnnotatedString,
    val offsetMapping: QuoteOffsetMapping,
    val spans: List<QuoteVisualSpan>,
)

object QuoteComposer {
    private val whitespaceRegex = Regex("""[\s\u00A0\u3000]+""")

    fun trimQuoteText(raw: String): String =
        raw.trim { it.isWhitespace() || it == '\u00A0' || it == '\u3000' }

    fun formatChipText(fullText: String, maxChars: Int = 10): String {
        val singleLine = trimQuoteText(fullText).replace(whitespaceRegex, " ")
        val short = if (singleLine.length <= maxChars) {
            singleLine
        } else {
            singleLine.take(maxChars).trimEnd() + "…"
        }
        val atomic = short.replace(' ', '\u00A0')
        // Outer \u00A0 on both sides acts as visual horizontal margin outside the drawn pill background.
        return "\u00A0\u00A0❝\u00A0$atomic\u00A0❞\u00A0\u00A0"
    }

    fun formatPreviewLine(fullText: String, maxChars: Int = 36): String {
        val singleLine = trimQuoteText(fullText).replace(whitespaceRegex, " ")
        return if (singleLine.length <= maxChars) singleLine else singleLine.take(maxChars).trimEnd() + "…"
    }

    /**
     * Reconciles edits on [TextFieldValue] so deleting/replacing any [QUOTE_PLACEHOLDER_CHAR]
     * removes the corresponding [ComposerQuote] cleanly, and literal placeholders pasted by the user
     * are stripped to preserve the 1:1 invariant between placeholder chars and [quotes].
     */
    fun applyChange(
        oldValue: TextFieldValue,
        newValue: TextFieldValue,
        oldQuotes: List<ComposerQuote>,
    ): ComposerChangeResult {
        val oldText = oldValue.text
        val rawNewText = newValue.text
        if (oldText == rawNewText) {
            return ComposerChangeResult(newValue, oldQuotes)
        }

        // Compute minimal changed span [prefix, oldEnd) -> [prefix, newEnd)
        val minLen = minOf(oldText.length, rawNewText.length)
        var prefix = 0
        while (prefix < minLen && oldText[prefix] == rawNewText[prefix]) {
            prefix++
        }
        var suffix = 0
        while (
            suffix < (oldText.length - prefix) &&
            suffix < (rawNewText.length - prefix) &&
            oldText[oldText.length - 1 - suffix] == rawNewText[rawNewText.length - 1 - suffix]
        ) {
            suffix++
        }

        val oldEnd = oldText.length - suffix
        val newEnd = rawNewText.length - suffix
        val insertedRaw = rawNewText.substring(prefix, newEnd)
        val insertedClean = insertedRaw.filter { it != QUOTE_PLACEHOLDER_CHAR }

        val quotesBefore = oldText.substring(0, prefix).count { it == QUOTE_PLACEHOLDER_CHAR }
        val quotesRemoved = oldText.substring(prefix, oldEnd).count { it == QUOTE_PLACEHOLDER_CHAR }

        val nextQuotes = if (quotesRemoved > 0 && quotesBefore < oldQuotes.size) {
            val safeEnd = (quotesBefore + quotesRemoved).coerceAtMost(oldQuotes.size)
            oldQuotes.subList(0, quotesBefore) + oldQuotes.subList(safeEnd, oldQuotes.size)
        } else {
            oldQuotes
        }

        val finalValue = if (insertedClean.length == insertedRaw.length) {
            newValue
        } else {
            val rebuilt = rawNewText.substring(0, prefix) + insertedClean + rawNewText.substring(newEnd)
            val removedChars = insertedRaw.length - insertedClean.length
            val selStart = adjustSelectionAfterStrip(newValue.selection.start, prefix, newEnd, removedChars, rebuilt.length)
            val selEnd = adjustSelectionAfterStrip(newValue.selection.end, prefix, newEnd, removedChars, rebuilt.length)
            newValue.copy(text = rebuilt, selection = TextRange(selStart, selEnd))
        }

        return ComposerChangeResult(finalValue, nextQuotes)
    }

    private fun adjustSelectionAfterStrip(
        pos: Int,
        rangeStart: Int,
        rangeEnd: Int,
        removed: Int,
        maxLen: Int,
    ): Int = when {
        pos <= rangeStart -> pos
        pos >= rangeEnd -> pos - removed
        else -> (pos - removed).coerceAtLeast(rangeStart)
    }.coerceIn(0, maxLen)

    /**
     * Inserts a new inline quote block at the current cursor position (replacing active selection).
     */
    fun insertQuote(
        currentValue: TextFieldValue,
        currentQuotes: List<ComposerQuote>,
        quotedText: String,
    ): ComposerChangeResult {
        val cleaned = trimQuoteText(quotedText)
        if (cleaned.isEmpty()) return ComposerChangeResult(currentValue, currentQuotes)

        val text = currentValue.text
        val selStart = currentValue.selection.min.coerceIn(0, text.length)
        val selEnd = currentValue.selection.max.coerceIn(0, text.length)

        val quotesBefore = text.substring(0, selStart).count { it == QUOTE_PLACEHOLDER_CHAR }
        val quotesRemoved = text.substring(selStart, selEnd).count { it == QUOTE_PLACEHOLDER_CHAR }

        val newQuote = ComposerQuote(text = cleaned)
        val updatedQuotes = buildList {
            addAll(currentQuotes.take(quotesBefore))
            add(newQuote)
            val afterIdx = (quotesBefore + quotesRemoved).coerceAtMost(currentQuotes.size)
            addAll(currentQuotes.drop(afterIdx))
        }

        val updatedText = text.substring(0, selStart) + QUOTE_PLACEHOLDER_CHAR + text.substring(selEnd)
        val newCursor = (selStart + 1).coerceIn(0, updatedText.length)
        return ComposerChangeResult(
            value = TextFieldValue(text = updatedText, selection = TextRange(newCursor)),
            quotes = updatedQuotes,
        )
    }

    /**
     * Converts composer text + quotes into ordered [ContentBlock]s preserving text before/between/after quotes.
     */
    fun toContentBlocks(text: String, quotes: List<ComposerQuote>): List<ContentBlock> {
        val blocks = ArrayList<ContentBlock>()
        val buf = StringBuilder()
        var quoteIdx = 0

        fun flushText() {
            val s = buf.toString().trim()
            if (s.isNotEmpty()) {
                blocks.add(ContentBlock.TextBlock(text = s))
            }
            buf.setLength(0)
        }

        for (ch in text) {
            if (ch == QUOTE_PLACEHOLDER_CHAR) {
                flushText()
                quotes.getOrNull(quoteIdx)?.let { q ->
                    blocks.add(ContentBlock.QuoteBlock(id = q.id, text = q.text))
                }
                quoteIdx++
            } else {
                buf.append(ch)
            }
        }
        flushText()
        return blocks
    }

    /**
     * Reconstructs composer text + quotes when editing an existing user message.
     */
    fun fromContentBlocks(blocks: List<ContentBlock>): ComposerChangeResult {
        val sb = StringBuilder()
        val quotes = ArrayList<ComposerQuote>()
        var lastWasText = false

        for (block in blocks) {
            when (block) {
                is ContentBlock.TextBlock -> {
                    if (block.text.isNotEmpty()) {
                        if (lastWasText && sb.isNotEmpty()) sb.append("\n")
                        sb.append(block.text)
                        lastWasText = true
                    }
                }
                is ContentBlock.QuoteBlock -> {
                    sb.append(QUOTE_PLACEHOLDER_CHAR)
                    quotes.add(ComposerQuote(id = block.id, text = block.text))
                    lastWasText = false
                }
                else -> Unit
            }
        }
        val text = sb.toString()
        return ComposerChangeResult(
            value = TextFieldValue(text = text, selection = TextRange(text.length)),
            quotes = quotes,
        )
    }

    /**
     * Builds the transformed [AnnotatedString], exact [QuoteOffsetMapping], and visual pill spans.
     */
    fun buildTransformed(
        original: AnnotatedString,
        quotes: List<ComposerQuote>,
        quoteTextColor: Color,
        quoteBackgroundColor: Color,
    ): TransformedQuote {
        val raw = original.text
        if (quotes.isEmpty() || !raw.contains(QUOTE_PLACEHOLDER_CHAR)) {
            return TransformedQuote(original, QuoteOffsetMapping.Identity, emptyList())
        }

        val origToTrans = IntArray(raw.length + 1)
        val transToOrigList = ArrayList<Int>(raw.length * 4 + 1)
        val spans = ArrayList<QuoteVisualSpan>()

        var quoteIdx = 0
        val out = buildAnnotatedString {
            for (i in raw.indices) {
                val ch = raw[i]
                origToTrans[i] = length
                if (ch == QUOTE_PLACEHOLDER_CHAR) {
                    val q = quotes.getOrNull(quoteIdx)
                    val chip = formatChipText(q?.text.orEmpty())
                    val tStart = length
                    pushStyle(
                        SpanStyle(
                            color = quoteTextColor,
                            background = quoteBackgroundColor,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium,
                        )
                    )
                    append(chip)
                    pop()
                    val tEnd = length
                    if (q != null) {
                        // Trim 1 outer margin space on each side so the rounded pill has clean horizontal spacing.
                        val pillStart = (tStart + 1).coerceAtMost(tEnd)
                        val pillEnd = (tEnd - 1).coerceAtLeast(pillStart)
                        spans.add(QuoteVisualSpan(q.id, pillStart, pillEnd))
                    }
                    // Map the first half of the pill to before placeholder, second half to after.
                    val half = chip.length / 2
                    for (k in 0 until chip.length) {
                        transToOrigList.add(if (k < half) i else i + 1)
                    }
                    quoteIdx++
                } else {
                    append(ch)
                    transToOrigList.add(i)
                }
            }
            origToTrans[raw.length] = length
            transToOrigList.add(raw.length)
        }

        val transLen = out.length
        val origLen = raw.length
        val transToOrig = transToOrigList.toIntArray()

        val mapping = object : QuoteOffsetMapping {
            override fun originalToTransformed(offset: Int): Int {
                return origToTrans[offset.coerceIn(0, origLen)].coerceIn(0, transLen)
            }

            override fun transformedToOriginal(offset: Int): Int {
                return transToOrig[offset.coerceIn(0, transLen)].coerceIn(0, origLen)
            }
        }
        return TransformedQuote(out, mapping, spans)
    }
}

class QuoteOutputTransformation(
    private val quotesProvider: () -> List<ComposerQuote>,
    private val quoteTextColorProvider: () -> Color,
) : OutputTransformation {
    override fun TextFieldBuffer.transformOutput() {
        val quotes = quotesProvider()
        if (quotes.isEmpty()) return
        val raw = asCharSequence().toString()
        if (!raw.contains(QUOTE_PLACEHOLDER_CHAR)) return

        val quoteTextColor = quoteTextColorProvider()
        var quoteIdx = 0
        var offsetDelta = 0
        for (i in raw.indices) {
            if (raw[i] != QUOTE_PLACEHOLDER_CHAR) continue
            val q = quotes.getOrNull(quoteIdx)
            val chip = QuoteComposer.formatChipText(q?.text.orEmpty())
            val start = i + offsetDelta
            replace(start, start + 1, chip)
            val end = start + chip.length
            addStyle(
                SpanStyle(
                    color = quoteTextColor,
                    background = Color.Transparent,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                ),
                start,
                end,
            )
            offsetDelta += chip.length - 1
            quoteIdx++
        }
    }
}
