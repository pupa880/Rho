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
        if (isCliHelpInvocation(args)) {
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
        val parsed = ParsedCliArgs.parse(args, valueFlags = setOf("limit"), shortAliases = mapOf("n" to "limit"))
            .getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, "${it.message}\nUsage: $USAGE_HOT") }
        if (parsed.wantsHelp) return CliResult.ok(HELP_HOT)
        if (!context.hasPermission(PERM_HOT)) return denied(PERM_HOT)
        val limit = parsed.intFlag("limit", default = 20, min = 1, max = 50).getOrElse {
            return CliResult.error(CliErrorCode.INVALID_ARGS, "${it.message}\nUsage: $USAGE_HOT")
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
        val parsed = ParsedCliArgs.parse(
            args = args,
            valueFlags = setOf("type", "page", "limit"),
            shortAliases = mapOf("t" to "type", "p" to "page", "n" to "limit"),
        ).getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, "${it.message}\nUsage: $USAGE_SEARCH") }
        if (parsed.wantsHelp) return CliResult.ok(HELP_SEARCH)
        if (!context.hasPermission(PERM_SEARCH)) return denied(PERM_SEARCH)
        val cookie = requireAuthCookie(context) ?: return authRequired()
        val query = parsed.positionals.joinToString(" ").trim()
        if (query.isEmpty()) {
            return CliResult.error(CliErrorCode.INVALID_ARGS, "Missing search query.\nUsage: $USAGE_SEARCH")
        }
        val type = (parsed.stringFlag("type") ?: "all").lowercase()
        val page = parsed.intFlag("page", default = 1, min = 1, max = 50).getOrElse {
            return CliResult.error(CliErrorCode.INVALID_ARGS, "${it.message}\nUsage: $USAGE_SEARCH")
        }
        val limit = parsed.intFlag("limit", default = 15, min = 1, max = 30).getOrElse {
            return CliResult.error(CliErrorCode.INVALID_ARGS, "${it.message}\nUsage: $USAGE_SEARCH")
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
        val parsed = ParsedCliArgs.parse(
            args = args,
            valueFlags = setOf("page", "limit"),
            shortAliases = mapOf("p" to "page", "n" to "limit"),
        ).getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, "${it.message}\nUsage: $USAGE_FEED") }
        if (parsed.wantsHelp) return CliResult.ok(HELP_FEED)
        if (!context.hasPermission(PERM_FEED)) return denied(PERM_FEED)
        val cookie = requireAuthCookie(context) ?: return authRequired()
        val page = parsed.intFlag("page", default = 1, min = 1, max = 50).getOrElse {
            return CliResult.error(CliErrorCode.INVALID_ARGS, "${it.message}\nUsage: $USAGE_FEED")
        }
        val limit = parsed.intFlag("limit", default = 15, min = 1, max = 30).getOrElse {
            return CliResult.error(CliErrorCode.INVALID_ARGS, "${it.message}\nUsage: $USAGE_FEED")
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
        val parsed = ParsedCliArgs.parse(args, valueFlags = emptySet()).getOrElse {
            return CliResult.error(CliErrorCode.INVALID_ARGS, "${it.message}\nUsage: $USAGE_POST")
        }
        if (parsed.wantsHelp) return CliResult.ok(HELP_POST)
        if (!context.hasPermission(PERM_POST_INFO)) return denied(PERM_POST_INFO)
        val ref = parsed.positionals.firstOrNull()?.trim()
            ?: return CliResult.error(CliErrorCode.INVALID_ARGS, "Missing post id or URL.\nUsage: $USAGE_POST")
        return apiClient.fetchStatusDetail(ref, context.readCookie()).fold(
            onSuccess = { status ->
                val out = if (parsed.wantsJson) CoreJson.Default.encodeToString(status) else WeiboCliFormatters.formatStatusDetail(status)
                CliResult.ok(out, displaySummary = "微博正文：@${status.authorName.ifBlank { ref }}")
            },
            onFailure = ::mapError,
        )
    }

    private suspend fun handleComments(args: List<String>, context: ConnectorExecutionContext): CliResult {
        val parsed = ParsedCliArgs.parse(
            args = args,
            valueFlags = setOf("cursor", "max-id-type", "limit"),
            shortAliases = mapOf("c" to "cursor", "n" to "limit"),
        ).getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, "${it.message}\nUsage: $USAGE_COMMENTS") }
        if (parsed.wantsHelp) return CliResult.ok(HELP_COMMENTS)
        if (!context.hasPermission(PERM_COMMENTS)) return denied(PERM_COMMENTS)
        val ref = parsed.positionals.firstOrNull()?.trim()
            ?: return CliResult.error(CliErrorCode.INVALID_ARGS, "Missing post id or URL.\nUsage: $USAGE_COMMENTS")
        val cursor = parsed.stringFlag("cursor")?.toLongOrNull() ?: 0L
        val maxIdType = parsed.intFlag("max-id-type", default = 0, min = 0, max = 10).getOrElse {
            return CliResult.error(CliErrorCode.INVALID_ARGS, "${it.message}\nUsage: $USAGE_COMMENTS")
        }
        val limit = parsed.intFlag("limit", default = 20, min = 1, max = 50).getOrElse {
            return CliResult.error(CliErrorCode.INVALID_ARGS, "${it.message}\nUsage: $USAGE_COMMENTS")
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
        val parsed = ParsedCliArgs.parse(
            args = args,
            valueFlags = setOf("cursor", "max-id-type", "limit"),
            shortAliases = mapOf("c" to "cursor", "n" to "limit"),
        ).getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, "${it.message}\nUsage: $USAGE_REPLIES") }
        if (parsed.wantsHelp) return CliResult.ok(HELP_REPLIES)
        if (!context.hasPermission(PERM_COMMENTS)) return denied(PERM_COMMENTS)
        val cid = parsed.positionals.firstOrNull()?.trim()
            ?: return CliResult.error(CliErrorCode.INVALID_ARGS, "Missing comment cid.\nUsage: $USAGE_REPLIES")
        val cursor = parsed.stringFlag("cursor")?.toLongOrNull() ?: 0L
        val maxIdType = parsed.intFlag("max-id-type", default = 0, min = 0, max = 10).getOrElse {
            return CliResult.error(CliErrorCode.INVALID_ARGS, "${it.message}\nUsage: $USAGE_REPLIES")
        }
        val limit = parsed.intFlag("limit", default = 20, min = 1, max = 50).getOrElse {
            return CliResult.error(CliErrorCode.INVALID_ARGS, "${it.message}\nUsage: $USAGE_REPLIES")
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
        if (isCliHelpInvocation(args)) {
            return CliResult.ok(formatUserHelp(context))
        }
        val action = args.first().lowercase()
        val rest = args.drop(1)
        return when (action) {
            "info", "profile" -> {
                val parsed = ParsedCliArgs.parse(rest, valueFlags = emptySet()).getOrElse {
                    return CliResult.error(CliErrorCode.INVALID_ARGS, "${it.message}\nUsage: $USAGE_USER_INFO")
                }
                if (parsed.wantsHelp) return CliResult.ok(HELP_USER_INFO)
                if (!context.hasPermission(PERM_USER_INFO)) return denied(PERM_USER_INFO)
                val cookie = requireAuthCookie(context) ?: return authRequired()
                val uid = parsed.positionals.firstOrNull()?.trim()
                    ?: return CliResult.error(CliErrorCode.INVALID_ARGS, "Missing user uid or URL.\nUsage: $USAGE_USER_INFO")
                apiClient.fetchUser(uid, cookie).fold(
                    onSuccess = { u ->
                        val out = if (parsed.wantsJson) CoreJson.Default.encodeToString(u) else WeiboCliFormatters.formatUser(u)
                        CliResult.ok(out, displaySummary = "微博用户：${u.screenName}")
                    },
                    onFailure = ::mapError,
                )
            }
            "posts", "statuses", "weibo" -> {
                val parsed = ParsedCliArgs.parse(
                    args = rest,
                    valueFlags = setOf("page", "limit", "since", "until", "keyword", "max-pages"),
                    shortAliases = mapOf("p" to "page", "n" to "limit", "k" to "keyword"),
                ).getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, "${it.message}\nUsage: $USAGE_USER_POSTS") }
                if (parsed.wantsHelp) return CliResult.ok(HELP_USER_POSTS)
                if (!context.hasPermission(PERM_USER_POSTS)) return denied(PERM_USER_POSTS)
                val cookie = requireAuthCookie(context) ?: return authRequired()
                val uid = parsed.positionals.firstOrNull()?.trim()
                    ?: return CliResult.error(CliErrorCode.INVALID_ARGS, "Missing user uid or URL.\nUsage: $USAGE_USER_POSTS")
                val page = parsed.intFlag("page", default = 1, min = 1, max = 50).getOrElse {
                    return CliResult.error(CliErrorCode.INVALID_ARGS, "${it.message}\nUsage: $USAGE_USER_POSTS")
                }
                val limit = parsed.intFlag("limit", default = 15, min = 1, max = 30).getOrElse {
                    return CliResult.error(CliErrorCode.INVALID_ARGS, "${it.message}\nUsage: $USAGE_USER_POSTS")
                }
                val scanParams = parseCursorScanParams(parsed).getOrElse {
                    return CliResult.error(CliErrorCode.INVALID_ARGS, "${it.message}\nUsage: $USAGE_USER_POSTS")
                }
                val result = if (!scanParams.hasFilter && scanParams.maxPages <= 1) {
                    apiClient.fetchUserPosts(uid, page, limit, cookie)
                } else {
                    val kwLower = scanParams.keyword.lowercase()
                    var title = "用户微博"
                    scanCursorStream(
                        initialCursor = page,
                        limit = limit,
                        params = scanParams,
                        timestampSecOf = { parseLooseTimestampSec(it.createdAt) },
                        matchesExtra = { s ->
                            kwLower.isEmpty() ||
                                s.text.lowercase().contains(kwLower) ||
                                (s.retweeted?.text?.lowercase()?.contains(kwLower) == true)
                        },
                        fetchPage = { curPage ->
                            apiClient.fetchUserPosts(uid, curPage, 30, cookie).map { batch ->
                                if (batch.title.isNotBlank()) title = batch.title
                                CursorScanBatch(
                                    items = batch.statuses,
                                    nextCursor = if (batch.hasMore) curPage + 1 else null,
                                    hasMore = batch.hasMore,
                                )
                            }
                        },
                    ).map { out ->
                        WeiboStatusPage(
                            title = title,
                            page = out.nextCursor ?: page,
                            hasMore = out.hasMore,
                            statuses = out.items,
                            pagesScanned = out.pagesScanned,
                            scannedCount = out.scannedCount,
                            hitScanLimit = out.hitScanLimit,
                        )
                    }
                }
                result.fold(
                    onSuccess = { res ->
                        val nextHint = if (res.hasMore) "weibo user posts $uid --page ${if (res.pagesScanned > 1) res.page else res.page + 1}" else null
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
                "Unknown `weibo user` action \"$action\". Supported: info, posts\n${formatUserHelp(context)}",
            )
        }
    }

    private suspend fun handleMe(args: List<String>, context: ConnectorExecutionContext): CliResult {
        if (args.isNotEmpty() && isCliHelpInvocation(args)) {
            return CliResult.ok(formatMeHelp(context))
        }
        val action = args.firstOrNull()?.lowercase() ?: "info"
        val rest = args.drop(1)
        return when (action) {
            "info", "profile" -> {
                val parsed = ParsedCliArgs.parse(rest, valueFlags = emptySet()).getOrElse {
                    return CliResult.error(CliErrorCode.INVALID_ARGS, "${it.message}\nUsage: $USAGE_ME_INFO")
                }
                if (parsed.wantsHelp) return CliResult.ok(HELP_ME_INFO)
                if (!context.hasPermission(PERM_ME_INFO)) return denied(PERM_ME_INFO)
                val cookie = requireAuthCookie(context) ?: return authRequired()
                apiClient.fetchMe(cookie).fold(
                    onSuccess = { u ->
                        val out = if (parsed.wantsJson) CoreJson.Default.encodeToString(u) else WeiboCliFormatters.formatUser(u, isMe = true)
                        CliResult.ok(out, displaySummary = "微博当前账号：${u.screenName}")
                    },
                    onFailure = ::mapError,
                )
            }
            "timeline", "friends", "home" -> {
                val parsed = ParsedCliArgs.parse(
                    args = rest,
                    valueFlags = setOf("cursor", "limit"),
                    shortAliases = mapOf("c" to "cursor", "n" to "limit"),
                ).getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, "${it.message}\nUsage: $USAGE_ME_TIMELINE") }
                if (parsed.wantsHelp) return CliResult.ok(HELP_ME_TIMELINE)
                if (!context.hasPermission(PERM_ME_TIMELINE)) return denied(PERM_ME_TIMELINE)
                val cookie = requireAuthCookie(context) ?: return authRequired()
                val cursor = parsed.stringFlag("cursor")
                val limit = parsed.intFlag("limit", default = 15, min = 1, max = 30).getOrElse {
                    return CliResult.error(CliErrorCode.INVALID_ARGS, "${it.message}\nUsage: $USAGE_ME_TIMELINE")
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
                "Unknown `weibo me` action \"$action\". Supported: info, timeline\n${formatMeHelp(context)}",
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
        appendLine("weibo — Weibo connector (status: ${if (context.isLoggedIn) "signed in" else "signed out"})")
        appendLine()
        appendLine("Discover:")
        appendLine("  hot              Hot search list [${cliPermissionTag(context, PERM_HOT)}]")
        appendLine("  search           Search posts or users [${cliPermissionTag(context, PERM_SEARCH, true)}]")
        appendLine("  feed             Hot feed [${cliPermissionTag(context, PERM_FEED, true)}]")
        appendLine("Post:")
        appendLine("  post             Post detail and images [${cliPermissionTag(context, PERM_POST_INFO)}]")
        appendLine("  comments         Post comments [${cliPermissionTag(context, PERM_COMMENTS)}]")
        appendLine("  replies          Comment thread replies [${cliPermissionTag(context, PERM_COMMENTS)}]")
        appendLine("User (weibo user -h):")
        appendLine("  user info        User profile [${cliPermissionTag(context, PERM_USER_INFO, true)}]")
        appendLine("  user posts       User timeline with filters [${cliPermissionTag(context, PERM_USER_POSTS, true)}]")
        appendLine("Account (weibo me -h):")
        appendLine("  me info          Signed-in account [${cliPermissionTag(context, PERM_ME_INFO, true)}]")
        appendLine("  me timeline      Following timeline [${cliPermissionTag(context, PERM_ME_TIMELINE, true)}]")
        appendLine()
        append("Subcommand help: weibo <cmd> -h")
    }

    private fun formatUserHelp(context: ConnectorExecutionContext): String = buildString {
        appendLine("weibo user — User commands")
        appendLine("  info <uid|url> [--json]                  [${cliPermissionTag(context, PERM_USER_INFO, true)}] User profile")
        append("  posts <uid|url> [flags] [--json]         [${cliPermissionTag(context, PERM_USER_POSTS, true)}] User posts (supports --since/--until/--keyword/--max-pages)")
    }

    private fun formatMeHelp(context: ConnectorExecutionContext): String = buildString {
        appendLine("weibo me — Account commands (sign-in required)")
        appendLine("  info [--json]                            [${cliPermissionTag(context, PERM_ME_INFO, true)}] Signed-in account")
        append("  timeline [--cursor C] [--limit N]        [${cliPermissionTag(context, PERM_ME_TIMELINE, true)}] Following timeline")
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

        private const val USAGE_HOT = "weibo hot [--limit 20] [--json]"
        private const val USAGE_SEARCH = "weibo search <query> [--type all|realtime|hot|user] [--page 1] [--limit 15] [--json]"
        private const val USAGE_FEED = "weibo feed [--page 1] [--limit 15] [--json]"
        private const val USAGE_POST = "weibo post <id|bid|url> [--json]"
        private const val USAGE_COMMENTS = "weibo comments <id|bid|url> [--cursor 0] [--max-id-type 0] [--limit 20] [--json]"
        private const val USAGE_REPLIES = "weibo replies <cid> [--cursor 0] [--max-id-type 0] [--limit 20] [--json]"
        private const val USAGE_USER_INFO = "weibo user info <uid|url> [--json]"
        private const val USAGE_USER_POSTS = "weibo user posts <uid|url> [--page 1] [--limit 15] [--since YYYY-MM-DD] [--until YYYY-MM-DD] [--keyword <q>] [--max-pages 5] [--json]"
        private const val USAGE_ME_INFO = "weibo me info [--json]"
        private const val USAGE_ME_TIMELINE = "weibo me timeline [--cursor C] [--limit 15] [--json]"

        private const val HELP_HOT = "Usage: $USAGE_HOT\nFlags:\n  --limit, -n  Items (1-50, default 20)\n  --json       Return [{rank, word, note, heat, category, label}]"
        private const val HELP_SEARCH = "Usage: $USAGE_SEARCH\nFlags:\n  --type, -t   all (default) | realtime | hot | user\n  --page, -p   Page number (1-50, default 1)\n  --limit, -n  Items (1-30, default 15)\n  --json       Return {title, page, hasMore, statuses|users}"
        private const val HELP_FEED = "Usage: $USAGE_FEED\nFlags:\n  --page, -p   Page number (1-50, default 1)\n  --limit, -n  Items (1-30, default 15)\n  --json       Return {title, page, nextCursor, hasMore, statuses}"
        private const val HELP_POST = "Usage: $USAGE_POST\n  --json       Return {id, bid, authorName, text, picUrls, retweeted, ...}"
        private const val HELP_COMMENTS = "Usage: $USAGE_COMMENTS\nFlags:\n  --cursor, -c     Pagination cursor\n  --max-id-type    Cursor type returned by previous page\n  --limit, -n      Items (1-50, default 20)\n  --json           Return {targetId, totalNumber, maxId, maxIdType, comments}"
        private const val HELP_REPLIES = "Usage: $USAGE_REPLIES\nFlags:\n  --cursor, -c     Pagination cursor\n  --max-id-type    Cursor type returned by previous page\n  --limit, -n      Items (1-50, default 20)\n  --json           Return {targetId, maxId, maxIdType, comments}"
        private const val HELP_USER_INFO = "Usage: $USAGE_USER_INFO\n  --json       Return {id, screenName, description, followersCount, followCount, statusesCount}"
        private const val HELP_USER_POSTS = "Usage: $USAGE_USER_POSTS\nFlags:\n  --page, -p     Start page (1-50, default 1)\n  --limit, -n    Max matched items (1-30, default 15)\n  --since        Include posts on/after YYYY-MM-DD\n  --until        Include posts on/before YYYY-MM-DD\n  --keyword, -k  Client-side keyword filter\n  --max-pages    Scan budget in pages (1-10; default 1 unfiltered, 5 filtered)\n  --json         Return {title, page, hasMore, pagesScanned, scannedCount, hitScanLimit, statuses}"
        private const val HELP_ME_INFO = "Usage: $USAGE_ME_INFO\n  --json       Return {id, screenName, description, followersCount, followCount}"
        private const val HELP_ME_TIMELINE = "Usage: $USAGE_ME_TIMELINE\nFlags:\n  --cursor, -c   Pagination cursor\n  --limit, -n    Items (1-30, default 15)\n  --json         Return {title, nextCursor, hasMore, statuses}"
    }
}
