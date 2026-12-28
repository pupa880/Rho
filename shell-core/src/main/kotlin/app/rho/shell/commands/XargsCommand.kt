package app.rho.shell.commands

import app.rho.shell.core.CommandCategory
import app.rho.shell.core.CommandResult
import app.rho.shell.core.CommandSpec
import app.rho.shell.core.ParsedArgs
import app.rho.shell.core.commandSpec

internal fun xargsCommand(): CommandSpec = commandSpec(
    name = "xargs",
    category = CommandCategory.TEXT,
    summary = "Build and execute command lines from stdin",
    usage = "Usage: xargs [-0] [-r] [-n NUM] [-d DELIM] [-I REPLACE] [COMMAND [ARGS...]]",
) { ctx ->
    val parsed = ParsedArgs.parse(
        ctx.args,
        booleanFlags = setOf("h", "help", "0", "r", "no-run-if-empty"),
        valueFlags = setOf("n", "d", "I"),
        stopAtFirstPositional = true,
    ).getOrElse { return@commandSpec CommandResult.err("xargs: ${it.message}") }

    val rawInput = ctx.stdin
    val items: List<String> = when {
        parsed.has("0") -> rawInput.split('\u0000').filter { it.isNotEmpty() }
        parsed.string("d") != null -> {
            val d = parsed.string("d")!!.replace("\\n", "\n").replace("\\t", "\t")
            rawInput.split(d).filter { it.isNotEmpty() }
        }
        parsed.string("I") != null -> rawInput.replace("\r\n", "\n").split('\n').map { it.trim() }.filter { it.isNotEmpty() }
        else -> rawInput.trim().takeIf { it.isNotEmpty() }?.split(Regex("\\s+")).orEmpty()
    }

    if (items.isEmpty()) {
        return@commandSpec if (parsed.has("r", "no-run-if-empty")) CommandResult.ok() else CommandResult.ok()
    }

    val cmdTemplate = parsed.positionals.ifEmpty { listOf("echo") }
    val replaceStr = parsed.string("I")
    val batchSize = parsed.int("n", default = items.size.coerceAtLeast(1), min = 1, max = 10_000).getOrElse { items.size.coerceAtLeast(1) }

    val outBuf = StringBuilder()
    val errBuf = StringBuilder()
    var lastExit = 0

    if (replaceStr != null) {
        for (item in items) {
            val argv = cmdTemplate.map { it.replace(replaceStr, item) }
            val res = ctx.subExecutor(argv, "")
            if (res.stdout.isNotEmpty()) outBuf.append(res.stdout)
            if (res.stderr.isNotEmpty()) errBuf.append(res.stderr)
            if (res.exitCode != 0) lastExit = res.exitCode
        }
    } else {
        for (chunk in items.chunked(batchSize)) {
            val argv = cmdTemplate + chunk
            val res = ctx.subExecutor(argv, "")
            if (res.stdout.isNotEmpty()) outBuf.append(res.stdout)
            if (res.stderr.isNotEmpty()) errBuf.append(res.stderr)
            if (res.exitCode != 0) lastExit = res.exitCode
        }
    }

    CommandResult(stdout = outBuf.toString(), stderr = errBuf.toString(), exitCode = lastExit)
}
