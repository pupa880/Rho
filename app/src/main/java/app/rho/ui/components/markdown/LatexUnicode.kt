package app.rho.ui.components.markdown

private val TEX_ENV_BEGIN_RE = Regex("""\\begin\{(?:aligned|align\*?|equation\*?|gather\*?|split)\}""")
private val TEX_ENV_END_RE = Regex("""\\end\{(?:aligned|align\*?|equation\*?|gather\*?|split)\}""")
private val TEX_COMMAND_RE = Regex("""\\([a-zA-Z]+)""")
private val TEX_SUP_BRACED_RE = Regex("""\^\{([^{}]+)\}""")
private val TEX_SUP_SINGLE_RE = Regex("""\^([0-9a-zA-Z+-])""")
private val TEX_SUB_BRACED_RE = Regex("""_\{([^{}]+)\}""")
private val TEX_SUB_SINGLE_RE = Regex("""_([0-9a-zA-Z+-])""")

/**
 * Converts common LaTeX math syntax into clean, readable Unicode notation.
 * Used for inline math (`$...$`, `\(...\)`) and as a lightweight fallback when
 * offline TeX layout cannot parse a partial or non-standard expression.
 * Supports nested braces (`\frac{... \sqrt{...}}{...}`) and matches command names on
 * whole-word boundaries so e.g. `\top` is never corrupted by `\to`.
 */
fun renderLatexToUnicode(raw: String): String {
    var s = raw.trim()
    s = TEX_ENV_BEGIN_RE.replace(s, "")
    s = TEX_ENV_END_RE.replace(s, "")
    s = s.replace("&=", "=").replace("&", " ")

    // Resolve nested formatting commands, \frac, and \sqrt from inside out.
    s = replaceNestedCommands(s)

    s = TEX_COMMAND_RE.replace(s) { match ->
        when (val name = match.groupValues[1]) {
            "left", "right" -> ""
            "quad" -> "  "
            "qquad" -> "    "
            in OPERATOR_NAMES -> name
            else -> LATEX_SYMBOL_MAP[name] ?: match.value
        }
    }

    // Superscripts / subscripts
    s = TEX_SUP_BRACED_RE.replace(s) { m -> toSuperscript(m.groupValues[1]) }
    s = TEX_SUP_SINGLE_RE.replace(s) { m -> toSuperscript(m.groupValues[1]) }
    s = TEX_SUB_BRACED_RE.replace(s) { m -> toSubscript(m.groupValues[1]) }
    s = TEX_SUB_SINGLE_RE.replace(s) { m -> toSubscript(m.groupValues[1]) }

    return s
        .replace("\\,", " ")
        .replace("\\;", " ")
        .replace("\\:", " ")
        .replace("\\!", "")
        .replace(Regex("""\s*\\\\\s*"""), "\n")
        .replace(Regex("""[ ]+\n"""), "\n")
        .replace(Regex("""\n[ ]+"""), "\n")
        .trim()
}

private fun replaceNestedCommands(input: String): String {
    val sb = StringBuilder(input.length)
    var i = 0
    while (i < input.length) {
        if (input[i] == '\\') {
            when {
                matchCommandAt(input, i, "frac") -> {
                    val afterCmd = skipSpaces(input, i + 5)
                    val first = readBracedGroup(input, afterCmd)
                    if (first != null) {
                        val afterFirst = skipSpaces(input, first.endIndex)
                        val second = readBracedGroup(input, afterFirst)
                        if (second != null) {
                            val num = replaceNestedCommands(first.content)
                            val den = replaceNestedCommands(second.content)
                            sb.append('(').append(num).append(") / (").append(den).append(')')
                            i = second.endIndex
                            continue
                        }
                    }
                }
                matchCommandAt(input, i, "sqrt") -> {
                    var cursor = skipSpaces(input, i + 5)
                    var degree: String? = null
                    if (cursor < input.length && input[cursor] == '[') {
                        val closeBracket = input.indexOf(']', cursor + 1)
                        if (closeBracket > cursor) {
                            degree = input.substring(cursor + 1, closeBracket)
                            cursor = skipSpaces(input, closeBracket + 1)
                        }
                    }
                    val body = readBracedGroup(input, cursor)
                    if (body != null) {
                        val inner = replaceNestedCommands(body.content)
                        val prefix = if (degree != null) toSuperscript(degree) else ""
                        sb.append(prefix).append('√').append('(').append(inner).append(')')
                        i = body.endIndex
                        continue
                    }
                }
                matchCommandAt(input, i, "mathbb") -> {
                    val arg = readBracedGroup(input, skipSpaces(input, i + 7))
                    if (arg != null) {
                        val mapped = BLACKBOARD_MAP[arg.content.trim()] ?: arg.content
                        sb.append(mapped)
                        i = arg.endIndex
                        continue
                    }
                }
                else -> {
                    val wrapper = WRAPPER_COMMANDS.firstOrNull { matchCommandAt(input, i, it) }
                    if (wrapper != null) {
                        val arg = readBracedGroup(input, skipSpaces(input, i + 1 + wrapper.length))
                        if (arg != null) {
                            sb.append(replaceNestedCommands(arg.content))
                            i = arg.endIndex
                            continue
                        }
                    }
                }
            }
        }
        sb.append(input[i++])
    }
    return sb.toString()
}

