package app.rho.core.protocol.tools

data class TtsSpeechSegment(
    val text: String,
    val engine: TtsEngineKind,
    val pauseAfterMs: Int,
)

/**
 * Splits Chinese, English, or mixed bilingual text into bounded speech segments routed to
 * Lvdou (Chinese) and Kanti Tiny (English), respecting sentence punctuation and Kanti's
 * per-call phoneme ceiling (1,023 phonemes).
 */
object TtsTextSegmenter {
    private const val MAX_ZH_CLAUSE_CHARS = 80
    private const val MAX_EN_CLAUSE_CHARS = 160

    const val PAUSE_SWITCH_MS = 45
    const val PAUSE_CLAUSE_MS = 120
    const val PAUSE_SENTENCE_MS = 200

    private val SENTENCE_SPLIT_RE = Regex("""[^\n。！？!?]+[。！？!?]*""")
    private val EN_SENTENCE_SPLIT_RE = Regex("""[^\n.!?]+(?:[.!?]+["')\]”’]*)?""")
    private val MULTI_SPACE_RE = Regex("""[ \t\u3000]+""")

    fun segment(rawText: String, langMode: TtsLanguageMode): List<TtsSpeechSegment> {
        val normalized = normalizeInput(rawText)
        if (normalized.isEmpty()) return emptyList()

        return when (langMode) {
            TtsLanguageMode.ZH -> splitChineseText(normalized)
            TtsLanguageMode.EN -> splitEnglishText(normalized)
            TtsLanguageMode.AUTO -> splitAutoBilingual(normalized)
        }
    }

    fun splitPinyinLines(rawPinyin: String): List<TtsSpeechSegment> {
        val lines = rawPinyin
            .replace("\r\n", "\n")
            .replace('\r', '\n')
            .split('\n')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        return lines.mapIndexed { idx, line ->
            val pause = if (idx == lines.lastIndex) 0 else PAUSE_SENTENCE_MS
            TtsSpeechSegment(text = line, engine = TtsEngineKind.LVDOU, pauseAfterMs = pause)
        }
    }

    private fun normalizeInput(raw: String): String = raw
        .replace("\r\n", "\n")
        .replace('\r', '\n')
        .lines()
        .map { it.replace(MULTI_SPACE_RE, " ").trim() }
        .filter { it.isNotEmpty() }
        .joinToString("\n")

    private fun splitAutoBilingual(text: String): List<TtsSpeechSegment> {
        val hasCjk = text.any(::isCjkIdeograph)
        val hasLatin = text.any(::isAsciiLetter)
        if (hasCjk && !hasLatin) return splitChineseText(text)
        if (hasLatin && !hasCjk) return splitEnglishText(text)
        if (!hasCjk && !hasLatin) return splitChineseText(text)

        val out = ArrayList<TtsSpeechSegment>()
        val paragraphs = text.split('\n')
        for ((pIdx, para) in paragraphs.withIndex()) {
            val paraSegments = segmentMixedParagraph(para)
            if (paraSegments.isEmpty()) continue
            for (i in paraSegments.indices) {
                val seg = paraSegments[i]
                val isLastInPara = i == paraSegments.lastIndex
                val pause = when {
                    isLastInPara && pIdx < paragraphs.lastIndex -> maxOf(seg.pauseAfterMs, PAUSE_SENTENCE_MS)
                    isLastInPara -> 0
                    else -> seg.pauseAfterMs
                }
                out.add(seg.copy(pauseAfterMs = pause))
            }
        }
        return out
    }

    private fun segmentMixedParagraph(para: String): List<TtsSpeechSegment> {
        val runs = splitScriptRuns(para)
        val out = ArrayList<TtsSpeechSegment>()
        for ((idx, run) in runs.withIndex()) {
            val chunks = when (run.engine) {
                TtsEngineKind.LVDOU -> splitChineseText(run.text)
                TtsEngineKind.KANTI -> splitEnglishText(run.text)
            }
            if (chunks.isEmpty()) continue
            val isLastRun = idx == runs.lastIndex
            for (cIdx in chunks.indices) {
                val chunk = chunks[cIdx]
                val isLastChunk = cIdx == chunks.lastIndex
                val pause = when {
                    !isLastChunk -> chunk.pauseAfterMs
                    isLastRun -> 0
                    else -> maxOf(run.trailingPauseMs, PAUSE_SWITCH_MS)
                }
                out.add(chunk.copy(pauseAfterMs = pause))
            }
        }
        return out
    }

