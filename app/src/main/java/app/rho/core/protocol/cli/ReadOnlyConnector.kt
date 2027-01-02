package app.rho.core.protocol.cli

import app.rho.core.model.CoreJson
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonElement

/** Small shared CLI plumbing for read-only connectors; platform requests stay in their API client. */
internal data class ReadFlag(
    val name: String,
    val default: String,
    val alias: String? = null,
    val range: IntRange? = null,
    val choices: Set<String>? = null,
    val pattern: Regex? = null,
    val required: Boolean = false,
    val isBoolean: Boolean = false,
) {
    fun normalize(raw: String): String {
        if (isBoolean) return if (raw.equals("true", ignoreCase = true) || raw == "1") "true" else "false"
        if (range != null) require(raw.toIntOrNull() in range) { "--$name must be ${range.first}..${range.last}." }
        if (choices != null) require(raw in choices) { "--$name must be ${choices.joinToString("|")}." }
        if (pattern != null) require(pattern.matches(raw)) { "--$name has an invalid or missing value." }
        return if (range != null) raw.toInt().toString() else raw
    }
}

internal data class ReadCommand(
    val path: String,
    val permission: String,
    val targetHint: String = "",
    val normalizeTarget: ((String) -> String?)? = null,
    val query: Boolean = false,
    val auth: Boolean = false,
    val flags: List<ReadFlag> = emptyList(),
    val schema: String,
    val ttlMs: Long = 300_000L,
    val description: String = "",
    val helpNote: String = "",
)

internal data class ReadCall(
    val command: ReadCommand,
    val target: String,
    val flags: Map<String, String>,
    val json: Boolean,
) {
    fun int(name: String): Int = flags.getValue(name).toInt()
    fun flag(name: String): String = flags.getValue(name)
    fun bool(name: String): Boolean = flags[name] == "true"
}

internal data class ReadOutput(val json: JsonElement, val text: String)

internal open class ReadApiException(val code: CliErrorCode, message: String) : Exception(message)

internal abstract class ReadOnlyConnector : VirtualCliConnector {
    protected abstract val summary: String
    protected open val showAuthStatus: Boolean = true
    protected abstract val commands: List<ReadCommand>
    protected abstract suspend fun read(call: ReadCall, context: ConnectorExecutionContext): ReadOutput

    override fun quickPrompt(context: ConnectorExecutionContext): String {
        val status = if (context.isLoggedIn) "signed in" else "anonymous"
        return "$summary ($status)."
    }

    override fun resolveCachePolicy(args: List<String>, context: ConnectorExecutionContext): ConnectorCachePolicy? =
        ConnectorCachePolicies.resolveReadOnly(args, context, this)

    internal fun cachePolicy(args: List<String>, context: ConnectorExecutionContext): ConnectorCachePolicy? {
        if (args.isEmpty() || args.takeWhile { it != "--" }.any { it in setOf("-h", "--help") }) return null
        val spec = findCommand(args) ?: return null
        if (spec.ttlMs <= 0 || !context.hasPermission(spec.permission)) return null
        if (spec.auth && (!context.isLoggedIn || context.readCookie() == null)) return null
        val call = runCatching { parse(spec, args) }.getOrNull() ?: return null
        // JSON encoding prevents query/flag delimiter collisions; all defaults and references are normalized.
        val parts = listOf(spec.path, call.target) + call.flags.toSortedMap().flatMap { listOf(it.key, it.value) } + call.json.toString()
        val key = CoreJson.Default.encodeToString(kotlinx.serialization.builtins.ListSerializer(kotlinx.serialization.serializer<String>()), parts)
        return ConnectorCachePolicy(key, spec.ttlMs, scopeByAuth = true)
    }

    override suspend fun execute(args: List<String>, context: ConnectorExecutionContext): CliResult {
        val spec = findCommand(args)
        if (spec == null) {
            val prefix = args.takeWhile { !isHelpToken(it) }.joinToString(" ")
            val group = commands.filter { prefix.isBlank() || it.path.startsWith("$prefix ") }
            if (args.isEmpty() || args.all(::isHelpToken) || (group.isNotEmpty() && args.all { !it.startsWith("--") || isHelpToken(it) })) {
                return CliResult.ok(helpIndex(context, group.ifEmpty { commands }))
            }
            val hint = suggestClosestCommand(args.firstOrNull().orEmpty(), commands.map { it.path.substringBefore(' ') }.distinct())
            return CliResult.error(CliErrorCode.UNKNOWN_COMMAND, "Unknown $commandName command.${hint?.let { " Did you mean `$it`?" }.orEmpty()}\n${helpIndex(context, commands)}")
        }
        val remaining = args.drop(spec.path.split(' ').size)
        if (remaining.takeWhile { it != "--" }.any { it in setOf("-h", "--help") } || (!spec.query && remaining == listOf("help"))) return CliResult.ok(leafHelp(spec))
        if (!context.hasPermission(spec.permission)) return CliResult.error(CliErrorCode.PERMISSION_DENIED, "Permission ${spec.permission} is disabled.")
        val call = try {
            parse(spec, args)
        } catch (e: IllegalArgumentException) {
            return CliResult.error(CliErrorCode.INVALID_ARGS, "${e.message}\nUsage: ${usage(spec)} [--json]")
        }
        if (spec.auth && (!context.isLoggedIn || context.readCookie() == null)) {
            return CliResult.error(CliErrorCode.AUTH_REQUIRED, "Sign in to ${id.commandName} in connector settings first.")
        }
        return try {
            val output = read(call, context)
            CliResult.ok(if (call.json) output.json.toString() else output.text, displaySummary = "${id.label} · ${spec.path}")
        } catch (e: CancellationException) {
            throw e
        } catch (e: ReadApiException) {
            CliResult.error(e.code, e.message.orEmpty())
        } catch (_: Exception) {
            CliResult.error(CliErrorCode.UPSTREAM_ERROR, "$commandName request failed. Please retry later.")
        }
    }

