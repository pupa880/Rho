package app.rho.core.model

import kotlinx.serialization.Serializable

/**
 * Built-in connector identifiers exposed through the unified `run_command` virtual CLI.
 * Adding a new connector only requires adding an entry here and registering a `VirtualCliConnector`.
 */
@Serializable
enum class ConnectorId(
    val commandName: String,
    val label: String,
    val description: String,
) {
    BILIBILI(
        commandName = "bili",
        label = "B站",
        description = "搜索视频/UP主与首页推荐、查看UP主投稿及稿件搜索、读取视频详情/相关推荐/字幕/评论/弹幕、访问历史与收藏",
    );

    companion object {
        fun fromCommandName(name: String?): ConnectorId? =
            entries.firstOrNull { it.commandName.equals(name?.trim(), ignoreCase = true) }
    }
}

/**
 * A permission scope controlling which capability of a connector is exposed to the LLM.
 * Descriptions are written in plain user-facing language (without exposing CLI syntax).
 */
data class ConnectorPermission(
    val id: String,
    val label: String,
    val description: String,
    val groupId: String = "general",
    val groupLabel: String = "通用",
    val requiresAuth: Boolean = false,
    val defaultEnabled: Boolean = true,
)

/**
 * Logical group of permissions presented together with a one-tap group toggle switch.
 */
data class ConnectorPermissionGroup(
    val id: String,
    val label: String,
    val permissions: List<ConnectorPermission>,
)

fun groupConnectorPermissions(permissions: List<ConnectorPermission>): List<ConnectorPermissionGroup> {
    if (permissions.isEmpty()) return emptyList()
    val grouped = LinkedHashMap<String, Pair<String, MutableList<ConnectorPermission>>>()
    for (perm in permissions) {
        val bucket = grouped.getOrPut(perm.groupId) { perm.groupLabel to ArrayList() }
        bucket.second.add(perm)
    }
    return grouped.entries.map { (id, pair) ->
        ConnectorPermissionGroup(id = id, label = pair.first, permissions = pair.second)
    }
}

/**
 * Non-secret persisted state for a connector. Credentials (such as cookies) are stored separately
 * via an encrypted credential store so secrets never enter JSON files, logs, or LLM prompts.
 */
@Serializable
data class ConnectorConfig(
    val id: ConnectorId,
    /** Granted permission IDs; when null, defaults defined by the connector are used. */
    val enabledPermissions: Set<String>? = null,
    val isLoggedIn: Boolean = false,
    val accountLabel: String? = null,
    val updatedAt: Long = 0L,
) {
    fun effectivePermissions(available: List<ConnectorPermission>): Set<String> {
        val allowedIds = available.map { it.id }.toSet()
        val configured = enabledPermissions
            ?: return available.filter { it.defaultEnabled }.map { it.id }.toSet()
        return configured.intersect(allowedIds)
    }
}

/**
 * One-line summary displayed on the Level-1 Connectors row in the chat quick sheet and settings.
 */
fun formatConnectorCategorySummary(
    enabledConnectors: Set<ConnectorId>,
    connectorConfigs: Map<ConnectorId, ConnectorConfig>,
): String {
    if (enabledConnectors.isEmpty()) {
        val loggedInCount = connectorConfigs.values.count { it.isLoggedIn }
        return if (loggedInCount > 0) "未启用（已登录 $loggedInCount 个）" else "未启用"
    }
    val names = enabledConnectors.joinToString(" · ") { id ->
        val loggedIn = connectorConfigs[id]?.isLoggedIn == true
        if (loggedIn) id.label else "${id.label}(未登录)"
    }
    return "已启用：$names"
}