    private data class ScriptRun(
        val text: String,
        val engine: TtsEngineKind,
        val trailingPauseMs: Int,
    )

    /**
     * Partitions a mixed paragraph into alternating Chinese (Lvdou) and English (Kanti) runs.
     * Neutral characters (spaces, digits, currency, punctuation) stay attached to their surrounding
     * language context so expressions like "2026年", "98.5%" stay Chinese and "v1.2", "$19.99",
     * "don't", "lvdou-tts" stay English.
     */
    private fun splitScriptRuns(para: String): List<ScriptRun> {
        val n = para.length
        val runs = ArrayList<ScriptRun>()
        var currentEngine: TtsEngineKind? = null
        val buf = StringBuilder()

        fun flush(trailingPause: Int) {
            val trimmed = buf.toString().trim()
            buf.setLength(0)
            val eng = currentEngine ?: return
            if (trimmed.isEmpty()) return
            if (eng == TtsEngineKind.KANTI && !trimmed.any { isAsciiLetter(it) || it.isDigit() }) {
                return
            }
            if (eng == TtsEngineKind.LVDOU && !trimmed.any { isCjkIdeograph(it) || it.isDigit() || isAsciiLetter(it) }) {
                return
            }
            runs.add(ScriptRun(trimmed, eng, trailingPause))
        }

        var i = 0
        while (i < n) {
            val ch = para[i]
            when {
                isCjkIdeograph(ch) -> {
                    if (currentEngine == TtsEngineKind.KANTI) {
                        flush(inferTrailingPause(buf.toString()))
                    }
                    currentEngine = TtsEngineKind.LVDOU
                    buf.append(ch)
                    i++
                }
                isAsciiLetter(ch) -> {
                    if (currentEngine == TtsEngineKind.LVDOU) {
                        flush(inferTrailingPause(buf.toString()))
                    }
                    currentEngine = TtsEngineKind.KANTI
                    buf.append(ch)
                    i++
                }
                ch.isDigit() -> {
                    // Decide whether this numeric token belongs to English or Chinese context.
                    val numEnd = scanNumericTokenEnd(para, i)
                    val target = resolveNumericEngine(para, i, numEnd, currentEngine)
                    if (currentEngine != null && currentEngine != target) {
                        flush(inferTrailingPause(buf.toString()))
                    }
                    currentEngine = target
                    buf.append(para, i, numEnd)
                    i = numEnd
                }
                isCjkPunctuation(ch) -> {
                    // CJK punctuation terminates an English run if one is active, contributing pause.
                    if (currentEngine == TtsEngineKind.KANTI) {
                        flush(pauseForChar(ch))
                        currentEngine = TtsEngineKind.LVDOU
                    } else {
                        if (currentEngine == null) currentEngine = TtsEngineKind.LVDOU
                        buf.append(ch)
                    }
                    i++
                }
                else -> {
                    // Neutral ASCII punctuation / whitespace / symbols.
                    val nextStrong = peekNextStrongEngine(para, i + 1)
                    if (currentEngine == null) {
                        if (nextStrong != null) {
                            currentEngine = nextStrong
                            if (shouldKeepLeadingNeutral(ch, nextStrong)) buf.append(ch)
                        }
                    } else if (currentEngine == TtsEngineKind.KANTI && nextStrong == TtsEngineKind.LVDOU &&
                        isBoundaryPunctuation(ch)
                    ) {
                        buf.append(ch)
                        flush(pauseForChar(ch))
                        currentEngine = TtsEngineKind.LVDOU
                    } else if (currentEngine == TtsEngineKind.LVDOU &&
                        ch in setOf('$', '£', '€') &&
                        (nextStrong == TtsEngineKind.KANTI || (i + 1 < n && para[i + 1].isDigit()))
                    ) {
                        flush(inferTrailingPause(buf.toString()))
                        currentEngine = TtsEngineKind.KANTI
                        buf.append(ch)
                    } else {
                        buf.append(ch)
                    }
                    i++
                }
            }
        }
        flush(0)
        return runs
    }

