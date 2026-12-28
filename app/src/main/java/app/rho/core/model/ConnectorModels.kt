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
    val supportsAccountLogin: Boolean = true,
) {
    BILIBILI(
        commandName = "bili",
        label = "B站",
        description = "搜索视频/UP主与首页推荐、查看UP主投稿及稿件搜索、读取视频详情/相关推荐/字幕/评论/弹幕、访问历史与收藏",
    ),
    DOUBAN(
        commandName = "douban",
        label = "豆瓣",
        description = "搜索电影/剧集/图书、浏览 Top250 与实时热门榜单、读取条目详情/评分分布/短评/长评及用户公开主页",
    ),
    HUPU(
        commandName = "hupu",
        label = "虎扑",
        description = "查看热榜与首页推荐、浏览专区与帖子列表、搜索帖子、读取帖子正文/亮评与楼中楼回复",
    ),
    WEIBO(
        commandName = "weibo",
        label = "微博",
        description = "查看微博热搜、搜索微博与用户、浏览热门与关注流、读取微博全文/评论/楼中楼及用户主页",
    ),
    ZHIHU(
        commandName = "zhihu",
        label = "知乎",
        description = "搜索知乎问题/回答/文章、查看问题详情与回答列表、读取回答全文及评论",
    ),
    TIEBA(
        commandName = "tieba",
        label = "贴吧",
        description = "搜索帖子、浏览吧内帖子列表、分页读取帖子楼层与楼中楼回复",
    ),
    COOLAPK(
        commandName = "coolapk",
        label = "酷安",
        description = "搜索酷安动态/用户/话题/应用、读取动态全文与评论、查看用户资料及应用详情",
    ),
    TONGHUASHUN(
        commandName = "ths",
        label = "同花顺",
        description = "查询个股行情、近期 K 线、行业与概念板块行情及指数日线，无需登录",
        supportsAccountLogin = false,
    ),
    MCP(
        commandName = "mcp",
        label = "MCP",
        description = "连接自定义远程 MCP 服务器（Streamable HTTP / SSE），按需列出工具、查看 Schema 并调用",
        supportsAccountLogin = false,
    ),
    DEVICE(
        commandName = "device",
        label = "本机能力",
        description = "读取时间/状态/位置与可启动应用列表，设置闹钟/计时器与定时提醒，读写日历与剪贴板，打开应用/导航/拨号盘/分享/系统设置",
        supportsAccountLogin = false,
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
        if (!id.supportsAccountLogin) {
            id.label
        } else {
            val loggedIn = connectorConfigs[id]?.isLoggedIn == true
            if (loggedIn) id.label else "${id.label}(未登录)"
        }
    }
    return "已启用：$names"
}

const val DEFAULT_CONNECTOR_CACHE_MAX_BYTES: Long = 30L * 1024L * 1024L

/**
 * Snapshot of on-disk connector command cache usage shown in Settings.
 */
data class ConnectorCacheStats(
    val entryCount: Int = 0,
    val totalBytes: Long = 0L,
    val maxBytes: Long = DEFAULT_CONNECTOR_CACHE_MAX_BYTES,
)

fun formatCacheBytes(bytes: Long): String {
    val safe = bytes.coerceAtLeast(0L)
    val mb = 1024L * 1024L
    return when {
        safe < 1024L -> "$safe B"
        safe < mb -> String.format(java.util.Locale.US, "%.1f KB", safe / 1024.0)
        safe % mb == 0L -> "${safe / mb} MB"
        else -> String.format(java.util.Locale.US, "%.2f MB", safe / mb.toDouble())
    }
}
