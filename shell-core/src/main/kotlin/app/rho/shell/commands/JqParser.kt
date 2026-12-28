package app.rho.shell.commands

import app.rho.shell.core.UnsupportedFeatureException
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive

/**
 * AST and recursive-descent parser for the `jq` filter subset (reused by `yq`).
 */
internal sealed interface JqExpr {
    data object Identity : JqExpr
    data class Lit(val value: JsonElement) : JqExpr
    data class Var(val name: String) : JqExpr
    data class Pipe(val left: JqExpr, val right: JqExpr) : JqExpr
    data class Comma(val left: JqExpr, val right: JqExpr) : JqExpr
    data class Field(val target: JqExpr, val key: String, val optional: Boolean) : JqExpr
    data class Index(val target: JqExpr, val indexExpr: JqExpr, val optional: Boolean) : JqExpr
    data class Slice(val target: JqExpr, val startExpr: JqExpr?, val endExpr: JqExpr?, val optional: Boolean) : JqExpr
    data class Iterate(val target: JqExpr, val optional: Boolean) : JqExpr
    data class ArrayCtor(val inner: JqExpr?) : JqExpr
    data class ObjectCtor(val entries: List<Pair<JqExpr, JqExpr>>) : JqExpr
    data class StrInterp(val parts: List<JqStrPart>) : JqExpr
    data class Unary(val op: String, val operand: JqExpr) : JqExpr
    data class Binary(val op: String, val left: JqExpr, val right: JqExpr) : JqExpr
    data class IfElse(val branches: List<Pair<JqExpr, JqExpr>>, val elseBranch: JqExpr?) : JqExpr
    data class Call(val name: String, val args: List<JqExpr>) : JqExpr
    data class TryOpt(val inner: JqExpr) : JqExpr
    data class Format(val name: String) : JqExpr
    data class Assign(val op: String, val path: JqExpr, val value: JqExpr) : JqExpr
}

internal sealed interface JqStrPart {
    data class Str(val value: String) : JqStrPart
    data class Sub(val expr: JqExpr) : JqStrPart
}

internal class JqParser(private val src: String) {
    private var pos = 0

    fun parse(): JqExpr {
        val expr = parsePipe()
        skipWs()
        if (pos < src.length) {
            throw IllegalArgumentException("unexpected token near '${src.substring(pos).take(16)}'")
        }
        return expr
    }

    private fun skipWs() {
        while (pos < src.length && src[pos].isWhitespace()) pos++
    }

    private fun peek(): Char? {
        skipWs()
        return src.getOrNull(pos)
    }

    private fun matchStr(s: String): Boolean {
        skipWs()
        if (src.startsWith(s, pos)) {
            pos += s.length
            return true
        }
        return false
    }

    private fun matchKeyword(kw: String): Boolean {
        skipWs()
        if (!src.startsWith(kw, pos)) return false
        val end = pos + kw.length
        if (end < src.length && (src[end].isLetterOrDigit() || src[end] == '_')) return false
        pos = end
        return true
    }

    private fun parsePipe(): JqExpr {
        var left = parseAssign()
        while (true) {
            skipWs()
            if (matchKeyword("as")) {
                throw UnsupportedFeatureException("variable binding 'as \$var' is not supported")
            }
            if (pos < src.length && src[pos] == '|' && src.getOrNull(pos + 1) != '|' && src.getOrNull(pos + 1) != '=') {
                pos++
                left = JqExpr.Pipe(left, parseAssign())
            } else {
                break
            }
        }
        return left
    }

    private fun parseAssign(): JqExpr {
        val left = parseComma()
        skipWs()
        val op = when {
            src.startsWith("|=", pos) -> { pos += 2; "|=" }
            src.startsWith("=", pos) && src.getOrNull(pos + 1) != '=' -> { pos += 1; "=" }
            else -> null
        } ?: return left
        return JqExpr.Assign(op, left, parseAssign())
    }

    private fun parseComma(): JqExpr {
        var left = parseAlt()
        while (matchStr(",")) left = JqExpr.Comma(left, parseAlt())
        return left
    }

