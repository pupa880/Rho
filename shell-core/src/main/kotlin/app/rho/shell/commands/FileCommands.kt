package app.rho.shell.commands

import app.rho.shell.core.CommandCategory
import app.rho.shell.core.CommandResult
import app.rho.shell.core.CommandSpec
import app.rho.shell.core.ParsedArgs
import app.rho.shell.core.commandSpec
import app.rho.shell.core.joinLinesWithTrailingNewline
import app.rho.shell.core.splitLinesPreserveEmpty

internal fun fileCommands(): List<CommandSpec> = listOf(
    commandSpec("cat", CommandCategory.FILE, "Concatenate and print files", "Usage: cat [-n] [FILE...]") { ctx ->
        val parsed = ParsedArgs.parse(ctx.args, booleanFlags = setOf("h", "help", "n")).getOrElse {
            return@commandSpec CommandResult.err("cat: ${it.message}")
        }
        val (text, err) = resolveTextOperands("cat", parsed.positionals, ctx.stdin, ctx)
        if (err != null) return@commandSpec err
        val input = text.orEmpty()
        if (!parsed.has("n")) return@commandSpec CommandResult.ok(input)
        val numbered = splitLinesPreserveEmpty(input).mapIndexed { i, l -> "${(i + 1).toString().padStart(4)}\t$l" }
        CommandResult.ok(joinLinesWithTrailingNewline(numbered))
    },
    commandSpec(
        name = "bat",
        category = CommandCategory.FILE,
        summary = "Plain file viewer with line numbers and line-range slicing",
        usage = "Usage: bat [-n|-p] [-r START:END] [FILE...]",
    ) { ctx ->
        val parsed = ParsedArgs.parse(
            ctx.args,
            booleanFlags = setOf("h", "help", "n", "number", "p", "plain", "P"),
            valueFlags = setOf("r", "line-range", "color", "style"),
            shortAliases = mapOf("r" to "line-range", "n" to "number", "p" to "plain"),
        ).getOrElse { return@commandSpec CommandResult.err("bat: ${it.message}") }
        val (text, err) = resolveTextOperands("bat", parsed.positionals, ctx.stdin, ctx)
        if (err != null) return@commandSpec err
        val lines = splitLinesPreserveEmpty(text.orEmpty())
        val range = parsed.string("line-range")
        var start = 1
        var end = lines.size
        if (range != null) {
            val parts = range.split(':', limit = 2)
            start = parts[0].toIntOrNull()?.coerceAtLeast(1) ?: 1
            end = if (parts.size == 2 && parts[1].isNotEmpty()) {
                parts[1].toIntOrNull()?.coerceAtMost(lines.size) ?: lines.size
            } else lines.size
        }
        val plain = parsed.has("plain") && !parsed.has("number")
        val slice = if (lines.isEmpty() || start > lines.size || start > end) emptyList() else {
            (start..end).map { idx ->
                val line = lines[idx - 1]
                if (plain) line else "${idx.toString().padStart(4)}  $line"
            }
        }
        CommandResult.ok(joinLinesWithTrailingNewline(slice))
    },
    commandSpec("head", CommandCategory.FILE, "Output the first lines/bytes", "Usage: head [-n N | -c N] [FILE...]") { ctx ->
        val (spec, byteSpec, operands, parseErr) = parseHeadTailArgs("head", ctx.args)
        if (parseErr != null) return@commandSpec parseErr
        val (text, err) = resolveTextOperands("head", operands, ctx.stdin, ctx)
        if (err != null) return@commandSpec err
        val input = text.orEmpty()
        if (byteSpec != null) {
            val n = byteSpec.toIntOrNull()?.coerceAtLeast(0) ?: return@commandSpec CommandResult.err("head: invalid -c '$byteSpec'")
            return@commandSpec CommandResult.ok(input.take(n))
        }
        val lines = splitLinesPreserveEmpty(input)
        val raw = spec ?: "10"
        val res = if (raw.startsWith("-")) {
            val drop = raw.substring(1).toIntOrNull()?.coerceAtLeast(0) ?: return@commandSpec CommandResult.err("head: invalid line count '$raw'")
            lines.dropLast(drop)
        } else {
            val n = raw.removePrefix("+").toIntOrNull()?.coerceAtLeast(0) ?: return@commandSpec CommandResult.err("head: invalid line count '$raw'")
            lines.take(n)
        }
        CommandResult.ok(joinLinesWithTrailingNewline(res))
    },
    commandSpec("tail", CommandCategory.FILE, "Output the last lines/bytes", "Usage: tail [-n N | -n +N | -c N] [FILE...]") { ctx ->
        val (spec, byteSpec, operands, parseErr) = parseHeadTailArgs("tail", ctx.args)
        if (parseErr != null) return@commandSpec parseErr
        val (text, err) = resolveTextOperands("tail", operands, ctx.stdin, ctx)
        if (err != null) return@commandSpec err
        val input = text.orEmpty()
        if (byteSpec != null) {
            val out = if (byteSpec.startsWith("+")) {
                val start = byteSpec.substring(1).toIntOrNull()?.coerceAtLeast(1) ?: return@commandSpec CommandResult.err("tail: invalid -c '$byteSpec'")
                input.drop(start - 1)
            } else {
                val n = byteSpec.removePrefix("-").toIntOrNull()?.coerceAtLeast(0) ?: return@commandSpec CommandResult.err("tail: invalid -c '$byteSpec'")
                input.takeLast(n)
            }
            return@commandSpec CommandResult.ok(out)
        }
        val lines = splitLinesPreserveEmpty(input)
        val raw = spec ?: "10"
        val res = if (raw.startsWith("+")) {
            val start = raw.substring(1).toIntOrNull()?.coerceAtLeast(1) ?: return@commandSpec CommandResult.err("tail: invalid line count '$raw'")
            lines.drop(start - 1)
        } else {
            val n = raw.removePrefix("-").toIntOrNull()?.coerceAtLeast(0) ?: return@commandSpec CommandResult.err("tail: invalid line count '$raw'")
            lines.takeLast(n)
        }
        CommandResult.ok(joinLinesWithTrailingNewline(res))
    },
    commandSpec("mkdir", CommandCategory.FILE, "Create directories", "Usage: mkdir [-p] DIR...") { ctx ->
        val parsed = ParsedArgs.parse(ctx.args, booleanFlags = setOf("h", "help", "p", "parents")).getOrElse {
            return@commandSpec CommandResult.err("mkdir: ${it.message}")
        }
        if (parsed.positionals.isEmpty()) return@commandSpec CommandResult.err("mkdir: missing operand")
        for (p in parsed.positionals) ctx.fs.mkdir(p, ctx.cwd, parents = parsed.has("p", "parents"))
        CommandResult.ok()
    },
    commandSpec("touch", CommandCategory.FILE, "Create empty file or update mtime", "Usage: touch FILE...") { ctx ->
        val paths = ctx.args.filterNot { it == "--" || it.startsWith("-") }
        if (paths.isEmpty()) return@commandSpec CommandResult.err("touch: missing operand")
        val now = ctx.nowProvider()
        for (p in paths) {
            val f = ctx.fs.resolve(p, ctx.cwd)
            if (f.exists()) f.setLastModified(now) else ctx.fs.writeBytes(p, ByteArray(0), ctx.cwd)
        }
        CommandResult.ok()
    },
    commandSpec("cp", CommandCategory.FILE, "Copy files or directories", "Usage: cp [-r] SRC... DST") { ctx ->
        val parsed = ParsedArgs.parse(ctx.args, booleanFlags = setOf("h", "help", "r", "R", "a", "f", "p")).getOrElse {
            return@commandSpec CommandResult.err("cp: ${it.message}")
        }
        if (parsed.positionals.size < 2) return@commandSpec CommandResult.err("cp: requires source and destination")
        val dst = parsed.positionals.last()
        val srcs = parsed.positionals.dropLast(1)
        if (srcs.size > 1 && !ctx.fs.resolve(dst, ctx.cwd).isDirectory) {
            return@commandSpec CommandResult.err("cp: target '$dst' is not a directory")
        }
        val rec = parsed.has("r", "R", "a")
        for (s in srcs) ctx.fs.copy(s, dst, ctx.cwd, rec)
        CommandResult.ok()
    },
    commandSpec("mv", CommandCategory.FILE, "Move or rename files", "Usage: mv SRC... DST") { ctx ->
        val parsed = ParsedArgs.parse(ctx.args, booleanFlags = setOf("h", "help", "f", "n")).getOrElse {
            return@commandSpec CommandResult.err("mv: ${it.message}")
        }
        if (parsed.positionals.size < 2) return@commandSpec CommandResult.err("mv: requires source and destination")
        val dst = parsed.positionals.last()
        val srcs = parsed.positionals.dropLast(1)
        if (srcs.size > 1 && !ctx.fs.resolve(dst, ctx.cwd).isDirectory) {
            return@commandSpec CommandResult.err("mv: target '$dst' is not a directory")
        }
        for (s in srcs) ctx.fs.move(s, dst, ctx.cwd)
        CommandResult.ok()
    },
    commandSpec("rm", CommandCategory.FILE, "Remove files or directories", "Usage: rm [-r] [-f] PATH...") { ctx ->
        val parsed = ParsedArgs.parse(ctx.args, booleanFlags = setOf("h", "help", "r", "R", "f")).getOrElse {
            return@commandSpec CommandResult.err("rm: ${it.message}")
        }
        val force = parsed.has("f")
        if (parsed.positionals.isEmpty()) {
            return@commandSpec if (force) CommandResult.ok() else CommandResult.err("rm: missing operand")
        }
        val rec = parsed.has("r", "R")
        for (p in parsed.positionals) ctx.fs.delete(p, ctx.cwd, rec, force)
        CommandResult.ok()
    },
    commandSpec("tee", CommandCategory.FILE, "Read stdin and write to stdout and files", "Usage: tee [-a] [FILE...]") { ctx ->
        val parsed = ParsedArgs.parse(ctx.args, booleanFlags = setOf("h", "help", "a", "append")).getOrElse {
            return@commandSpec CommandResult.err("tee: ${it.message}")
        }
        val append = parsed.has("a", "append")
        for (p in parsed.positionals) ctx.fs.writeText(p, ctx.stdin, ctx.cwd, append)
        CommandResult.ok(ctx.stdin)
    },
)

