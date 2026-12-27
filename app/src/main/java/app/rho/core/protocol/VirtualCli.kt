package app.rho.core.protocol

import app.rho.core.model.ConnectorId
import app.rho.core.model.ConnectorPermission
import app.rho.core.model.ToolDefinition

/**
 * Unified tool definition exposing all enabled connectors through a single virtual CLI entry point.
 */
object VirtualCliToolDefinition {
    const val RUN_COMMAND_NAME: String = "run_command"

    val RUN_COMMAND = ToolDefinition(
        name = RUN_COMMAND_NAME,
        description = "Run an enabled connector CLI command.",
        parametersJson = """{"type":"object","properties":{"command":{"type":"string"}},"required":["command"]}""",
    )

    fun runCommand(
        workspaceEnabled: Boolean,
        enabledConnectors: Set<ConnectorId>,
    ): ToolDefinition {
        val desc = when {
            workspaceEnabled && enabledConnectors.isNotEmpty() ->
                "Run sandboxed shell commands in the conversation workspace directory and enabled connector CLI commands."
            workspaceEnabled ->
                "Run sandboxed shell commands in the conversation workspace directory (file inspection, reading/writing, text/JSON filtering, base64, unzip, PDF tools)."
            else ->
                "Run an enabled connector CLI command."
        }
        return RUN_COMMAND.copy(description = desc)
    }
}

enum class CliErrorCode(val code: String) {
    AUTH_REQUIRED("AUTH_REQUIRED"),
    PERMISSION_DENIED("PERMISSION_DENIED"),
    INVALID_ARGS("INVALID_ARGS"),
    UNKNOWN_COMMAND("UNKNOWN_COMMAND"),
    NOT_FOUND("NOT_FOUND"),
    UPSTREAM_ERROR("UPSTREAM_ERROR"),
}

data class CliResult(
    val output: String,
    val isError: Boolean = false,
    val errorCode: CliErrorCode? = null,
    val displaySummary: String? = null,
    val fromCache: Boolean = false,
    val cachedAtMs: Long? = null,
) {
    companion object {
        fun ok(output: String, displaySummary: String? = null): CliResult =
            CliResult(output = output, isError = false, errorCode = null, displaySummary = displaySummary)

        fun error(code: CliErrorCode, message: String, displaySummary: String? = null): CliResult {
            val formatted = if (message.startsWith("ERR [")) message else "ERR [${code.code}]: $message"
            return CliResult(
                output = formatted,
                isError = true,
                errorCode = code,
                displaySummary = displaySummary ?: formatted.lineSequence().firstOrNull().orEmpty(),
            )
        }
    }
}

/**
 * Runtime context supplied when executing a connector command.
 * Secrets are only fetched inside the executor via [cookieProvider] and must never be printed.
 */
class ConnectorExecutionContext(
    val isLoggedIn: Boolean,
    val grantedPermissions: Set<String>,
    val defaultUserAgent: String,
    private val cookieProvider: () -> String?,
    private val beforeExecute: (suspend () -> Unit)? = null,
    /** Stable non-secret scope identifier separating anonymous and per-account cache buckets. */
    val accountScope: String = if (isLoggedIn) "auth" else "anon",
) {
    fun hasPermission(permissionId: String): Boolean = permissionId in grantedPermissions
    fun readCookie(): String? = cookieProvider()?.takeIf { it.isNotBlank() }
    suspend fun prepare() {
        beforeExecute?.invoke()
    }
}

/**
 * Contract for any virtual CLI connector registered with [VirtualCliRouter].
 */
interface VirtualCliConnector {
    val id: ConnectorId
    val commandName: String
        get() = id.commandName
    val displayName: String
        get() = id.label
    val permissions: List<ConnectorPermission>

    /** One-sentence English summary injected into the system prompt when this connector is enabled. */
    fun quickPrompt(context: ConnectorExecutionContext): String

    /** Optional technical explanation shown when the user taps the help (`?`) icon on the connector page. */
    fun howItWorksText(): String =
        "本连接器通过统一的虚拟 CLI 工具 `run_command`（命令前缀：`$commandName`）按需调用外部接口，不会运行系统 shell。\n" +
            "LLM 可通过 `$commandName -h` 查看当前授权与用法，登录凭证仅在本地加密保存并在请求时注入，不会发送给模型。"

    /**
     * Optional cache policy for a specific command invocation. Returning `null` skips caching.
     * Implementations must verify permissions and required auth before returning a policy.
     */
    fun resolveCachePolicy(args: List<String>, context: ConnectorExecutionContext): ConnectorCachePolicy? = null

    /** Executes the command arguments after the connector prefix (e.g. `["video", "info", "BV1xx"]`). */
    suspend fun execute(args: List<String>, context: ConnectorExecutionContext): CliResult
}