    private fun parseAlt(): JqExpr {
        var left = parseOr()
        while (matchStr("//")) left = JqExpr.Binary("//", left, parseOr())
        return left
    }

    private fun parseOr(): JqExpr {
        var left = parseAnd()
        while (matchKeyword("or")) left = JqExpr.Binary("or", left, parseAnd())
        return left
    }

    private fun parseAnd(): JqExpr {
        var left = parseCmp()
        while (matchKeyword("and")) left = JqExpr.Binary("and", left, parseCmp())
        return left
    }

    private fun parseCmp(): JqExpr {
        var left = parseAdd()
        while (true) {
            val op = when {
                matchStr("==") -> "=="
                matchStr("!=") -> "!="
                matchStr("<=") -> "<="
                matchStr(">=") -> ">="
                matchStr("<") -> "<"
                matchStr(">") -> ">"
                else -> null
            } ?: break
            left = JqExpr.Binary(op, left, parseAdd())
        }
        return left
    }

    private fun parseAdd(): JqExpr {
        var left = parseMul()
        while (true) {
            val op = when {
                matchStr("+") -> "+"
                matchStr("-") -> "-"
                else -> null
            } ?: break
            left = JqExpr.Binary(op, left, parseMul())
        }
        return left
    }

    private fun parseMul(): JqExpr {
        var left = parseUnary()
        while (true) {
            skipWs()
            val op = when {
                matchStr("*") -> "*"
                pos < src.length && src[pos] == '/' && src.getOrNull(pos + 1) != '/' -> { pos++; "/" }
                matchStr("%") -> "%"
                else -> null
            } ?: break
            left = JqExpr.Binary(op, left, parseUnary())
        }
        return left
    }

    private fun parseUnary(): JqExpr {
        if (matchStr("-")) return JqExpr.Unary("-", parseUnary())
        return parsePostfix()
    }

    private fun parsePostfix(): JqExpr {
        var expr = parsePrimary()
        while (true) {
            if (pos < src.length && src[pos] == '.') {
                pos++
                val field = readFieldKeyAfterDot()
                expr = JqExpr.Field(expr, field, consumeOptionalQuestion())
                continue
            }
            if (pos < src.length && src[pos] == '[') {
                expr = parseBracketSuffix(expr)
                continue
            }
            if (pos < src.length && src[pos] == '?') {
                pos++
                expr = JqExpr.TryOpt(expr)
                continue
            }
            break
        }
        return expr
    }

    private fun parseBracketSuffix(target: JqExpr): JqExpr {
        pos++ // '['
        skipWs()
        if (pos < src.length && src[pos] == ']') {
            pos++
            return JqExpr.Iterate(target, consumeOptionalQuestion())
        }
        if (pos < src.length && src[pos] == ':') {
            pos++
            val endExpr = if (peek() == ']') null else parsePipe()
            if (!matchStr("]")) throw IllegalArgumentException("expected ']'")
            return JqExpr.Slice(target, null, endExpr, consumeOptionalQuestion())
        }
        val first = parsePipe()
        if (matchStr(":")) {
            val endExpr = if (peek() == ']') null else parsePipe()
            if (!matchStr("]")) throw IllegalArgumentException("expected ']'")
            return JqExpr.Slice(target, first, endExpr, consumeOptionalQuestion())
        }
        if (!matchStr("]")) throw IllegalArgumentException("expected ']'")
        return JqExpr.Index(target, first, consumeOptionalQuestion())
    }

    private fun consumeOptionalQuestion(): Boolean {
        if (pos < src.length && src[pos] == '?') { pos++; return true }
        return false
    }

