package app.rho.ui.components.markdown

import org.intellij.markdown.IElementType
import org.intellij.markdown.MarkdownTokenTypes
import org.intellij.markdown.flavours.gfm.GFMFlavourDescriptor
import org.intellij.markdown.flavours.gfm.GFMTokenTypes
import org.intellij.markdown.flavours.gfm.StrikeThroughDelimiterParser
import org.intellij.markdown.flavours.gfm.lexer._GFMLexer
import org.intellij.markdown.lexer.GeneratedLexer
import org.intellij.markdown.lexer.MarkdownLexer
import org.intellij.markdown.parser.CancellationToken
import org.intellij.markdown.parser.MarkdownParser
import org.intellij.markdown.parser.sequentialparsers.DelimiterParser
import org.intellij.markdown.parser.sequentialparsers.EmphasisLikeParser
import org.intellij.markdown.parser.sequentialparsers.SequentialParser
import org.intellij.markdown.parser.sequentialparsers.SequentialParserManager
import org.intellij.markdown.parser.sequentialparsers.TokensCache
import org.intellij.markdown.parser.sequentialparsers.impl.AutolinkParser
import org.intellij.markdown.parser.sequentialparsers.impl.BacktickParser
import org.intellij.markdown.parser.sequentialparsers.impl.EmphStrongDelimiterParser
import org.intellij.markdown.parser.sequentialparsers.impl.ImageParser
import org.intellij.markdown.parser.sequentialparsers.impl.InlineLinkParser
import org.intellij.markdown.parser.sequentialparsers.impl.MathParser
import org.intellij.markdown.parser.sequentialparsers.impl.ReferenceLinkParser

/**
 * Shared immutable GFM flavour & parser with CJK-friendly `*` emphasis/strong flanking rules
 * (so patterns like `按**最新发布（`--sort`）**排序`, `这是**「重点」**内容`, `**注意：**请查看`,
 * and `**12.1℃**左右` parse cleanly without mutating text or inserting zero-width spaces).
 */
internal object RhoGfmFlavour : GFMFlavourDescriptor() {
    override fun createInlinesLexer(): MarkdownLexer = MarkdownLexer(BacktickSafeGfmGeneratedLexer())

    override val sequentialParserManager: SequentialParserManager = object : SequentialParserManager() {
        override fun getParserSequence(): List<SequentialParser> = listOf(
            BacktickParser(),
            AutolinkParser(listOf(MarkdownTokenTypes.AUTOLINK, GFMTokenTypes.GFM_AUTOLINK)),
            MathParser(),
            ImageParser(),
            InlineLinkParser(),
            ReferenceLinkParser(),
            EmphasisLikeParser(CjkEmphStrongDelimiterParser(), StrikeThroughDelimiterParser()),
        )
    }
}

/**
 * Prevents `_GFMLexer` from greedily absorbing backticks or CJK/fullwidth punctuation into
 * `GFM_AUTOLINK` tokens (e.g. `` `https://www.bilibili.com/video/BV号`： ``), restoring the
 * real closing `` ` `` token so `BacktickParser` renders an inline code span cleanly.
 */
private class BacktickSafeGfmGeneratedLexer : GeneratedLexer {
    private val delegate = _GFMLexer()
    private var buffer: CharSequence = ""
    private var bufferEnd: Int = 0
    private var curStart: Int = 0
    private var curEnd: Int = 0

    override val tokenStart: Int
        get() = curStart

    override val tokenEnd: Int
        get() = curEnd

    override val state: Int
        get() = delegate.state

    override fun reset(buffer: CharSequence, start: Int, end: Int, initialState: Int) {
        this.buffer = buffer
        this.bufferEnd = end
        curStart = start
        curEnd = start
        delegate.reset(buffer, start, end, initialState)
    }

    override fun advance(): IElementType? {
        val type = delegate.advance() ?: return null
        val start = delegate.tokenStart
        val end = delegate.tokenEnd
        if (type == GFMTokenTypes.GFM_AUTOLINK) {
            var split = start
            while (split < end && !isAutolinkStopChar(buffer[split])) {
                split++
            }
            if (split in (start + 1) until end) {
                // Trim the token at the first stop char and re-lex the remainder cleanly.
                curStart = start
                curEnd = split
                delegate.reset(buffer, split, bufferEnd, 0)
                return type
            }
        }
        curStart = start
        curEnd = end
        return type
    }

    private fun isAutolinkStopChar(ch: Char): Boolean {
        if (ch == '`') return true
        val code = ch.code
        return code in 0x3000..0x303F || // CJK symbols & punctuation (、。〈〉《》「」『』【】)
            code in 0xFF01..0xFF65 || // Fullwidth/halfwidth CJK punctuation (！（），：；？)
            code in 0x2010..0x2027 // Dashes, curly quotes (‘’“”), ellipsis (…)
    }
}