internal fun cliPermissionTag(
    context: ConnectorExecutionContext,
    permissionId: String,
    requiresAuth: Boolean = false,
): String = when {
    !context.hasPermission(permissionId) -> "denied"
    requiresAuth && !context.isLoggedIn -> "auth required"
    else -> "allowed"
}

internal fun isCliHelpInvocation(args: List<String>): Boolean =
    args.isEmpty() || args.first() == "-h" || args.first() == "--help" || args.first().equals("help", ignoreCase = true)

/**
 * Pure Kotlin argv tokenizer supporting single/double quotes and backslash escapes.
 * Does NOT spawn or invoke any system shell.
 */
object CliArgvTokenizer {
    fun tokenize(command: String): Result<List<String>> {
        val tokens = ArrayList<String>()
        val current = StringBuilder()
        var inSingleQuote = false
        var inDoubleQuote = false
        var escaping = false
        var tokenStarted = false

        for (ch in command) {
            if (escaping) {
                current.append(ch)
                escaping = false
                tokenStarted = true
                continue
            }
            when {
                inSingleQuote -> {
                    if (ch == '\'') {
                        inSingleQuote = false
                    } else {
                        current.append(ch)
                    }
                    tokenStarted = true
                }
                inDoubleQuote -> when (ch) {
                    '"' -> inDoubleQuote = false
                    '\\' -> escaping = true
                    else -> current.append(ch)
                }.also { tokenStarted = true }
                ch == '\\' -> {
                    escaping = true
                    tokenStarted = true
                }
                ch == '\'' -> {
                    inSingleQuote = true
                    tokenStarted = true
                }
                ch == '"' -> {
                    inDoubleQuote = true
                    tokenStarted = true
                }
                ch.isWhitespace() -> {
                    if (tokenStarted) {
                        tokens.add(current.toString())
                        current.setLength(0)
                        tokenStarted = false
                    }
                }
                else -> {
                    current.append(ch)
                    tokenStarted = true
                }
            }
        }

        if (escaping) {
            return Result.failure(IllegalArgumentException("Unclosed trailing backslash escape in command"))
        }
        if (inSingleQuote || inDoubleQuote) {
            return Result.failure(IllegalArgumentException("Unclosed quote in command"))
        }
        if (tokenStarted) {
            tokens.add(current.toString())
        }
        return Result.success(tokens)
    }
}

data class ParsedCliArgs(
    val positionals: List<String>,
    val flags: Map<String, String>,
    val booleanFlags: Set<String>,
) {
    val wantsHelp: Boolean
        get() = "help" in booleanFlags || "h" in booleanFlags

    val wantsJson: Boolean
        get() = "json" in booleanFlags

    fun stringFlag(vararg names: String): String? =
        names.firstNotNullOfOrNull { flags[it] }

    fun intFlag(vararg names: String, default: Int, min: Int = Int.MIN_VALUE, max: Int = Int.MAX_VALUE): Result<Int> {
        val raw = stringFlag(*names) ?: return Result.success(default)
        val parsed = raw.toIntOrNull()
            ?: return Result.failure(IllegalArgumentException("Flag --${names.first()} expects an integer, got \"$raw\""))
        return Result.success(parsed.coerceIn(min, max))
    }

    fun hasFlag(vararg names: String): Boolean =
        names.any { it in booleanFlags || it in flags }

    companion object {
        /**
         * Parses CLI args with optional short-flag aliases (e.g. `mapOf("n" to "limit", "p" to "page")`)
         * and value-taking flag names (e.g. `setOf("limit", "page", "offset", "sort", "lang", "part")`).
         */
        fun parse(
            args: List<String>,
            valueFlags: Set<String>,
            shortAliases: Map<String, String> = emptyMap(),
            booleanFlags: Set<String> = setOf("help", "h", "json"),
        ): Result<ParsedCliArgs> {
            val positionals = ArrayList<String>()
            val values = LinkedHashMap<String, String>()
            val bools = LinkedHashSet<String>()
            var endOfOptions = false
            var i = 0

            while (i < args.size) {
                val token = args[i]
                if (endOfOptions || !token.startsWith("-") || token == "-") {
                    positionals.add(token)
                    i++
                    continue
                }
                if (token == "--") {
                    endOfOptions = true
                    i++
                    continue
                }
                if (token.startsWith("--")) {
                    val body = token.substring(2)
                    val eqIdx = body.indexOf('=')
                    if (eqIdx >= 0) {
                        val key = body.substring(0, eqIdx).lowercase()
                        val value = body.substring(eqIdx + 1)
                        if (key in valueFlags) {
                            values[key] = value
                        } else if (key in booleanFlags) {
                            if (value.equals("false", ignoreCase = true) || value == "0") {
                                bools.remove(key)
                            } else {
                                bools.add(key)
                            }
                        } else {
                            return Result.failure(IllegalArgumentException("Unknown flag: --$key"))
                        }
                    } else {
                        val key = body.lowercase()
                        when {
                            key in booleanFlags -> bools.add(key)
                            key in valueFlags -> {
                                val next = args.getOrNull(i + 1)
                                    ?: return Result.failure(IllegalArgumentException("Flag --$key is missing a value"))
                                values[key] = next
                                i++
                            }
                            else -> return Result.failure(IllegalArgumentException("Unknown flag: --$key"))
                        }
                    }
                    i++
                    continue
                }

                // Single-dash short flag(s), e.g. -h, -n 5, -n=5
                val body = token.substring(1)
                val eqIdx = body.indexOf('=')
                if (eqIdx >= 0) {
                    val shortKey = body.substring(0, eqIdx)
                    val canonical = shortAliases[shortKey] ?: shortKey
                    val value = body.substring(eqIdx + 1)
                    if (canonical in valueFlags) {
                        values[canonical] = value
                    } else if (canonical in booleanFlags) {
                        bools.add(canonical)
                    } else {
                        return Result.failure(IllegalArgumentException("Unknown short flag: -$shortKey"))
                    }
                    i++
                    continue
                }

                val mapped = shortAliases[body] ?: body
                when {
                    mapped in booleanFlags -> bools.add(mapped)
                    mapped in valueFlags -> {
                        val next = args.getOrNull(i + 1)
                            ?: return Result.failure(IllegalArgumentException("Flag -$body is missing a value"))
                        values[mapped] = next
                        i++
                    }
                    else -> return Result.failure(IllegalArgumentException("Unknown short flag: -$body"))
                }
                i++
            }
            return Result.success(ParsedCliArgs(positionals, values, bools))
        }
    }
}