    private fun parsePrimary(): JqExpr {
        skipWs()
        if (pos >= src.length) throw IllegalArgumentException("unexpected end of jq filter")
        val ch = src[pos]
        return when {
            matchKeyword("as") -> throw UnsupportedFeatureException("variable binding 'as \$var' is not supported")
            matchKeyword("reduce") -> throw UnsupportedFeatureException("'reduce' is not supported")
            matchKeyword("foreach") -> throw UnsupportedFeatureException("'foreach' is not supported")
            matchKeyword("def") -> throw UnsupportedFeatureException("custom function 'def' is not supported")
            ch == '.' -> {
                pos++
                when {
                    pos < src.length && src[pos] == '.' -> throw UnsupportedFeatureException("recursive descent '..' is not supported")
                    pos < src.length && (src[pos].isLetter() || src[pos] == '_' || src[pos] == '"') -> {
                        val key = readFieldKeyAfterDot()
                        JqExpr.Field(JqExpr.Identity, key, consumeOptionalQuestion())
                    }
                    pos < src.length && src[pos] == '[' -> parseBracketSuffix(JqExpr.Identity)
                    else -> JqExpr.Identity
                }
            }
            ch == '(' -> {
                pos++
                val inner = parsePipe()
                if (!matchStr(")")) throw IllegalArgumentException("expected ')'")
                inner
            }
            ch == '[' -> {
                pos++
                skipWs()
                if (pos < src.length && src[pos] == ']') {
                    pos++
                    JqExpr.ArrayCtor(null)
                } else {
                    val inner = parsePipe()
                    if (!matchStr("]")) throw IllegalArgumentException("expected ']'")
                    JqExpr.ArrayCtor(inner)
                }
            }
            ch == '{' -> parseObjectCtor()
            ch == '"' -> parseStringExpr()
            ch == '$' -> { pos++; JqExpr.Var(readIdent()) }
            ch == '@' -> { pos++; JqExpr.Format(readIdent()) }
            ch.isDigit() -> parseNumber()
            matchKeyword("null") -> JqExpr.Lit(JsonNull)
            matchKeyword("true") -> JqExpr.Lit(JsonPrimitive(true))
            matchKeyword("false") -> JqExpr.Lit(JsonPrimitive(false))
            matchKeyword("if") -> parseIfElse()
            ch.isLetter() || ch == '_' -> {
                val name = readIdent()
                val callArgs = ArrayList<JqExpr>()
                if (matchStr("(")) {
                    skipWs()
                    if (pos < src.length && src[pos] != ')') {
                        callArgs.add(parsePipe())
                        while (matchStr(";")) callArgs.add(parsePipe())
                    }
                    if (!matchStr(")")) throw IllegalArgumentException("expected ')' after '$name(...)'")
                }
                JqExpr.Call(name, callArgs)
            }
            else -> throw IllegalArgumentException("unexpected character '$ch' in jq filter")
        }
    }

    private fun parseObjectCtor(): JqExpr {
        pos++
        val entries = ArrayList<Pair<JqExpr, JqExpr>>()
        skipWs()
        if (pos < src.length && src[pos] == '}') { pos++; return JqExpr.ObjectCtor(entries) }
        while (true) {
            skipWs()
            val keyExpr: JqExpr
            val valExpr: JqExpr
            if (pos < src.length && src[pos] == '(') {
                pos++
                keyExpr = parsePipe()
                if (!matchStr(")")) throw IllegalArgumentException("expected ')' in object key")
                if (!matchStr(":")) throw IllegalArgumentException("expected ':' after computed key")
                valExpr = parseAlt()
            } else if (pos < src.length && src[pos] == '"') {
                val kExpr = parseStringExpr()
                if (matchStr(":")) {
                    keyExpr = kExpr
                    valExpr = parseAlt()
                } else if (kExpr is JqExpr.Lit && kExpr.value is JsonPrimitive) {
                    keyExpr = kExpr
                    valExpr = JqExpr.Field(JqExpr.Identity, kExpr.value.content, optional = false)
                } else throw IllegalArgumentException("expected ':' in object construction")
            } else {
                val ident = readIdent()
                keyExpr = JqExpr.Lit(JsonPrimitive(ident))
                valExpr = if (matchStr(":")) parseAlt() else JqExpr.Field(JqExpr.Identity, ident, optional = false)
            }
            entries.add(keyExpr to valExpr)
            if (!matchStr(",")) break
            skipWs()
            if (pos < src.length && src[pos] == '}') break
        }
        if (!matchStr("}")) throw IllegalArgumentException("expected '}' in object construction")
        return JqExpr.ObjectCtor(entries)
    }

