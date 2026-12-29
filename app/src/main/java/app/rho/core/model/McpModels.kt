package app.rho.core.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import java.util.UUID

@Serializable
enum class McpTransport(val label: String) {
    AUTO("自动（Streamable HTTP 优先，兼容 SSE）"),
    STREAMABLE_HTTP("Streamable HTTP"),
    SSE("HTTP + SSE（旧版）"),
}

/**
 * Non-secret persisted configuration for a user-defined remote MCP server.
 * Auth tokens and custom headers live separately in encrypted credential storage.
 */
@Serializable
data class McpServerConfig(
    val id: String = UUID.randomUUID().toString(),
    /** Short CLI identifier used in `mcp <alias> list|schema|call`. */
    val alias: String,
    val name: String,
    val url: String,
    val transport: McpTransport = McpTransport.AUTO,
    val enabled: Boolean = true,
    val disabledTools: Set<String> = emptySet(),
    val updatedAt: Long = 0L,
) {
    companion object {
        private val ALIAS_REGEX = Regex("^[a-zA-Z0-9_-]{1,32}$")

        fun isValidAlias(raw: String): Boolean = ALIAS_REGEX.matches(raw.trim())
    }
}

@Serializable
data class McpToolInfo(
    val name: String,
    val description: String = "",
    val inputSchemaJson: String = "{}",
    val outputSchemaJson: String? = null,
)

@Serializable
data class McpResourceInfo(
    val uri: String,
    val name: String,
    val description: String = "",
    val mimeType: String? = null,
    val size: Long? = null,
)

@Serializable
data class McpResourceTemplateInfo(
    val uriTemplate: String,
    val name: String,
    val description: String = "",
    val mimeType: String? = null,
)

@Serializable
data class McpPromptArgumentInfo(
    val name: String,
    val description: String = "",
    val required: Boolean = false,
)

@Serializable
data class McpPromptInfo(
    val name: String,
    val description: String = "",
    val arguments: List<McpPromptArgumentInfo> = emptyList(),
)

/**
 * Encrypted per-server authentication headers stored inside `AndroidKeystoreCredentialStore`
 * under `ConnectorId.MCP`. Never serialized into JSON backups or LLM prompts.
 */
@Serializable
data class McpServerSecret(
    val bearerToken: String? = null,
    val headers: Map<String, String> = emptyMap(),
) {
    val hasAnySecret: Boolean
        get() = !bearerToken.isNullOrBlank() || headers.isNotEmpty()
}

@Serializable
data class McpSecretsBundle(
    val servers: Map<String, McpServerSecret> = emptyMap(),
) {
    fun encode(): String = CoreJson.Default.encodeToString(this)

    companion object {
        fun decode(raw: String?): McpSecretsBundle {
            val trimmed = raw?.trim().orEmpty()
            if (trimmed.isEmpty()) return McpSecretsBundle()
            return runCatching {
                CoreJson.Default.decodeFromString<McpSecretsBundle>(trimmed)
            }.getOrDefault(McpSecretsBundle())
        }
    }
}
