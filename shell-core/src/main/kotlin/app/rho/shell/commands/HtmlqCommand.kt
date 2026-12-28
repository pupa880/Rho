package app.rho.shell.commands

import app.rho.shell.core.CliErrorCode
import app.rho.shell.core.CommandCategory
import app.rho.shell.core.CommandResult
import app.rho.shell.core.CommandSpec
import app.rho.shell.core.ParsedArgs
import app.rho.shell.core.commandSpec
import java.nio.file.NoSuchFileException

internal fun htmlqCommand(): CommandSpec = commandSpec(
    name = "htmlq",
    category = CommandCategory.DATA,
    summary = "Query HTML with CSS selectors",
    usage = "Usage: htmlq [-t] [-a NAME] [-r SEL]... [-p] [-w] [-f FILE] [-B URL] [-n N] [SELECTOR] [FILE]",
) { ctx ->
    val parsed = ParsedArgs.parse(
        ctx.args,
        booleanFlags = setOf("h", "help", "t", "text", "p", "pretty", "w", "ignore-whitespace"),
        valueFlags = setOf("a", "attribute", "r", "remove-nodes", "f", "filename", "B", "base", "n", "limit"),
        shortAliases = mapOf(
            "t" to "text",
            "a" to "attribute",
            "r" to "remove-nodes",
            "p" to "pretty",
            "w" to "ignore-whitespace",
            "f" to "filename",
            "B" to "base",
            "n" to "limit",
        ),
    ).getOrElse { return@commandSpec CommandResult.err("htmlq: ${it.message}") }

    val textMode = parsed.has("text")
    val attrFlag = parsed.string("attribute")?.lowercase()
    val removeSelectors = parsed.all("remove-nodes")
    val pretty = parsed.has("pretty")
    val ignoreWhitespace = parsed.has("ignore-whitespace")
    val filenameFlag = parsed.string("filename")
    val baseUrl = parsed.string("base")
    val limit = if (parsed.has("limit")) {
        parsed.int("limit", default = Int.MAX_VALUE, min = 0).getOrElse {
            return@commandSpec CommandResult.err("htmlq: ${it.message}")
        }
    } else {
        null
    }

    val selector = parsed.positionals.firstOrNull()

    val html = when {
        filenameFlag != null -> {
            try {
                ctx.fs.readText(filenameFlag, ctx.cwd)
            } catch (e: SecurityException) {
                return@commandSpec CommandResult.err("htmlq: ${e.message}", CliErrorCode.PERMISSION_DENIED, 1)
            } catch (e: NoSuchFileException) {
                return@commandSpec CommandResult.err("htmlq: ${e.reason ?: "No such file: '$filenameFlag'"}", CliErrorCode.NOT_FOUND, 1)
            } catch (e: Exception) {
                return@commandSpec CommandResult.err("htmlq: ${e.message ?: "Cannot read '$filenameFlag'"}", CliErrorCode.IO_ERROR, 1)
            }
        }
        parsed.positionals.size >= 2 -> {
            val candidate = parsed.positionals[1]
            val exists = try {
                val info = ctx.fs.stat(candidate, ctx.cwd)
                !info.isDirectory
            } catch (_: Exception) {
                false
            }
            if (exists) {
                try {
                    ctx.fs.readText(candidate, ctx.cwd)
                } catch (e: SecurityException) {
                    return@commandSpec CommandResult.err("htmlq: ${e.message}", CliErrorCode.PERMISSION_DENIED, 1)
                } catch (e: Exception) {
                    return@commandSpec CommandResult.err("htmlq: ${e.message ?: "Cannot read '$candidate'"}", CliErrorCode.IO_ERROR, 1)
                }
            } else {
                ctx.stdin
            }
        }
        else -> ctx.stdin
    }

    val doc = HtmlDom.parse(html)
    for (rem in removeSelectors) {
        doc.remove(rem)
    }

    val urlAttrs = setOf("href", "src", "action", "poster")
    val outputs = ArrayList<String>()

    if (selector == null) {
        val raw = if (textMode) doc.innerText() else doc.outerHtml(pretty)
        val cleaned = if (ignoreWhitespace) normalizeWhitespace(raw) else raw
        if (!ignoreWhitespace || cleaned.isNotEmpty()) outputs.add(cleaned)
    } else {
        val selections = HtmlDom.selectExtended(doc, selector)
        val capped = if (limit != null) selections.take(limit) else selections
        for (sel in capped) {
            val effectiveAttr = sel.pseudoAttr ?: attrFlag
            val effectiveText = sel.pseudoText || (sel.pseudoAttr == null && attrFlag == null && textMode)
            val piece = when {
                effectiveAttr != null -> {
                    val v = sel.element.attr(effectiveAttr) ?: continue
                    if (baseUrl != null && effectiveAttr in urlAttrs) {
                        HtmlDom.resolveUrl(baseUrl, v)
                    } else {
                        v
                    }
                }
                effectiveText -> sel.element.innerText()
                else -> sel.element.outerHtml(pretty)
            }
            val cleaned = if (ignoreWhitespace) normalizeWhitespace(piece) else piece
            if (ignoreWhitespace && cleaned.isEmpty()) continue
            outputs.add(cleaned)
        }
    }

    val stdout = if (outputs.isEmpty()) "" else outputs.joinToString("\n") + "\n"
    CommandResult.ok(stdout)
}

private fun normalizeWhitespace(s: String): String =
    s.replace(Regex("\\s+"), " ").trim()