    private fun findCommand(args: List<String>): ReadCommand? = commands.firstOrNull { spec ->
        val tokens = spec.path.split(' ')
        args.take(tokens.size).map(String::lowercase) == tokens
    }

    private fun parse(spec: ReadCommand, args: List<String>): ReadCall {
        val valueFlags = spec.flags.filterNot { it.isBoolean }.map { it.name }.toSet()
        val boolFlags = setOf("help", "h", "json") + spec.flags.filter { it.isBoolean }.map { it.name }
        val parsed = ParsedCliArgs.parse(
            args.drop(spec.path.split(' ').size), valueFlags,
            spec.flags.mapNotNull { f -> f.alias?.let { it to f.name } }.toMap(),
            booleanFlags = boolFlags,
        ).getOrThrow()
        val raw = if (spec.query) parsed.positionals.joinToString(" ").trim() else {
            require(parsed.positionals.size <= if (spec.targetHint.isBlank()) 0 else 1) { "Unexpected positional arguments." }
            parsed.positionals.firstOrNull().orEmpty().trim()
        }
        if (spec.targetHint.isNotBlank()) require(raw.isNotBlank()) { "Missing ${spec.targetHint}." }
        val target = spec.normalizeTarget?.let { it(raw) ?: throw IllegalArgumentException("Invalid ${spec.targetHint}.") } ?: raw
        return ReadCall(
            spec,
            target,
            spec.flags.associate { f ->
                val rawVal = if (f.isBoolean) {
                    if (parsed.hasFlag(f.name)) "true" else f.default
                } else {
                    parsed.stringFlag(f.name) ?: f.default
                }
                f.name to f.normalize(rawVal)
            },
            parsed.wantsJson,
        )
    }

    private fun usage(spec: ReadCommand): String = buildString {
        append("$commandName ${spec.path}")
        if (spec.targetHint.isNotBlank()) append(" <${spec.targetHint}>")
        spec.flags.forEach {
            val flag = if (it.isBoolean) "--${it.name}" else "--${it.name} ${it.choices?.joinToString("|") ?: "<${it.name.uppercase()}>"}"
            append(if (it.required) " $flag" else " [$flag]")
        }
    }

    private fun leafHelp(spec: ReadCommand): String = buildString {
        appendLine("Usage: ${usage(spec)} [--json]")
        if (spec.helpNote.isNotBlank()) appendLine(spec.helpNote)
        appendLine("Flags:")
        spec.flags.forEach { f ->
            if (f.isBoolean) {
                appendLine("  --${f.name}${f.alias?.let { ", -$it" }.orEmpty()}: Return untruncated full text")
            } else {
                appendLine("  --${f.name}${f.alias?.let { ", -$it" }.orEmpty()}: ${f.choices?.joinToString("|") ?: f.range?.let { "${it.first}..${it.last}" }.orEmpty()} (${if (f.required) "required" else "default ${f.default.ifBlank { "empty" }}"})")
            }
        }
        appendLine("  --json: Return ${spec.schema}")
        append("  --no-cache: Bypass saved results")
    }

    private fun helpIndex(context: ConnectorExecutionContext, specs: List<ReadCommand>): String = buildString {
        val statusSuffix = if (showAuthStatus) " (status: ${if (context.isLoggedIn) "signed in" else "signed out"})" else ""
        appendLine("$commandName — $summary$statusSuffix")
        val padWidth = (specs.maxOfOrNull { it.path.length } ?: 8).coerceAtLeast(8)
        specs.forEach { spec ->
            val tag = "[${cliPermissionTag(context, spec.permission, spec.auth)}]"
            val desc = if (spec.description.isNotBlank()) " ${spec.description}" else ""
            appendLine("  ${spec.path.padEnd(padWidth)}  $tag$desc")
        }
        append("Detailed flags and output schema: $commandName <command> -h")
    }
}

internal fun pageFlag() = ReadFlag("page", "1", "p", 1..100)
internal fun limitFlag() = ReadFlag("limit", "8", "n", 1..20)
internal fun offsetFlag() = ReadFlag("offset", "0", "o", 0..10000)
internal fun sortFlag(default: String, vararg choices: String) = ReadFlag("sort", default, "s", choices = choices.toSet())
internal fun fullFlag() = ReadFlag("full", "false", isBoolean = true)

private fun isHelpToken(token: String): Boolean = token.lowercase() in setOf("help", "--help", "-h")