private fun matchCommandAt(text: String, index: Int, cmd: String): Boolean {
    val cmdStart = index + 1
    val cmdEnd = cmdStart + cmd.length
    if (cmdEnd > text.length) return false
    if (!text.regionMatches(cmdStart, cmd, 0, cmd.length)) return false
    return cmdEnd == text.length || !text[cmdEnd].isLetter()
}

private fun skipSpaces(text: String, start: Int): Int {
    var i = start
    while (i < text.length && text[i].isWhitespace()) i++
    return i
}

private data class BracedGroup(val content: String, val endIndex: Int)

private fun readBracedGroup(text: String, start: Int): BracedGroup? {
    if (start >= text.length || text[start] != '{') return null
    var depth = 0
    var i = start
    while (i < text.length) {
        val ch = text[i]
        if (ch == '\\' && i + 1 < text.length) {
            i += 2
            continue
        }
        if (ch == '{') {
            depth++
        } else if (ch == '}') {
            depth--
            if (depth == 0) {
                return BracedGroup(text.substring(start + 1, i), i + 1)
            }
        }
        i++
    }
    return null
}

private fun toSuperscript(str: String): String =
    if (str.all { it in SUP_MAP }) str.map { SUP_MAP[it]!! }.joinToString("") else "^($str)"

private fun toSubscript(str: String): String =
    if (str.all { it in SUB_MAP }) str.map { SUB_MAP[it]!! }.joinToString("") else "_($str)"

private val WRAPPER_COMMANDS = listOf("text", "mathrm", "mathbf", "mathit", "operatorname", "boldsymbol", "mathcal")

private val OPERATOR_NAMES = setOf(
    "lim", "sin", "cos", "tan", "cot", "sec", "csc",
    "arcsin", "arccos", "arctan", "sinh", "cosh", "tanh",
    "log", "ln", "lg", "exp", "min", "max", "sup", "inf",
    "arg", "det", "dim", "gcd", "mod", "Pr", "deg",
)

private val BLACKBOARD_MAP = mapOf(
    "R" to "ℝ", "N" to "ℕ", "Z" to "ℤ", "Q" to "ℚ", "C" to "ℂ", "P" to "ℙ", "E" to "𝔼",
)

private val SUP_MAP = mapOf(
    '0' to '⁰', '1' to '¹', '2' to '²', '3' to '³', '4' to '⁴',
    '5' to '⁵', '6' to '⁶', '7' to '⁷', '8' to '⁸', '9' to '⁹',
    '+' to '⁺', '-' to '⁻', '=' to '⁼', '(' to '⁽', ')' to '⁾',
    'n' to 'ⁿ', 'i' to 'ⁱ',
)

private val SUB_MAP = mapOf(
    '0' to '₀', '1' to '₁', '2' to '₂', '3' to '₃', '4' to '₄',
    '5' to '₅', '6' to '₆', '7' to '₇', '8' to '₈', '9' to '₉',
    '+' to '₊', '-' to '₋', '=' to '₌', '(' to '₍', ')' to '₎',
    'a' to 'ₐ', 'e' to 'ₑ', 'i' to 'ᵢ', 'j' to 'ⱼ', 'k' to 'ₖ',
    'm' to 'ₘ', 'n' to 'ₙ', 'o' to 'ₒ', 'p' to 'ₚ', 'r' to 'ᵣ',
    's' to 'ₛ', 't' to 'ₜ', 'x' to 'ₓ',
)

private val LATEX_SYMBOL_MAP = mapOf(
    "Longleftrightarrow" to "⟺",
    "Rightarrow" to "⇒",
    "Leftarrow" to "⇐",
    "leftrightarrow" to "↔",
    "rightarrow" to "→",
    "leftarrow" to "←",
    "infty" to "∞",
    "partial" to "∂",
    "nabla" to "∇",
    "forall" to "∀",
    "exists" to "∃",
    "approx" to "≈",
    "equiv" to "≡",
    "neq" to "≠",
    "leq" to "≤",
    "geq" to "≥",
    "le" to "≤",
    "ge" to "≥",
    "times" to "×",
    "cdot" to "·",
    "div" to "÷",
    "pm" to "±",
    "mp" to "∓",
    "sum" to "∑",
    "prod" to "∏",
    "int" to "∫",
    "in" to "∈",
    "notin" to "∉",
    "subset" to "⊂",
    "subseteq" to "⊆",
    "cup" to "∪",
    "cap" to "∩",
    "to" to "→",
    "top" to "⊤",
    "bot" to "⊥",
    "alpha" to "α",
    "beta" to "β",
    "gamma" to "γ",
    "delta" to "δ",
    "epsilon" to "ε",
    "varepsilon" to "ε",
    "zeta" to "ζ",
    "eta" to "η",
    "theta" to "θ",
    "lambda" to "λ",
    "mu" to "μ",
    "nu" to "ν",
    "xi" to "ξ",
    "pi" to "π",
    "rho" to "ρ",
    "sigma" to "σ",
    "tau" to "τ",
    "phi" to "φ",
    "varphi" to "φ",
    "chi" to "χ",
    "psi" to "ψ",
    "omega" to "ω",
    "Gamma" to "Γ",
    "Delta" to "Δ",
    "Theta" to "Θ",
    "Lambda" to "Λ",
    "Sigma" to "Σ",
    "Phi" to "Φ",
    "Psi" to "Ψ",
    "Omega" to "Ω",
    "dots" to "…",
    "cdots" to "⋯",
    "ldots" to "…",
)