    private fun scanNumericTokenEnd(s: String, start: Int): Int {
        var j = start
        while (j < s.length && (s[j].isDigit() ||
                ((s[j] == '.' || s[j] == ',' || s[j] == '/' || s[j] == ':') && j + 1 < s.length && s[j + 1].isDigit()))
        ) {
            j++
        }
        if (j < s.length && s[j] == '%') j++
        return j
    }

    private fun resolveNumericEngine(
        para: String,
        numStart: Int,
        numEnd: Int,
        currentEngine: TtsEngineKind?,
    ): TtsEngineKind {
        // Immediate currency prefix like $19.99 or £5 -> English.
        if (numStart > 0 && para[numStart - 1] in setOf('$', '£', '€')) {
            return TtsEngineKind.KANTI
        }
        // Immediate letter right before digit (e.g. v1.2, GPT4, MP3) -> English.
        if (numStart > 0 && isAsciiLetter(para[numStart - 1])) {
            return TtsEngineKind.KANTI
        }
        // Look ahead past optional single space for immediate CJK unit (e.g. 2026年, 100 元, 23.5℃).
        var next = numEnd
        while (next < para.length && para[next] == ' ') next++
        if (next < para.length) {
            val ch = para[next]
            if (isCjkIdeograph(ch) || ch == '℃' || ch == '￥' || ch == '¥') {
                return TtsEngineKind.LVDOU
            }
            if (isAsciiLetter(ch)) {
                return TtsEngineKind.KANTI
            }
        }
        return currentEngine ?: peekNextStrongEngine(para, numEnd) ?: TtsEngineKind.LVDOU
    }

    private fun peekNextStrongEngine(s: String, start: Int): TtsEngineKind? {
        for (k in start until s.length) {
            val ch = s[k]
            if (isCjkIdeograph(ch)) return TtsEngineKind.LVDOU
            if (isAsciiLetter(ch)) return TtsEngineKind.KANTI
        }
        return null
    }

    private fun splitChineseText(text: String): List<TtsSpeechSegment> {
        val out = ArrayList<TtsSpeechSegment>()
        val sentences = SENTENCE_SPLIT_RE.findAll(text)
            .map { it.value.trim() }
            .filter { it.isNotEmpty() }
            .toList()
        for ((sIdx, sentence) in sentences.withIndex()) {
            val subClauses = chunkClause(sentence, MAX_ZH_CLAUSE_CHARS, isEnglish = false)
            for ((cIdx, clause) in subClauses.withIndex()) {
                val isVeryLast = sIdx == sentences.lastIndex && cIdx == subClauses.lastIndex
                val pause = if (isVeryLast) 0 else inferTrailingPause(clause, defaultPause = PAUSE_SENTENCE_MS)
                out.add(TtsSpeechSegment(clause, TtsEngineKind.LVDOU, pause))
            }
        }
        return out
    }

    private fun splitEnglishText(text: String): List<TtsSpeechSegment> {
        val out = ArrayList<TtsSpeechSegment>()
        val lines = text.split('\n').map { it.trim() }.filter { it.isNotEmpty() }
        for ((lIdx, line) in lines.withIndex()) {
            val sentences = splitEnglishSentences(line)
            for ((sIdx, sentence) in sentences.withIndex()) {
                val subClauses = chunkClause(sentence, MAX_EN_CLAUSE_CHARS, isEnglish = true)
                for ((cIdx, clause) in subClauses.withIndex()) {
                    val isVeryLast = lIdx == lines.lastIndex &&
                        sIdx == sentences.lastIndex &&
                        cIdx == subClauses.lastIndex
                    val pause = if (isVeryLast) 0 else inferTrailingPause(clause, defaultPause = PAUSE_SENTENCE_MS)
                    out.add(TtsSpeechSegment(clause, TtsEngineKind.KANTI, pause))
                }
            }
        }
        return out
    }

