package app.rho.core.protocol.cli

import app.rho.core.model.AppSettings
import app.rho.core.model.ConnectorId
import app.rho.core.model.ConnectorPermission
import app.rho.core.model.CurlConfig
import app.rho.core.model.ToolDefinition
import app.rho.core.protocol.agent.AgentCliRuntime
import app.rho.core.protocol.connectors.web.WebCliRuntime
import app.rho.core.protocol.workspace.WorkspaceFs

/**
 * Unified tool definition exposing all enabled CLI capabilities (workspace, HTTP, web, connectors)
 * through a single virtual shell entry point.
 */
object VirtualCliToolDefinition {
    const val RUN_COMMAND_NAME: String = "run_command"

    val RUN_COMMAND = ToolDefinition(
        name = RUN_COMMAND_NAME,
        description = "Run sandboxed virtual CLI commands.",
        parametersJson = """{"type":"object","properties":{"command":{"type":"string"}},"required":["command"]}""",
    )

    fun runCommand(
        workspaceEnabled: Boolean,
        httpEnabled: Boolean = false,
        webEnabled: Boolean = false,
        enabledConnectors: Set<ConnectorId> = emptySet(),
    ): ToolDefinition {
        val parts = buildList {
            if (workspaceEnabled) add("workspace")
            if (webEnabled) add("web")
            if (httpEnabled) add("xh")
            if (enabledConnectors.isNotEmpty()) add("connectors")
        }
        val desc = if (parts.isEmpty()) {
            "Run sandboxed virtual CLI commands."
        } else {
            "Run sandboxed virtual CLI commands (${parts.joinToString(", ")})."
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
    UNSUPPORTED("UNSUPPORTED"),
}

data class CliMediaImage(
    val bytes: ByteArray,
    val mimeType: String,
    val sourceLabel: String,
    val workspacePath: String? = null,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is CliMediaImage) return false
        return bytes.contentEquals(other.bytes) &&
            mimeType == other.mimeType &&
            sourceLabel == other.sourceLabel &&
            workspacePath == other.workspacePath
    }

    override fun hashCode(): Int {
        var result = bytes.contentHashCode()
        result = 31 * result + mimeType.hashCode()
        result = 31 * result + sourceLabel.hashCode()
        result = 31 * result + (workspacePath?.hashCode() ?: 0)
        return result
    }
}

data class CliResult(
    val output: String,
    val isError: Boolean = false,
    val errorCode: CliErrorCode? = null,
    val displaySummary: String? = null,
    val fromCache: Boolean = false,
    val cachedAtMs: Long? = null,
    val spilledPath: String? = null,
    val images: List<CliMediaImage> = emptyList(),
) {
    companion object {
        fun ok(
            output: String,
            displaySummary: String? = null,
            images: List<CliMediaImage> = emptyList(),
        ): CliResult =
            CliResult(
                output = output,
                isError = false,
                errorCode = null,
                displaySummary = displaySummary,
                images = images,
            )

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
    val workspaceFs: WorkspaceFs? = null,
) {
    fun hasPermission(permissionId: String): Boolean = permissionId in grantedPermissions
    fun readCookie(): String? = cookieProvider()?.takeIf { it.isNotBlank() }
    fun withWorkspaceFs(fs: WorkspaceFs?): ConnectorExecutionContext =
        if (fs == null || workspaceFs === fs) this else ConnectorExecutionContext(
            isLoggedIn = isLoggedIn,
            grantedPermissions = grantedPermissions,
            defaultUserAgent = defaultUserAgent,
            cookieProvider = cookieProvider,
            beforeExecute = beforeExecute,
            accountScope = accountScope,
            workspaceFs = fs,
        )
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
 * Per-invocation environment passed into [VirtualCliRouter.execute].
 */
data class CliExecutionEnv(
    val enabledConnectors: Set<ConnectorId> = emptySet(),
    val contextFor: (ConnectorId) -> ConnectorExecutionContext = { error("No connector context provided") },
    val workspaceFs: WorkspaceFs? = null,
    val httpEnabled: Boolean = false,
    val httpConfig: CurlConfig = CurlConfig(),
    val defaultUserAgent: String = AppSettings.DEFAULT_FIREFOX_USER_AGENT,
    val webRuntime: WebCliRuntime? = null,
    val agentCliRuntime: AgentCliRuntime? = null,
    val secretResolver: ((secretName: String, targetHost: String) -> String?)? = null,
)
