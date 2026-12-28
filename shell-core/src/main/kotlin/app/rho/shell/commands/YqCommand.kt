package app.rho.shell.commands

import app.rho.shell.core.CliErrorCode
import app.rho.shell.core.CommandCategory
import app.rho.shell.core.CommandResult
import app.rho.shell.core.CommandSpec
import app.rho.shell.core.ParsedArgs
import app.rho.shell.core.UnsupportedFeatureException
import app.rho.shell.core.commandSpec
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import java.nio.file.NoSuchFileException

internal fun yqCommand(): CommandSpec = commandSpec(
    name = "yq",
    category = CommandCategory.DATA,
    summary = "Query and convert YAML, JSON, TOML, XML, and CSV",
    usage = "Usage: yq [-p FMT] [-o FMT] [-r] [-c] [-e] [-n] [-i] [EXPR] [FILE...]",
) { ctx ->
    val parsed = ParsedArgs.parse(
        ctx.args,
        booleanFlags = setOf(
            "h", "help",
            "r", "raw-output",
            "c", "compact",
            "e", "exit-status",
            "n", "null-input",
            "i", "inplace",
        ),
        valueFlags = setOf("p", "input-format", "o", "output-format"),
        shortAliases = mapOf(
            "p" to "input-format",
            "o" to "output-format",
            "r" to "raw-output",
            "c" to "compact",
            "e" to "exit-status",
            "n" to "null-input",
            "i" to "inplace",
        ),
    ).getOrElse { return@commandSpec CommandResult.err("yq: ${it.message}") }

    val rawOutput = parsed.has("raw-output")
    val compact = parsed.has("compact")
    val exitStatus = parsed.has("exit-status")
    val nullInput = parsed.has("null-input")
    val inplace = parsed.has("inplace")
    val explicitInFmt = parsed.string("input-format")
    val explicitOutFmt = parsed.string("output-format")

    val expr = parsed.positionals.firstOrNull() ?: "."
    val fileOperands = if (nullInput || parsed.positionals.size <= 1) emptyList() else parsed.positionals.drop(1)

    if (inplace) {
        if (nullInput) {
            return@commandSpec CommandResult.err("yq: -i/--inplace cannot be used with -n/--null-input")
        }
        if (fileOperands.size != 1 || fileOperands[0] == "-") {
            return@commandSpec CommandResult.err("yq: -i/--inplace requires exactly one file operand")
        }
    }

    val inputText = if (nullInput) {
        ""
    } else if (inplace) {
        val path = fileOperands[0]
        try {
            ctx.fs.readText(path, ctx.cwd)
        } catch (e: SecurityException) {
            return@commandSpec CommandResult.err("yq: ${e.message}", CliErrorCode.PERMISSION_DENIED, 1)
        } catch (e: NoSuchFileException) {
            return@commandSpec CommandResult.err("yq: ${e.reason ?: "No such file: '$path'"}", CliErrorCode.NOT_FOUND, 1)
        } catch (e: Exception) {
            return@commandSpec CommandResult.err("yq: ${e.message ?: "Cannot read '$path'"}", CliErrorCode.IO_ERROR, 1)
        }
    } else {
        val (text, err) = resolveTextOperands("yq", fileOperands, ctx.stdin, ctx)
        if (err != null) return@commandSpec err
        text.orEmpty()
    }

    val inFmt = try {
        explicitInFmt?.let { StructuredFormats.normalizeFormat(it) }
            ?: if (nullInput) "yaml" else StructuredFormats.detectFormat(fileOperands.singleOrNull(), inputText)
    } catch (e: IllegalArgumentException) {
        return@commandSpec CommandResult.err("yq: ${e.message}", CliErrorCode.INVALID_ARGS, 2)
    }

    val outFmt = try {
        explicitOutFmt?.let { StructuredFormats.normalizeFormat(it) } ?: inFmt
    } catch (e: IllegalArgumentException) {
        return@commandSpec CommandResult.err("yq: ${e.message}", CliErrorCode.INVALID_ARGS, 2)
    }

    val inputElement = if (nullInput) {
        JsonNull
    } else if (inputText.isBlank()) {
        return@commandSpec CommandResult(stdout = "", exitCode = if (exitStatus) 1 else 0)
    } else {
        try {
            StructuredFormats.parse(inputText, inFmt)
        } catch (e: UnsupportedFeatureException) {
            return@commandSpec CommandResult.unsupported("yq", e.message ?: "feature is not supported")
        } catch (e: SerializationException) {
            return@commandSpec CommandResult.err("yq: ${e.message}", CliErrorCode.SYNTAX_ERROR, 1)
        } catch (e: IllegalArgumentException) {
            return@commandSpec CommandResult.err("yq: ${e.message}", CliErrorCode.SYNTAX_ERROR, 1)
        }
    }

    val results = try {
        JqEngine.eval(expr, inputElement, emptyMap())
    } catch (e: UnsupportedFeatureException) {
        return@commandSpec CommandResult.unsupported("yq", e.message ?: "feature is not supported")
    } catch (e: IllegalArgumentException) {
        return@commandSpec CommandResult.err("yq: ${e.message}", CliErrorCode.SYNTAX_ERROR, 1)
    } catch (e: Exception) {
        return@commandSpec CommandResult.err("yq: ${e.message ?: "Query error"}", CliErrorCode.SYNTAX_ERROR, 1)
    }

    val renderedParts = try {
        results.map { el ->
            when {
                rawOutput && el is JsonPrimitive && el.isString -> el.content
                outFmt == "json" -> JqEngine.format(el, raw = rawOutput, sortKeys = false, compact = compact)
                else -> StructuredFormats.emit(el, outFmt)
            }
        }
    } catch (e: IllegalArgumentException) {
        return@commandSpec CommandResult.err("yq: ${e.message}", CliErrorCode.INVALID_ARGS, 1)
    }

    val sep = if (outFmt == "yaml" && !rawOutput) "\n---\n" else "\n"
    val output = if (renderedParts.isEmpty()) "" else renderedParts.joinToString(sep) + "\n"

    val exitCode = if (exitStatus) {
        val last = results.lastOrNull()
        if (last == null || last is JsonNull || (last is JsonPrimitive && last.booleanOrNull == false)) 1 else 0
    } else {
        0
    }

    if (inplace) {
        val path = fileOperands[0]
        try {
            ctx.fs.writeText(path, output, ctx.cwd)
        } catch (e: SecurityException) {
            return@commandSpec CommandResult.err("yq: ${e.message}", CliErrorCode.PERMISSION_DENIED, 1)
        } catch (e: Exception) {
            return@commandSpec CommandResult.err("yq: ${e.message ?: "Cannot write '$path'"}", CliErrorCode.IO_ERROR, 1)
        }
        return@commandSpec CommandResult(stdout = "", exitCode = exitCode)
    }

    CommandResult(stdout = output, exitCode = exitCode)
}
