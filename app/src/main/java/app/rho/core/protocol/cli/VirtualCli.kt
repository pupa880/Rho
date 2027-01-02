package app.rho.core.protocol.cli

import app.rho.core.model.ConnectorId
import app.rho.core.model.CurlConfig
import app.rho.core.model.WorkspaceConfig
import app.rho.core.protocol.agent.agentCliCommand
import app.rho.core.protocol.connectors.web.webCliCommand
import app.rho.core.protocol.tools.ImageToolDriver
import app.rho.core.protocol.tools.PdfToolDriver
import app.rho.core.protocol.tools.TtsToolDriver
import app.rho.core.protocol.tools.imageCliCommands
import app.rho.core.protocol.tools.pdfCliCommands
import app.rho.core.protocol.tools.ttsCliCommands
import app.rho.core.protocol.workspace.WorkspaceFs
import app.rho.shell.DefaultShellFactory
import app.rho.shell.core.CliErrorCode as ShellErrorCode
import app.rho.shell.core.CommandAttachment
import app.rho.shell.core.CommandCategory
import app.rho.shell.core.CommandResult
import app.rho.shell.core.CommandSpec
import app.rho.shell.core.HttpPolicy
import app.rho.shell.core.HttpTransport
import app.rho.shell.core.OkHttpTransport
import app.rho.shell.core.OutputSpillConfig
import app.rho.shell.core.ShellConfig
import app.rho.shell.core.ShellExecutor
import app.rho.shell.core.ShellSession
import app.rho.shell.core.VirtualFs
import app.rho.shell.core.commandSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Central virtual CLI dispatcher powered by `:shell-core` ([ShellExecutor] + [OutputSpill]).
 */
