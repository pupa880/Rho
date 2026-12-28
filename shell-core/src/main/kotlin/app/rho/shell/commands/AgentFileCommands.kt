package app.rho.shell.commands

import app.rho.shell.core.CliErrorCode
import app.rho.shell.core.CommandCategory
import app.rho.shell.core.CommandResult
import app.rho.shell.core.CommandSpec
import app.rho.shell.core.ParsedArgs
import app.rho.shell.core.VirtualFs
import app.rho.shell.core.commandSpec
import app.rho.shell.core.splitLinesPreserveEmpty

private const val DEFAULT_READ_LIMIT = 200
private const val MAX_READ_LIMIT = 2000

/**
 * High-level LLM-friendly file commands: `read`, `write`, and `replace`.
 */
internal fun agentFileCommands(): List<CommandSpec> = listOf(
    readCommand(),
    writeCommand(),
    replaceCommand(),
)

private fun readCommand(): CommandSpec = commandSpec(
    name = "read",
    category = CommandCategory.FILE,
    summary = "Read a text file with line numbers and safe pagination",
    usage = """
Usage: read [-r START:END] [--offset LINE] [--limit LINES] [-p|--plain] FILE
  -r, --range START:END  1-indexed inclusive line range (e.g. 1:100, 50:, :80)
  --offset LINE          1-indexed start line (default 1)
  --limit LINES          Max lines to show (default $DEFAULT_READ_LIMIT, max $MAX_READ_LIMIT)
  -p, --plain            Omit line numbers and header/footer framing
""".trimIndent(),
) { ctx ->
    val parsed = ParsedArgs.parse(
        ctx.args,
        booleanFlags = setOf("h", "help", "p", "plain"),
        valueFlags = setOf("r", "range", "offset", "limit"),
        shortAliases = mapOf("r" to "range", "p" to "plain"),
    ).getOrElse { return@commandSpec CommandResult.err("read: ${it.message}") }

    if (parsed.positionals.isEmpty()) {
        return@commandSpec CommandResult.err("read: missing FILE operand")
    }
    if (parsed.positionals.size > 1) {
        return@commandSpec CommandResult.err("read: expected a single FILE operand")
    }

    val rawPath = parsed.positionals[0]
    val file = ctx.fs.resolve(rawPath, ctx.cwd)
    val relPath = "/" + ctx.fs.toRelativePath(file)
    val text = ctx.fs.readText(rawPath, ctx.cwd)
    val lines = splitLinesPreserveEmpty(text)
    val plain = parsed.has("plain")

    if (lines.isEmpty()) {
        return@commandSpec CommandResult.ok(if (plain) "" else "# $relPath (empty file, 0 lines)\n")
    }

    val total = lines.size
    val rangeSpec = parsed.string("range")
    val start: Int
    val end: Int
    if (rangeSpec != null) {
        val parts = rangeSpec.split(':', limit = 2)
        val rawStart = parts[0].trim()
        val rawEnd = parts.getOrNull(1)?.trim().orEmpty()
        start = if (rawStart.isEmpty()) {
            1
        } else {
            rawStart.toIntOrNull()?.takeIf { it >= 1 }
                ?: return@commandSpec CommandResult.err("read: invalid range start '$rawStart'")
        }
        end = if (parts.size == 1) {
            minOf(start, total)
        } else if (rawEnd.isEmpty()) {
            minOf(start + MAX_READ_LIMIT - 1, total)
        } else {
            val parsedEnd = rawEnd.toIntOrNull()?.takeIf { it >= 1 }
                ?: return@commandSpec CommandResult.err("read: invalid range end '$rawEnd'")
            minOf(parsedEnd, total)
        }
    } else {
        start = parsed.int("offset", default = 1, min = 1).getOrElse {
            return@commandSpec CommandResult.err("read: ${it.message}")
        }
        val limit = parsed.int("limit", default = DEFAULT_READ_LIMIT, min = 1, max = MAX_READ_LIMIT).getOrElse {
            return@commandSpec CommandResult.err("read: ${it.message}")
        }
        end = minOf(start + limit - 1, total)
    }

    if (start > total || start > end) {
        return@commandSpec CommandResult.ok(
            if (plain) "" else "# $relPath (requested start $start > total $total lines)\n",
        )
    }

    val width = end.toString().length.coerceAtLeast(4)
    val out = buildString {
        if (!plain) {
            append("# ").append(relPath)
            append(" (lines ").append(start).append('-').append(end).append(" of ").append(total).appendLine(")")
        }
        for (idx in start..end) {
            val line = lines[idx - 1]
            if (plain) {
                appendLine(line)
            } else {
                append(idx.toString().padStart(width)).append(" | ").appendLine(line)
            }
        }
        if (!plain && end < total) {
            val nextStart = end + 1
            val nextEnd = minOf(nextStart + DEFAULT_READ_LIMIT - 1, total)
            append("[more: lines ").append(nextStart).append('-').append(total)
            append("; next: read -r ").append(nextStart).append(':').append(nextEnd).append(' ').append(relPath).appendLine("]")
        }
    }
    CommandResult.ok(out)
}

