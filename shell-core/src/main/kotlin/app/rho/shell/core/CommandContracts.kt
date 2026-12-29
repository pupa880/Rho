package app.rho.shell.core

/**
 * Logical grouping for commands, used by `help` and prompt generation.
 */
enum class CommandCategory(val title: String) {
    NAV("Navigation"),
    FILE("Files"),
    EDIT("Edit"),
    SEARCH("Search"),
    TEXT("Text"),
    DATA("Data"),
    NET("Network"),
    WEB("Web"),
    DOC("Documents"),
    UTIL("Utils"),
    ARCHIVE("Archives"),
    SHELL("Shell"),
    CONNECTOR("Connectors"),
}

enum class CliErrorCode(val code: String) {
    INVALID_ARGS("INVALID_ARGS"),
    UNKNOWN_COMMAND("UNKNOWN_COMMAND"),
    NOT_FOUND("NOT_FOUND"),
    PERMISSION_DENIED("PERMISSION_DENIED"),
    IO_ERROR("IO_ERROR"),
    NETWORK_ERROR("NETWORK_ERROR"),
    LIMIT_EXCEEDED("LIMIT_EXCEEDED"),
    SYNTAX_ERROR("SYNTAX_ERROR"),
    UNSUPPORTED("UNSUPPORTED"),
}

/**
 * Thrown by parsers/commands when a known CLI feature or syntax is not implemented.
 */
class UnsupportedFeatureException(message: String) : IllegalArgumentException(message)

/**
 * Side-channel payload returned by commands (e.g. image attachments or UI signals)
 * without polluting stdout with raw binary or base64 data.
 */
sealed interface CommandAttachment {
    data class FileRef(val relativePath: String, val mimeType: String, val sizeBytes: Long) : CommandAttachment
    data class ClearScreen(val ignored: Boolean = true) : CommandAttachment
    data class Meta(val key: String, val value: String) : CommandAttachment
}

/**
 * Structured result from executing a command or full shell script.
 */
data class CommandResult(
    val stdout: String = "",
    val stderr: String = "",
    val exitCode: Int = 0,
    val errorCode: CliErrorCode? = null,
    val truncated: Boolean = false,
    val attachments: List<CommandAttachment> = emptyList(),
    val durationMs: Long = 0L,
    /** Optional raw binary payload preserved across pipes and `>` file redirections. */
    val stdoutBytes: ByteArray? = null,
    /** Sandbox path where truncated full stdout was automatically saved (e.g. `/.tmp/out_...txt`). */
    val spilledPath: String? = null,
) {
    val isSuccess: Boolean get() = exitCode == 0

    fun outputBytes(): ByteArray = stdoutBytes ?: stdout.toByteArray(Charsets.UTF_8)

    /** Combined human/LLM-facing text output. */
    fun combinedText(): String = buildString {
        if (stdout.isNotEmpty()) append(stdout)
        if (stderr.isNotEmpty()) {
            if (isNotEmpty() && !endsWith('\n')) append('\n')
            append(stderr)
        }
    }

    companion object {
        fun ok(stdout: String = "", attachments: List<CommandAttachment> = emptyList()): CommandResult =
            CommandResult(stdout = stdout, exitCode = 0, attachments = attachments)

        fun err(
            message: String,
            code: CliErrorCode = CliErrorCode.INVALID_ARGS,
            exitCode: Int = 2,
            stdout: String = "",
        ): CommandResult {
            val formatted = if (message.endsWith('\n')) message else "$message\n"
            return CommandResult(
                stdout = stdout,
                stderr = formatted,
                exitCode = exitCode,
                errorCode = code,
            )
        }

        fun unsupported(cmd: String, detail: String): CommandResult =
            err(
                message = "ERR [UNSUPPORTED]: $cmd: $detail",
                code = CliErrorCode.UNSUPPORTED,
                exitCode = 2,
            )
    }
}

/**
 * Execution budgets protecting the host app and LLM context window.
 */
data class ShellConfig(
    val maxSteps: Int = 200,
    val maxOutputChars: Int = 12_000,
    val maxSubstitutionDepth: Int = 4,
    val maxHttpCalls: Int = 10,
    val maxFileBytes: Long = 20L * 1024L * 1024L,
    val maxHistorySize: Int = 200,
    val isInteractiveTty: Boolean = false,
    val spillConfig: OutputSpillConfig = OutputSpillConfig(),
    /** When true, a hard error (`errorCode != null`) in an upstream pipeline stage is not masked by downstream filters. */
    val propagatePipelineErrors: Boolean = false,
)

/**
 * Persistent state for a virtual terminal session.
 */