private data class HeadTailParsed(
    val lineSpec: String?,
    val byteSpec: String?,
    val operands: List<String>,
    val error: CommandResult?,
)

private fun parseHeadTailArgs(cmd: String, args: List<String>): HeadTailParsed {
    var lineSpec: String? = null
    var byteSpec: String? = null
    val operands = ArrayList<String>()
    var i = 0
    while (i < args.size) {
        val a = args[i]
        when {
            a == "--" -> { operands.addAll(args.subList(i + 1, args.size)); break }
            a == "-n" -> lineSpec = args.getOrNull(++i) ?: return HeadTailParsed(null, null, emptyList(), CommandResult.err("$cmd: -n requires a value"))
            a.startsWith("-n") && a.length > 2 -> lineSpec = a.substring(2)
            a.startsWith("--lines=") -> lineSpec = a.substringAfter('=')
            a == "-c" -> byteSpec = args.getOrNull(++i) ?: return HeadTailParsed(null, null, emptyList(), CommandResult.err("$cmd: -c requires a value"))
            a.startsWith("-c") && a.length > 2 -> byteSpec = a.substring(2)
            a.length >= 2 && a[0] == '-' && (a[1].isDigit() || (a[1] == '+' && a.length > 2)) -> lineSpec = a.substring(1)
            a.startsWith("-") && a != "-" -> return HeadTailParsed(null, null, emptyList(), CommandResult.err("$cmd: unsupported flag '$a'"))
            else -> operands.add(a)
        }
        i++
    }
    return HeadTailParsed(lineSpec, byteSpec, operands, null)
}
