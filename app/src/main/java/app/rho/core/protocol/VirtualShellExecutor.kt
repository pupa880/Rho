package app.rho.core.protocol

/**
 * Result of a single command or pipeline stage inside [VirtualShellExecutor].
 */
internal data class ShellStepResult(
    val stdout: String,
    val exitCode: Int,
    val errorCode: CliErrorCode? = null,
    val displaySummary: String? = null,
    val fromCache: Boolean = false,
    val cachedAtMs: Long? = null,
    val isConnectorError: Boolean = false,
    val invokedConnector: Boolean = false,
)

/**
 * Sandboxed in-memory executor for parsed [ShellScript]s.
 *
 * Bridges connector commands via [connectorInvoker] while handling variables, command
 * substitutions, pipelines, chaining (`;`, `&&`, `||`), and built-in text/JSON filters.
 */
internal class VirtualShellExecutor(
    private val connectorInvoker: suspend (argv: List<String>) -> CliResult,
    private val globalHelpProvider: () -> String,
    private val workspaceFs: WorkspaceFs? = null,
    private val pdfDriver: PdfToolDriver? = null,
    private val maxConnectorCalls: Int = DEFAULT_MAX_CONNECTOR_CALLS,
    private val maxSteps: Int = DEFAULT_MAX_STEPS,
    private val maxOutputChars: Int = DEFAULT_MAX_OUTPUT_CHARS,
    private val maxSubstitutionDepth: Int = DEFAULT_MAX_SUBSTITUTION_DEPTH,
) {
    private class ShellRuntimeState(
        val workspace: ShellWorkspaceContext? = null,
    ) {
        val env: MutableMap<String, String> = LinkedHashMap()
        var lastExitCode: Int = 0
        var connectorCalls: Int = 0
        var totalSteps: Int = 0
    }

    private class BudgetExceededException(val code: CliErrorCode, override val message: String) : Exception(message)

    suspend fun execute(rawCommand: String): CliResult {
        val trimmed = rawCommand.trim()
        if (trimmed.isEmpty()) {
            return CliResult.error(
                CliErrorCode.INVALID_ARGS,
                "Command cannot be empty.\n${globalHelpProvider()}",
            )
        }

        val script = VirtualShellParser.parse(trimmed, allowFileRedirections = workspaceFs != null).getOrElse { err ->
            return CliResult.error(CliErrorCode.INVALID_ARGS, err.message ?: "Invalid command syntax.")
        }
        if (script.entries.isEmpty()) {
            return CliResult.ok("")
        }

        // Preserve exact single-command behavior (cache flags, displaySummary, errorCode) when no shell features are used.
        if (VirtualShellParser.isSinglePlainCommand(script)) {
            val argv = script.entries.first().pipeline.commands.first().words.map { it.plainLiteralOrNull().orEmpty() }
            if (argv.isNotEmpty() && !VirtualShellBuiltins.isBuiltin(argv.first(), hasWorkspace = workspaceFs != null) && argv.first() != "export") {
                return connectorInvoker(argv)
            }
        }

        val state = ShellRuntimeState(
            workspace = workspaceFs?.let { ShellWorkspaceContext(fs = it, pdfDriver = pdfDriver) },
        )
        return try {
            val res = executeScript(script, state, substitutionDepth = 0)
            val truncatedOutput = truncateIfNeeded(res.stdout)
            if (res.exitCode != 0) {
                if (res.errorCode == null && res.exitCode == 1) {
                    val output = truncatedOutput.ifBlank { "(no output; exit status 1)" }
                    return CliResult(
                        output = output,
                        isError = false,
                        errorCode = null,
                        displaySummary = res.displaySummary,
                        fromCache = res.fromCache,
                        cachedAtMs = res.cachedAtMs,
                    )
                }
                val errCode = res.errorCode ?: CliErrorCode.INVALID_ARGS
                val msg = truncatedOutput.ifBlank {
                    "ERR [${errCode.code}]: Command exited with status ${res.exitCode}."
                }
                CliResult(
                    output = msg,
                    isError = true,
                    errorCode = errCode,
                    displaySummary = res.displaySummary ?: msg.lineSequence().firstOrNull().orEmpty(),
                    fromCache = res.fromCache,
                    cachedAtMs = res.cachedAtMs,
                )
            } else {
                CliResult(
                    output = truncatedOutput,
                    isError = false,
                    errorCode = null,
                    displaySummary = res.displaySummary,
                    fromCache = res.fromCache,
                    cachedAtMs = res.cachedAtMs,
                )
            }
        } catch (e: BudgetExceededException) {
            CliResult.error(e.code, e.message)
        } catch (e: IllegalArgumentException) {
            CliResult.error(CliErrorCode.INVALID_ARGS, e.message ?: "Invalid command syntax.")
        }
    }

    private suspend fun executeScript(
        script: ShellScript,
        state: ShellRuntimeState,
        substitutionDepth: Int,
    ): ShellStepResult {
        val outputChunks = ArrayList<String>()
        var lastResult = ShellStepResult(stdout = "", exitCode = 0)
        var anyCacheHit = false
        var allConnectorCacheHits = true
        var lastCachedAtMs: Long? = null
        var connectorExecuted = false

        for (i in script.entries.indices) {
            val entry = script.entries[i]
            val prevOp = if (i > 0) script.entries[i - 1].nextOperator else null

            val shouldRun = when (prevOp) {
                null, ShellListOp.SEQ -> true
                ShellListOp.AND -> state.lastExitCode == 0
                ShellListOp.OR -> state.lastExitCode != 0
            }

            if (!shouldRun) {
                continue
            }

            val step = executePipeline(entry.pipeline, state, substitutionDepth)
            state.lastExitCode = step.exitCode
            lastResult = step
            if (step.invokedConnector) {
                connectorExecuted = true
                if (step.fromCache) {
                    anyCacheHit = true
                    lastCachedAtMs = step.cachedAtMs
                } else {
                    allConnectorCacheHits = false
                }
            }

            // If this pipeline failed and the very next operator is `||`, let the fallback branch
            // handle it cleanly without polluting combined stdout with a recovered error message.
            val recoveredByOr = step.exitCode != 0 && entry.nextOperator == ShellListOp.OR
            if (!recoveredByOr && step.stdout.isNotEmpty()) {
                outputChunks.add(step.stdout)
            }
        }

        val combined = joinOutputChunks(outputChunks)
        return ShellStepResult(
            stdout = combined,
            exitCode = lastResult.exitCode,
            errorCode = if (lastResult.exitCode != 0) lastResult.errorCode else null,
            displaySummary = if (script.entries.size == 1) lastResult.displaySummary else null,
            fromCache = connectorExecuted && anyCacheHit && allConnectorCacheHits,
            cachedAtMs = if (connectorExecuted && anyCacheHit && allConnectorCacheHits) lastCachedAtMs else null,
            isConnectorError = lastResult.isConnectorError,
        )
    }

    private suspend fun executePipeline(
        pipeline: ShellPipeline,
        state: ShellRuntimeState,
        substitutionDepth: Int,
    ): ShellStepResult {
        var stdin = ""
        var lastStep = ShellStepResult(stdout = "", exitCode = 0)
        var anyConnector = false
        var allConnectorCacheHits = true
        var lastCachedAtMs: Long? = null

        for (cmd in pipeline.commands) {
            val step = executeSimpleCommand(cmd, stdin, state, substitutionDepth)
            lastStep = step
            if (step.invokedConnector) {
                anyConnector = true
                if (step.fromCache) {
                    lastCachedAtMs = step.cachedAtMs
                } else {
                    allConnectorCacheHits = false
                }
            }
            // Propagate connector errors immediately (pipefail) so `bili ... | head -n 5`
            // never masks ERR [AUTH_REQUIRED] / ERR [PERMISSION_DENIED] as empty success.
            if (step.isConnectorError) {
                break
            }
            stdin = step.stdout
        }

        val finalExit = if (pipeline.negated) {
            if (lastStep.exitCode == 0) 1 else 0
        } else {
            lastStep.exitCode
        }
        val pipelineFromCache = anyConnector && allConnectorCacheHits
        return lastStep.copy(
            exitCode = finalExit,
            errorCode = if (finalExit == 0) null else lastStep.errorCode,
            fromCache = pipelineFromCache,
            cachedAtMs = if (pipelineFromCache) lastCachedAtMs else null,
            invokedConnector = anyConnector,
        )
    }

    private suspend fun executeSimpleCommand(
        cmd: ShellSimpleCommand,
        pipelineStdin: String,
        state: ShellRuntimeState,
        substitutionDepth: Int,
    ): ShellStepResult {
        state.totalSteps++
        if (state.totalSteps > maxSteps) {
            throw BudgetExceededException(
                CliErrorCode.INVALID_ARGS,
                "Command exceeded maximum execution steps ($maxSteps).",
            )
        }

        var discardStdout = false
        var discardStderr = false
        var writeStdoutTarget: Pair<String, Boolean>? = null
        var writeAllTarget: Pair<String, Boolean>? = null
        var effectiveStdin = pipelineStdin
        for (redir in cmd.redirects) {
            when (redir) {
                ShellRedirect.MergeStderrToStdout -> Unit
                ShellRedirect.DiscardStdout -> discardStdout = true
                ShellRedirect.DiscardStderr -> discardStderr = true
                ShellRedirect.DiscardAll -> {
                    discardStdout = true
                    discardStderr = true
                }
                is ShellRedirect.HereString -> {
                    effectiveStdin = expandWordAsSingleString(redir.word, state, substitutionDepth) + "\n"
                }
                is ShellRedirect.HereDoc -> {
                    effectiveStdin = if (redir.expandVars) {
                        expandHereDocText(redir.body, state, substitutionDepth)
                    } else {
                        redir.body
                    }
                }
                is ShellRedirect.ReadStdin -> {
                    val ws = state.workspace
                        ?: return ShellStepResult(
                            stdout = "ERR [INVALID_ARGS]: File input redirection is not enabled.",
                            exitCode = 2,
                            errorCode = CliErrorCode.INVALID_ARGS,
                        )
                    val targetPath = expandWordAsSingleString(redir.target, state, substitutionDepth)
                    effectiveStdin = try {
                        ws.fs.readText(targetPath, ws.cwdRelative)
                    } catch (e: SecurityException) {
                        return VirtualShellWorkspaceBuiltins.errWithCode(CliErrorCode.PERMISSION_DENIED, e.message ?: "Access denied.")
                    } catch (e: NoSuchFileException) {
                        return VirtualShellWorkspaceBuiltins.errWithCode(CliErrorCode.NOT_FOUND, e.reason ?: "No such file: `$targetPath`.")
                    } catch (e: Exception) {
                        return VirtualShellWorkspaceBuiltins.errWithCode(CliErrorCode.INVALID_ARGS, e.message ?: "Cannot read `$targetPath`.")
                    }
                }
                is ShellRedirect.WriteStdout -> {
                    val targetPath = expandWordAsSingleString(redir.target, state, substitutionDepth)
                    writeStdoutTarget = targetPath to redir.append
                }
                is ShellRedirect.WriteAll -> {
                    val targetPath = expandWordAsSingleString(redir.target, state, substitutionDepth)
                    writeAllTarget = targetPath to redir.append
                }
            }
        }

        // Pure variable assignment (no command words): persists in script env.
        if (cmd.words.isEmpty()) {
            state.lastExitCode = 0
            for (assign in cmd.assignments) {
                state.env[assign.name] = expandWordAsSingleString(assign.value, state, substitutionDepth)
            }
            return ShellStepResult(stdout = "", exitCode = state.lastExitCode)
        }

        // Prefix assignments apply only for this command.
        val savedEnv = if (cmd.assignments.isNotEmpty()) HashMap<String, String?>(cmd.assignments.size) else null
        if (savedEnv != null) {
            for (assign in cmd.assignments) {
                savedEnv[assign.name] = state.env[assign.name]
                state.env[assign.name] = expandWordAsSingleString(assign.value, state, substitutionDepth)
            }
        }

        val rawResult = try {
            val argv = expandWordsToArgv(cmd.words, state, substitutionDepth)
            if (argv.isEmpty()) {
                ShellStepResult(stdout = "", exitCode = 0)
            } else {
                dispatchCommand(argv, effectiveStdin, state)
            }
        } finally {
            if (savedEnv != null) {
                for ((k, prev) in savedEnv) {
                    if (prev == null) state.env.remove(k) else state.env[k] = prev
                }
            }
        }

        val writeTarget = writeAllTarget ?: writeStdoutTarget
        if (writeTarget != null) {
            val shouldWrite = writeAllTarget != null || rawResult.exitCode == 0
            if (shouldWrite) {
                val ws = state.workspace
                    ?: return ShellStepResult(
                        stdout = "ERR [INVALID_ARGS]: File output redirection is not enabled.",
                        exitCode = 2,
                        errorCode = CliErrorCode.INVALID_ARGS,
                    )
                val (path, append) = writeTarget
                try {
                    ws.fs.writeText(path, rawResult.stdout, ws.cwdRelative, append = append)
                } catch (e: SecurityException) {
                    return VirtualShellWorkspaceBuiltins.errWithCode(CliErrorCode.PERMISSION_DENIED, e.message ?: "Access denied.")
                } catch (e: Exception) {
                    return VirtualShellWorkspaceBuiltins.errWithCode(CliErrorCode.INVALID_ARGS, e.message ?: "Cannot write `$path`.")
                }
                return rawResult.copy(stdout = "")
            }
        }

        val finalStdout = when {
            rawResult.exitCode == 0 && discardStdout -> ""
            rawResult.exitCode != 0 && discardStderr -> ""
            else -> rawResult.stdout
        }
        return rawResult.copy(stdout = finalStdout)
    }

    private suspend fun dispatchCommand(
        argv: List<String>,
        stdin: String,
        state: ShellRuntimeState,
    ): ShellStepResult {
        val head = argv.first()
        val args = argv.drop(1)

        if (head == "export") {
            return executeExport(args, state)
        }
        if (VirtualShellBuiltins.isBuiltin(head, hasWorkspace = state.workspace != null)) {
            return VirtualShellBuiltins.execute(head, args, stdin, state.workspace)
        }

        val lowered = head.lowercase()
        if (lowered == "-h" || lowered == "--help" || lowered == "help") {
            return ShellStepResult(
                stdout = globalHelpProvider(),
                exitCode = 0,
                displaySummary = "查看连接器帮助",
            )
        }

        state.connectorCalls++
        if (state.connectorCalls > maxConnectorCalls) {
            throw BudgetExceededException(
                CliErrorCode.INVALID_ARGS,
                "Single `run_command` call exceeded maximum connector invocations ($maxConnectorCalls).",
            )
        }

        val res = connectorInvoker(argv)
        return ShellStepResult(
            stdout = res.output,
            exitCode = if (res.isError) 1 else 0,
            errorCode = res.errorCode,
            displaySummary = res.displaySummary,
            fromCache = res.fromCache,
            cachedAtMs = res.cachedAtMs,
            isConnectorError = res.isError,
            invokedConnector = true,
        )
    }

    private fun executeExport(args: List<String>, state: ShellRuntimeState): ShellStepResult {
        for (arg in args) {
            val eqIdx = arg.indexOf('=')
            if (eqIdx > 0) {
                val name = arg.substring(0, eqIdx)
                if (!VirtualShellParser.isValidVarName(name)) {
                    return ShellStepResult(
                        stdout = "ERR [INVALID_ARGS]: export: `$arg`: not a valid identifier.",
                        exitCode = 1,
                        errorCode = CliErrorCode.INVALID_ARGS,
                    )
                }
                state.env[name] = arg.substring(eqIdx + 1)
            }
        }
        return ShellStepResult(stdout = "", exitCode = 0)
    }

    private suspend fun expandWordsToArgv(
        words: List<ShellWord>,
        state: ShellRuntimeState,
        substitutionDepth: Int,
    ): List<String> {
        val argv = ArrayList<String>(words.size)
        for (word in words) {
            expandWordInto(word, state, substitutionDepth, argv)
        }
        return argv
    }

    private suspend fun expandWordInto(
        word: ShellWord,
        state: ShellRuntimeState,
        substitutionDepth: Int,
        out: MutableList<String>,
    ) {
        // Fast path: any quoted part or pure literal with no unquoted expansion produces exactly one word.
        val hasUnquotedExpansion = word.parts.any {
            (it is ShellWordPart.VarRef && !it.quoted) || (it is ShellWordPart.CommandSubst && !it.quoted)
        }
        if (!hasUnquotedExpansion) {
            out.add(expandWordAsSingleString(word, state, substitutionDepth))
            return
        }

        // Standard POSIX word splitting on unquoted expansions, keeping quoted segments intact.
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
                    val value = resolveVar(part, state, substitutionDepth)
                    if (part.quoted) {
                        current.append(value)
                        hasContent = true
                    } else {
                        appendSplitUnquoted(value, current, { hasContent = true }, ::flush)
                    }
                }
                is ShellWordPart.CommandSubst -> {
                    val value = evaluateCommandSubst(part.script, state, substitutionDepth)
                    if (part.quoted) {
                        current.append(value)
                        hasContent = true
                    } else {
                        appendSplitUnquoted(value, current, { hasContent = true }, ::flush)
                    }
                }
            }
        }
        flush()
    }

    private fun appendSplitUnquoted(
        value: String,
        current: StringBuilder,
        markContent: () -> Unit,
        flush: () -> Unit,
    ) {
        var i = 0
        while (i < value.length) {
            if (value[i] == ' ' || value[i] == '\t' || value[i] == '\n' || value[i] == '\r') {
                flush()
                while (i < value.length && (value[i] == ' ' || value[i] == '\t' || value[i] == '\n' || value[i] == '\r')) {
                    i++
                }
            } else {
                current.append(value[i])
                markContent()
                i++
            }
        }
    }

    private suspend fun expandWordAsSingleString(
        word: ShellWord,
        state: ShellRuntimeState,
        substitutionDepth: Int,
    ): String {
        val sb = StringBuilder()
        for (part in word.parts) {
            when (part) {
                is ShellWordPart.Literal -> sb.append(part.text)
                is ShellWordPart.VarRef -> sb.append(resolveVar(part, state, substitutionDepth))
                is ShellWordPart.CommandSubst -> sb.append(evaluateCommandSubst(part.script, state, substitutionDepth))
            }
        }
        return sb.toString()
    }

    private suspend fun resolveVar(
        ref: ShellWordPart.VarRef,
        state: ShellRuntimeState,
        substitutionDepth: Int,
    ): String {
        val raw = if (ref.name == "?") state.lastExitCode.toString() else state.env[ref.name]
        if (ref.lengthOnly) {
            return (raw?.length ?: 0).toString()
        }
        val useDefault = if (ref.defaultOnEmpty) raw.isNullOrEmpty() else raw == null
        return if (useDefault && ref.defaultValue != null) {
            expandWordAsSingleString(ref.defaultValue, state, substitutionDepth)
        } else {
            raw.orEmpty()
        }
    }

    private suspend fun evaluateCommandSubst(
        scriptText: String,
        state: ShellRuntimeState,
        substitutionDepth: Int,
    ): String {
        if (substitutionDepth >= maxSubstitutionDepth) {
            throw BudgetExceededException(
                CliErrorCode.INVALID_ARGS,
                "Command substitution nesting depth exceeded ($maxSubstitutionDepth).",
            )
        }
        val nested = VirtualShellParser.parse(scriptText, allowFileRedirections = workspaceFs != null).getOrElse { err ->
            throw IllegalArgumentException(err.message ?: "Invalid command substitution syntax.")
        }
        val subState = ShellRuntimeState(
            workspace = state.workspace?.let {
                ShellWorkspaceContext(fs = it.fs, cwdRelative = it.cwdRelative, pdfDriver = it.pdfDriver)
            },
        ).apply {
            env.putAll(state.env)
            lastExitCode = state.lastExitCode
            connectorCalls = state.connectorCalls
            totalSteps = state.totalSteps
        }
        val res = executeScript(nested, subState, substitutionDepth + 1)
        state.connectorCalls = subState.connectorCalls
        state.totalSteps = subState.totalSteps
        state.lastExitCode = res.exitCode
        // Standard bash behavior: strip trailing newlines from command substitution output.
        return res.stdout.trimEnd('\n', '\r')
    }

    private suspend fun expandHereDocText(
        body: String,
        state: ShellRuntimeState,
        substitutionDepth: Int,
    ): String {
        if ('$' !in body) return body
        val sb = StringBuilder(body.length)
        var i = 0
        while (i < body.length) {
            val ch = body[i]
            if (ch == '\\' && i + 1 < body.length && (body[i + 1] == '$' || body[i + 1] == '\\')) {
                sb.append(body[i + 1])
                i += 2
                continue
            }
            if (ch == '$' && i + 1 < body.length) {
                val next = body[i + 1]
                if (next == '?') {
                    sb.append(state.lastExitCode)
                    i += 2
                    continue
                }
                if (next == '{') {
                    val close = body.indexOf('}', i + 2)
                    if (close > i + 2) {
                        val name = body.substring(i + 2, close)
                        sb.append(if (name == "?") state.lastExitCode.toString() else state.env[name].orEmpty())
                        i = close + 1
                        continue
                    }
                }
                if (next == '_' || next in 'a'..'z' || next in 'A'..'Z') {
                    var end = i + 2
                    while (end < body.length && (body[end] == '_' || body[end] in 'a'..'z' || body[end] in 'A'..'Z' || body[end] in '0'..'9')) {
                        end++
                    }
                    val name = body.substring(i + 1, end)
                    sb.append(state.env[name].orEmpty())
                    i = end
                    continue
                }
            }
            sb.append(ch)
            i++
        }
        return sb.toString()
    }

    private fun joinOutputChunks(chunks: List<String>): String {
        if (chunks.isEmpty()) return ""
        if (chunks.size == 1) return chunks.first()
        val sb = StringBuilder()
        for (chunk in chunks) {
            if (sb.isNotEmpty() && !sb.endsWith('\n') && !chunk.startsWith('\n')) {
                sb.append('\n')
            }
            sb.append(chunk)
        }
        return sb.toString()
    }

    private fun truncateIfNeeded(output: String): String {
        if (output.length <= maxOutputChars) return output
        val head = output.take(maxOutputChars)
        return "$head\n... [output truncated at $maxOutputChars chars; total ${output.length} chars]"
    }

    companion object {
        const val DEFAULT_MAX_CONNECTOR_CALLS = 10
        const val DEFAULT_MAX_STEPS = 100
        const val DEFAULT_MAX_OUTPUT_CHARS = 64_000
        const val DEFAULT_MAX_SUBSTITUTION_DEPTH = 4
    }
}