    /**
     * Splits English line into sentences while avoiding splitting on decimals or version numbers
     * like "1.2.3" or common abbreviations like "Dr." / "No.".
     */
    private fun splitEnglishSentences(line: String): List<String> {
        if (line.length <= MAX_EN_CLAUSE_CHARS && !line.contains('!') && !line.contains('?')) {
            // Still split on clear sentence-ending periods followed by space + uppercase/quote.
            if (!line.contains(". ")) return listOf(line)
        }
        val out = ArrayList<String>()
        var start = 0
        var i = 0
        while (i < line.length) {
            val ch = line[i]
            val isTerminal = when (ch) {
                '!', '?' -> true
                '.' -> {
                    val prevIsDigit = i > 0 && line[i - 1].isDigit()
                    val nextIsDigit = i + 1 < line.length && line[i + 1].isDigit()
                    val isEndOrSpace = i + 1 == line.length || line[i + 1] == ' '
                    !(prevIsDigit && nextIsDigit) && isEndOrSpace && !isCommonAbbreviation(line, i)
                }
                else -> false
            }
            if (isTerminal) {
                var end = i + 1
                while (end < line.length && line[end] in setOf('.', '!', '?', '"', '\'', ')', ']')) {
                    end++
                }
                val piece = line.substring(start, end).trim()
                if (piece.isNotEmpty()) out.add(piece)
                start = end
                i = end
            } else {
                i++
            }
        }
        if (start < line.length) {
            val tail = line.substring(start).trim()
            if (tail.isNotEmpty()) out.add(tail)
        }
        return if (out.isEmpty()) listOf(line) else out
    }

    private fun isCommonAbbreviation(line: String, dotIdx: Int): Boolean {
        var wStart = dotIdx - 1
        while (wStart >= 0 && line[wStart].isLetter()) wStart--
        val word = line.substring(wStart + 1, dotIdx).lowercase()
        return word in setOf("mr", "mrs", "ms", "dr", "prof", "sr", "jr", "st", "no", "vs", "etc", "e.g", "i.e")
    }

    private fun chunkClause(text: String, maxChars: Int, isEnglish: Boolean): List<String> {
        val trimmed = text.trim()
        if (trimmed.length <= maxChars) return listOf(trimmed)
        val out = ArrayList<String>()
        var remaining = trimmed
        while (remaining.length > maxChars) {
            val cut = findBestCutIndex(remaining, maxChars, isEnglish)
            val head = remaining.substring(0, cut).trim()
            if (head.isNotEmpty()) out.add(head)
            remaining = remaining.substring(cut).trim()
        }
        if (remaining.isNotEmpty()) out.add(remaining)
        return out
    }

    private fun findBestCutIndex(s: String, maxChars: Int, isEnglish: Boolean): Int {
        val minCut = maxChars / 2
        // 1. Prefer comma / semicolon / colon punctuation
        for (i in maxChars downTo minCut) {
            if (s[i - 1] in setOf('，', '；', '：', '、', ',', ';', ':')) return i
        }
        // 2. For English, prefer whitespace boundary so words are never torn apart
        if (isEnglish) {
            for (i in maxChars downTo minCut) {
                if (s[i - 1].isWhitespace()) return i
            }
        }
        return maxChars
    }

    private fun inferTrailingPause(text: String, defaultPause: Int = PAUSE_SWITCH_MS): Int {
        val trimmed = text.trimEnd()
        if (trimmed.isEmpty()) return defaultPause
        return pauseForChar(trimmed.last(), defaultPause)
    }

    private fun pauseForChar(ch: Char, defaultPause: Int = PAUSE_SWITCH_MS): Int = when (ch) {
        '。', '！', '？', '!', '?', '.' -> PAUSE_SENTENCE_MS
        '，', '、', '；', '：', ',', ';', ':' -> PAUSE_CLAUSE_MS
        else -> defaultPause
    }

    private fun isBoundaryPunctuation(ch: Char): Boolean =
        ch in setOf('.', '!', '?', ',', ';', ':')

    private fun shouldKeepLeadingNeutral(ch: Char, nextEngine: TtsEngineKind): Boolean =
        nextEngine == TtsEngineKind.KANTI && ch in setOf('$', '£', '€', '-', '+')

    internal fun isCjkIdeograph(ch: Char): Boolean {
        val code = ch.code
        return code in 0x4E00..0x9FFF || code in 0x3400..0x4DBF || code in 0xF900..0xFAFF
    }

    internal fun isAsciiLetter(ch: Char): Boolean =
        ch in 'A'..'Z' || ch in 'a'..'z'

    private fun isCjkPunctuation(ch: Char): Boolean =
        ch in setOf('，', '。', '！', '？', '、', '；', '：', '（', '）', '【', '】', '《', '》', '“', '”', '‘', '’', '…', '—')
}