class VirtualCliRouter(
    connectors: List<VirtualCliConnector>,
    private val commandCache: ConnectorCommandCache? = null,
    private val cacheEnabledProvider: () -> Boolean = { true },
    private val nowProvider: () -> Long = { System.currentTimeMillis() },
    private val pdfDriver: PdfToolDriver? = null,
    private val imageDriver: ImageToolDriver? = null,
    private val ttsDriver: TtsToolDriver? = null,
    private val httpTransport: HttpTransport = OkHttpTransport(),
) {
    private val connectorByName = connectors.associateBy { it.commandName.lowercase() }
    private val connectorById = connectors.associateBy { it.id }

    fun allConnectors(): List<VirtualCliConnector> = connectorById.values.toList()

    fun connectorFor(id: ConnectorId): VirtualCliConnector? = connectorById[id]

    suspend fun execute(
        rawCommand: String,
        enabledConnectors: Set<ConnectorId>,
        contextFor: (ConnectorId) -> ConnectorExecutionContext,
    ): CliResult = execute(
        rawCommand = rawCommand,
        env = CliExecutionEnv(
            enabledConnectors = enabledConnectors,
            contextFor = contextFor,
            workspaceFs = null,
        ),
    )

    suspend fun execute(
        rawCommand: String,
        enabledConnectors: Set<ConnectorId>,
        workspaceFs: WorkspaceFs? = null,
        contextFor: (ConnectorId) -> ConnectorExecutionContext,
    ): CliResult = execute(
        rawCommand = rawCommand,
        env = CliExecutionEnv(
            enabledConnectors = enabledConnectors,
            contextFor = contextFor,
            workspaceFs = workspaceFs,
        ),
    )

    suspend fun execute(
        rawCommand: String,
        env: CliExecutionEnv,
    ): CliResult = withContext(Dispatchers.IO) {
        val trimmed = rawCommand.trim()
        if (trimmed.isEmpty()) {
            return@withContext CliResult.error(
                CliErrorCode.INVALID_ARGS,
                "Command cannot be empty.\n${formatGlobalHelp(env)}",
            )
        }

        val virtualFs = env.workspaceFs?.toShellVirtualFs()
            ?: VirtualFs(rootDir = NO_WORKSPACE_PLACEHOLDER_DIR, enabled = false)

        val connectorCallCount = java.util.concurrent.atomic.AtomicInteger(0)
        val collectedImages = java.util.Collections.synchronizedList(ArrayList<CliMediaImage>())
        val extraCommands = buildList<CommandSpec> {
            if (env.workspaceFs != null) {
                addAll(pdfCliCommands(pdfDriver, env.workspaceFs))
                addAll(imageCliCommands(imageDriver, env.workspaceFs))
                addAll(ttsCliCommands(ttsDriver, env.workspaceFs))
            }
            val webRuntime = env.webRuntime
            if (webRuntime != null && webRuntime.hasAnyEnabled) {
                add(webCliCommand(webRuntime))
            }
            val agentRuntime = env.agentCliRuntime
            if (agentRuntime != null) {
                add(agentCliCommand(agentRuntime, env.workspaceFs, nowProvider))
            }
            for (connector in connectorById.values) {
                if (connector.id in env.enabledConnectors) {
                    add(adaptConnectorCommand(connector, env, connectorCallCount, collectedImages))
                }
            }
        }

        val registry = DefaultShellFactory.createRegistry(
            includeWorkspace = env.workspaceFs != null,
            includeHttp = env.httpEnabled,
            includeInteractiveGlue = false,
            extraCommands = extraCommands,
        )

        val httpPolicy = buildHttpPolicy(
            config = env.httpConfig,
            defaultUserAgent = env.defaultUserAgent,
            maxFileDownloadBytes = env.workspaceFs?.maxSingleWriteBytes,
            secretResolver = env.secretResolver,
        )
        val shellConfig = ShellConfig(
            maxOutputChars = MAX_CONNECTOR_OUTPUT_CHARS,
            maxFileBytes = virtualFs.maxFileBytes,
            isInteractiveTty = false,
            spillConfig = OutputSpillConfig(enabled = env.workspaceFs != null),
            propagatePipelineErrors = true,
        )
        val session = ShellSession(fs = virtualFs)
        val executor = ShellExecutor(
            registry = registry,
            session = session,
            httpTransport = httpTransport,
            httpPolicy = httpPolicy,
            config = shellConfig,
            nowProvider = nowProvider,
        )

        val shellRes = executor.execute(trimmed, recordHistory = false)
        val mediaImages = synchronized(collectedImages) { collectedImages.toList() }
        mapShellResult(shellRes, env, mediaImages)
    }

    private fun adaptConnectorCommand(
        connector: VirtualCliConnector,
        env: CliExecutionEnv,
        connectorCallCount: java.util.concurrent.atomic.AtomicInteger,
        collectedImages: MutableList<CliMediaImage>,
    ): CommandSpec = commandSpec(
        name = connector.commandName,
        category = CommandCategory.CONNECTOR,
        summary = "${connector.displayName} connector (run `${connector.commandName} -h` for subcommands and permissions).",
        usage = "Run `${connector.commandName} -h` for subcommands, flags, and permissions.",
        handlesOwnHelp = true,
    ) { ctx ->
        if (connectorCallCount.incrementAndGet() > MAX_CONNECTOR_CALLS_PER_COMMAND) {
            return@commandSpec CommandResult.err(
                "ERR [INVALID_ARGS]: Exceeded maximum connector invocations ($MAX_CONNECTOR_CALLS_PER_COMMAND) per run_command.",
                code = ShellErrorCode.LIMIT_EXCEEDED,
                exitCode = 1,
            )
        }
        val res = executeSingleConnectorCommand(connector, ctx.args) { id ->
            env.contextFor(id).withWorkspaceFs(env.workspaceFs)
        }
        if (res.images.isNotEmpty()) {
            collectedImages.addAll(res.images)
        }
        val meta = buildList<CommandAttachment> {
            if (res.fromCache) add(CommandAttachment.Meta(META_FROM_CACHE, "true"))
            res.cachedAtMs?.let { add(CommandAttachment.Meta(META_CACHED_AT, it.toString())) }
            res.displaySummary?.let { add(CommandAttachment.Meta(META_DISPLAY_SUMMARY, it)) }
            res.errorCode?.let { add(CommandAttachment.Meta(META_RHO_ERROR_CODE, it.code)) }
        }
        if (res.isError) {
            CommandResult(
                stdout = "",
                stderr = if (res.output.endsWith('\n')) res.output else "${res.output}\n",
                exitCode = 1,
                errorCode = mapToShellErrorCode(res.errorCode),
                attachments = meta,
            )
        } else {
            CommandResult(
                stdout = res.output,
                stderr = "",
                exitCode = 0,
                attachments = meta,
            )
        }
    }

    private fun mapShellResult(
        res: CommandResult,
        env: CliExecutionEnv,
        images: List<CliMediaImage> = emptyList(),
    ): CliResult {
        val metas = res.attachments.filterIsInstance<CommandAttachment.Meta>()
        val fromCache = metas.any { it.key == META_FROM_CACHE && it.value == "true" }
        val cachedAtMs = metas.lastOrNull { it.key == META_CACHED_AT }?.value?.toLongOrNull()
        val displaySummary = metas.lastOrNull { it.key == META_DISPLAY_SUMMARY }?.value
        val rhoCodeFromMeta = metas.lastOrNull { it.key == META_RHO_ERROR_CODE }?.value
            ?.let { raw -> CliErrorCode.entries.firstOrNull { it.code == raw } }

        // If the user invoked a known connector that is not enabled in this conversation, surface PERMISSION_DENIED.
        if (res.errorCode == ShellErrorCode.UNKNOWN_COMMAND) {
            val missingCmd = res.stderr.substringBefore(':').trim().lowercase()
            val disabledConnector = connectorByName[missingCmd]?.takeIf { it.id !in env.enabledConnectors }
            if (disabledConnector != null) {
                return CliResult.error(
                    CliErrorCode.PERMISSION_DENIED,
                    "Connector \"${disabledConnector.commandName}\" is not enabled in this conversation. Ask the user to enable it in the Tools panel.",
                )
            }
        }

        // Benign non-zero exit (e.g., rg/diff no match, test false) without stderr or hard errorCode.
        if (res.exitCode == 1 && res.stderr.isEmpty() && res.errorCode == null && rhoCodeFromMeta == null) {
            val out = res.stdout.ifBlank { "(no output; exit status 1)" }
            return CliResult(
                output = out,
                isError = false,
                errorCode = null,
                displaySummary = displaySummary,
                fromCache = fromCache,
                cachedAtMs = cachedAtMs,
                spilledPath = res.spilledPath,
                images = images,
            )
        }

        if (!res.isSuccess) {
            val errCode = rhoCodeFromMeta ?: mapFromShellErrorCode(res.errorCode)
            val combined = res.combinedText().trimEnd('\n')
            val message = when {
                combined.isBlank() -> "ERR [${errCode.code}]: Command exited with status ${res.exitCode}."
                combined.startsWith("ERR [") -> combined
                else -> "ERR [${errCode.code}]: $combined"
            }
            return CliResult(
                output = message,
                isError = true,
                errorCode = errCode,
                displaySummary = displaySummary ?: message.lineSequence().firstOrNull().orEmpty(),
                fromCache = fromCache,
                cachedAtMs = cachedAtMs,
                spilledPath = res.spilledPath,
                images = images,
            )
        }

        val combined = res.combinedText()
        return CliResult(
            output = combined,
            isError = false,
            errorCode = null,
            displaySummary = displaySummary,
            fromCache = fromCache,
            cachedAtMs = cachedAtMs,
            spilledPath = res.spilledPath,
            images = images,
        )
    }

    private suspend fun executeSingleConnectorCommand(
        connector: VirtualCliConnector,
        rawArgs: List<String>,
        contextFor: (ConnectorId) -> ConnectorExecutionContext,
    ): CliResult {
        val (forwardedArgs, bypassCache) = extractCacheControlArgs(connector.id, rawArgs)
        val context = contextFor(connector.id)
        val cache = commandCache
        val cacheEnabled = cache != null && cacheEnabledProvider()
        val policy = if (cacheEnabled) connector.resolveCachePolicy(forwardedArgs, context) else null
        val storageKey = policy?.let {
            ConnectorCacheKeyBuilder.buildStorageKey(connector.id, it, context.accountScope)
        }

        if (cache != null && storageKey != null && !bypassCache) {
            val hit = cache.get(storageKey, nowMs = nowProvider())
            if (hit != null) {
                return CliResult(
                    output = hit.output,
                    isError = false,
                    errorCode = null,
                    displaySummary = hit.displaySummary,
                    fromCache = true,
                    cachedAtMs = hit.cachedAtMs,
                )
            }
        }

        context.prepare()
        val result = connector.execute(forwardedArgs, context)

        if (cache != null && policy != null && storageKey != null && !result.isError && policy.ttlMs > 0L) {
            val now = nowProvider()
            cache.put(
                key = storageKey,
                connectorId = connector.id,
                entry = CachedCliEntry(
                    output = result.output,
                    displaySummary = result.displaySummary,
                    cachedAtMs = now,
                    expiresAtMs = now + policy.ttlMs,
                ),
                nowMs = now,
            )
        }
        return result
    }

    private fun extractCacheControlArgs(
        connectorId: ConnectorId,
        rawArgs: List<String>,
    ): Pair<List<String>, Boolean> {
        var bypassCache = false
        val forwarded = ArrayList<String>(rawArgs.size)
        var endOfOptions = false
        for (arg in rawArgs) {
            if (!endOfOptions && arg == "--") {
                endOfOptions = true
                forwarded.add(arg)
                continue
            }
            if (!endOfOptions && arg.equals("--no-cache", ignoreCase = true)) {
                bypassCache = true
                continue
            }
            if (!endOfOptions && connectorId != ConnectorId.MCP && arg.equals("--refresh", ignoreCase = true)) {
                bypassCache = true
                continue
            }
            forwarded.add(arg)
        }
        return forwarded to bypassCache
    }

    fun buildSystemPromptSection(
        enabledConnectors: Set<ConnectorId>,
        contextFor: (ConnectorId) -> ConnectorExecutionContext,
    ): String = buildSystemPromptSection(
        enabledConnectors = enabledConnectors,
        workspaceEnabled = false,
        httpEnabled = false,
        httpConfig = CurlConfig(),
        webSubcommands = emptyList(),
        contextFor = contextFor,
    )

    fun buildSystemPromptSection(
        enabledConnectors: Set<ConnectorId>,
        workspaceEnabled: Boolean = false,
        httpEnabled: Boolean = false,
        httpConfig: CurlConfig = CurlConfig(),
        webSubcommands: List<String> = emptyList(),
        agentCliEnabled: Boolean = false,
        contextFor: (ConnectorId) -> ConnectorExecutionContext,
    ): String {
        val active = enabledConnectors.mapNotNull { connectorById[it] }
        if (!workspaceEnabled && !httpEnabled && webSubcommands.isEmpty() && !agentCliEnabled && active.isEmpty()) return ""

        return buildString {
            appendLine("## Virtual CLI (`run_command`)")
            if (workspaceEnabled) {
                appendLine("Sandboxed workspace at `/` (uploads in `uploads/`); POSIX-like shell (pipes, `;`/`&&`/`||`, `\$VAR`, `\$(...)`, redirections/heredocs).")
                appendLine("Built-ins: standard file/text/archive utils plus `timeout`, `read`/`write`/`replace`, `rg`/`fd`/`sd` (no grep/find/sed), `jq`/`yq`/`htmlq`/`awk`, `pdfinfo`/`pdftotext`/`pdf2img`, `magick`/`identify`, `tts`.")
            } else {
                appendLine("Sandboxed CLI (file I/O disabled); POSIX-like pipelines with standard Unix filters plus `timeout`, `rg`/`sd`/`jq`/`yq`/`htmlq`/`awk`.")
            }
            if (webSubcommands.isNotEmpty()) {
                appendLine("- `web`: ${webSubcommands.joinToString("/")}")
            }
            if (httpEnabled) {
                val norm = httpConfig.normalized()
                val methods = if (norm.allowWriteMethods) "GET/HEAD/POST/PUT/PATCH/DELETE/OPTIONS" else "GET/HEAD only"
                val net = if (norm.allowPrivateNetwork) "private/local allowed" else "private/local blocked"
                appendLine("- `xh`: HTTP (`-F` redirects <=${norm.maxRedirects}; $methods; $net; timeout ${norm.defaultTimeoutSeconds}s/${norm.maxTimeoutSeconds}s; <=${norm.maxResponseKb} KB)")
            }
            if (agentCliEnabled) {
                appendLine("- `agent`: manage scheduled/watcher background tasks (`agent task list|create|update|pause|resume|delete|test|probe`) and check-in status (`agent checkin status`).")
            }
            if (active.isNotEmpty()) {
                val cacheNote = if (commandCache != null && cacheEnabledProvider()) "; `--no-cache` bypasses cache" else ""
                appendLine("Connectors (external data$cacheNote):")
                for (connector in active) {
                    val summary = connector.quickPrompt(contextFor(connector.id)).trim()
                    appendLine("- `${connector.commandName}`: $summary")
                }
            }
            val spillNote = if (workspaceEnabled) " (full text saved to `/.tmp/`)" else ""
            append("Output >$MAX_CONNECTOR_OUTPUT_CHARS chars keeps head+tail$spillNote. Run `<cmd> -h` for usage/flags/permissions or `help` to list commands.")
        }.trimEnd()
    }

    private fun formatGlobalHelp(env: CliExecutionEnv): String {
        val active = env.enabledConnectors.mapNotNull { connectorById[it] }
        val webSubs = env.webRuntime?.enabledSubcommands().orEmpty()
        if (env.workspaceFs == null && !env.httpEnabled && webSubs.isEmpty() && active.isEmpty()) {
            return "No CLI capabilities are enabled in this conversation."
        }
        return buildString {
            if (env.workspaceFs != null) {
                appendLine("Workspace: read, write, replace, cat, bat, head, tail, sd, diff, patch, ls, tree, fd, rg, jq, yq, htmlq, awk, tar, unzip, timeout, pdfinfo, pdftotext, pdf2img, magick, identify, tts")
            }
            if (webSubs.isNotEmpty()) {
                appendLine("Web: web (${webSubs.joinToString("/")})")
            }
            if (env.httpEnabled) {
                appendLine("HTTP: xh (run `xh --help`)")
            }
            if (env.agentCliRuntime != null) {
                appendLine("Agent: agent (run `agent -h`)")
            }
            if (active.isNotEmpty()) {
                appendLine("Connectors:")
                for (connector in active) {
                    val ctx = env.contextFor(connector.id)
                    val authLabel = if (ctx.isLoggedIn) "signed in" else "signed out"
                    appendLine("  ${connector.commandName} — ${connector.id.name.lowercase()} [$authLabel]")
                }
            }
            append("Run `<command> -h` for usage.")
        }.trimEnd()
    }

    companion object {
        const val MAX_CONNECTOR_OUTPUT_CHARS: Int = 12_000
        const val MAX_CONNECTOR_CALLS_PER_COMMAND: Int = 10
        private const val META_FROM_CACHE = "rho.fromCache"
        private const val META_CACHED_AT = "rho.cachedAtMs"
        internal const val META_DISPLAY_SUMMARY = "rho.displaySummary"
        internal const val META_RHO_ERROR_CODE = "rho.errorCode"

        private val NO_WORKSPACE_PLACEHOLDER_DIR: File by lazy {
            File(System.getProperty("java.io.tmpdir") ?: ".", "rho_no_workspace")
        }

        fun buildHttpPolicy(
            config: CurlConfig,
            defaultUserAgent: String,
            maxFileDownloadBytes: Long? = null,
            secretResolver: ((secretName: String, targetHost: String) -> String?)? = null,
        ): HttpPolicy {
            val norm = config.normalized()
            val methods = if (norm.allowWriteMethods) {
                setOf("GET", "HEAD", "POST", "PUT", "PATCH", "DELETE", "OPTIONS")
            } else {
                setOf("GET", "HEAD")
            }
            val downloadCap = (maxFileDownloadBytes ?: (50L * 1024L * 1024L))
                .coerceIn(
                    norm.maxResponseKb.toLong() * 1024L,
                    WorkspaceConfig.MAX_SINGLE_FILE_MB.toLong() * 1024L * 1024L,
                )
            return HttpPolicy(
                allowedMethods = methods,
                blockPrivateNetworks = !norm.allowPrivateNetwork,
                defaultTimeoutSeconds = norm.defaultTimeoutSeconds,
                maxTimeoutSeconds = norm.maxTimeoutSeconds,
                maxResponseBytes = norm.maxResponseKb * 1024,
                maxFileDownloadBytes = downloadCap,
                maxRedirects = norm.maxRedirects,
                defaultUserAgent = if (norm.useDefaultUserAgent) defaultUserAgent else "",
                secretResolver = secretResolver,
            )
        }

        internal fun mapToShellErrorCode(code: CliErrorCode?): ShellErrorCode = when (code) {
            CliErrorCode.PERMISSION_DENIED, CliErrorCode.AUTH_REQUIRED -> ShellErrorCode.PERMISSION_DENIED
            CliErrorCode.NOT_FOUND -> ShellErrorCode.NOT_FOUND
            CliErrorCode.UNKNOWN_COMMAND -> ShellErrorCode.UNKNOWN_COMMAND
            CliErrorCode.UPSTREAM_ERROR -> ShellErrorCode.NETWORK_ERROR
            CliErrorCode.UNSUPPORTED -> ShellErrorCode.UNSUPPORTED
            CliErrorCode.INVALID_ARGS, null -> ShellErrorCode.INVALID_ARGS
        }

        private fun mapFromShellErrorCode(code: ShellErrorCode?): CliErrorCode = when (code) {
            ShellErrorCode.PERMISSION_DENIED -> CliErrorCode.PERMISSION_DENIED
            ShellErrorCode.NOT_FOUND -> CliErrorCode.NOT_FOUND
            ShellErrorCode.UNKNOWN_COMMAND -> CliErrorCode.UNKNOWN_COMMAND
            ShellErrorCode.NETWORK_ERROR, ShellErrorCode.IO_ERROR, ShellErrorCode.LIMIT_EXCEEDED -> CliErrorCode.UPSTREAM_ERROR
            ShellErrorCode.UNSUPPORTED -> CliErrorCode.UNSUPPORTED
            ShellErrorCode.INVALID_ARGS, ShellErrorCode.SYNTAX_ERROR, null -> CliErrorCode.INVALID_ARGS
        }
    }
}

/**
 * Computes a simple Levenshtein-based suggestion for unknown subcommands.
 */
fun suggestClosestCommand(input: String, candidates: Collection<String>): String? {
    val needle = input.lowercase()
    return candidates
        .map { it to levenshtein(needle, it.lowercase()) }
        .filter { (_, dist) -> dist <= maxOf(2, needle.length / 2) }
        .minByOrNull { it.second }
        ?.first
}

private fun levenshtein(a: String, b: String): Int {
    if (a == b) return 0
    if (a.isEmpty()) return b.length
    if (b.isEmpty()) return a.length
    var prev = IntArray(b.length + 1) { it }
    var curr = IntArray(b.length + 1)
    for (i in 1..a.length) {
        curr[0] = i
        for (j in 1..b.length) {
            val cost = if (a[i - 1] == b[j - 1]) 0 else 1
            curr[j] = minOf(
                curr[j - 1] + 1,
                prev[j] + 1,
                prev[j - 1] + cost,
            )
        }
        val tmp = prev
        prev = curr
        curr = tmp
    }
    return prev[b.length]
}