class ShellSession(
    val fs: VirtualFs,
    var cwdRelative: String = "",
    var prevCwdRelative: String? = null,
    val env: MutableMap<String, String> = LinkedHashMap(),
    val history: MutableList<String> = ArrayList(),
    var lastExitCode: Int = 0,
    private val maxHistorySize: Int = 200,
) {
    init {
        env.putIfAbsent("HOME", "/")
        env.putIfAbsent("SHELL", "/bin/rho-sh")
        env.putIfAbsent("TERM", "rho-virtual")
    }

    fun recordHistory(command: String) {
        val trimmed = command.trim()
        if (trimmed.isEmpty()) return
        if (history.lastOrNull() != trimmed) {
            history.add(trimmed)
            while (history.size > maxHistorySize) {
                history.removeAt(0)
            }
        }
    }

    fun formattedPwd(): String = fs.formatVirtualPwd(cwdRelative)

    fun snapshotEnv(): Map<String, String> = LinkedHashMap(env)
}

/**
 * Runtime context supplied to every [CommandSpec.execute] invocation.
 */
class CommandContext(
    val args: List<String>,
    val stdin: String,
    val session: ShellSession,
    val registry: CommandRegistry,
    val httpTransport: HttpTransport,
    val httpPolicy: HttpPolicy,
    val config: ShellConfig,
    val nowProvider: () -> Long = { System.currentTimeMillis() },
    val subExecutor: suspend (argv: List<String>, stdin: String) -> CommandResult,
    val subExecutorWithBytes: suspend (argv: List<String>, stdin: String, stdinBytes: ByteArray?) -> CommandResult = { argv, s, _ ->
        subExecutor(argv, s)
    },
    val countHttpCall: () -> Unit = {},
    /** Optional raw binary stdin payload forwarded from an upstream pipe stage. */
    val stdinBytes: ByteArray? = null,
) {
    val fs: VirtualFs get() = session.fs
    val cwd: String get() = session.cwdRelative
    val env: MutableMap<String, String> get() = session.env

    fun inputBytes(): ByteArray = stdinBytes ?: stdin.toByteArray(Charsets.UTF_8)

    fun wantsHelp(): Boolean =
        args.any { it == "-h" || it == "--help" } && args.firstOrNull() != "--"
}

/**
 * Plug-in contract for any command registered in [CommandRegistry].
 */
interface CommandSpec {
    val name: String
    val aliases: List<String> get() = emptyList()
    val category: CommandCategory
    val summary: String
    val usage: String
    /** When true, the command handles `-h`/`--help` itself (e.g. subcommand help, `xh`, `echo`). */
    val handlesOwnHelp: Boolean get() = false

    suspend fun execute(ctx: CommandContext): CommandResult
}

/**
 * Registry mapping command names/aliases to [CommandSpec] implementations.
 */
class CommandRegistry(commands: List<CommandSpec> = emptyList()) {
    private val primary = LinkedHashMap<String, CommandSpec>()
    private val lookup = LinkedHashMap<String, CommandSpec>()

    init {
        commands.forEach(::register)
    }

    fun register(spec: CommandSpec) {
        primary[spec.name] = spec
        lookup[spec.name] = spec
        for (alias in spec.aliases) {
            lookup[alias] = spec
        }
    }

    fun resolve(name: String): CommandSpec? = lookup[name]

    fun all(): List<CommandSpec> = primary.values.toList()

    fun names(): Set<String> = lookup.keys.toSet()

    fun byCategory(): Map<CommandCategory, List<CommandSpec>> =
        primary.values.groupBy { it.category }

    fun suggestClosest(input: String): String? {
        val needle = input.lowercase()
        return lookup.keys
            .map { it to levenshtein(needle, it.lowercase()) }
            .filter { (_, d) -> d <= maxOf(2, needle.length / 2) }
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
                curr[j] = minOf(curr[j - 1] + 1, prev[j] + 1, prev[j - 1] + cost)
            }
            val tmp = prev; prev = curr; curr = tmp
        }
        return prev[b.length]
    }
}

/**
 * Helper to avoid boilerplate when creating simple [CommandSpec] entries.
 */
fun commandSpec(
    name: String,
    category: CommandCategory,
    summary: String,
    usage: String,
    aliases: List<String> = emptyList(),
    handlesOwnHelp: Boolean = false,
    handler: suspend (CommandContext) -> CommandResult,
): CommandSpec = object : CommandSpec {
    override val name: String = name
    override val aliases: List<String> = aliases
    override val category: CommandCategory = category
    override val summary: String = summary
    override val usage: String = usage
    override val handlesOwnHelp: Boolean = handlesOwnHelp
    override suspend fun execute(ctx: CommandContext): CommandResult = handler(ctx)
}

internal fun splitLinesPreserveEmpty(input: String): List<String> {
    if (input.isEmpty()) return emptyList()
    val normalized = input.replace("\r\n", "\n")
    val trimmed = if (normalized.endsWith('\n')) normalized.dropLast(1) else normalized
    return if (trimmed.isEmpty() && input == "\n") listOf("") else trimmed.split('\n')
}

internal fun joinLinesWithTrailingNewline(lines: List<String>): String =
    if (lines.isEmpty()) "" else lines.joinToString("\n") + "\n"
