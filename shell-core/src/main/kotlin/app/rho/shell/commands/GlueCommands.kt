package app.rho.shell.commands

import app.rho.shell.core.CliErrorCode
import app.rho.shell.core.CommandAttachment
import app.rho.shell.core.CommandCategory
import app.rho.shell.core.CommandResult
import app.rho.shell.core.CommandSpec
import app.rho.shell.core.ShellParser
import app.rho.shell.core.commandSpec
import java.io.File
import java.util.Locale

internal fun glueCommands(): List<CommandSpec> = listOf(
    commandSpec("echo", CommandCategory.SHELL, "Print arguments to stdout", "Usage: echo [-n] [-e|-E] [TEXT...]", handlesOwnHelp = true) { ctx ->
        var noNewline = false
        var esc = false
        var i = 0
        while (i < ctx.args.size) {
            val a = ctx.args[i]
            if (a.length >= 2 && a[0] == '-' && a.drop(1).all { it == 'n' || it == 'e' || it == 'E' }) {
                for (c in a.drop(1)) when (c) {
                    'n' -> noNewline = true
                    'e' -> esc = true
                    'E' -> esc = false
                }
                i++
            } else break
        }
        val joined = ctx.args.subList(i, ctx.args.size).joinToString(" ")
        val text = if (esc) unescape(joined) else joined
        CommandResult.ok(if (noNewline) text else "$text\n")
    },
    commandSpec("printf", CommandCategory.SHELL, "Format and print text", "Usage: printf FORMAT [ARGS...]", handlesOwnHelp = true) { ctx ->
        if (ctx.args.isEmpty()) return@commandSpec CommandResult.err("printf: missing format string")
        val fmt = ctx.args[0]
        val params = ctx.args.drop(1)
        val out = StringBuilder()
        var pi = 0
        var i = 0
        while (i < fmt.length) {
            val ch = fmt[i]
            if (ch == '\\' && i + 1 < fmt.length) {
                when (fmt[i + 1]) {
                    'n' -> out.append('\n')
                    't' -> out.append('\t')
                    'r' -> out.append('\r')
                    '\\' -> out.append('\\')
                    else -> out.append('\\').append(fmt[i + 1])
                }
                i += 2; continue
            }
            if (ch == '%' && i + 1 < fmt.length) {
                if (fmt[i + 1] == '%') { out.append('%'); i += 2; continue }
                val start = i + 1
                var end = start
                while (end < fmt.length && fmt[end] in "-+0123456789. ") end++
                if (end < fmt.length) {
                    val conv = fmt[end]
                    val mod = fmt.substring(start, end)
                    val v = params.getOrNull(pi++).orEmpty()
                    val formatted = when (conv) {
                        's' -> if (mod.isEmpty()) v else String.format(Locale.US, "%${mod}s", v)
                        'd', 'i' -> String.format(Locale.US, "%${mod}d", v.toLongOrNull() ?: 0L)
                        'f' -> String.format(Locale.US, "%${mod}f", v.toDoubleOrNull() ?: 0.0)
                        'x' -> String.format(Locale.US, "%${mod}x", v.toLongOrNull() ?: 0L)
                        else -> "%$mod$conv"
                    }
                    out.append(formatted)
                    i = end + 1; continue
                }
            }
            out.append(ch); i++
        }
        CommandResult.ok(out.toString())
    },
    commandSpec("true", CommandCategory.SHELL, "Return exit status 0", "Usage: true") { CommandResult.ok() },
    commandSpec("false", CommandCategory.SHELL, "Return exit status 1", "Usage: false") {
        CommandResult(exitCode = 1)
    },
    commandSpec(
        name = "test",
        aliases = listOf("["),
        category = CommandCategory.SHELL,
        summary = "Evaluate conditional expression",
        usage = "Usage: test EXPR | [ EXPR ]\nSupports: -e -f -d -s -z -n, = != -eq -ne -lt -le -gt -ge, ! -a -o ( )",
        handlesOwnHelp = true,
    ) { ctx ->
        val tokens = if (ctx.args.lastOrNull() == "]") ctx.args.dropLast(1) else ctx.args
        val ok = evalTest(tokens, ctx.fs, ctx.cwd)
        CommandResult(exitCode = if (ok) 0 else 1)
    },
    commandSpec("env", CommandCategory.SHELL, "Print session environment variables", "Usage: env") { ctx ->
        val text = ctx.env.entries.joinToString("\n") { (k, v) -> "$k=$v" }
        CommandResult.ok(if (text.isEmpty()) "" else "$text\n")
    },
    commandSpec("export", CommandCategory.SHELL, "Set environment variables", "Usage: export NAME=VALUE...") { ctx ->
        for (arg in ctx.args) {
            val eq = arg.indexOf('=')
            if (eq > 0) {
                val name = arg.substring(0, eq)
                if (!ShellParser.isValidVarName(name)) {
                    return@commandSpec CommandResult.err("export: '$arg': not a valid identifier")
                }
                ctx.env[name] = arg.substring(eq + 1)
            }
        }
        CommandResult.ok()
    },
    commandSpec("which", CommandCategory.SHELL, "Show command resolution", "Usage: which NAME...") { ctx ->
        if (ctx.args.isEmpty()) return@commandSpec CommandResult.err("which: missing command name")
        val out = StringBuilder()
        var missing = false
        for (name in ctx.args) {
            val spec = ctx.registry.resolve(name)
            if (spec != null) {
                val aliasNote = if (spec.name != name) " (alias for ${spec.name})" else ""
                out.appendLine("/bin/${spec.name}$aliasNote")
            } else {
                missing = true
                out.appendLine("$name not found")
            }
        }
        CommandResult(stdout = out.toString(), exitCode = if (missing) 1 else 0)
    },
    commandSpec("help", CommandCategory.SHELL, "List commands or show command usage", "Usage: help [COMMAND]") { ctx ->
        val target = ctx.args.firstOrNull()
        if (target != null) {
            val spec = ctx.registry.resolve(target)
                ?: return@commandSpec CommandResult.err("help: unknown command '$target'", CliErrorCode.UNKNOWN_COMMAND, 1)
            return@commandSpec CommandResult.ok("${spec.name}: ${spec.summary}\n${spec.usage.trimEnd()}\n")
        }
        val sb = StringBuilder()
        sb.appendLine("rho-cli virtual shell (sandboxed at /)")
        for ((cat, specs) in ctx.registry.byCategory()) {
            val names = specs.joinToString(" ") { it.name }
            sb.appendLine("  ${cat.title.padEnd(10)} $names")
        }
        sb.appendLine("Run '<cmd> -h' for flags and usage.")
        CommandResult.ok(sb.toString())
    },
    commandSpec("clear", CommandCategory.SHELL, "Clear terminal screen", "Usage: clear") {
        CommandResult.ok(attachments = listOf(CommandAttachment.ClearScreen()))
    },
    commandSpec("history", CommandCategory.SHELL, "Show command history", "Usage: history [-c | N]") { ctx ->
        if (ctx.args.firstOrNull() == "-c") {
            ctx.session.history.clear()
            return@commandSpec CommandResult.ok()
        }
        val limit = ctx.args.firstOrNull()?.toIntOrNull()
        val list = if (limit != null && limit >= 0) ctx.session.history.takeLast(limit) else ctx.session.history
        val offset = ctx.session.history.size - list.size
        val sb = StringBuilder()
        list.forEachIndexed { idx, cmd -> sb.appendLine("${(offset + idx + 1).toString().padStart(4)}  $cmd") }
        CommandResult.ok(sb.toString())
    },
)

