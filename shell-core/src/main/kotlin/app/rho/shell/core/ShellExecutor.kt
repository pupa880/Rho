package app.rho.shell.core

import kotlinx.coroutines.CancellationException

/**
 * High-level shell engine wiring [ShellParser], [CommandRegistry], [ShellSession], and [HttpTransport].
 */
class ShellExecutor(
    val registry: CommandRegistry,
    val session: ShellSession,
    val httpTransport: HttpTransport = OkHttpTransport(),
    val httpPolicy: HttpPolicy = HttpPolicy(),
    val config: ShellConfig = ShellConfig(),
    private val nowProvider: () -> Long = { System.currentTimeMillis() },
) {
    private class RuntimeState(
        var steps: Int = 0,
        var httpCalls: Int = 0,
        val attachments: MutableList<CommandAttachment> = ArrayList(),
    )

    private class BudgetException(val code: CliErrorCode, override val message: String) : Exception(message)

    suspend fun execute(rawCommand: String, recordHistory: Boolean = true): CommandResult {
        val startMs = nowProvider()
        val trimmed = rawCommand.trim()
        if (trimmed.isEmpty()) {
            return CommandResult.ok()
        }
        if (recordHistory) {
            session.recordHistory(trimmed)
        }
        val script = ShellParser.parse(trimmed).getOrElse { err ->
            session.lastExitCode = 2
            return CommandResult.err(
                message = "syntax error: ${err.message}",
                code = CliErrorCode.SYNTAX_ERROR,
                exitCode = 2,
            ).copy(durationMs = (nowProvider() - startMs).coerceAtLeast(0L))
        }
        if (script.entries.isEmpty()) return CommandResult.ok()

        val state = RuntimeState()
        val sourceFileRelPath = detectSingleFileReadSource(script)
        val res = try {
            executeScript(script, state, substDepth = 0)
        } catch (e: CancellationException) {
            throw e
        } catch (e: BudgetException) {
            CommandResult.err(e.message, code = e.code, exitCode = 1)
        } catch (e: SecurityException) {
            CommandResult.err(e.message ?: "Permission denied", code = CliErrorCode.PERMISSION_DENIED, exitCode = 1)
        } catch (e: Exception) {
            CommandResult.err(e.message ?: e.javaClass.simpleName, code = CliErrorCode.IO_ERROR, exitCode = 1)
        }

        val nowMs = nowProvider()
        val stdoutOutcome = if (res.stdoutBytes != null && res.stdout.isEmpty()) {
            SpillOutcome(
                text = "[binary output: ${VirtualFs.formatHumanSize(res.stdoutBytes.size.toLong())}; pipe to base64/gunzip/tar/xxd or redirect with > file]\n",
                truncated = false,
                spilledPath = null,
            )
        } else {
            val effectiveSpillConfig = if (session.fs.enabled) config.spillConfig else config.spillConfig.copy(enabled = false)
            OutputSpill.processStdout(
                text = res.stdout,
                maxChars = config.maxOutputChars,
                fs = session.fs,
                config = effectiveSpillConfig,
                sourceFileRelPath = sourceFileRelPath,
                nowMs = nowMs,
            )
        }
        val (stderrText, stderrTruncated) = OutputSpill.processStderr(res.stderr, config.maxOutputChars)
        session.lastExitCode = res.exitCode
        return res.copy(
            stdout = stdoutOutcome.text,
            stderr = stderrText,
            truncated = res.truncated || stdoutOutcome.truncated || stderrTruncated,
            spilledPath = stdoutOutcome.spilledPath,
            attachments = state.attachments.toList(),
            durationMs = (nowMs - startMs).coerceAtLeast(0L),
        )
    }

    /**
     * Detects a bare single-file read (`cat <file>` or `bat <file>`) so truncation points directly
     * to the existing file instead of duplicating it into `/.tmp/`.
     */
    private fun detectSingleFileReadSource(script: ShellScript): String? {
        if (!session.fs.enabled) return null
        if (script.entries.size != 1) return null
        val pipeline = script.entries[0].pipeline
        if (pipeline.commands.size != 1) return null
        val cmd = pipeline.commands[0]
        if (cmd.redirects.isNotEmpty() || cmd.assignments.isNotEmpty() || cmd.words.size < 2) return null
        val literals = cmd.words.map { w ->
            if (w.parts.size == 1 && w.parts[0] is ShellWordPart.Literal) (w.parts[0] as ShellWordPart.Literal).text else return null
        }
        val head = literals[0]
        if (head != "cat" && head != "bat" && head != "read") return null
        val valueFlags = when (head) {
            "read" -> setOf("-r", "--range", "--offset", "--limit")
            "bat" -> setOf("-r", "--line-range", "--color", "--style")
            else -> emptySet()
        }
        val fileArgs = ArrayList<String>()
        var i = 1
        var afterDashDash = false
        while (i < literals.size) {
            val tok = literals[i]
            if (!afterDashDash && tok == "--") {
                afterDashDash = true
                i++
                continue
            }
            if (!afterDashDash && tok.startsWith("-") && tok != "-") {
                if (tok in valueFlags) i++
                i++
                continue
            }
            fileArgs.add(tok)
            i++
        }
        if (fileArgs.size != 1 || fileArgs[0] == "-") return null
        return runCatching {
            val f = session.fs.resolve(fileArgs[0], session.cwdRelative)
            if (f.isFile) session.fs.toRelativePath(f) else null
        }.getOrNull()
    }

    /** Generates a concise, token-efficient system prompt section listing available commands. */
    fun buildSystemPromptSummary(): String = buildString {
        appendLine("## Virtual Shell (`run_command`)")
        appendLine("Sandboxed directory rooted at `/`. Syntax: `;`, `&&`, `||`, `|`, quotes, `\$VAR`, `\$(...)`, globs (`*`, `?`), redirections (`>`, `>>`, `<`, `<<<`, `<<EOF`, `2>&1`).")
        for ((cat, specs) in registry.byCategory()) {
            val names = specs.joinToString(" ") { it.name }
            appendLine("- ${cat.title}: $names")
        }
        append("Run `<cmd> -h` for flags and usage.")
    }

    private suspend fun executeScript(script: ShellScript, state: RuntimeState, substDepth: Int): CommandResult {
        val outBuf = StringBuilder()
        val errBuf = StringBuilder()
        var last = CommandResult.ok()

        for (i in script.entries.indices) {
            val entry = script.entries[i]
            val prevOp = if (i > 0) script.entries[i - 1].nextOp else null
            val shouldRun = when (prevOp) {
                null, ShellListOp.SEQ -> true
                ShellListOp.AND -> session.lastExitCode == 0
                ShellListOp.OR -> session.lastExitCode != 0
            }
            if (!shouldRun) continue

            val step = executePipeline(entry.pipeline, state, substDepth)
            session.lastExitCode = step.exitCode
            last = step

            if (step.stdout.isNotEmpty()) appendChunk(outBuf, step.stdout)
            val recoveredByOr = step.exitCode != 0 && entry.nextOp == ShellListOp.OR
            if (!recoveredByOr && step.stderr.isNotEmpty()) appendChunk(errBuf, step.stderr)
        }
        return CommandResult(
            stdout = outBuf.toString(),
            stderr = errBuf.toString(),
            exitCode = last.exitCode,
            errorCode = if (last.exitCode != 0) last.errorCode else null,
        )
    }

    private suspend fun executePipeline(pipeline: ShellPipeline, state: RuntimeState, substDepth: Int): CommandResult {
        var stdin = ""
        var stdinBytes: ByteArray? = null
        val errBuf = StringBuilder()
        var last = CommandResult.ok()
        var upstreamHardError: CommandResult? = null

        for (cmd in pipeline.commands) {
            val step = executeSimpleCommand(cmd, stdin, stdinBytes, state, substDepth)
            last = step
            if (step.stderr.isNotEmpty()) appendChunk(errBuf, step.stderr)
            if (config.propagatePipelineErrors && upstreamHardError == null && step.exitCode != 0 && step.errorCode != null) {
                upstreamHardError = step
            }
            stdin = step.stdout
            stdinBytes = step.stdoutBytes
        }

        val effective = if (upstreamHardError != null && last.exitCode == 0) upstreamHardError else last
        val finalExit = if (pipeline.negated) {
            if (effective.exitCode == 0) 1 else 0
        } else {
            effective.exitCode
        }
        return CommandResult(
            stdout = if (upstreamHardError != null && last.exitCode == 0) "" else last.stdout,
            stderr = errBuf.toString(),
            exitCode = finalExit,
            errorCode = if (finalExit == 0) null else effective.errorCode,
            stdoutBytes = if (upstreamHardError != null && last.exitCode == 0) null else last.stdoutBytes,
        )
    }

    private suspend fun executeSimpleCommand(
        cmd: ShellSimpleCommand,
        pipelineStdin: String,
        pipelineStdinBytes: ByteArray?,
        state: RuntimeState,
        substDepth: Int,
    ): CommandResult {
        if (++state.steps > config.maxSteps) {
            throw BudgetException(CliErrorCode.LIMIT_EXCEEDED, "Exceeded maximum execution steps (${config.maxSteps})")
        }

        var mergeStderrToStdout = false
        var mergeStdoutToStderr = false
        var discardStdout = false
        var discardStderr = false
        var writeStdout: Pair<String, Boolean>? = null
        var writeStderr: Pair<String, Boolean>? = null
        var writeAll: Pair<String, Boolean>? = null
        var effectiveStdin = pipelineStdin
        var effectiveStdinBytes: ByteArray? = pipelineStdinBytes

        for (rawRedir in cmd.redirects) {
            val redir = if (rawRedir is RedirectSlot) rawRedir.resolve() else rawRedir
            when (redir) {
                ShellRedirect.MergeStderrToStdout -> mergeStderrToStdout = true
                ShellRedirect.MergeStdoutToStderr -> mergeStdoutToStderr = true
                ShellRedirect.DiscardStdout -> discardStdout = true
                ShellRedirect.DiscardStderr -> discardStderr = true
                ShellRedirect.DiscardAll -> { discardStdout = true; discardStderr = true }
                is ShellRedirect.HereString -> {
                    effectiveStdin = expandWordSingle(redir.word, state, substDepth) + "\n"
                    effectiveStdinBytes = null
                }
                is ShellRedirect.HereDoc -> {
                    effectiveStdin = if (redir.expandVars) expandHereDoc(redir.body) else redir.body
                    effectiveStdinBytes = null
                }
                is ShellRedirect.ReadStdin -> {
                    val path = expandWordSingle(redir.target, state, substDepth)
                    val bytes = try {
                        session.fs.readBytes(path, session.cwdRelative)
                    } catch (e: SecurityException) {
                        return CommandResult.err(e.message ?: "Access denied", CliErrorCode.PERMISSION_DENIED, exitCode = 1)
                    } catch (e: NoSuchFileException) {
                        return CommandResult.err(e.reason ?: "No such file: '$path'", CliErrorCode.NOT_FOUND, exitCode = 1)
                    } catch (e: Exception) {
                        return CommandResult.err(e.message ?: "Cannot read '$path'", CliErrorCode.IO_ERROR, exitCode = 1)
                    }
                    effectiveStdinBytes = bytes
                    effectiveStdin = if (VirtualFs.isLikelyBinary(bytes)) "" else runCatching { VirtualFs.decodeUtf8OrThrow(bytes, path) }.getOrDefault("")
                }
                is ShellRedirect.WriteStdout -> writeStdout = expandWordSingle(redir.target, state, substDepth) to redir.append
                is ShellRedirect.WriteStderr -> writeStderr = expandWordSingle(redir.target, state, substDepth) to redir.append
                is ShellRedirect.WriteAll -> writeAll = expandWordSingle(redir.target, state, substDepth) to redir.append
                is RedirectSlot -> Unit
            }
        }

        // Pure assignment persists in session env
        if (cmd.words.isEmpty()) {
            for (assign in cmd.assignments) {
                session.env[assign.name] = expandWordSingle(assign.value, state, substDepth)
            }
            return CommandResult.ok()
        }

        val savedEnv = if (cmd.assignments.isNotEmpty()) HashMap<String, String?>(cmd.assignments.size) else null
        if (savedEnv != null) {
            for (assign in cmd.assignments) {
                savedEnv[assign.name] = session.env[assign.name]
                session.env[assign.name] = expandWordSingle(assign.value, state, substDepth)
            }
        }

        var result = try {
            val argv = expandWordsToArgv(cmd.words, state, substDepth)
            if (argv.isEmpty()) CommandResult.ok() else invokeArgv(argv, effectiveStdin, effectiveStdinBytes, state, substDepth)
        } finally {
            if (savedEnv != null) {
                for ((k, prev) in savedEnv) {
                    if (prev == null) session.env.remove(k) else session.env[k] = prev
                }
            }
        }

        if (result.attachments.isNotEmpty()) {
            state.attachments.addAll(result.attachments)
        }

        var out = result.stdout
        var err = result.stderr
        var outBytes = result.stdoutBytes
        if (mergeStderrToStdout && err.isNotEmpty()) {
            out = buildString {
                append(out)
                if (isNotEmpty() && !endsWith('\n')) append('\n')
                append(err)
            }
            outBytes = null
            err = ""
        } else if (mergeStdoutToStderr && out.isNotEmpty()) {
            err = buildString {
                append(err)
                if (isNotEmpty() && !endsWith('\n')) append('\n')
                append(out)
            }
            out = ""
            outBytes = null
        }

        writeAll?.let { (path, append) ->
            val combinedBytes = if (outBytes != null && err.isEmpty()) outBytes else buildString {
                append(out)
                if (err.isNotEmpty()) {
                    if (isNotEmpty() && !endsWith('\n')) append('\n')
                    append(err)
                }
            }.toByteArray(Charsets.UTF_8)
            try {
                session.fs.writeBytes(path, combinedBytes, session.cwdRelative, append)
                out = ""
                outBytes = null
                err = ""
            } catch (e: Exception) {
                return CommandResult.err("redirect: ${e.message}", CliErrorCode.IO_ERROR, exitCode = 1)
            }
        }
        writeStdout?.let { (path, append) ->
            try {
                if (outBytes != null) {
                    session.fs.writeBytes(path, outBytes, session.cwdRelative, append)
                } else {
                    session.fs.writeText(path, out, session.cwdRelative, append)
                }
                out = ""
                outBytes = null
            } catch (e: Exception) {
                return CommandResult.err("redirect: ${e.message}", CliErrorCode.IO_ERROR, exitCode = 1)
            }
        }
        writeStderr?.let { (path, append) ->
            try {
                session.fs.writeText(path, err, session.cwdRelative, append)
                err = ""
            } catch (e: Exception) {
                return CommandResult.err("redirect: ${e.message}", CliErrorCode.IO_ERROR, exitCode = 1)
            }
        }

        if (discardStdout) { out = ""; outBytes = null }
        if (discardStderr) err = ""
        return result.copy(stdout = out, stderr = err, stdoutBytes = outBytes)
    }

    private suspend fun invokeArgv(
        argv: List<String>,
        stdin: String,
        stdinBytes: ByteArray?,
        state: RuntimeState,
        substDepth: Int,
    ): CommandResult {
        val head = argv.first()
        val args = argv.drop(1)
        val spec = registry.resolve(head)
        if (spec == null) {
            val suggestion = registry.suggestClosest(head)
            val hint = if (suggestion != null) " (did you mean '$suggestion'?)" else ""
            return CommandResult.err(
                message = "$head: command not found$hint. Run 'help' to list available commands.",
                code = CliErrorCode.UNKNOWN_COMMAND,
                exitCode = 127,
            )
        }
        if (!spec.handlesOwnHelp && args.any { it == "-h" || it == "--help" } && args.firstOrNull() != "--") {
            return CommandResult.ok("${spec.name}: ${spec.summary}\n${spec.usage.trimEnd()}\n")
        }
        val ctx = CommandContext(
            args = args,
            stdin = stdin,
            session = session,
            registry = registry,
            httpTransport = httpTransport,
            httpPolicy = httpPolicy,
            config = config,
            nowProvider = nowProvider,
            subExecutor = { subArgv, subStdin ->
                if (++state.steps > config.maxSteps) {
                    throw BudgetException(CliErrorCode.LIMIT_EXCEEDED, "Exceeded maximum execution steps (${config.maxSteps})")
                }
                invokeArgv(subArgv, subStdin, null, state, substDepth)
            },
            subExecutorWithBytes = { subArgv, subStdin, subStdinBytes ->
                if (++state.steps > config.maxSteps) {
                    throw BudgetException(CliErrorCode.LIMIT_EXCEEDED, "Exceeded maximum execution steps (${config.maxSteps})")
                }
                invokeArgv(subArgv, subStdin, subStdinBytes, state, substDepth)
            },
            countHttpCall = {
                if (++state.httpCalls > config.maxHttpCalls) {
                    throw BudgetException(CliErrorCode.LIMIT_EXCEEDED, "Exceeded maximum HTTP calls per command (${config.maxHttpCalls})")
                }
            },
            stdinBytes = stdinBytes,
        )
        return try {
            spec.execute(ctx)
        } catch (e: CancellationException) {
            throw e
        } catch (e: SecurityException) {
            CommandResult.err("${spec.name}: ${e.message ?: "permission denied"}", CliErrorCode.PERMISSION_DENIED, exitCode = 1)
        } catch (e: NoSuchFileException) {
            CommandResult.err("${spec.name}: ${e.reason ?: e.message ?: "file not found"}", CliErrorCode.NOT_FOUND, exitCode = 1)
        } catch (e: BinaryFileException) {
            CommandResult.err("${spec.name}: ${e.message}", CliErrorCode.INVALID_ARGS, exitCode = 1)
        } catch (e: UnsupportedFeatureException) {
            CommandResult.unsupported(spec.name, e.message ?: "feature is not supported")
        } catch (e: IllegalArgumentException) {
            CommandResult.err("${spec.name}: ${e.message ?: "invalid arguments"}", CliErrorCode.INVALID_ARGS, exitCode = 2)
        } catch (e: IllegalStateException) {
            CommandResult.err("${spec.name}: ${e.message ?: "limit exceeded"}", CliErrorCode.LIMIT_EXCEEDED, exitCode = 1)
        }
    }

    private suspend fun expandWordsToArgv(
        words: List<ShellWord>,
        state: RuntimeState,
        substDepth: Int,
    ): List<String> {
        val argv = ArrayList<String>(words.size)
        for (word in words) {
            val shouldGlob = word.hasUnquotedGlob
            val expanded = ArrayList<String>()
            expandWordInto(word, state, substDepth, expanded)
            for (token in expanded) {
                if (shouldGlob && session.fs.enabled) {
                    argv.addAll(session.fs.expandGlob(token, session.cwdRelative))
                } else {
                    argv.add(token)
                }
            }
        }
        return argv
    }

    private suspend fun expandWordInto(
        word: ShellWord,
        state: RuntimeState,
        substDepth: Int,
        out: MutableList<String>,
    ) {
        val hasUnquotedExpansion = word.parts.any {
            (it is ShellWordPart.VarRef && !it.quoted) || (it is ShellWordPart.CommandSubst && !it.quoted)
        }
        if (!hasUnquotedExpansion) {
            out.add(expandWordSingle(word, state, substDepth))
            return
        }
        val current = StringBuilder()
        var hasContent = false
        fun flush() {
            if (hasContent) {
                out.add(current.toString())
                current.setLength(0)
                hasContent = false
            }
        }
        for (part in word.parts) {
            when (part) {
                is ShellWordPart.Literal -> {
                    current.append(part.text)
                    hasContent = true
                }
                is ShellWordPart.VarRef -> {
                    val v = resolveVar(part, state, substDepth)
                    if (part.quoted) { current.append(v); hasContent = true }
                    else splitUnquoted(v, current, { hasContent = true }, ::flush)
                }
                is ShellWordPart.CommandSubst -> {
                    val v = evalSubst(part.script, state, substDepth)
                    if (part.quoted) { current.append(v); hasContent = true }
                    else splitUnquoted(v, current, { hasContent = true }, ::flush)
                }
            }
        }
        flush()
    }

    private fun splitUnquoted(value: String, cur: StringBuilder, mark: () -> Unit, flush: () -> Unit) {
        var i = 0
        while (i < value.length) {
            if (value[i].isWhitespace()) {
                flush()
                while (i < value.length && value[i].isWhitespace()) i++
            } else {
                cur.append(value[i++])
                mark()
            }
        }
    }

    private suspend fun expandWordSingle(word: ShellWord, state: RuntimeState, substDepth: Int): String {
        val sb = StringBuilder()
        for (part in word.parts) {
            when (part) {
                is ShellWordPart.Literal -> sb.append(part.text)
                is ShellWordPart.VarRef -> sb.append(resolveVar(part, state, substDepth))
                is ShellWordPart.CommandSubst -> sb.append(evalSubst(part.script, state, substDepth))
            }
        }
        return sb.toString()
    }

    private suspend fun resolveVar(ref: ShellWordPart.VarRef, state: RuntimeState, substDepth: Int): String {
        val raw = if (ref.name == "?") session.lastExitCode.toString() else session.env[ref.name]
        if (ref.lengthOnly) return (raw?.length ?: 0).toString()
        val useDef = if (ref.defaultOnEmpty) raw.isNullOrEmpty() else raw == null
        return if (useDef && ref.defaultValue != null) expandWordSingle(ref.defaultValue, state, substDepth) else raw.orEmpty()
    }

    private suspend fun evalSubst(scriptText: String, state: RuntimeState, substDepth: Int): String {
        if (substDepth >= config.maxSubstitutionDepth) {
            throw BudgetException(CliErrorCode.LIMIT_EXCEEDED, "Command substitution depth exceeded (${config.maxSubstitutionDepth})")
        }
        val nested = ShellParser.parse(scriptText).getOrElse { err ->
            throw IllegalArgumentException("substitution syntax error: ${err.message}")
        }
        val savedCwd = session.cwdRelative
        val res = executeScript(nested, state, substDepth + 1)
        session.cwdRelative = savedCwd
        return res.stdout.trimEnd('\n', '\r')
    }

    private fun expandHereDoc(body: String): String {
        if ('$' !in body) return body
        val sb = StringBuilder(body.length)
        var i = 0
        while (i < body.length) {
            val ch = body[i]
            if (ch == '\\' && i + 1 < body.length && (body[i + 1] == '$' || body[i + 1] == '\\')) {
                sb.append(body[i + 1]); i += 2; continue
            }
            if (ch == '$' && i + 1 < body.length) {
                val next = body[i + 1]
                if (next == '?') { sb.append(session.lastExitCode); i += 2; continue }
                if (next == '{') {
                    val close = body.indexOf('}', i + 2)
                    if (close > i + 2) {
                        val name = body.substring(i + 2, close)
                        sb.append(if (name == "?") session.lastExitCode.toString() else session.env[name].orEmpty())
                        i = close + 1; continue
                    }
                }
                if (next == '_' || next in 'a'..'z' || next in 'A'..'Z') {
                    var end = i + 2
                    while (end < body.length && (body[end] == '_' || body[end] in 'a'..'z' || body[end] in 'A'..'Z' || body[end] in '0'..'9')) end++
                    sb.append(session.env[body.substring(i + 1, end)].orEmpty())
                    i = end; continue
                }
            }
            sb.append(ch); i++
        }
        return sb.toString()
    }

    private fun appendChunk(buf: StringBuilder, chunk: String) {
        if (buf.isNotEmpty() && !buf.endsWith('\n') && !chunk.startsWith('\n')) buf.append('\n')
        buf.append(chunk)
    }
}
