package app.rho.core.protocol

import app.rho.core.model.ConnectorId
import app.rho.core.model.ConnectorPermission
import app.rho.core.model.CoreJson
import kotlinx.serialization.encodeToString

/**
 * Hupu virtual CLI connector (`hupu`).
 * Public browsing (hot, home, zones, topic threads, search, post detail, comments, sub-replies)
 * works anonymously via `m.hupu.com` SSR/JSON endpoints.
 */
class HupuConnector(
    private val apiClient: HupuApiClient,
) : VirtualCliConnector {

    override val id: ConnectorId = ConnectorId.HUPU

    override val permissions: List<ConnectorPermission> = listOf(
        ConnectorPermission(
            id = PERM_HOT,
            label = "热榜与话题",
            description = "查看虎扑实时热榜及热榜话题下的帖子",
            groupId = GROUP_DISCOVER,
            groupLabel = "发现与搜索",
        ),
        ConnectorPermission(
            id = PERM_HOME,
            label = "首页推荐",
            description = "浏览虎扑移动端首页推荐帖子",
            groupId = GROUP_DISCOVER,
            groupLabel = "发现与搜索",
        ),
        ConnectorPermission(
            id = PERM_SEARCH,
            label = "搜索帖子",
            description = "按关键词搜索虎扑论坛帖子",
            groupId = GROUP_DISCOVER,
            groupLabel = "发现与搜索",
        ),
        ConnectorPermission(
            id = PERM_ZONES,
            label = "专区与帖子列表",
            description = "查看专区列表与指定专区帖子（支持最新回复、最新发布与 24 小时榜）",
            groupId = GROUP_FORUM,
            groupLabel = "专区与帖子",
        ),
        ConnectorPermission(
            id = PERM_POST_INFO,
            label = "帖子详情",
            description = "读取帖子正文、作者信息与亮了回复",
            groupId = GROUP_FORUM,
            groupLabel = "专区与帖子",
        ),
        ConnectorPermission(
            id = PERM_COMMENTS,
            label = "评论与楼中楼",
            description = "分页读取帖子评论及指定楼层的子回复",
            groupId = GROUP_FORUM,
            groupLabel = "专区与帖子",
        ),
        ConnectorPermission(
            id = PERM_ME,
            label = "个人账号",
            description = "查看当前登录账号的虎扑资料",
            groupId = GROUP_ME,
            groupLabel = "个人账号",
            requiresAuth = true,
        ),
    )

    override fun howItWorksText(): String = buildString {
        appendLine("虎扑连接器通过统一的虚拟 CLI 工具 `run_command`（命令前缀：`hupu`）按需读取虎扑移动版页面（__NEXT_DATA__）与公开接口，不会运行系统 shell。")
        appendLine()
        appendLine("命令分组：")
        appendLine("• hupu hot / hupu topic <tagId> / hupu home / hupu search <关键词>")
        appendLine("• hupu zones / hupu zone <topicId> [--sort reply|post|hot]")
        appendLine("• hupu post <tid> / hupu comments <tid> / hupu replies <tid> <pid>")
        appendLine("• hupu me info（需登录虎扑账号）")
        appendLine()
        append("公开内容无需登录即可浏览；登录后保存的 Cookie 仅在本地加密存储，不会发送给模型。")
    }

    override fun quickPrompt(context: ConnectorExecutionContext): String {
        val status = if (context.isLoggedIn) "signed in" else "anonymous (public read available)"
        val lines = buildList {
            if (context.hasPermission(PERM_HOT)) {
                add("hupu hot [--limit N] [--json] | hupu topic <tagId> [--page N] [--limit N] [--json]")
            }
            if (context.hasPermission(PERM_HOME)) {
                add("hupu home [--limit N] [--json]")
            }
            if (context.hasPermission(PERM_SEARCH)) {
                add("hupu search <query> [--page N] [--limit N] [--json]")
            }
            if (context.hasPermission(PERM_ZONES)) {
                add("hupu zones [--json] | hupu zone <topicId> [--sort reply|post|hot] [--page N] [--cursor C] [--limit N]")
            }
            if (context.hasPermission(PERM_POST_INFO)) {
                add("hupu post <tid> [--json]")
            }
            if (context.hasPermission(PERM_COMMENTS)) {
                add("hupu comments <tid> [--page N] [--limit N] [--json] | hupu replies <tid> <pid> [--limit N]")
            }
            if (context.hasPermission(PERM_ME) && context.isLoggedIn) {
                add("hupu me info [--json]")
            }
        }
        return buildString {
            appendLine("### Hupu (`hupu`) — $status")
            if (lines.isEmpty()) {
                appendLine("All Hupu permissions are currently disabled.")
            } else {
                lines.forEach { appendLine("- $it") }
            }
            append("Help: `hupu -h`")
        }
    }

    override fun resolveCachePolicy(args: List<String>, context: ConnectorExecutionContext): ConnectorCachePolicy? =
        ConnectorCachePolicies.resolveHupu(args, context)

    override suspend fun execute(args: List<String>, context: ConnectorExecutionContext): CliResult {
        if (isCliHelpInvocation(args)) {
            return CliResult.ok(formatHelp(context), displaySummary = "查看虎扑命令帮助")
        }

        val sub = args.first().lowercase()
        val rest = args.drop(1)

        return when (sub) {
            "hot" -> handleHot(rest, context)
            "topic", "tag" -> handleTopic(rest, context)
            "home", "feed" -> handleHome(rest, context)
            "search" -> handleSearch(rest, context)
            "zones", "forums" -> handleZones(rest, context)
            "zone", "forum" -> handleZone(rest, context)
            "post", "thread", "detail" -> handlePost(rest, context)
            "comments", "comment" -> handleComments(rest, context)
            "replies", "subreplies" -> handleSubReplies(rest, context)
            "me" -> handleMe(rest, context)
            else -> {
                val hint = suggestClosestCommand(sub, ALL_COMMANDS)
                val suffix = if (hint != null) " Did you mean `$hint`?" else ""
                CliResult.error(CliErrorCode.UNKNOWN_COMMAND, "Unknown hupu subcommand \"$sub\".$suffix\n${formatHelp(context)}")
            }
        }
    }

    private suspend fun handleHot(args: List<String>, context: ConnectorExecutionContext): CliResult {
        val parsed = ParsedCliArgs.parse(args, valueFlags = setOf("limit"), shortAliases = mapOf("n" to "limit"))
            .getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, "${it.message}\nUsage: $USAGE_HOT") }
        if (parsed.wantsHelp) return CliResult.ok(HELP_HOT)
        if (!context.hasPermission(PERM_HOT)) return denied(PERM_HOT)
        val limit = parsed.intFlag("limit", default = 20, min = 1, max = 50).getOrElse {
            return CliResult.error(CliErrorCode.INVALID_ARGS, it.message ?: "Invalid --limit")
        }
        return apiClient.fetchHot(limit).fold(
            onSuccess = { list ->
                val out = if (parsed.wantsJson) CoreJson.Default.encodeToString(list) else HupuCliFormatters.formatHot(list)
                CliResult.ok(out, displaySummary = "虎扑热榜（${list.size} 条）")
            },
            onFailure = { mapError(it) },
        )
    }

    private suspend fun handleTopic(args: List<String>, context: ConnectorExecutionContext): CliResult {
        val parsed = ParsedCliArgs.parse(
            args = args,
            valueFlags = setOf("page", "limit"),
            shortAliases = mapOf("p" to "page", "n" to "limit"),
        ).getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, "${it.message}\nUsage: $USAGE_TOPIC") }
        if (parsed.wantsHelp) return CliResult.ok(HELP_TOPIC)
        if (!context.hasPermission(PERM_HOT)) return denied(PERM_HOT)
        val tagId = parsed.positionals.firstOrNull()?.toLongOrNull()
            ?: return CliResult.error(CliErrorCode.INVALID_ARGS, "Missing numeric <tagId>.\nUsage: $USAGE_TOPIC")
        val page = parsed.intFlag("page", default = 1, min = 1, max = 100).getOrElse {
            return CliResult.error(CliErrorCode.INVALID_ARGS, it.message ?: "Invalid --page")
        }
        val limit = parsed.intFlag("limit", default = 15, min = 1, max = 50).getOrElse {
            return CliResult.error(CliErrorCode.INVALID_ARGS, it.message ?: "Invalid --limit")
        }
        return apiClient.fetchTopicThreads(tagId, page, limit).fold(
            onSuccess = { res ->
                val out = if (parsed.wantsJson) CoreJson.Default.encodeToString(res) else HupuCliFormatters.formatTopicPage(res)
                CliResult.ok(out, displaySummary = "虎扑话题 ${res.name.ifBlank { tagId.toString() }}（${res.posts.size} 帖）")
            },
            onFailure = { mapError(it) },
        )
    }

    private suspend fun handleHome(args: List<String>, context: ConnectorExecutionContext): CliResult {
        val parsed = ParsedCliArgs.parse(args, valueFlags = setOf("limit"), shortAliases = mapOf("n" to "limit"))
            .getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, "${it.message}\nUsage: $USAGE_HOME") }
        if (parsed.wantsHelp) return CliResult.ok(HELP_HOME)
        if (!context.hasPermission(PERM_HOME)) return denied(PERM_HOME)
        val limit = parsed.intFlag("limit", default = 20, min = 1, max = 50).getOrElse {
            return CliResult.error(CliErrorCode.INVALID_ARGS, it.message ?: "Invalid --limit")
        }
        return apiClient.fetchHome(limit).fold(
            onSuccess = { list ->
                val out = if (parsed.wantsJson) CoreJson.Default.encodeToString(list) else HupuCliFormatters.formatHome(list)
                CliResult.ok(out, displaySummary = "虎扑首页推荐（${list.size} 帖）")
            },
            onFailure = { mapError(it) },
        )
    }

    private suspend fun handleSearch(args: List<String>, context: ConnectorExecutionContext): CliResult {
        val parsed = ParsedCliArgs.parse(
            args = args,
            valueFlags = setOf("page", "limit"),
            shortAliases = mapOf("p" to "page", "n" to "limit"),
        ).getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, "${it.message}\nUsage: $USAGE_SEARCH") }
        if (parsed.wantsHelp) return CliResult.ok(HELP_SEARCH)
        if (!context.hasPermission(PERM_SEARCH)) return denied(PERM_SEARCH)
        val query = parsed.positionals.joinToString(" ").trim()
        if (query.isEmpty()) {
            return CliResult.error(CliErrorCode.INVALID_ARGS, "Missing search query.\nUsage: $USAGE_SEARCH")
        }
        val page = parsed.intFlag("page", default = 1, min = 1, max = 50).getOrElse {
            return CliResult.error(CliErrorCode.INVALID_ARGS, it.message ?: "Invalid --page")
        }
        val limit = parsed.intFlag("limit", default = 15, min = 1, max = 30).getOrElse {
            return CliResult.error(CliErrorCode.INVALID_ARGS, it.message ?: "Invalid --limit")
        }
        return apiClient.searchPosts(query, page, limit).fold(
            onSuccess = { res ->
                val out = if (parsed.wantsJson) CoreJson.Default.encodeToString(res) else HupuCliFormatters.formatSearch(res)
                CliResult.ok(out, displaySummary = "虎扑搜索「$query」（${res.posts.size} 帖）")
            },
            onFailure = { mapError(it) },
        )
    }

    private suspend fun handleZones(args: List<String>, context: ConnectorExecutionContext): CliResult {
        val parsed = ParsedCliArgs.parse(args, valueFlags = emptySet()).getOrElse {
            return CliResult.error(CliErrorCode.INVALID_ARGS, "${it.message}\nUsage: $USAGE_ZONES")
        }
        if (parsed.wantsHelp) return CliResult.ok(HELP_ZONES)
        if (!context.hasPermission(PERM_ZONES)) return denied(PERM_ZONES)
        return apiClient.fetchZones().fold(
            onSuccess = { list ->
                val out = if (parsed.wantsJson) CoreJson.Default.encodeToString(list) else HupuCliFormatters.formatZones(list)
                CliResult.ok(out, displaySummary = "虎扑专区列表（${list.size} 个）")
            },
            onFailure = { mapError(it) },
        )
    }

    private suspend fun handleZone(args: List<String>, context: ConnectorExecutionContext): CliResult {
        val parsed = ParsedCliArgs.parse(
            args = args,
            valueFlags = setOf("sort", "page", "cursor", "limit"),
            shortAliases = mapOf("p" to "page", "n" to "limit"),
        ).getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, "${it.message}\nUsage: $USAGE_ZONE") }
        if (parsed.wantsHelp) return CliResult.ok(HELP_ZONE)
        if (!context.hasPermission(PERM_ZONES)) return denied(PERM_ZONES)
        val topicId = parsed.positionals.firstOrNull()?.toIntOrNull()
            ?: return CliResult.error(CliErrorCode.INVALID_ARGS, "Missing numeric <topicId>.\nUsage: $USAGE_ZONE")
        val sort = parsed.stringFlag("sort")?.lowercase() ?: "reply"
        val page = parsed.intFlag("page", default = 1, min = 1, max = 20).getOrElse {
            return CliResult.error(CliErrorCode.INVALID_ARGS, it.message ?: "Invalid --page")
        }
        val limit = parsed.intFlag("limit", default = 15, min = 1, max = 50).getOrElse {
            return CliResult.error(CliErrorCode.INVALID_ARGS, it.message ?: "Invalid --limit")
        }
        val cursor = parsed.stringFlag("cursor")
        return apiClient.fetchZoneThreads(topicId, sort, page, cursor, limit).fold(
            onSuccess = { res ->
                val out = if (parsed.wantsJson) CoreJson.Default.encodeToString(res) else HupuCliFormatters.formatZonePage(res)
                CliResult.ok(out, displaySummary = "虎扑专区 ${res.zoneName.ifBlank { topicId.toString() }}（${res.posts.size} 帖）")
            },
            onFailure = { mapError(it) },
        )
    }

    private suspend fun handlePost(args: List<String>, context: ConnectorExecutionContext): CliResult {
        val parsed = ParsedCliArgs.parse(args, valueFlags = emptySet()).getOrElse {
            return CliResult.error(CliErrorCode.INVALID_ARGS, "${it.message}\nUsage: $USAGE_POST")
        }
        if (parsed.wantsHelp) return CliResult.ok(HELP_POST)
        if (!context.hasPermission(PERM_POST_INFO)) return denied(PERM_POST_INFO)
        val tid = parsed.positionals.firstOrNull()?.trim()
            ?: return CliResult.error(CliErrorCode.INVALID_ARGS, "Missing <tid>.\nUsage: $USAGE_POST")
        return apiClient.fetchPostDetail(tid).fold(
            onSuccess = { d ->
                val out = if (parsed.wantsJson) CoreJson.Default.encodeToString(d) else HupuCliFormatters.formatPostDetail(d)
                CliResult.ok(out, displaySummary = "虎扑帖子：${d.title.ifBlank { tid }}")
            },
            onFailure = { mapError(it) },
        )
    }

    private suspend fun handleComments(args: List<String>, context: ConnectorExecutionContext): CliResult {
        val parsed = ParsedCliArgs.parse(
            args = args,
            valueFlags = setOf("page", "limit"),
            shortAliases = mapOf("p" to "page", "n" to "limit"),
        ).getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, "${it.message}\nUsage: $USAGE_COMMENTS") }
        if (parsed.wantsHelp) return CliResult.ok(HELP_COMMENTS)
        if (!context.hasPermission(PERM_COMMENTS)) return denied(PERM_COMMENTS)
        val tid = parsed.positionals.firstOrNull()?.trim()
            ?: return CliResult.error(CliErrorCode.INVALID_ARGS, "Missing <tid>.\nUsage: $USAGE_COMMENTS")
        val page = parsed.intFlag("page", default = 1, min = 1, max = 500).getOrElse {
            return CliResult.error(CliErrorCode.INVALID_ARGS, it.message ?: "Invalid --page")
        }
        val limit = parsed.intFlag("limit", default = 20, min = 1, max = 50).getOrElse {
            return CliResult.error(CliErrorCode.INVALID_ARGS, it.message ?: "Invalid --limit")
        }
        return apiClient.fetchReplies(tid, page, limit).fold(
            onSuccess = { res ->
                val out = if (parsed.wantsJson) CoreJson.Default.encodeToString(res) else HupuCliFormatters.formatReplyPage(res)
                CliResult.ok(out, displaySummary = "虎扑评论 tid:$tid（${res.comments.size} 条）")
            },
            onFailure = { mapError(it) },
        )
    }

    private suspend fun handleSubReplies(args: List<String>, context: ConnectorExecutionContext): CliResult {
        val parsed = ParsedCliArgs.parse(args, valueFlags = setOf("limit"), shortAliases = mapOf("n" to "limit"))
            .getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, "${it.message}\nUsage: $USAGE_REPLIES") }
        if (parsed.wantsHelp) return CliResult.ok(HELP_REPLIES)
        if (!context.hasPermission(PERM_COMMENTS)) return denied(PERM_COMMENTS)
        if (parsed.positionals.size < 2) {
            return CliResult.error(CliErrorCode.INVALID_ARGS, "Missing <tid> or <pid>.\nUsage: $USAGE_REPLIES")
        }
        val tid = parsed.positionals[0].trim()
        val pid = parsed.positionals[1].trim()
        val limit = parsed.intFlag("limit", default = 20, min = 1, max = 50).getOrElse {
            return CliResult.error(CliErrorCode.INVALID_ARGS, it.message ?: "Invalid --limit")
        }
        return apiClient.fetchSubReplies(tid, pid, limit).fold(
            onSuccess = { list ->
                val out = if (parsed.wantsJson) CoreJson.Default.encodeToString(list) else HupuCliFormatters.formatSubReplies(tid, pid, list)
                CliResult.ok(out, displaySummary = "虎扑楼中楼 pid:$pid（${list.size} 条）")
            },
            onFailure = { mapError(it) },
        )
    }

    private suspend fun handleMe(args: List<String>, context: ConnectorExecutionContext): CliResult {
        if (args.any { it == "-h" || it == "--help" || it.equals("help", ignoreCase = true) }) {
            return CliResult.ok(HELP_ME)
        }
        if (!context.hasPermission(PERM_ME)) return denied(PERM_ME)
        val cookie = context.readCookie()
        if (!context.isLoggedIn || cookie.isNullOrBlank()) {
            return CliResult.error(CliErrorCode.AUTH_REQUIRED, "未登录虎扑账号，请先在「设置 → 连接器 → 虎扑」中登录。")
        }
        val wantJson = args.any { it == "--json" }
        return apiClient.fetchMyInfo(cookie).fold(
            onSuccess = { u ->
                val out = if (wantJson) CoreJson.Default.encodeToString(u) else HupuCliFormatters.formatUserInfo(u)
                CliResult.ok(out, displaySummary = "虎扑当前账号：${u.nickname}")
            },
            onFailure = { mapError(it) },
        )
    }

    private fun denied(permId: String): CliResult =
        CliResult.error(
            CliErrorCode.PERMISSION_DENIED,
            "Permission \"$permId\" is disabled for Hupu connector. Ask the user to enable it in Settings → Connectors → Hupu.",
        )

    private fun mapError(err: Throwable): CliResult = when (err) {
        is HupuApiException -> when (err.code) {
            "auth_required" -> CliResult.error(CliErrorCode.AUTH_REQUIRED, err.message)
            "not_found" -> CliResult.error(CliErrorCode.NOT_FOUND, err.message)
            "invalid_id", "invalid_cookie" -> CliResult.error(CliErrorCode.INVALID_ARGS, err.message)
            else -> CliResult.error(CliErrorCode.UPSTREAM_ERROR, "${err.message} (code=${err.code})")
        }
        else -> CliResult.error(CliErrorCode.UPSTREAM_ERROR, err.message ?: "虎扑请求失败")
    }

    private fun formatHelp(context: ConnectorExecutionContext): String = buildString {
        appendLine("hupu — Hupu connector (status: ${if (context.isLoggedIn) "signed in" else "signed out"})")
        appendLine()
        appendLine("Discover:")
        appendLine("  hot              Hot topics [${cliPermissionTag(context, PERM_HOT)}]")
        appendLine("  topic            Topic threads [${cliPermissionTag(context, PERM_HOT)}]")
        appendLine("  home             Home feed [${cliPermissionTag(context, PERM_HOME)}]")
        appendLine("  search           Search threads [${cliPermissionTag(context, PERM_SEARCH)}]")
        appendLine("Forum:")
        appendLine("  zones            Forum zones [${cliPermissionTag(context, PERM_ZONES)}]")
        appendLine("  zone             Threads in a zone [${cliPermissionTag(context, PERM_ZONES)}]")
        appendLine("  post             Thread detail [${cliPermissionTag(context, PERM_POST_INFO)}]")
        appendLine("  comments         Thread comments [${cliPermissionTag(context, PERM_COMMENTS)}]")
        appendLine("  replies          Sub-replies [${cliPermissionTag(context, PERM_COMMENTS)}]")
        appendLine("Account:")
        appendLine("  me info          Signed-in account [${cliPermissionTag(context, PERM_ME, true)}]")
        appendLine()
        append("Subcommand help: hupu <cmd> -h")
    }

    companion object {
        const val GROUP_DISCOVER = "discover"
        const val GROUP_FORUM = "forum"
        const val GROUP_ME = "me"

        const val PERM_HOT = "hot"
        const val PERM_HOME = "home"
        const val PERM_SEARCH = "search"
        const val PERM_ZONES = "zones"
        const val PERM_POST_INFO = "post_info"
        const val PERM_COMMENTS = "comments"
        const val PERM_ME = "me"

        private val ALL_COMMANDS = listOf(
            "hot", "topic", "home", "search", "zones", "zone", "post", "comments", "replies", "me",
        )

        private const val USAGE_HOT = "hupu hot [--limit 20] [--json]"
        private const val USAGE_TOPIC = "hupu topic <tagId> [--page 1] [--limit 15] [--json]"
        private const val USAGE_HOME = "hupu home [--limit 20] [--json]"
        private const val USAGE_SEARCH = "hupu search <query> [--page 1] [--limit 15] [--json]"
        private const val USAGE_ZONES = "hupu zones [--json]"
        private const val USAGE_ZONE = "hupu zone <topicId> [--sort reply|post|hot] [--page 1] [--cursor C] [--limit 15] [--json]"
        private const val USAGE_POST = "hupu post <tid> [--json]"
        private const val USAGE_COMMENTS = "hupu comments <tid> [--page 1] [--limit 20] [--json]"
        private const val USAGE_REPLIES = "hupu replies <tid> <pid> [--limit 20] [--json]"
        private const val USAGE_ME = "hupu me info [--json]"

        private const val HELP_HOT = "Usage: $USAGE_HOT\nFlags:\n  --limit, -n  Items (1-50, default 20)\n  --json       Return [{tagId, title, heat, ...}]"
        private const val HELP_TOPIC = "Usage: $USAGE_TOPIC\nFlags:\n  --page, -p   Page number (1-100, default 1)\n  --limit, -n  Items (1-50, default 15)\n  --json       Return {tagId, name, page, hasMore, posts}"
        private const val HELP_HOME = "Usage: $USAGE_HOME\nFlags:\n  --limit, -n  Items (1-50, default 20)\n  --json       Return [{tid, title, author, replies, lights, ...}]"
        private const val HELP_SEARCH = "Usage: $USAGE_SEARCH\nFlags:\n  --page, -p   Page number (1-50, default 1)\n  --limit, -n  Items (1-30, default 15)\n  --json       Return {query, page, hasMore, posts}"
        private const val HELP_ZONES = "Usage: $USAGE_ZONES\n  --json       Return [{topicId, name, desc, ...}]"
        private const val HELP_ZONE = "Usage: $USAGE_ZONE\nFlags:\n  --sort       reply (default) | post | hot\n  --page, -p   Page number (1-20, default 1)\n  --cursor     Pagination cursor\n  --limit, -n  Items (1-50, default 15)\n  --json       Return {topicId, zoneName, page, nextCursor, hasMore, posts}"
        private const val HELP_POST = "Usage: $USAGE_POST\n  --json       Return {tid, title, author, content, replies, lights, ...}"
        private const val HELP_COMMENTS = "Usage: $USAGE_COMMENTS\nFlags:\n  --page, -p   Page number (1-500, default 1)\n  --limit, -n  Items (1-50, default 20)\n  --json       Return {tid, page, hasMore, comments}"
        private const val HELP_REPLIES = "Usage: $USAGE_REPLIES\nFlags:\n  --limit, -n  Items (1-50, default 20)\n  --json       Return [{pid, author, content, lights, ...}]"
        private const val HELP_ME = "Usage: $USAGE_ME\n  --json       Return {uid, nickname, ...}"
    }
}