private fun writeCommand(): CommandSpec = commandSpec(
    name = "write",
    category = CommandCategory.FILE,
    summary = "Write or append text to a workspace file (from arg or stdin/heredoc)",
    usage = """
Usage: write [-a|--append] [-x|--create-only] FILE [CONTENT]
Reads from stdin (e.g. heredoc `write file.txt <<'EOF'`) when CONTENT is omitted.
Automatically creates parent directories.
""".trimIndent(),
) { ctx ->
    val parsed = ParsedArgs.parse(
        ctx.args,
        booleanFlags = setOf("h", "help", "a", "append", "x", "create-only", "no-clobber"),
        shortAliases = mapOf("a" to "append", "x" to "create-only"),
    ).getOrElse { return@commandSpec CommandResult.err("write: ${it.message}") }

    if (parsed.positionals.isEmpty()) {
        return@commandSpec CommandResult.err("write: missing FILE operand")
    }
    if (parsed.positionals.size > 2) {
        return@commandSpec CommandResult.err("write: too many positional arguments (expected FILE [CONTENT])")
    }

    val rawPath = parsed.positionals[0]
    val append = parsed.has("append")
    val createOnly = parsed.has("create-only", "no-clobber")
    val target = ctx.fs.resolve(rawPath, ctx.cwd)
    if (createOnly && target.exists()) {
        return@commandSpec CommandResult.err(
            "write: file already exists: '$rawPath'",
            code = CliErrorCode.INVALID_ARGS,
            exitCode = 1,
        )
    }

    val content = if (parsed.positionals.size == 2) parsed.positionals[1] else ctx.stdin
    val written = ctx.fs.writeText(rawPath, content, ctx.cwd, append = append)
    val relPath = "/" + ctx.fs.toRelativePath(written)
    val bytes = content.toByteArray(Charsets.UTF_8).size.toLong()
    val lineCount = splitLinesPreserveEmpty(content).size
    val verb = if (append) "appended" else "wrote"
    CommandResult.ok("$verb $relPath ($lineCount lines, ${VirtualFs.formatHumanSize(bytes)})\n")
}

private data class ReplaceBlock(val oldText: String, val newText: String)

