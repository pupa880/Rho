package app.rho.shell.commands

import app.rho.shell.core.CliErrorCode
import app.rho.shell.core.CommandCategory
import app.rho.shell.core.CommandResult
import app.rho.shell.core.CommandSpec
import app.rho.shell.core.ParsedArgs
import app.rho.shell.core.commandSpec
import kotlinx.coroutines.withTimeoutOrNull

private const val TIMEOUT_EXIT_CODE = 124
private const val TIMEOUT_INTERNAL_ERROR_EXIT_CODE = 125

private val DURATION_RE = Regex("""^([0-9]+(?:\.[0-9]+)?|\.[0-9]+)(ms|s|m|h|d)?$""", RegexOption.IGNORE_CASE)

internal fun timeoutCommand(): CommandSpec = commandSpec(
    name = "timeout",
    category = CommandCategory.SHELL,
    summary = "Run a command with a time limit",
    usage = """
        Usage: timeout [OPTION] DURATION COMMAND [ARG...]
        Run COMMAND, cancelling it if still running after DURATION.
        DURATION is a non-negative number with optional suffix: ms, s (default), m, h, d; 0 disables the limit.
        Exit status is 124 on timeout, 125 on invalid timeout options, or COMMAND's exit status.
        Options:
          --preserve-status       exit with 128+SIGNAL instead of 124 when timed out
          -s, --signal=SIGNAL     signal name or number for --preserve-status (default: TERM)
          -k, --kill-after=DUR    accepted for GNU compatibility
          --foreground            accepted for GNU compatibility
          -v, --verbose           diagnose to stderr when timeout occurs
          -h, --help              display this help and exit
    """.trimIndent(),
    handlesOwnHelp = true,
) { ctx ->
    val parsed = ParsedArgs.parse(
        args = ctx.args,
        booleanFlags = setOf("h", "help", "preserve-status", "foreground", "v", "verbose"),
        valueFlags = setOf("s", "signal", "k", "kill-after"),
        shortAliases = mapOf("s" to "signal", "k" to "kill-after", "v" to "verbose"),
        stopAtFirstPositional = true,
    ).getOrElse { err ->
        return@commandSpec CommandResult.err(
            message = "timeout: ${err.message}",
            code = CliErrorCode.INVALID_ARGS,
            exitCode = TIMEOUT_INTERNAL_ERROR_EXIT_CODE,
        )
    }

    if (parsed.has("h", "help")) {
        return@commandSpec CommandResult.ok(
            "timeout: Run a command with a time limit\n" +
                "Usage: timeout [OPTION] DURATION COMMAND [ARG...]\n" +
                "DURATION is a non-negative number with optional suffix: ms, s (default), m, h, d; 0 disables the limit.\n" +
                "Exit status is 124 on timeout, 125 on invalid options, or COMMAND's exit status.\n" +
                "Options: --preserve-status, -s/--signal=SIGNAL, -k/--kill-after=DUR, --foreground, -v/--verbose, -h/--help\n",
        )
    }

    val signalNum = parsed.string("signal")?.let { rawSig ->
        parseSignalNumber(rawSig) ?: return@commandSpec CommandResult.err(
            message = "timeout: invalid signal '$rawSig'",
            code = CliErrorCode.INVALID_ARGS,
            exitCode = TIMEOUT_INTERNAL_ERROR_EXIT_CODE,
        )
    } ?: 15 // SIGTERM

    parsed.string("kill-after")?.let { rawKillAfter ->
        parseTimeoutDurationMs(rawKillAfter).onFailure { err ->
            return@commandSpec CommandResult.err(
                message = "timeout: ${err.message}",
                code = CliErrorCode.INVALID_ARGS,
                exitCode = TIMEOUT_INTERNAL_ERROR_EXIT_CODE,
            )
        }
    }

    if (parsed.positionals.size < 2) {
        return@commandSpec CommandResult.err(
            message = "timeout: missing operand\nUsage: timeout [OPTION] DURATION COMMAND [ARG...]",
            code = CliErrorCode.INVALID_ARGS,
            exitCode = TIMEOUT_INTERNAL_ERROR_EXIT_CODE,
        )
    }

    val rawDuration = parsed.positionals[0]
    val durationMs = parseTimeoutDurationMs(rawDuration).getOrElse { err ->
        return@commandSpec CommandResult.err(
            message = "timeout: ${err.message}",
            code = CliErrorCode.INVALID_ARGS,
            exitCode = TIMEOUT_INTERNAL_ERROR_EXIT_CODE,
        )
    }

    val cmdArgv = parsed.positionals.drop(1)
    if (durationMs == 0L) {
        return@commandSpec ctx.subExecutorWithBytes(cmdArgv, ctx.stdin, ctx.stdinBytes)
    }

    val result = withTimeoutOrNull(durationMs) {
        ctx.subExecutorWithBytes(cmdArgv, ctx.stdin, ctx.stdinBytes)
    }
    if (result != null) {
        return@commandSpec result
    }

    val exitCode = if (parsed.has("preserve-status")) 128 + signalNum else TIMEOUT_EXIT_CODE
    CommandResult.err(
        message = "timeout: command '${cmdArgv.first()}' timed out after $rawDuration",
        code = CliErrorCode.LIMIT_EXCEEDED,
        exitCode = exitCode,
    )
}

internal fun parseTimeoutDurationMs(raw: String): Result<Long> {
    val trimmed = raw.trim()
    val match = DURATION_RE.matchEntire(trimmed)
        ?: return Result.failure(IllegalArgumentException("invalid time interval '$raw'"))
    val num = match.groupValues[1].toDoubleOrNull()
        ?: return Result.failure(IllegalArgumentException("invalid time interval '$raw'"))
    if (num.isNaN() || num.isInfinite() || num < 0.0) {
        return Result.failure(IllegalArgumentException("invalid time interval '$raw'"))
    }
    if (num == 0.0) return Result.success(0L)
    val multiplier = when (match.groupValues[2].lowercase()) {
        "ms" -> 1.0
        "", "s" -> 1_000.0
        "m" -> 60_000.0
        "h" -> 3_600_000.0
        "d" -> 86_400_000.0
        else -> return Result.failure(IllegalArgumentException("invalid time interval '$raw'"))
    }
    val millis = num * multiplier
    if (millis >= Long.MAX_VALUE.toDouble()) return Result.success(Long.MAX_VALUE)
    return Result.success(millis.toLong().coerceAtLeast(1L))
}

private fun parseSignalNumber(raw: String): Int? {
    val trimmed = raw.trim()
    trimmed.toIntOrNull()?.let { n ->
        return if (n in 1..64) n else null
    }
    val normalized = trimmed.uppercase().removePrefix("SIG")
    return when (normalized) {
        "HUP" -> 1
        "INT" -> 2
        "QUIT" -> 3
        "ABRT" -> 6
        "KILL" -> 9
        "ALRM" -> 14
        "TERM" -> 15
        "USR1" -> 10
        "USR2" -> 12
        else -> null
    }
}
