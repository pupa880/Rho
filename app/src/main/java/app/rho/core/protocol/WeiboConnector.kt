package app.rho.core.protocol

import app.rho.core.model.ConnectorId
import app.rho.core.model.ConnectorPermission
import app.rho.core.model.CoreJson
import kotlinx.serialization.encodeToString

/**
 * Weibo virtual CLI connector (`weibo`).
 * Hot search (`weibo hot`), post details (`weibo post`), and comments (`weibo comments`/`replies`)
 * work publicly; search, hot feed, user profiles/posts, and personal timeline require WebView login.
 */
class WeiboConnector(
    private val apiClient: WeiboApiClient,
) : VirtualCliConnector {

    override val id: ConnectorId = ConnectorId.WEIBO

    override val permissions: List<ConnectorPermission> = listOf(
        ConnectorPermission(
            id = PERM_HOT,
            label = "微博热搜榜",
            description = "查看实时微博热搜榜单与热度排名",
            groupId = GROUP_DISCOVER,
            groupLabel = "发现与搜索",
        ),
        ConnectorPermission(
            id = PERM_SEARCH,
            label = "搜索微博与用户",
            description = "按关键词综合/实时/热门搜索微博或查找用户",
            groupId = GROUP_DISCOVER,
            groupLabel = "发现与搜索",
            requiresAuth = true,
        ),
        ConnectorPermission(
            id = PERM_FEED,
            label = "热门微博流",
            description = "浏览微博移动端热门发现流",
            groupId = GROUP_DISCOVER,
            groupLabel = "发现与搜索",
            requiresAuth = true,
        ),
        ConnectorPermission(
            id = PERM_POST_INFO,
            label = "微博详情与全文",
            description = "读取单条微博全文、配图链接、转发原博与互动数据",
            groupId = GROUP_POST,
            groupLabel = "微博与评论",
        ),
        ConnectorPermission(
            id = PERM_COMMENTS,
            label = "评论与楼中楼",
            description = "分页读取微博热门评论及指定评论的楼中楼回复",
            groupId = GROUP_POST,
            groupLabel = "微博与评论",
        ),
        ConnectorPermission(
            id = PERM_USER_INFO,
            label = "用户资料",
            description = "查看指定微博用户的个人简介、认证与关注/粉丝数",
            groupId = GROUP_USER,
            groupLabel = "用户主页",
            requiresAuth = true,
        ),
        ConnectorPermission(
            id = PERM_USER_POSTS,
            label = "用户微博列表",
            description = "分页查看指定用户发布的微博内容",
            groupId = GROUP_USER,
            groupLabel = "用户主页",
            requiresAuth = true,
        ),
        ConnectorPermission(
            id = PERM_ME_INFO,
            label = "个人账号资料",
            description = "查看当前登录微博账号的基本资料",
            groupId = GROUP_ME,
            groupLabel = "个人账号",
            requiresAuth = true,
        ),
        ConnectorPermission(
            id = PERM_ME_TIMELINE,
            label = "关注时间线",
            description = "读取当前账号关注的人的最新微博动态",
            groupId = GROUP_ME,
            groupLabel = "个人账号",
            requiresAuth = true,
        ),
    )

    override fun howItWorksText(): String = buildString {
        appendLine("微博连接器通过统一的虚拟 CLI 工具 `run_command`（命令前缀：`weibo`）按需调用微博公开热搜与移动版 Web 接口（`m.weibo.cn`），不会运行系统 shell。")
        appendLine()
        appendLine("命令分组：")
        appendLine("• weibo hot / weibo search <关键词> [--type all|realtime|hot|user] / weibo feed")
        appendLine("• weibo post <id|bid|url> / weibo comments <id|bid|url> / weibo replies <cid>")
        appendLine("• weibo user info <uid|url> / weibo user posts <uid|url>")
        appendLine("• weibo me info / weibo me timeline")
        appendLine()
        append("热搜榜与单条微博/评论可免登录查询；搜索、热门流、用户主页与个人关注流需先登录微博，登录态 Cookie 仅本地加密存储，不会发送给模型。")
    }

    override fun quickPrompt(context: ConnectorExecutionContext): String {
        val status = if (context.isLoggedIn) "signed in" else "anonymous (hot/post/comments available; sign in for search/user/feed)"
        val lines = buildList {
            if (context.hasPermission(PERM_HOT)) {
                add("weibo hot [--limit N] [--json]")
            }
            if (context.hasPermission(PERM_SEARCH) && context.isLoggedIn) {
                add("weibo search <query> [--type all|realtime|hot|user] [--page N] [--limit N] [--json]")
            }
            if (context.hasPermission(PERM_FEED) && context.isLoggedIn) {
                add("weibo feed [--page N] [--limit N] [--json]")
            }
            if (context.hasPermission(PERM_POST_INFO)) {
                add("weibo post <id|bid|url> [--json]")
            }
            if (context.hasPermission(PERM_COMMENTS)) {
                add("weibo comments <id|bid|url> [--cursor C] [--max-id-type T] [--limit N] [--json] | weibo replies <cid> [--cursor C] [--limit N]")
            }
            if (context.hasPermission(PERM_USER_INFO) && context.isLoggedIn) {
                add("weibo user info <uid|url> [--json]")
            }
            if (context.hasPermission(PERM_USER_POSTS) && context.isLoggedIn) {
                add("weibo user posts <uid|url> [--page N] [--limit N] [--json]")
            }
            if (context.hasPermission(PERM_ME_INFO) && context.isLoggedIn) {
                add("weibo me info [--json]")
            }
            if (context.hasPermission(PERM_ME_TIMELINE) && context.isLoggedIn) {
                add("weibo me timeline [--cursor C] [--limit N] [--json]")
            }
        }
        return buildString {
            appendLine("### Weibo (`weibo`) — $status")
            if (lines.isEmpty()) {
                appendLine("All available Weibo permissions are currently disabled or require sign-in.")
            } else {
                lines.forEach { appendLine("- $it") }
            }
            append("Help: `weibo -h`")
        }
    }

    override fun resolveCachePolicy(args: List<String>, context: ConnectorExecutionContext): ConnectorCachePolicy? =
        ConnectorCachePolicies.resolveWeibo(args, context)

    override suspend fun execute(args: List<String>, context: ConnectorExecutionContext): CliResult {
        if (args.isEmpty() || args.first() == "-h" || args.first() == "--help" || args.first() == "help") {
            return CliResult.ok(formatHelp(context), displaySummary = "查看微博命令帮助")
        }

        val sub = args.first().lowercase()
        val rest = args.drop(1)

        return when (sub) {
            "hot", "hotsearch", "trending" -> handleHot(rest, context)
            "search" -> handleSearch(rest, context)
            "feed", "home", "discover" -> handleFeed(rest, context)
            "post", "status", "detail", "show" -> handlePost(rest, context)
            "comments", "comment" -> handleComments(rest, context)
            "replies", "subreplies", "child" -> handleReplies(rest, context)
            "user" -> handleUser(rest, context)
            "me" -> handleMe(rest, context)
            else -> {
                val hint = suggestClosestCommand(sub, ALL_COMMANDS)
                val suffix = if (hint != null) " Did you mean `$hint`?" else ""
                CliResult.error(CliErrorCode.UNKNOWN_COMMAND, "Unknown weibo subcommand \"$sub\".$suffix\n${formatHelp(context)}")
            }
        }
    }

    private suspend fun handleHot(args: List<String>, context: ConnectorExecutionContext): CliResult {
        if (!context.hasPermission(PERM_HOT)) return denied(PERM_HOT)
        val parsed = ParsedCliArgs.parse(args, valueFlags = setOf("limit"), shortAliases = mapOf("n" to "limit"))
            .getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, it.message ?: "Invalid args") }
        val limit = parsed.intFlag("limit", default = 20, min = 1, max = 50).getOrElse {
            return CliResult.error(CliErrorCode.INVALID_ARGS, it.message ?: "Invalid --limit")
        }
        return apiClient.fetchHot(limit).fold(
            onSuccess = { list ->
                val out = if (parsed.wantsJson) CoreJson.Default.encodeToString(list) else WeiboCliFormatters.formatHot(list)
                CliResult.ok(out, displaySummary = "微博热搜榜（${list.size} 条）")
            },
            onFailure = ::mapError,
        )
    }

    private suspend fun handleSearch(args: List<String>, context: ConnectorExecutionContext): CliResult {
        if (!context.hasPermission(PERM_SEARCH)) return denied(PERM_SEARCH)
        val cookie = requireAuthCookie(context) ?: return authRequired()
        val parsed = ParsedCliArgs.parse(
            args = args,
            valueFlags = setOf("type", "page", "limit"),
            shortAliases = mapOf("t" to "type", "p" to "page", "n" to "limit"),
        ).getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, it.message ?: "Invalid args") }
        val query = parsed.positionals.joinToString(" ").trim()
        if (query.isEmpty()) {
            return CliResult.error(CliErrorCode.INVALID_ARGS, "Usage: weibo search <query> [--type all|realtime|hot|user] [--page N] [--limit N]")
        }
        val type = (parsed.stringFlag("type") ?: "all").lowercase()
        val page = parsed.intFlag("page", default = 1, min = 1, max = 50).getOrElse {
            return CliResult.error(CliErrorCode.INVALID_ARGS, it.message ?: "Invalid --page")
        }
        val limit = parsed.intFlag("limit", default = 15, min = 1, max = 30).getOrElse {
            return CliResult.error(CliErrorCode.INVALID_ARGS, it.message ?: "Invalid --limit")
        }
        if (type == "user" || type == "users") {
            return apiClient.searchUsers(query, page, limit, cookie).fold(
                onSuccess = { res ->
                    val out = if (parsed.wantsJson) CoreJson.Default.encodeToString(res) else WeiboCliFormatters.formatUserSearch(res)
                    CliResult.ok(out, displaySummary = "微博搜索用户「$query」（${res.users.size} 位）")
                },
                onFailure = ::mapError,
            )
        }
        return apiClient.searchStatuses(query, type, page, limit, cookie).fold(
            onSuccess = { res ->
                val nextHint = if (res.hasMore) {
                    val typeFlag = if (type != "all") " --type $type" else ""
                    "weibo search \"$query\"$typeFlag --page ${res.page + 1}"
                } else {
                    null
                }
                val out = if (parsed.wantsJson) {
                    CoreJson.Default.encodeToString(res)
                } else {
                    WeiboCliFormatters.formatStatusPage(res, nextHint)
                }
                CliResult.ok(out, displaySummary = "微博搜索「$query」（${res.statuses.size} 条）")
            },
            onFailure = ::mapError,
        )
    }

    private suspend fun handleFeed(args: List<String>, context: ConnectorExecutionContext): CliResult {
        if (!context.hasPermission(PERM_FEED)) return denied(PERM_FEED)
        val cookie = requireAuthCookie(context) ?: return authRequired()
        val parsed = ParsedCliArgs.parse(
            args = args,
            valueFlags = setOf("page", "limit"),
            shortAliases = mapOf("p" to "page", "n" to "limit"),
        ).getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, it.message ?: "Invalid args") }
        val page = parsed.intFlag("page", default = 1, min = 1, max = 50).getOrElse {
            return CliResult.error(CliErrorCode.INVALID_ARGS, it.message ?: "Invalid --page")
        }
        val limit = parsed.intFlag("limit", default = 15, min = 1, max = 30).getOrElse {
            return CliResult.error(CliErrorCode.INVALID_ARGS, it.message ?: "Invalid --limit")
        }
        return apiClient.fetchHotFeed(page, limit, cookie).fold(
            onSuccess = { res ->
                val nextHint = if (res.hasMore) "weibo feed --page ${res.page + 1}" else null
                val out = if (parsed.wantsJson) {
                    CoreJson.Default.encodeToString(res)
                } else {
                    WeiboCliFormatters.formatStatusPage(res, nextHint)
                }
                CliResult.ok(out, displaySummary = "微博热门流（${res.statuses.size} 条）")
            },
            onFailure = ::mapError,
        )
    }

    private suspend fun handlePost(args: List<String>, context: ConnectorExecutionContext): CliResult {
        if (!context.hasPermission(PERM_POST_INFO)) return denied(PERM_POST_INFO)
        val parsed = ParsedCliArgs.parse(args, valueFlags = emptySet()).getOrElse {
            return CliResult.error(CliErrorCode.INVALID_ARGS, it.message ?: "Invalid args")
        }
        val ref = parsed.positionals.firstOrNull()?.trim()
            ?: return CliResult.error(CliErrorCode.INVALID_ARGS, "Usage: weibo post <id|bid|url> [--json]")
        return apiClient.fetchStatusDetail(ref, context.readCookie()).fold(
            onSuccess = { status ->
                val out = if (parsed.wantsJson) CoreJson.Default.encodeToString(status) else WeiboCliFormatters.formatStatusDetail(status)
                CliResult.ok(out, displaySummary = "微博正文：@${status.authorName.ifBlank { ref }}")
            },
            onFailure = ::mapError,
        )
    }

    private suspend fun handleComments(args: List<String>, context: ConnectorExecutionContext): CliResult {
        if (!context.hasPermission(PERM_COMMENTS)) return denied(PERM_COMMENTS)
        val parsed = ParsedCliArgs.parse(
            args = args,
            valueFlags = setOf("cursor", "max-id-type", "limit"),
            shortAliases = mapOf("c" to "cursor", "n" to "limit"),
        ).getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, it.message ?: "Invalid args") }
        val ref = parsed.positionals.firstOrNull()?.trim()
            ?: return CliResult.error(CliErrorCode.INVALID_ARGS, "Usage: weibo comments <id|bid|url> [--cursor C] [--max-id-type T] [--limit N]")
        val cursor = parsed.stringFlag("cursor")?.toLongOrNull() ?: 0L
        val maxIdType = parsed.intFlag("max-id-type", default = 0, min = 0, max = 10).getOrElse {
            return CliResult.error(CliErrorCode.INVALID_ARGS, it.message ?: "Invalid --max-id-type")
        }
        val limit = parsed.intFlag("limit", default = 20, min = 1, max = 50).getOrElse {
            return CliResult.error(CliErrorCode.INVALID_ARGS, it.message ?: "Invalid --limit")
        }
        return apiClient.fetchComments(ref, cursor, maxIdType, limit, context.readCookie()).fold(
            onSuccess = { page ->
                val out = if (parsed.wantsJson) CoreJson.Default.encodeToString(page) else WeiboCliFormatters.formatComments(page, isChild = false)
                CliResult.ok(out, displaySummary = "微博评论（${page.comments.size} 条）")
            },
            onFailure = ::mapError,
        )
    }

    private suspend fun handleReplies(args: List<String>, context: ConnectorExecutionContext): CliResult {
        if (!context.hasPermission(PERM_COMMENTS)) return denied(PERM_COMMENTS)
        val parsed = ParsedCliArgs.parse(
            args = args,
            valueFlags = setOf("cursor", "max-id-type", "limit"),
            shortAliases = mapOf("c" to "cursor", "n" to "limit"),
        ).getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, it.message ?: "Invalid args") }
        val cid = parsed.positionals.firstOrNull()?.trim()
            ?: return CliResult.error(CliErrorCode.INVALID_ARGS, "Usage: weibo replies <cid> [--cursor C] [--max-id-type T] [--limit N]")
        val cursor = parsed.stringFlag("cursor")?.toLongOrNull() ?: 0L
        val maxIdType = parsed.intFlag("max-id-type", default = 0, min = 0, max = 10).getOrElse {
            return CliResult.error(CliErrorCode.INVALID_ARGS, it.message ?: "Invalid --max-id-type")
        }
        val limit = parsed.intFlag("limit", default = 20, min = 1, max = 50).getOrElse {
            return CliResult.error(CliErrorCode.INVALID_ARGS, it.message ?: "Invalid --limit")
        }
        return apiClient.fetchChildComments(cid, cursor, maxIdType, limit, context.readCookie()).fold(
            onSuccess = { page ->
                val out = if (parsed.wantsJson) CoreJson.Default.encodeToString(page) else WeiboCliFormatters.formatComments(page, isChild = true)
                CliResult.ok(out, displaySummary = "微博楼中楼（${page.comments.size} 条）")
            },
            onFailure = ::mapError,
        )
    }

    private suspend fun handleUser(args: List<String>, context: ConnectorExecutionContext): CliResult {
        val action = args.firstOrNull()?.lowercase()
            ?: return CliResult.error(CliErrorCode.INVALID_ARGS, "Usage: weibo user <info|posts> <uid|url> [--page N] [--limit N]")
        val rest = args.drop(1)
        return when (action) {
            "info", "profile" -> {
                if (!context.hasPermission(PERM_USER_INFO)) return denied(PERM_USER_INFO)
                val cookie = requireAuthCookie(context) ?: return authRequired()
                val parsed = ParsedCliArgs.parse(rest, valueFlags = emptySet()).getOrElse {
                    return CliResult.error(CliErrorCode.INVALID_ARGS, it.message ?: "Invalid args")
                }
                val uid = parsed.positionals.firstOrNull()?.trim()
                    ?: return CliResult.error(CliErrorCode.INVALID_ARGS, "Usage: weibo user info <uid|url> [--json]")
                apiClient.fetchUser(uid, cookie).fold(
                    onSuccess = { u ->
                        val out = if (parsed.wantsJson) CoreJson.Default.encodeToString(u) else WeiboCliFormatters.formatUser(u)
                        CliResult.ok(out, displaySummary = "微博用户：${u.screenName}")
                    },
                    onFailure = ::mapError,
                )
            }
            "posts", "statuses", "weibo" -> {
                if (!context.hasPermission(PERM_USER_POSTS)) return denied(PERM_USER_POSTS)
                val cookie = requireAuthCookie(context) ?: return authRequired()
                val parsed = ParsedCliArgs.parse(
                    args = rest,
                    valueFlags = setOf("page", "limit"),
                    shortAliases = mapOf("p" to "page", "n" to "limit"),
                ).getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, it.message ?: "Invalid args") }
                val uid = parsed.positionals.firstOrNull()?.trim()
                    ?: return CliResult.error(CliErrorCode.INVALID_ARGS, "Usage: weibo user posts <uid|url> [--page N] [--limit N]")
                val page = parsed.intFlag("page", default = 1, min = 1, max = 50).getOrElse {
                    return CliResult.error(CliErrorCode.INVALID_ARGS, it.message ?: "Invalid --page")
                }
                val limit = parsed.intFlag("limit", default = 15, min = 1, max = 30).getOrElse {
                    return CliResult.error(CliErrorCode.INVALID_ARGS, it.message ?: "Invalid --limit")
                }
                apiClient.fetchUserPosts(uid, page, limit, cookie).fold(
                    onSuccess = { res ->
                        val nextHint = if (res.hasMore) "weibo user posts $uid --page ${res.page + 1}" else null
                        val out = if (parsed.wantsJson) {
                            CoreJson.Default.encodeToString(res)
                        } else {
                            WeiboCliFormatters.formatStatusPage(res, nextHint)
                        }
                        CliResult.ok(out, displaySummary = "用户微博（${res.statuses.size} 条）")
                    },
                    onFailure = ::mapError,
                )
            }
            else -> CliResult.error(
                CliErrorCode.INVALID_ARGS,
                "Unknown `weibo user` action \"$action\". Supported: info, posts",
            )
        }
    }

    private suspend fun handleMe(args: List<String>, context: ConnectorExecutionContext): CliResult {
        val action = args.firstOrNull()?.lowercase() ?: "info"
        val rest = args.drop(1)
        return when (action) {
            "info", "profile" -> {
                if (!context.hasPermission(PERM_ME_INFO)) return denied(PERM_ME_INFO)
                val cookie = requireAuthCookie(context) ?: return authRequired()
                val wantJson = rest.any { it == "--json" }
                apiClient.fetchMe(cookie).fold(
                    onSuccess = { u ->
                        val out = if (wantJson) CoreJson.Default.encodeToString(u) else WeiboCliFormatters.formatUser(u, isMe = true)
                        CliResult.ok(out, displaySummary = "微博当前账号：${u.screenName}")
                    },
                    onFailure = ::mapError,
                )
            }
            "timeline", "friends", "home" -> {
                if (!context.hasPermission(PERM_ME_TIMELINE)) return denied(PERM_ME_TIMELINE)
                val cookie = requireAuthCookie(context) ?: return authRequired()
                val parsed = ParsedCliArgs.parse(
                    args = rest,
                    valueFlags = setOf("cursor", "limit"),
                    shortAliases = mapOf("c" to "cursor", "n" to "limit"),
                ).getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, it.message ?: "Invalid args") }
                val cursor = parsed.stringFlag("cursor")
                val limit = parsed.intFlag("limit", default = 15, min = 1, max = 30).getOrElse {
                    return CliResult.error(CliErrorCode.INVALID_ARGS, it.message ?: "Invalid --limit")
                }
                apiClient.fetchFriendsTimeline(cursor, limit, cookie).fold(
                    onSuccess = { res ->
                        val nextHint = res.nextCursor?.let { "weibo me timeline --cursor $it" }
                        val out = if (parsed.wantsJson) {
                            CoreJson.Default.encodeToString(res)
                        } else {
                            WeiboCliFormatters.formatStatusPage(res, nextHint)
                        }
                        CliResult.ok(out, displaySummary = "微博关注流（${res.statuses.size} 条）")
                    },
                    onFailure = ::mapError,
                )
            }
            else -> CliResult.error(
                CliErrorCode.INVALID_ARGS,
                "Unknown `weibo me` action \"$action\". Supported: info, timeline",
            )
        }
    }

    private fun requireAuthCookie(context: ConnectorExecutionContext): String? {
        if (!context.isLoggedIn) return null
        return context.readCookie()?.takeIf { it.isNotBlank() }
    }

    private fun authRequired(): CliResult = CliResult.error(
        CliErrorCode.AUTH_REQUIRED,
        "未登录微博账号，请先在「设置 → 连接器 → 微博」中登录。",
    )

    private fun denied(permId: String): CliResult = CliResult.error(
        CliErrorCode.PERMISSION_DENIED,
        "Permission \"$permId\" is disabled for Weibo connector. Ask the user to enable it in Settings → Connectors → Weibo.",
    )

    private fun mapError(err: Throwable): CliResult = when (err) {
        is WeiboApiException -> when (err.code) {
            "auth_required" -> CliResult.error(CliErrorCode.AUTH_REQUIRED, err.message)
            "not_found" -> CliResult.error(CliErrorCode.NOT_FOUND, err.message)
            "invalid_args" -> CliResult.error(CliErrorCode.INVALID_ARGS, err.message)
            else -> CliResult.error(CliErrorCode.UPSTREAM_ERROR, "${err.message} (code=${err.code})")
        }
        else -> CliResult.error(CliErrorCode.UPSTREAM_ERROR, err.message ?: "微博请求失败")
    }

    private fun formatHelp(context: ConnectorExecutionContext): String = buildString {
        appendLine("Weibo virtual CLI (`weibo`) — ${if (context.isLoggedIn) "signed in" else "anonymous"}")
        appendLine("Commands:")
        appendLine("  weibo hot [--limit N] [--json]")
        appendLine("  weibo search <query> [--type all|realtime|hot|user] [--page N] [--limit N] [--json]  (requires login)")
        appendLine("  weibo feed [--page N] [--limit N] [--json]  (requires login)")
        appendLine("  weibo post <id|bid|url> [--json]")
        appendLine("  weibo comments <id|bid|url> [--cursor C] [--max-id-type T] [--limit N] [--json]")
        appendLine("  weibo replies <cid> [--cursor C] [--max-id-type T] [--limit N] [--json]")
        appendLine("  weibo user info <uid|url> [--json]  (requires login)")
        appendLine("  weibo user posts <uid|url> [--page N] [--limit N] [--json]  (requires login)")
        appendLine("  weibo me info [--json]  (requires login)")
        append("  weibo me timeline [--cursor C] [--limit N] [--json]  (requires login)")
    }

    companion object {
        const val GROUP_DISCOVER = "discover"
        const val GROUP_POST = "post"
        const val GROUP_USER = "user"
        const val GROUP_ME = "me"

        const val PERM_HOT = "hot"
        const val PERM_SEARCH = "search"
        const val PERM_FEED = "feed"
        const val PERM_POST_INFO = "post_info"
        const val PERM_COMMENTS = "comments"
        const val PERM_USER_INFO = "user_info"
        const val PERM_USER_POSTS = "user_posts"
        const val PERM_ME_INFO = "me_info"
        const val PERM_ME_TIMELINE = "me_timeline"

        private val ALL_COMMANDS = listOf(
            "hot", "search", "feed", "post", "comments", "replies", "user", "me",
        )
    }
}