private fun replaceCommand(): CommandSpec = commandSpec(
    name = "replace",
    category = CommandCategory.EDIT,
    summary = "Exact literal find-and-replace in a file with uniqueness guard",
    usage = """
Usage:
  replace [--all] [--dry-run] FILE OLD NEW
  replace [--all] [--dry-run] FILE <<'EOF'
  <<<<<<< OLD
  exact existing text
  =======
  replacement text
  >>>>>>> NEW
  EOF
Flags:
  --all      Replace all occurrences (default requires exactly 1 match)
  --dry-run  Preview result without modifying FILE
""".trimIndent(),
) { ctx ->
    val parsed = ParsedArgs.parse(
        ctx.args,
        booleanFlags = setOf("h", "help", "all", "dry-run"),
    ).getOrElse { return@commandSpec CommandResult.err("replace: ${it.message}") }

    if (parsed.positionals.isEmpty()) {
        return@commandSpec CommandResult.err("replace: missing FILE operand")
    }

    val rawPath = parsed.positionals[0]
    val replaceAll = parsed.has("all")
    val dryRun = parsed.has("dry-run")

    val blocks: List<ReplaceBlock> = when (parsed.positionals.size) {
        3 -> listOf(ReplaceBlock(oldText = parsed.positionals[1], newText = parsed.positionals[2]))
        1 -> {
            if (ctx.stdin.isBlank()) {
                return@commandSpec CommandResult.err("replace: provide OLD NEW args or search/replace blocks via stdin")
            }
            parseReplaceBlocks(ctx.stdin).getOrElse {
                return@commandSpec CommandResult.err("replace: ${it.message}")
            }
        }
        else -> return@commandSpec CommandResult.err("replace: expected FILE OLD NEW, or FILE with stdin blocks")
    }

    val original = ctx.fs.readText(rawPath, ctx.cwd)
    val file = ctx.fs.resolve(rawPath, ctx.cwd)
    val relPath = "/" + ctx.fs.toRelativePath(file)

    var current = original
    var totalReplacements = 0
    val summaries = ArrayList<String>(blocks.size)

    for ((idx, block) in blocks.withIndex()) {
        if (block.oldText.isEmpty()) {
            return@commandSpec CommandResult.err("replace: block #${idx + 1} OLD text cannot be empty")
        }
        val matchOffsets = findAllLiteralOffsets(current, block.oldText)
        if (matchOffsets.isEmpty()) {
            return@commandSpec CommandResult.err(
                "replace: target text not found in '$relPath'${if (blocks.size > 1) " (block #${idx + 1})" else ""}",
                code = CliErrorCode.NOT_FOUND,
                exitCode = 1,
            )
        }
        if (matchOffsets.size > 1 && !replaceAll) {
            val lineNums = matchOffsets.take(8).map { lineNumberAt(current, it) }.joinToString(", ")
            val extra = if (matchOffsets.size > 8) ", ..." else ""
            return@commandSpec CommandResult.err(
                "replace: target text matched ${matchOffsets.size} times in '$relPath' (lines $lineNums$extra); include more context or pass --all",
                code = CliErrorCode.INVALID_ARGS,
                exitCode = 1,
            )
        }

        val firstLine = lineNumberAt(current, matchOffsets.first())
        val updated = if (replaceAll) {
            totalReplacements += matchOffsets.size
            current.replace(block.oldText, block.newText)
        } else {
            totalReplacements += 1
            val pos = matchOffsets.first()
            current.substring(0, pos) + block.newText + current.substring(pos + block.oldText.length)
        }
        val countLabel = if (replaceAll && matchOffsets.size > 1) "${matchOffsets.size} occurrences" else "line $firstLine"
        summaries.add(countLabel)
        current = updated
    }

    if (!dryRun) {
        ctx.fs.writeText(rawPath, current, ctx.cwd, append = false)
    }

    val prefix = if (dryRun) "[dry-run] would update" else "replaced"
    val lineCount = splitLinesPreserveEmpty(current).size
    CommandResult.ok("$prefix $relPath ($totalReplacements replacement(s): ${summaries.joinToString("; ")}; $lineCount lines)\n")
}

private fun parseReplaceBlocks(input: String): Result<List<ReplaceBlock>> {
    val lines = input.replace("\r\n", "\n").split('\n')
    val blocks = ArrayList<ReplaceBlock>()
    var i = 0
    while (i < lines.size) {
        val line = lines[i]
        if (line.trim().isEmpty()) {
            i++
            continue
        }
        if (!line.startsWith("<<<<<<<")) {
            return Result.failure(IllegalArgumentException("expected '<<<<<<< OLD' marker at stdin line ${i + 1}"))
        }
        i++
        val oldLines = ArrayList<String>()
        while (i < lines.size && lines[i].trim() != "=======") {
            oldLines.add(lines[i])
            i++
        }
        if (i >= lines.size) {
            return Result.failure(IllegalArgumentException("missing '=======' separator in replace block"))
        }
        i++ // skip =======
        val newLines = ArrayList<String>()
        while (i < lines.size && !lines[i].startsWith(">>>>>>>")) {
            newLines.add(lines[i])
            i++
        }
        if (i >= lines.size) {
            return Result.failure(IllegalArgumentException("missing '>>>>>>> NEW' terminator in replace block"))
        }
        i++ // skip >>>>>>>
        blocks.add(ReplaceBlock(oldLines.joinToString("\n"), newLines.joinToString("\n")))
    }
    if (blocks.isEmpty()) {
        return Result.failure(IllegalArgumentException("no replace blocks found in stdin"))
    }
    return Result.success(blocks)
}

private fun findAllLiteralOffsets(text: String, needle: String): List<Int> {
    val offsets = ArrayList<Int>()
    var from = 0
    while (from <= text.length - needle.length) {
        val idx = text.indexOf(needle, startIndex = from)
        if (idx < 0) break
        offsets.add(idx)
        from = idx + needle.length
    }
    return offsets
}

private fun lineNumberAt(text: String, offset: Int): Int {
    var line = 1
    val end = offset.coerceIn(0, text.length)
    for (i in 0 until end) {
        if (text[i] == '\n') line++
    }
    return line
}