private fun evalTest(raw: List<String>, fs: app.rho.shell.core.VirtualFs, cwd: String): Boolean =
    if (raw.isEmpty()) false else TestExprParser(raw, fs, cwd).parseOr()

private class TestExprParser(
    private val raw: List<String>,
    private val fs: app.rho.shell.core.VirtualFs,
    private val cwd: String,
) {
    private var pos = 0

    fun parseOr(): Boolean {
        var left = parseAnd()
        while (pos < raw.size && raw[pos] == "-o") {
            pos++
            val right = parseAnd()
            left = left || right
        }
        return left
    }

    private fun parseAnd(): Boolean {
        var left = parseNot()
        while (pos < raw.size && raw[pos] == "-a") {
            pos++
            val right = parseNot()
            left = left && right
        }
        return left
    }

    private fun parseNot(): Boolean {
        if (pos < raw.size && raw[pos] == "!") {
            pos++
            return !parseNot()
        }
        return parsePrimary()
    }

    private fun parsePrimary(): Boolean {
        if (pos >= raw.size) return false
        if (raw[pos] == "(") {
            pos++
            val inner = parseOr()
            if (pos < raw.size && raw[pos] == ")") pos++
            return inner
        }
        val t0 = raw[pos]
        if (pos + 2 < raw.size && raw[pos + 1] in setOf("=", "==", "!=", "-eq", "-ne", "-lt", "-le", "-gt", "-ge")) {
            val op = raw[pos + 1]; val b = raw[pos + 2]
            pos += 3
            return when (op) {
                "=", "==" -> t0 == b
                "!=" -> t0 != b
                "-eq" -> t0.toLongOrNull() == b.toLongOrNull()
                "-ne" -> t0.toLongOrNull() != b.toLongOrNull()
                "-lt" -> (t0.toLongOrNull() ?: 0L) < (b.toLongOrNull() ?: 0L)
                "-le" -> (t0.toLongOrNull() ?: 0L) <= (b.toLongOrNull() ?: 0L)
                "-gt" -> (t0.toLongOrNull() ?: 0L) > (b.toLongOrNull() ?: 0L)
                "-ge" -> (t0.toLongOrNull() ?: 0L) >= (b.toLongOrNull() ?: 0L)
                else -> false
            }
        }
        if (pos + 1 < raw.size && t0 in setOf("-z", "-n", "-e", "-f", "-d", "-s")) {
            val arg = raw[pos + 1]
            pos += 2
            val resolved = runCatching { fs.resolve(arg, cwd) }.getOrNull()
            return when (t0) {
                "-z" -> arg.isEmpty()
                "-n" -> arg.isNotEmpty()
                "-e" -> resolved?.exists() == true
                "-f" -> resolved?.isFile == true
                "-d" -> resolved?.isDirectory == true
                "-s" -> resolved?.let { it.exists() && it.length() > 0L } == true
                else -> false
            }
        }
        pos++
        return t0.isNotEmpty()
    }
}