/**
 * Central dispatcher for virtual CLI connectors.
 */
class VirtualCliRouter(
    connectors: List<VirtualCliConnector>,
    private val commandCache: ConnectorCommandCache? = null,
    private val cacheEnabledProvider: () -> Boolean = { true },
    private val nowProvider: () -> Long = { System.currentTimeMillis() },
    private val pdfDriver: PdfToolDriver? = null,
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
        enabledConnectors = enabledConnectors,
        workspaceFs = null,
        contextFor = contextFor,
    )

    suspend fun execute(
        rawCommand: String,
        enabledConnectors: Set<ConnectorId>,
        workspaceFs: WorkspaceFs? = null,
        contextFor: (ConnectorId) -> ConnectorExecutionContext,
    ): CliResult {
        val executor = VirtualShellExecutor(
            connectorInvoker = { tokens ->
                executeSingleConnectorCommand(tokens, enabledConnectors, contextFor, workspaceEnabled = workspaceFs != null)
            },
            globalHelpProvider = { formatGlobalHelp(enabledConnectors, contextFor, workspaceEnabled = workspaceFs != null) },
            workspaceFs = workspaceFs,
            pdfDriver = pdfDriver,
        )
        return capOutputBudget(executor.execute(rawCommand))
    }

    private fun capOutputBudget(result: CliResult): CliResult {
        if (result.isError || result.output.length <= MAX_CONNECTOR_OUTPUT_CHARS) return result
        val totalChars = result.output.length
        val prefix = result.output.take(MAX_CONNECTOR_OUTPUT_CHARS)
        val cutAt = prefix.lastIndexOf('\n').takeIf { it > MAX_CONNECTOR_OUTPUT_CHARS - 1200 }
            ?: MAX_CONNECTOR_OUTPUT_CHARS
        val trimmed = prefix.substring(0, cutAt).trimEnd()
        val notice = "\n\n[Output truncated at $cutAt chars (total $totalChars chars). Narrow --limit, paginate with --page/--offset, fetch a single item detail, or slice with `| tail -c +${cutAt + 1}`.]"
        return result.copy(output = trimmed + notice)
    }

    companion object {
        /** Global safety ceiling for a single virtual CLI output returned to the LLM. */
        const val MAX_CONNECTOR_OUTPUT_CHARS: Int = 12_000
    }

    private suspend fun executeSingleConnectorCommand(
        tokens: List<String>,
        enabledConnectors: Set<ConnectorId>,
        contextFor: (ConnectorId) -> ConnectorExecutionContext,
        workspaceEnabled: Boolean = false,
    ): CliResult {
        if (tokens.isEmpty()) {
            return CliResult.error(CliErrorCode.INVALID_ARGS, "Command cannot be empty.")
        }

        val head = tokens.first().lowercase()
        if (head == "-h" || head == "--help" || head == "help") {
            return CliResult.ok(formatGlobalHelp(enabledConnectors, contextFor, workspaceEnabled), displaySummary = "查看命令帮助")
        }

        val connector = connectorByName[head]
            ?: return CliResult.error(
                CliErrorCode.UNKNOWN_COMMAND,
                "Unknown command \"$head\".\n${formatGlobalHelp(enabledConnectors, contextFor, workspaceEnabled)}",
            )

        if (connector.id !in enabledConnectors) {
            return CliResult.error(
                CliErrorCode.PERMISSION_DENIED,
                "Connector \"${connector.commandName}\" is not enabled in this conversation. Ask the user to enable it in the Tools panel.",
            )
        }

        val (forwardedArgs, bypassCache) = extractCacheControlArgs(connector.id, tokens.drop(1))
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
        contextFor = contextFor,
    )

    fun buildSystemPromptSection(
        enabledConnectors: Set<ConnectorId>,
        workspaceEnabled: Boolean = false,
        contextFor: (ConnectorId) -> ConnectorExecutionContext,
    ): String {
        val active = enabledConnectors.mapNotNull { connectorById[it] }
        if (!workspaceEnabled && active.isEmpty()) return ""
        return buildString {
            if (workspaceEnabled) {
                appendLine("## Session Workspace & Virtual Shell (`run_command`)")
                appendLine("Sandboxed per-conversation directory rooted at `/`; user uploads live in `uploads/`.")
                appendLine("Shell syntax: `;`, `&&`, `||`, `|`, variables, `$(...)`, redirections (`>`, `>>`, `<`, `<<<`, `<<EOF`).")
                appendLine("File & text commands: `pwd`, `cd`, `ls`, `find`, `stat`, `file`, `du`, `mkdir`, `touch`, `cp`, `mv`, `rm`, `tee`, `cat`, `head`, `tail`, `grep`, `wc`, `sort`, `uniq`, `cut`, `tr`, `sed`, `jq`, `base64`, `sha256sum`, `md5sum`, `unzip`, `pdfinfo`, `pdftotext`, `pdf2img` (run `<cmd> -h` for document flags).")
                appendLine("Large text outputs are capped at $MAX_CONNECTOR_OUTPUT_CHARS chars; slice with `head`/`tail`/`sed -n`/`grep` or `--offset`.")
            } else {
                appendLine("## Connectors (`run_command`)")
                appendLine("Virtual CLI for the enabled platforms below (external reference data). Supports basic shell syntax (`;`, `&&`, `||`, `|`, variables, `$(...)`) and filters (`grep`, `head`, `tail`, `wc`, `sort`, `uniq`, `cut`, `tr`, `sed`, `jq`). Run `<cmd> -h` for commands, flags, and permissions.")
            }
            if (active.isNotEmpty()) {
                if (workspaceEnabled) {
                    appendLine()
                    appendLine("Enabled platform connectors (external reference data; run `<cmd> -h` for commands, flags, and permissions):")
                }
                if (commandCache != null && cacheEnabledProvider()) {
                    appendLine("Supports `--no-cache` to bypass connector cache.")
                }
                if (!workspaceEnabled) appendLine()
                for (connector in active) {
                    val summary = connector.quickPrompt(contextFor(connector.id)).trim()
                    appendLine("- `${connector.commandName}`: $summary")
                }
            }
        }.trimEnd()
    }

    private fun formatGlobalHelp(
        enabledConnectors: Set<ConnectorId>,
        contextFor: (ConnectorId) -> ConnectorExecutionContext,
        workspaceEnabled: Boolean = false,
    ): String {
        val active = enabledConnectors.mapNotNull { connectorById[it] }
        if (!workspaceEnabled && active.isEmpty()) {
            return "No connectors are enabled in this conversation."
        }
        return buildString {
            if (workspaceEnabled) {
                appendLine("Session workspace built-ins:")
                appendLine("  Files: pwd, cd, ls, find, stat, file, du, mkdir, touch, cp, mv, rm, tee")
                appendLine("  Text/Data: cat, head, tail, grep, wc, sort, uniq, cut, tr, sed, jq, base64, sha256sum, md5sum")
                appendLine("  Documents/Archives: pdfinfo, pdftotext, pdf2img, unzip")
            }
            if (active.isNotEmpty()) {
                if (workspaceEnabled) appendLine()
                appendLine("Enabled connectors in this conversation:")
                for (connector in active) {
                    val ctx = contextFor(connector.id)
                    val authLabel = if (ctx.isLoggedIn) "signed in" else "signed out"
                    appendLine("  ${connector.commandName} — ${connector.id.name.lowercase()} [$authLabel]")
                }
                append("Run `<command> -h` for usage.")
            }
        }.trimEnd()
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
