package app.rho.ui.components.markdown

private val TEX_FRAC_RE = Regex("""\\frac\{([^{}]+)\}\{([^{}]+)\}""")
private val TEX_SQRT_RE = Regex("""\\sqrt\{([^{}]+)\}""")
private val TEX_WRAP_RE = Regex("""\\(?:text|mathrm|mathbf|mathit|operatorname|boldsymbol)\{([^{}]+)\}""")
private val TEX_COMMAND_RE = Regex("""\\([a-zA-Z]+)""")
private val TEX_SUP_BRACED_RE = Regex("""\^\{([^{}]+)\}""")
private val TEX_SUP_SINGLE_RE = Regex("""\^([0-9a-zA-Z+-])""")
private val TEX_SUB_BRACED_RE = Regex("""_\{([^{}]+)\}""")
private val TEX_SUB_SINGLE_RE = Regex("""_([0-9a-zA-Z+-])""")

/**
 * Converts common LaTeX math syntax into clean, readable Unicode notation so formulas render
 * immediately in pure Compose during streaming with zero WebView overhead.
 * Matches commands on whole-word boundaries so e.g. `\top` is never corrupted by `\to`.
 */
fun renderLatexToUnicode(raw: String): String {
    var s = raw.trim()
    // Fractions: \frac{a}{b} -> (a)/(b)
    repeat(3) {
        s = TEX_FRAC_RE.replace(s) { m -> "(${m.groupValues[1]}) / (${m.groupValues[2]})" }
    }
    // Sqrt: \sqrt{x} -> √(x)
    s = TEX_SQRT_RE.replace(s) { m -> "√(${m.groupValues[1]})" }
    // Text/formatting wrappers
    s = TEX_WRAP_RE.replace(s) { it.groupValues[1] }
    s = TEX_COMMAND_RE.replace(s) { match ->
        when (val name = match.groupValues[1]) {
            "left", "right" -> ""
            "quad" -> "  "
            else -> LATEX_SYMBOL_MAP[name] ?: match.value
        }
    }

    // Superscripts / subscripts
    s = TEX_SUP_BRACED_RE.replace(s) { m -> toSuperscript(m.groupValues[1]) }
    s = TEX_SUP_SINGLE_RE.replace(s) { m -> toSuperscript(m.groupValues[1]) }
    s = TEX_SUB_BRACED_RE.replace(s) { m -> toSubscript(m.groupValues[1]) }
    s = TEX_SUB_SINGLE_RE.replace(s) { m -> toSubscript(m.groupValues[1]) }

    return s.replace("\\,", " ").replace("\\;", " ").replace("\\\\", "\n")
}

private fun toSuperscript(str: String): String =
    if (str.all { it in SUP_MAP }) str.map { SUP_MAP[it]!! }.joinToString("") else "^($str)"

private fun toSubscript(str: String): String =
    if (str.all { it in SUB_MAP }) str.map { SUB_MAP[it]!! }.joinToString("") else "_($str)"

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
)