private fun unescape(text: String): String {
    val sb = StringBuilder(text.length)
    var i = 0
    while (i < text.length) {
        val ch = text[i]
        if (ch == '\\' && i + 1 < text.length) {
            when (text[i + 1]) {
                'n' -> sb.append('\n')
                't' -> sb.append('\t')
                'r' -> sb.append('\r')
                '\\' -> sb.append('\\')
                else -> sb.append('\\').append(text[i + 1])
            }
            i += 2
        } else {
            sb.append(ch); i++
        }
    }
    return sb.toString()
}

internal fun resolveTextOperands(
    cmd: String,
    operands: List<String>,
    stdin: String,
    ctx: app.rho.shell.core.CommandContext,
): Pair<String?, CommandResult?> {
    if (operands.isEmpty()) return stdin to null
    val sb = StringBuilder()
    for (op in operands) {
        if (op == "-") { sb.append(stdin); continue }
        val text = try {
            ctx.fs.readText(op, ctx.cwd)
        } catch (e: SecurityException) {
            return null to CommandResult.err("$cmd: ${e.message}", CliErrorCode.PERMISSION_DENIED, 1)
        } catch (e: NoSuchFileException) {
            return null to CommandResult.err("$cmd: ${e.reason ?: "No such file: '$op'"}", CliErrorCode.NOT_FOUND, 1)
        } catch (e: Exception) {
            return null to CommandResult.err("$cmd: ${e.message ?: "Cannot read '$op'"}", CliErrorCode.IO_ERROR, 1)
        }
        sb.append(text)
    }
    return sb.toString() to null
}

internal fun formatTimestamp(ms: Long): String =
    java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(java.util.Date(ms))

internal fun countFileLines(file: File): Int {
    var count = 0
    var lastByte = -1
    file.inputStream().buffered().use { ins ->
        val buf = ByteArray(8192)
        while (true) {
            val n = ins.read(buf)
            if (n <= 0) break
            for (i in 0 until n) if (buf[i] == '\n'.code.toByte()) count++
            lastByte = buf[n - 1].toInt()
        }
    }
    return if (lastByte != -1 && lastByte != '\n'.code) count + 1 else count
}