    private fun parseIfElse(): JqExpr {
        val branches = ArrayList<Pair<JqExpr, JqExpr>>()
        val cond = parsePipe()
        if (!matchKeyword("then")) throw IllegalArgumentException("expected 'then'")
        branches.add(cond to parsePipe())
        while (matchKeyword("elif")) {
            val c = parsePipe()
            if (!matchKeyword("then")) throw IllegalArgumentException("expected 'then' after 'elif'")
            branches.add(c to parsePipe())
        }
        val elseExpr = if (matchKeyword("else")) parsePipe() else null
        if (!matchKeyword("end")) throw IllegalArgumentException("expected 'end' to close 'if'")
        return JqExpr.IfElse(branches, elseExpr)
    }

    private fun readFieldKeyAfterDot(): String {
        if (pos < src.length && src[pos] == '"') {
            val s = parseStringExpr()
            if (s is JqExpr.Lit && s.value is JsonPrimitive) return s.value.content
            throw IllegalArgumentException("interpolation not allowed in dot field name")
        }
        return readIdent()
    }

    private fun readIdent(): String {
        skipWs()
        val start = pos
        if (pos >= src.length || !(src[pos].isLetter() || src[pos] == '_')) {
            throw IllegalArgumentException("expected identifier near '${src.substring(pos).take(12)}'")
        }
        pos++
        while (pos < src.length && (src[pos].isLetterOrDigit() || src[pos] == '_')) pos++
        return src.substring(start, pos)
    }

    private fun parseNumber(): JqExpr {
        val start = pos
        while (pos < src.length && src[pos].isDigit()) pos++
        var isFloat = false
        if (pos < src.length && src[pos] == '.' && src.getOrNull(pos + 1)?.isDigit() == true) {
            isFloat = true; pos++
            while (pos < src.length && src[pos].isDigit()) pos++
        }
        if (pos < src.length && (src[pos] == 'e' || src[pos] == 'E')) {
            isFloat = true; pos++
            if (pos < src.length && (src[pos] == '+' || src[pos] == '-')) pos++
            while (pos < src.length && src[pos].isDigit()) pos++
        }
        val raw = src.substring(start, pos)
        return JqExpr.Lit(if (isFloat) JsonPrimitive(raw.toDouble()) else JsonPrimitive(raw.toLong()))
    }

    private fun parseStringExpr(): JqExpr {
        pos++
        val parts = ArrayList<JqStrPart>()
        val buf = StringBuilder()
        while (pos < src.length) {
            val ch = src[pos++]
            if (ch == '"') {
                if (parts.isEmpty()) return JqExpr.Lit(JsonPrimitive(buf.toString()))
                if (buf.isNotEmpty()) parts.add(JqStrPart.Str(buf.toString()))
                return JqExpr.StrInterp(parts)
            }
            if (ch == '\\') {
                if (pos >= src.length) throw IllegalArgumentException("unterminated string escape")
                when (val esc = src[pos++]) {
                    '(' -> {
                        if (buf.isNotEmpty()) { parts.add(JqStrPart.Str(buf.toString())); buf.setLength(0) }
                        val sub = parsePipe()
                        if (!matchStr(")")) throw IllegalArgumentException("expected ')' in interpolation")
                        parts.add(JqStrPart.Sub(sub))
                    }
                    'n' -> buf.append('\n')
                    't' -> buf.append('\t')
                    'r' -> buf.append('\r')
                    '"' -> buf.append('"')
                    '\\' -> buf.append('\\')
                    '/' -> buf.append('/')
                    'u' -> {
                        if (pos + 4 > src.length) throw IllegalArgumentException("invalid \\u escape")
                        buf.append(src.substring(pos, pos + 4).toInt(16).toChar())
                        pos += 4
                    }
                    else -> buf.append(esc)
                }
            } else {
                buf.append(ch)
            }
        }
        throw IllegalArgumentException("unterminated string literal")
    }
}