internal val RHO_MARKDOWN_PARSER = MarkdownParser(RhoGfmFlavour, true, CancellationToken.NonCancellable)

/**
 * CommonMark `*`/`_` delimiter parser extended with CJK flanking rules for `*` runs:
 * CJK ideographs/kana/hangul do not use spaces around punctuation, so CJK characters adjacent
 * to punctuation and CJK/fullwidth punctuation adjacent to `*` are allowed to open/close emphasis
 * and strong spans while keeping standard CommonMark rules intact for `_` (protecting `snake_case`).
 */
private class CjkEmphStrongDelimiterParser : DelimiterParser() {
    private val delegate = EmphStrongDelimiterParser()

    override fun scan(
        tokens: TokensCache,
        iterator: TokensCache.Iterator,
        delimiters: MutableList<Info>,
    ): Int {
        if (iterator.type != MarkdownTokenTypes.EMPH) return 0

        var stepsToAdvance = 1
        var rightIt = iterator
        val delimChar = getType(rightIt)
        for (i in 0 until maxAdvance) {
            if (rightIt.rawLookup(1) != MarkdownTokenTypes.EMPH) break
            val nextIt = rightIt.advance()
            if (getType(nextIt) != delimChar) break
            rightIt = nextIt
            stepsToAdvance++
        }

        val (canOpen, canClose) = canOpenCloseCjk(
            tokens = tokens,
            left = iterator,
            right = rightIt,
            canSplitText = delimChar == '*',
        )
        for (i in 0 until stepsToAdvance) {
            delimiters.add(
                Info(
                    tokenType = MarkdownTokenTypes.EMPH,
                    position = iterator.index + i,
                    length = stepsToAdvance,
                    canOpen = canOpen,
                    canClose = canClose,
                    marker = delimChar,
                )
            )
        }
        return stepsToAdvance
    }

    override fun process(
        tokens: TokensCache,
        iterator: TokensCache.Iterator,
        delimiters: MutableList<Info>,
        result: SequentialParser.ParsingResultBuilder,
    ) {
        delegate.process(tokens, iterator, delimiters, result)
    }

    private fun canOpenCloseCjk(
        tokens: TokensCache,
        left: TokensCache.Iterator,
        right: TokensCache.Iterator,
        canSplitText: Boolean,
    ): Pair<Boolean, Boolean> {
        if (!canSplitText) {
            return canOpenClose(tokens, left, right, canSplitText = false)
        }

        val prevChar = left.charLookup(-1)
        val nextChar = right.charLookup(1)
        val delimChar = getType(left)

        val leftFlanking = !isWhitespace(right, 1) && (
            !isPunctuation(right, 1) ||
                isWhitespace(left, -1) ||
                isPunctuation(left, -1) ||
                isCjkChar(prevChar) ||
                isCjkPunctuationOrSymbol(nextChar)
            )

        val rightFlanking = prevChar != delimChar && !isWhitespace(left, -1) && (
            !isPunctuation(left, -1) ||
                isWhitespace(right, 1) ||
                isPunctuation(right, 1) ||
                isCjkChar(nextChar) ||
                isCjkPunctuationOrSymbol(prevChar)
            )

        return leftFlanking to rightFlanking
    }

    companion object {
        private fun isCjkChar(ch: Char): Boolean {
            val code = ch.code
            return code in 0x4E00..0x9FFF || // CJK Unified Ideographs
                code in 0x3400..0x4DBF || // CJK Unified Ideographs Extension A
                code in 0xF900..0xFAFF || // CJK Compatibility Ideographs
                code in 0x3040..0x309F || // Hiragana
                code in 0x30A0..0x30FF || // Katakana
                code in 0x31F0..0x31FF || // Katakana Phonetic Extensions
                code in 0xAC00..0xD7AF || // Hangul Syllables
                code in 0x1100..0x11FF || // Hangul Jamo
                code in 0x2E80..0x2FDF || // CJK Radicals / Kangxi
                code in 0x3100..0x312F // Bopomofo
        }

        private fun isCjkPunctuationOrSymbol(ch: Char): Boolean {
            val code = ch.code
            return code in 0x3000..0x303F || // CJK Symbols and Punctuation (、。〈〉《》「」『』【】)
                code in 0xFF01..0xFF65 || // Fullwidth / Halfwidth CJK Punctuation (！（），：；？～)
                code in 0xFE30..0xFE6F || // CJK Compatibility Forms & Small Form Variants
                code in 0x2010..0x2027 || // Dashes, curly quotes (‘’“”), ellipsis (…)
                ch == '\u00B7' || // Middle dot ·
                ch == '\u00B0' || // Degree °
                ch == '\u2103' || // Celsius ℃
                ch == '\u2109' // Fahrenheit ℉
        }
    }
}
