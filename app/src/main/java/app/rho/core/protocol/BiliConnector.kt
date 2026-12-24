package app.rho.core.protocol

import app.rho.core.model.ConnectorId
import app.rho.core.model.ConnectorPermission
import app.rho.core.model.CoreJson
import kotlinx.serialization.encodeToString

/**
 * Bilibili virtual CLI connector (`bili`).
 * Covers discover/search/recommend, video info/related/subtitle/comments/danmaku,
 * user profile/videos/search, and personal history/favorites.
 */
class BiliConnector(
    private val apiClient: BiliApiClient,
) : VirtualCliConnector {

    private val followingsCommand = BiliFollowingsCommand(apiClient)

    override val id: ConnectorId = ConnectorId.BILIBILI

    override val permissions: List<ConnectorPermission> = listOf(
        // Discover & Search
        ConnectorPermission(
            id = PERM_SEARCH,
            label = "搜索",
            description = "搜索视频与 UP 主",
            groupId = GROUP_DISCOVER,
            groupLabel = "发现与搜索",
        ),
        ConnectorPermission(
            id = PERM_RECOMMEND,
            label = "推荐视频",
            description = "获取首页个性化或综合推荐，以及视频相关推荐",
            groupId = GROUP_DISCOVER,
            groupLabel = "发现与搜索",
        ),
        ConnectorPermission(
            id = PERM_POPULAR,
            label = "热门视频",
            description = "浏览当前综合热门榜单",
            groupId = GROUP_DISCOVER,
            groupLabel = "发现与搜索",
        ),
        // Video
        ConnectorPermission(
            id = PERM_VIDEO_INFO,
            label = "视频详情",
            description = "查看标题、UP 主、简介、互动数据与分 P",
            groupId = GROUP_VIDEO,
            groupLabel = "视频",
        ),
        ConnectorPermission(
            id = PERM_VIDEO_SUBTITLE,
            label = "视频字幕",
            description = "读取视频字幕内容",
            groupId = GROUP_VIDEO,
            groupLabel = "视频",
            requiresAuth = true,
        ),
        ConnectorPermission(
            id = PERM_VIDEO_COMMENTS,
            label = "视频评论",
            description = "查看视频下的热门或最新评论",
            groupId = GROUP_VIDEO,
            groupLabel = "视频",
        ),
        ConnectorPermission(
            id = PERM_VIDEO_DANMAKU,
            label = "视频弹幕",
            description = "读取视频弹幕及出现时间点",
            groupId = GROUP_VIDEO,
            groupLabel = "视频",
        ),
        // User / UP
        ConnectorPermission(
            id = PERM_USER_INFO,
            label = "UP 主主页",
            description = "查看昵称、签名、粉丝与关注数",
            groupId = GROUP_USER,
            groupLabel = "UP 主",
        ),
        ConnectorPermission(
            id = PERM_USER_VIDEOS,
            label = "UP 主投稿",
            description = "浏览或搜索指定 UP 主发布的视频",
            groupId = GROUP_USER,
            groupLabel = "UP 主",
        ),
        ConnectorPermission(
            id = PERM_USER_DYNAMICS,
            label = "UP 主动态",
            description = "查看 UP 主动态列表、动态详情及图片链接",
            groupId = GROUP_USER,
            groupLabel = "UP 主",
        ),
        // Personal Account
        ConnectorPermission(
            id = PERM_ME_INFO,
            label = "账号信息",
            description = "查看当前登录账号的昵称、UID 与等级",
            groupId = GROUP_ME,
            groupLabel = "个人账号",
            requiresAuth = true,
        ),
        ConnectorPermission(
            id = PERM_ME_HISTORY,
            label = "观看历史",
            description = "读取最近观看过的视频记录",
            groupId = GROUP_ME,
            groupLabel = "个人账号",
            requiresAuth = true,
        ),
        ConnectorPermission(
            id = PERM_ME_TIMELINE,
            label = "关注动态",
            description = "读取当前账号关注的人发布的最新动态、视频与番剧更新",
            groupId = GROUP_ME,
            groupLabel = "个人账号",
            requiresAuth = true,
        ),
        ConnectorPermission(
            id = PERM_ME_FAVORITES,
            label = "收藏夹",
            description = "查看收藏夹列表及夹内视频",
            groupId = GROUP_ME,
            groupLabel = "个人账号",
            requiresAuth = true,
        ),
    ) + followingsCommand.permissions

    override fun howItWorksText(): String = buildString {
        appendLine("B 站连接器通过统一的虚拟 CLI 工具 `run_command`（命令前缀：`bili`）按需调用 B 站接口，不会运行系统 shell。")
        appendLine()
        appendLine("命令分组：")
        appendLine("• bili search / bili recommend / bili popular（搜索、推荐与热门）")
        appendLine("• bili video info | related | subtitle | comments | danmaku")
        appendLine("• bili user info | videos | search | dynamics | followings")
        appendLine("• bili dynamic detail <动态ID|链接>")
        appendLine("• bili me info | timeline | history | favorites")
        appendLine()
        appendLine("模型可通过 `bili -h` 查看当前实时授权状态与参数用法；关闭某项权限后，即使模型尝试调用也会在本地被拦截。")
        append("登录态（含刷新令牌）使用 Android Keystore 在本地加密保存，并自动按 B 站风控周期续期，不会发送给模型。")
    }

    override fun quickPrompt(context: ConnectorExecutionContext): String {
        val authStatus = if (context.isLoggedIn) "signed in" else "signed out"
        val hasVideo = listOf(PERM_VIDEO_INFO, PERM_RECOMMEND, PERM_VIDEO_SUBTITLE, PERM_VIDEO_COMMENTS, PERM_VIDEO_DANMAKU)
            .any { context.hasPermission(it) }
        val hasUser = listOf(PERM_USER_INFO, PERM_USER_VIDEOS, PERM_USER_DYNAMICS, PERM_USER_FOLLOWINGS).any { context.hasPermission(it) }
        val hasMe = listOf(PERM_ME_INFO, PERM_ME_TIMELINE, PERM_ME_HISTORY, PERM_ME_FAVORITES).any { context.hasPermission(it) }

        val syntaxLines = buildList {
            if (context.hasPermission(PERM_SEARCH)) {
                add("- bili search <query> [--type video|user] [--page N] [--limit N]")
            }
            val feedSubs = buildList {
                if (context.hasPermission(PERM_RECOMMEND)) add("recommend")
                if (context.hasPermission(PERM_POPULAR)) add("popular")
            }
            if (feedSubs.isNotEmpty()) {
                add("- bili ${feedSubs.joinToString("|")} [--page N] [--limit N]")
            }
            if (hasVideo) {
                val subs = buildList {
                    if (context.hasPermission(PERM_VIDEO_INFO)) add("info")
                    if (context.hasPermission(PERM_RECOMMEND)) add("related")
                    if (context.hasPermission(PERM_VIDEO_SUBTITLE)) add("subtitle")
                    if (context.hasPermission(PERM_VIDEO_COMMENTS)) add("comments")
                    if (context.hasPermission(PERM_VIDEO_DANMAKU)) add("danmaku")
                }.joinToString("|")
                add("- bili video $subs <BV|av|url>")
            }
            if (hasUser) {
                val subs = buildList {
                    if (context.hasPermission(PERM_USER_INFO)) add("info")
                    if (context.hasPermission(PERM_USER_VIDEOS)) add("videos|search")
                    if (context.hasPermission(PERM_USER_DYNAMICS)) add("dynamics")
                    if (context.hasPermission(PERM_USER_FOLLOWINGS)) add("followings")
                }.joinToString("|")
                add("- bili user $subs <UID|url> [query]")
            }
            if (context.hasPermission(PERM_USER_DYNAMICS)) {
                add("- bili dynamic detail <id|url>")
            }
            if (hasMe) {
                val subs = buildList {
                    if (context.hasPermission(PERM_ME_INFO)) add("info")
                    if (context.hasPermission(PERM_ME_TIMELINE)) add("timeline")
                    if (context.hasPermission(PERM_ME_HISTORY)) add("history")
                    if (context.hasPermission(PERM_ME_FAVORITES)) add("favorites")
                }.joinToString("|")
                val suffix = if (context.hasPermission(PERM_ME_FAVORITES)) " [folder_id]" else ""
                add("- bili me $subs$suffix")
            }
        }

        return buildString {
            appendLine("### `bili` ($authStatus)")
            if (syntaxLines.isEmpty()) {
                append("No permissions enabled.")
            } else {
                syntaxLines.forEachIndexed { idx, line ->
                    if (idx > 0) appendLine()
                    append(line)
                }
            }
        }
    }

    override fun resolveCachePolicy(args: List<String>, context: ConnectorExecutionContext): ConnectorCachePolicy? =
        ConnectorCachePolicies.resolveBili(args, context)

    override suspend fun execute(args: List<String>, context: ConnectorExecutionContext): CliResult {
        if (args.isEmpty() || args.first() == "-h" || args.first() == "--help" || args.first() == "help") {
            return CliResult.ok(formatRootHelp(context))
        }
        return when (val group = args.first().lowercase()) {
            "search" -> handleSearch(args.drop(1), context)
            "recommend", "rcmd", "feed" -> handleRecommend(args.drop(1), context)
            "popular", "hot" -> handlePopular(args.drop(1), context)
            "video" -> handleVideo(args.drop(1), context)
            "user", "up" -> handleUser(args.drop(1), context)
            "dynamic", "dyn" -> handleDynamic(args.drop(1), context)
            "me", "account" -> handleMe(args.drop(1), context)
            else -> {
                val hint = suggestClosestCommand(group, listOf("search", "recommend", "popular", "video", "user", "dynamic", "me"))
                val suggestion = if (hint != null) " Did you mean: $hint?" else ""
                CliResult.error(
                    CliErrorCode.UNKNOWN_COMMAND,
                    "Unknown command \"bili $group\".$suggestion\nRun `bili -h` for help.",
                )
            }
        }
    }

    private suspend fun handleSearch(args: List<String>, context: ConnectorExecutionContext): CliResult {
        val parsed = ParsedCliArgs.parse(
            args = args,
            valueFlags = setOf("type", "page", "limit", "sort"),
            shortAliases = mapOf("t" to "type", "p" to "page", "n" to "limit", "s" to "sort"),
            booleanFlags = setOf("help", "h", "json"),
        ).getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, "${it.message}\nUsage: $USAGE_SEARCH") }

        if (parsed.wantsHelp) return CliResult.ok(HELP_SEARCH)
        if (!context.hasPermission(PERM_SEARCH)) return denyPermission(PERM_SEARCH)

        val query = parsed.positionals.joinToString(" ").trim()
        if (query.isEmpty()) return CliResult.error(CliErrorCode.INVALID_ARGS, "Missing search query.\nUsage: $USAGE_SEARCH")

        val type = (parsed.stringFlag("type") ?: "video").lowercase()
        val page = parsed.intFlag("page", default = 1, min = 1, max = 50)
            .getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, it.message.orEmpty()) }
        val limit = parsed.intFlag("limit", default = 10, min = 1, max = 30)
            .getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, it.message.orEmpty()) }

        return if (type == "user" || type == "up") {
            apiClient.searchUsers(query, page, limit, context.readCookie(), context.defaultUserAgent).fold(
                onSuccess = { res ->
                    if (parsed.wantsJson) CliResult.ok(CoreJson.Pretty.encodeToString(res))
                    else CliResult.ok(BiliCliFormatters.formatSearchUsersOutput(res))
                },
                onFailure = { mapApiError(it, "Failed to search creators") },
            )
        } else {
            val sort = parsed.stringFlag("sort") ?: "default"
            apiClient.searchVideos(query, page, limit, sort, context.readCookie(), context.defaultUserAgent).fold(
                onSuccess = { res ->
                    if (parsed.wantsJson) CliResult.ok(CoreJson.Pretty.encodeToString(res))
                    else CliResult.ok(BiliCliFormatters.formatSearchOutput(res))
                },
                onFailure = { mapApiError(it, "Failed to search videos") },
            )
        }
    }

    private suspend fun handleRecommend(args: List<String>, context: ConnectorExecutionContext): CliResult {
        val parsed = ParsedCliArgs.parse(
            args = args,
            valueFlags = setOf("page", "limit"),
            shortAliases = mapOf("p" to "page", "n" to "limit"),
            booleanFlags = setOf("help", "h", "json"),
        ).getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, "${it.message}\nUsage: $USAGE_RECOMMEND") }

        if (parsed.wantsHelp) return CliResult.ok("Usage: $USAGE_RECOMMEND\n  --json  Return JSON array [{bvid, aid, title, author, mid, duration, play, pubdate}]")
        if (!context.hasPermission(PERM_RECOMMEND)) return denyPermission(PERM_RECOMMEND)

        val page = parsed.intFlag("page", default = 1, min = 1, max = 20)
            .getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, it.message.orEmpty()) }
        val limit = parsed.intFlag("limit", default = 15, min = 1, max = 30)
            .getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, it.message.orEmpty()) }

        return apiClient.getRecommendVideos(page, limit, context.readCookie(), context.defaultUserAgent).fold(
            onSuccess = { items ->
                if (parsed.wantsJson) CliResult.ok(CoreJson.Pretty.encodeToString(items))
                else if (items.isEmpty()) CliResult.ok("暂未获取到推荐视频。")
                else CliResult.ok(
                    BiliCliFormatters.formatVideoListOutput(
                        header = "首页推荐（第 $page 页，共 ${items.size} 条）",
                        items = items,
                        nextHint = "bili recommend --page ${page + 1}",
                    )
                )
            },
            onFailure = { mapApiError(it, "Failed to fetch recommended videos") },
        )
    }

    private suspend fun handlePopular(args: List<String>, context: ConnectorExecutionContext): CliResult {
        val parsed = ParsedCliArgs.parse(
            args = args,
            valueFlags = setOf("page", "limit"),
            shortAliases = mapOf("p" to "page", "n" to "limit"),
            booleanFlags = setOf("help", "h", "json"),
        ).getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, "${it.message}\nUsage: $USAGE_POPULAR") }

        if (parsed.wantsHelp) return CliResult.ok("Usage: $USAGE_POPULAR\n  --json  Return JSON array [{bvid, aid, title, author, mid, duration, play, pubdate}]")
        if (!context.hasPermission(PERM_POPULAR)) return denyPermission(PERM_POPULAR)

        val page = parsed.intFlag("page", default = 1, min = 1, max = 20)
            .getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, it.message.orEmpty()) }
        val limit = parsed.intFlag("limit", default = 15, min = 1, max = 50)
            .getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, it.message.orEmpty()) }

        return apiClient.getPopularVideos(page, limit, context.readCookie(), context.defaultUserAgent).fold(
            onSuccess = { items ->
                if (parsed.wantsJson) CliResult.ok(CoreJson.Pretty.encodeToString(items))
                else CliResult.ok(BiliCliFormatters.formatVideoListOutput("综合热门（第 $page 页，共 ${items.size} 条）", items, "bili popular --page ${page + 1}"))
            },
            onFailure = { mapApiError(it, "Failed to fetch popular videos") },
        )
    }

    private suspend fun handleVideo(args: List<String>, context: ConnectorExecutionContext): CliResult {
        if (args.isEmpty() || args.first() == "-h" || args.first() == "--help" || args.first() == "help") {
            return CliResult.ok(formatVideoHelp(context))
        }
        return when (val action = args.first().lowercase()) {
            "info" -> handleVideoInfo(args.drop(1), context)
            "related", "rcmd" -> handleVideoRelated(args.drop(1), context)
            "subtitle", "sub" -> handleVideoSubtitle(args.drop(1), context)
            "comments", "comment" -> handleVideoComments(args.drop(1), context)
            "danmaku", "dm" -> handleVideoDanmaku(args.drop(1), context)
            else -> {
                val hint = suggestClosestCommand(action, listOf("info", "related", "subtitle", "comments", "danmaku"))
                val suggestion = if (hint != null) " Did you mean: $hint?" else ""
                CliResult.error(CliErrorCode.UNKNOWN_COMMAND, "Unknown subcommand \"bili video $action\".$suggestion\nRun `bili video -h` for help.")
            }
        }
    }

    private suspend fun handleVideoRelated(args: List<String>, context: ConnectorExecutionContext): CliResult {
        val parsed = ParsedCliArgs.parse(
            args = args,
            valueFlags = setOf("limit"),
            shortAliases = mapOf("n" to "limit"),
            booleanFlags = setOf("help", "h", "json"),
        ).getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, "${it.message}\nUsage: $USAGE_VIDEO_RELATED") }
        if (parsed.wantsHelp) return CliResult.ok("Usage: $USAGE_VIDEO_RELATED\n  --json  Return JSON array [{bvid, aid, title, author, mid, duration, play, pubdate}]")
        if (!context.hasPermission(PERM_RECOMMEND)) return denyPermission(PERM_RECOMMEND)
        val target = parsed.positionals.firstOrNull()?.trim().orEmpty()
        if (target.isEmpty()) return CliResult.error(CliErrorCode.INVALID_ARGS, "Missing video identifier.\nUsage: $USAGE_VIDEO_RELATED")

        val limit = parsed.intFlag("limit", default = 10, min = 1, max = 30)
            .getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, it.message.orEmpty()) }

        return apiClient.getRelatedVideos(target, limit, context.readCookie(), context.defaultUserAgent).fold(
            onSuccess = { (ref, items) ->
                if (parsed.wantsJson) CliResult.ok(CoreJson.Pretty.encodeToString(items))
                else if (items.isEmpty()) CliResult.ok("未找到相关推荐视频。")
                else {
                    val label = when (ref) {
                        is BiliVideoRef.Bvid -> ref.bvid
                        is BiliVideoRef.Aid -> "av${ref.aid}"
                        is BiliVideoRef.ShortUrl -> ref.url
                    }
                    CliResult.ok(
                        BiliCliFormatters.formatVideoListOutput(
                            header = "视频 $label 的相关推荐（共 ${items.size} 条）",
                            items = items,
                            nextHint = "bili recommend",
                        )
                    )
                }
            },
            onFailure = { mapApiError(it, "Failed to fetch related videos") },
        )
    }

    private suspend fun handleVideoInfo(args: List<String>, context: ConnectorExecutionContext): CliResult {
        val parsed = ParsedCliArgs.parse(args, emptySet(), booleanFlags = setOf("help", "h", "json"))
            .getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, "${it.message}\nUsage: $USAGE_VIDEO_INFO") }
        if (parsed.wantsHelp) return CliResult.ok(HELP_VIDEO_INFO)
        if (!context.hasPermission(PERM_VIDEO_INFO)) return denyPermission(PERM_VIDEO_INFO)
        val target = parsed.positionals.firstOrNull()?.trim().orEmpty()
        if (target.isEmpty()) return CliResult.error(CliErrorCode.INVALID_ARGS, "Missing video identifier.\nUsage: $USAGE_VIDEO_INFO")

        return apiClient.getVideoInfo(target, context.readCookie(), context.defaultUserAgent).fold(
            onSuccess = { info ->
                if (parsed.wantsJson) CliResult.ok(CoreJson.Pretty.encodeToString(info))
                else CliResult.ok(BiliCliFormatters.formatVideoInfoOutput(info))
            },
            onFailure = { mapApiError(it, "Failed to fetch video info") },
        )
    }

    private suspend fun handleVideoSubtitle(args: List<String>, context: ConnectorExecutionContext): CliResult {
        val parsed = ParsedCliArgs.parse(
            args = args,
            valueFlags = setOf("part", "lang", "offset", "limit"),
            shortAliases = mapOf("p" to "part", "l" to "lang", "n" to "limit", "o" to "offset"),
            booleanFlags = setOf("help", "h", "json", "timestamps", "ts"),
        ).getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, "${it.message}\nUsage: $USAGE_VIDEO_SUBTITLE") }
        if (parsed.wantsHelp) return CliResult.ok(HELP_VIDEO_SUBTITLE)
        if (!context.hasPermission(PERM_VIDEO_SUBTITLE)) return denyPermission(PERM_VIDEO_SUBTITLE)
        val target = parsed.positionals.firstOrNull()?.trim().orEmpty()
        if (target.isEmpty()) return CliResult.error(CliErrorCode.INVALID_ARGS, "Missing video identifier.\nUsage: $USAGE_VIDEO_SUBTITLE")

        val part = parsed.intFlag("part", default = 1, min = 1, max = 999)
            .getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, it.message.orEmpty()) }
        val offset = parsed.intFlag("offset", default = 0, min = 0)
            .getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, it.message.orEmpty()) }
        val limit = parsed.intFlag("limit", default = 4000, min = 100, max = 20_000)
            .getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, it.message.orEmpty()) }
        val lang = parsed.stringFlag("lang")
        val withTimestamps = parsed.hasFlag("timestamps", "ts")

        return apiClient.getVideoSubtitles(target, part, lang, context.readCookie(), context.defaultUserAgent).fold(
            onSuccess = { sub ->
                if (parsed.wantsJson) CliResult.ok(CoreJson.Pretty.encodeToString(sub))
                else CliResult.ok(BiliCliFormatters.formatSubtitleOutput(sub, offset, limit, withTimestamps))
            },
            onFailure = { mapApiError(it, "Failed to fetch subtitles") },
        )
    }

    private suspend fun handleVideoComments(args: List<String>, context: ConnectorExecutionContext): CliResult {
        val parsed = ParsedCliArgs.parse(
            args = args,
            valueFlags = setOf("sort", "page", "limit"),
            shortAliases = mapOf("s" to "sort", "p" to "page", "n" to "limit"),
            booleanFlags = setOf("help", "h", "json"),
        ).getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, "${it.message}\nUsage: $USAGE_VIDEO_COMMENTS") }
        if (parsed.wantsHelp) return CliResult.ok("Usage: $USAGE_VIDEO_COMMENTS\n  --json  Return {bvid, title, page, totalCount, sort, items: [{rpid, author, mid, message, like, replyCount, topReplies}]}")
        if (!context.hasPermission(PERM_VIDEO_COMMENTS)) return denyPermission(PERM_VIDEO_COMMENTS)
        val target = parsed.positionals.firstOrNull()?.trim().orEmpty()
        if (target.isEmpty()) return CliResult.error(CliErrorCode.INVALID_ARGS, "Missing video identifier.\nUsage: $USAGE_VIDEO_COMMENTS")

        val sort = parsed.stringFlag("sort") ?: "hot"
        val page = parsed.intFlag("page", default = 1, min = 1, max = 50)
            .getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, it.message.orEmpty()) }
        val limit = parsed.intFlag("limit", default = 15, min = 1, max = 20)
            .getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, it.message.orEmpty()) }

        return apiClient.getVideoComments(target, sort, page, limit, context.readCookie(), context.defaultUserAgent).fold(
            onSuccess = { res ->
                if (parsed.wantsJson) CliResult.ok(CoreJson.Pretty.encodeToString(res))
                else CliResult.ok(BiliCliFormatters.formatCommentsOutput(res))
            },
            onFailure = { mapApiError(it, "Failed to fetch comments") },
        )
    }

    private suspend fun handleVideoDanmaku(args: List<String>, context: ConnectorExecutionContext): CliResult {
        val parsed = ParsedCliArgs.parse(
            args = args,
            valueFlags = setOf("part", "limit"),
            shortAliases = mapOf("p" to "part", "n" to "limit"),
            booleanFlags = setOf("help", "h", "json"),
        ).getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, "${it.message}\nUsage: $USAGE_VIDEO_DANMAKU") }
        if (parsed.wantsHelp) return CliResult.ok("Usage: $USAGE_VIDEO_DANMAKU\n  --json  Return {bvid, title, part, totalCount, items: [{timeSec, text}]}")
        if (!context.hasPermission(PERM_VIDEO_DANMAKU)) return denyPermission(PERM_VIDEO_DANMAKU)
        val target = parsed.positionals.firstOrNull()?.trim().orEmpty()
        if (target.isEmpty()) return CliResult.error(CliErrorCode.INVALID_ARGS, "Missing video identifier.\nUsage: $USAGE_VIDEO_DANMAKU")

        val part = parsed.intFlag("part", default = 1, min = 1, max = 999)
            .getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, it.message.orEmpty()) }
        val limit = parsed.intFlag("limit", default = 80, min = 1, max = 300)
            .getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, it.message.orEmpty()) }

        return apiClient.getVideoDanmaku(target, part, limit, context.readCookie(), context.defaultUserAgent).fold(
            onSuccess = { res ->
                if (parsed.wantsJson) CliResult.ok(CoreJson.Pretty.encodeToString(res))
                else CliResult.ok(BiliCliFormatters.formatDanmakuOutput(res))
            },
            onFailure = { mapApiError(it, "Failed to fetch danmaku") },
        )
    }

    private suspend fun handleUser(args: List<String>, context: ConnectorExecutionContext): CliResult {
        if (args.isEmpty() || args.first() == "-h" || args.first() == "--help" || args.first() == "help") {
            return CliResult.ok(formatUserHelp(context))
        }
        return when (val action = args.first().lowercase()) {
            "followings" -> followingsCommand.execute(listOf("user", "followings") + args.drop(1), context)
            "info" -> handleUserInfo(args.drop(1), context)
            "videos", "video" -> handleUserVideos(args.drop(1), context)
            "search" -> handleUserSearch(args.drop(1), context)
            "dynamics", "dynamic", "dyn" -> handleUserDynamics(args.drop(1), context)
            else -> {
                val hint = suggestClosestCommand(action, listOf("info", "videos", "search", "dynamics", "followings"))
                val suggestion = if (hint != null) " Did you mean: $hint?" else ""
                CliResult.error(CliErrorCode.UNKNOWN_COMMAND, "Unknown subcommand \"bili user $action\".$suggestion\nRun `bili user -h` for help.")
            }
        }
    }

    private suspend fun handleUserInfo(args: List<String>, context: ConnectorExecutionContext): CliResult {
        val parsed = ParsedCliArgs.parse(args, emptySet(), booleanFlags = setOf("help", "h", "json"))
            .getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, "${it.message}\nUsage: $USAGE_USER_INFO") }
        if (parsed.wantsHelp) return CliResult.ok("Usage: $USAGE_USER_INFO\n  --json  Return {mid, name, sign, level, follower, following, archiveCount, officialTitle}")
        if (!context.hasPermission(PERM_USER_INFO)) return denyPermission(PERM_USER_INFO)
        val target = parsed.positionals.firstOrNull()?.trim().orEmpty()
        if (target.isEmpty()) return CliResult.error(CliErrorCode.INVALID_ARGS, "Missing creator UID or profile URL.\nUsage: $USAGE_USER_INFO")

        return apiClient.getUserInfo(target, context.readCookie(), context.defaultUserAgent).fold(
            onSuccess = { u ->
                if (parsed.wantsJson) CliResult.ok(CoreJson.Pretty.encodeToString(u))
                else CliResult.ok(buildString {
                    appendLine("UP主：${u.name} (mid:${u.mid}) | Lv${u.level}")
                    if (u.officialTitle.isNotBlank()) appendLine("认证：${u.officialTitle}")
                    appendLine("粉丝：${BiliCliFormatters.formatCount(u.follower)} | 关注：${BiliCliFormatters.formatCount(u.following)}" + if (u.archiveCount > 0) " | 投稿：${u.archiveCount}" else "")
                    if (u.sign.isNotBlank()) appendLine("签名：${u.sign}")
                    append("提示：查看投稿 -> bili user videos ${u.mid}")
                })
            },
            onFailure = { mapApiError(it, "Failed to fetch creator info") },
        )
    }

    private suspend fun handleUserVideos(args: List<String>, context: ConnectorExecutionContext): CliResult {
        val parsed = ParsedCliArgs.parse(
            args = args,
            valueFlags = setOf("page", "limit", "sort", "keyword"),
            shortAliases = mapOf("p" to "page", "n" to "limit", "s" to "sort", "k" to "keyword"),
            booleanFlags = setOf("help", "h", "json"),
        ).getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, "${it.message}\nUsage: $USAGE_USER_VIDEOS") }
        if (parsed.wantsHelp) return CliResult.ok("Usage: $USAGE_USER_VIDEOS\n  --keyword, -k  Filter creator videos by keyword\n  --json         Return {mid, page, totalCount, keyword, items: [{bvid, title, length, play, comment, created}]}")
        if (!context.hasPermission(PERM_USER_VIDEOS)) return denyPermission(PERM_USER_VIDEOS)
        val target = parsed.positionals.firstOrNull()?.trim().orEmpty()
        if (target.isEmpty()) return CliResult.error(CliErrorCode.INVALID_ARGS, "Missing creator UID or profile URL.\nUsage: $USAGE_USER_VIDEOS")

        val page = parsed.intFlag("page", default = 1, min = 1, max = 50)
            .getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, it.message.orEmpty()) }
        val limit = parsed.intFlag("limit", default = 10, min = 1, max = 30)
            .getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, it.message.orEmpty()) }
        val sort = parsed.stringFlag("sort") ?: "pubdate"
        val keyword = parsed.stringFlag("keyword")

        return apiClient.getUserVideos(target, page, limit, sort, context.readCookie(), context.defaultUserAgent, keyword = keyword).fold(
            onSuccess = { res ->
                if (parsed.wantsJson) CliResult.ok(CoreJson.Pretty.encodeToString(res))
                else CliResult.ok(BiliCliFormatters.formatUserVideosOutput(res))
            },
            onFailure = { mapApiError(it, "Failed to fetch creator videos") },
        )
    }

    private suspend fun handleUserSearch(args: List<String>, context: ConnectorExecutionContext): CliResult {
        val parsed = ParsedCliArgs.parse(
            args = args,
            valueFlags = setOf("page", "limit", "sort"),
            shortAliases = mapOf("p" to "page", "n" to "limit", "s" to "sort"),
            booleanFlags = setOf("help", "h", "json"),
        ).getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, "${it.message}\nUsage: $USAGE_USER_SEARCH") }
        if (parsed.wantsHelp) return CliResult.ok("Usage: $USAGE_USER_SEARCH\n  --json  Return {mid, page, totalCount, keyword, items: [{bvid, title, length, play, comment, created}]}")
        if (!context.hasPermission(PERM_USER_VIDEOS)) return denyPermission(PERM_USER_VIDEOS)
        val target = parsed.positionals.firstOrNull()?.trim().orEmpty()
        val query = parsed.positionals.drop(1).joinToString(" ").trim()
        if (target.isEmpty() || query.isEmpty()) {
            return CliResult.error(CliErrorCode.INVALID_ARGS, "Missing creator identifier or search query.\nUsage: $USAGE_USER_SEARCH")
        }

        val page = parsed.intFlag("page", default = 1, min = 1, max = 50)
            .getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, it.message.orEmpty()) }
        val limit = parsed.intFlag("limit", default = 10, min = 1, max = 30)
            .getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, it.message.orEmpty()) }
        val sort = parsed.stringFlag("sort") ?: "pubdate"

        return apiClient.getUserVideos(target, page, limit, sort, context.readCookie(), context.defaultUserAgent, keyword = query).fold(
            onSuccess = { res ->
                if (parsed.wantsJson) CliResult.ok(CoreJson.Pretty.encodeToString(res))
                else CliResult.ok(BiliCliFormatters.formatUserVideosOutput(res))
            },
            onFailure = { mapApiError(it, "Failed to search creator videos") },
        )
    }

    private suspend fun handleUserDynamics(args: List<String>, context: ConnectorExecutionContext): CliResult {
        val parsed = ParsedCliArgs.parse(
            args = args,
            valueFlags = setOf("offset", "limit", "since", "until", "keyword", "type", "max-pages"),
            shortAliases = mapOf("o" to "offset", "n" to "limit", "k" to "keyword", "t" to "type"),
            booleanFlags = setOf("help", "h", "json"),
        ).getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, "${it.message}\nUsage: $USAGE_USER_DYNAMICS") }
        if (parsed.wantsHelp) return CliResult.ok(HELP_USER_DYNAMICS)
        if (!context.hasPermission(PERM_USER_DYNAMICS)) return denyPermission(PERM_USER_DYNAMICS)
        val target = parsed.positionals.firstOrNull()?.trim().orEmpty()
        if (target.isEmpty()) return CliResult.error(CliErrorCode.INVALID_ARGS, "Missing creator UID or profile URL.\nUsage: $USAGE_USER_DYNAMICS")

        val offset = parsed.stringFlag("offset").orEmpty()
        val limit = parsed.intFlag("limit", default = 10, min = 1, max = 20)
            .getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, it.message.orEmpty()) }
        val scanParams = parseCursorScanParams(parsed, supportsType = true)
            .getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, "${it.message}\nUsage: $USAGE_USER_DYNAMICS") }

        val cookie = context.readCookie()
        val ua = context.defaultUserAgent
        val result = if (!scanParams.hasFilter && scanParams.maxPages <= 1) {
            apiClient.getUserDynamics(target, offset, limit, cookie, ua)
        } else {
            val mid = BiliUserIdParser.parse(target)
                ?: return CliResult.error(CliErrorCode.INVALID_ARGS, "Unrecognized creator identifier \"$target\".")
            val kwLower = scanParams.keyword.lowercase()
            scanCursorStream(
                initialCursor = offset,
                limit = limit,
                params = scanParams,
                timestampSecOf = { it.pubTs.takeIf { ts -> ts > 0L } },
                isPinnedOf = { it.isTop },
                matchesExtra = { item ->
                    val typeOk = scanParams.typeFilter.isEmpty() || matchesDynamicType(item, scanParams.typeFilter)
                    typeOk && dynamicMatchesKeyword(item, kwLower)
                },
                fetchPage = { cursor ->
                    apiClient.getUserDynamics(mid.toString(), cursor, 20, cookie, ua).map { page ->
                        CursorScanBatch(items = page.items, nextCursor = page.offset, hasMore = page.hasMore)
                    }
                },
            ).map { out ->
                BiliDynamicFeedResult(
                    mid = mid,
                    offset = out.nextCursor.orEmpty(),
                    hasMore = out.hasMore,
                    items = out.items,
                    pagesScanned = out.pagesScanned,
                    scannedCount = out.scannedCount,
                    hitScanLimit = out.hitScanLimit,
                )
            }
        }

        return result.fold(
            onSuccess = { res ->
                if (parsed.wantsJson) CliResult.ok(CoreJson.Pretty.encodeToString(res))
                else CliResult.ok(BiliCliFormatters.formatUserDynamicsOutput(res))
            },
            onFailure = { mapApiError(it, "Failed to fetch creator dynamics") },
        )
    }

    private fun matchesDynamicType(item: BiliDynamicItem, filter: String): Boolean = when (filter) {
        "all" -> true
        "word", "text" -> item.type == "DYNAMIC_TYPE_WORD"
        "draw", "image", "pic", "opus" -> item.type == "DYNAMIC_TYPE_DRAW" || item.images.isNotEmpty()
        "av", "video" -> item.type == "DYNAMIC_TYPE_AV"
        "pgc", "bangumi" -> item.type == "DYNAMIC_TYPE_PGC" || item.type == "DYNAMIC_TYPE_PGC_UNION"
        "forward", "repost" -> item.type == "DYNAMIC_TYPE_FORWARD"
        "article" -> item.type == "DYNAMIC_TYPE_ARTICLE"
        else -> item.type.contains(filter, ignoreCase = true) || item.typeLabel.contains(filter)
    }

    private fun dynamicMatchesKeyword(item: BiliDynamicItem, kwLower: String): Boolean =
        kwLower.isEmpty() ||
            item.authorName.lowercase().contains(kwLower) ||
            item.text.lowercase().contains(kwLower) ||
            item.title.lowercase().contains(kwLower) ||
            item.videoTitle.lowercase().contains(kwLower) ||
            item.articleTitle.lowercase().contains(kwLower) ||
            (item.origin?.let { o ->
                o.authorName.lowercase().contains(kwLower) ||
                    o.text.lowercase().contains(kwLower) ||
                    o.title.lowercase().contains(kwLower) ||
                    o.videoTitle.lowercase().contains(kwLower)
            } == true)

    private suspend fun handleDynamic(args: List<String>, context: ConnectorExecutionContext): CliResult {
        if (args.isEmpty() || args.first() == "-h" || args.first() == "--help" || args.first() == "help") {
            return CliResult.ok(formatDynamicHelp(context))
        }
        val firstLower = args.first().lowercase()
        val tail = if (firstLower == "detail" || firstLower == "info" || firstLower == "show") args.drop(1) else args
        val parsed = ParsedCliArgs.parse(tail, emptySet(), booleanFlags = setOf("help", "h", "json"))
            .getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, "${it.message}\nUsage: $USAGE_DYNAMIC_DETAIL") }
        if (parsed.wantsHelp) return CliResult.ok("Usage: $USAGE_DYNAMIC_DETAIL\n  Accepts numeric dynamic ID, t.bilibili.com/<id>, or bilibili.com/opus/<id>.\n  --json  Return full dynamic item including images: [{url, width, height}] and origin")
        if (!context.hasPermission(PERM_USER_DYNAMICS)) return denyPermission(PERM_USER_DYNAMICS)
        val target = parsed.positionals.firstOrNull()?.trim().orEmpty()
        if (target.isEmpty()) return CliResult.error(CliErrorCode.INVALID_ARGS, "Missing dynamic ID or URL.\nUsage: $USAGE_DYNAMIC_DETAIL")

        return apiClient.getDynamicDetail(target, context.readCookie(), context.defaultUserAgent).fold(
            onSuccess = { item ->
                if (parsed.wantsJson) CliResult.ok(CoreJson.Pretty.encodeToString(item))
                else CliResult.ok(BiliCliFormatters.formatDynamicDetailOutput(item))
            },
            onFailure = { mapApiError(it, "Failed to fetch dynamic detail") },
        )
    }

    private suspend fun handleMe(args: List<String>, context: ConnectorExecutionContext): CliResult {
        if (args.isEmpty() || args.first() == "-h" || args.first() == "--help" || args.first() == "help") {
            return CliResult.ok(formatMeHelp(context))
        }
        return when (val action = args.first().lowercase()) {
            "info" -> handleMeInfo(args.drop(1), context)
            "timeline", "following", "dynamics", "dyn" -> handleMeTimeline(args.drop(1), context)
            "history" -> handleMeHistory(args.drop(1), context)
            "favorites", "fav", "favs" -> handleMeFavorites(args.drop(1), context)
            else -> {
                val hint = suggestClosestCommand(action, listOf("info", "timeline", "history", "favorites"))
                val suggestion = if (hint != null) " Did you mean: $hint?" else ""
                CliResult.error(CliErrorCode.UNKNOWN_COMMAND, "Unknown subcommand \"bili me $action\".$suggestion\nRun `bili me -h` for help.")
            }
        }
    }

    private suspend fun handleMeTimeline(args: List<String>, context: ConnectorExecutionContext): CliResult {
        val parsed = ParsedCliArgs.parse(
            args = args,
            valueFlags = setOf("type", "offset", "limit", "since", "until", "keyword", "max-pages"),
            shortAliases = mapOf("t" to "type", "o" to "offset", "n" to "limit", "k" to "keyword"),
            booleanFlags = setOf("help", "h", "json"),
        ).getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, "${it.message}\nUsage: $USAGE_ME_TIMELINE") }
        if (parsed.wantsHelp) return CliResult.ok(HELP_ME_TIMELINE)
        if (!context.hasPermission(PERM_ME_TIMELINE)) return denyPermission(PERM_ME_TIMELINE)
        val cookie = context.readCookie()
            ?: return CliResult.error(CliErrorCode.AUTH_REQUIRED, "Bilibili sign-in is required to view the following timeline. Ask the user to sign in under Settings -> Tools -> Connectors -> Bilibili.")

        val offset = parsed.stringFlag("offset").orEmpty()
        val limit = parsed.intFlag("limit", default = 10, min = 1, max = 20)
            .getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, it.message.orEmpty()) }
        val scanParams = parseCursorScanParams(parsed, supportsType = true)
            .getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, "${it.message}\nUsage: $USAGE_ME_TIMELINE") }

        val rawType = scanParams.typeFilter
        val upstreamType = when (rawType) {
            "video", "av" -> "video"
            "pgc", "bangumi" -> "pgc"
            "article" -> "article"
            else -> "all"
        }
        val needsClientTypeFilter = rawType.isNotEmpty() && rawType != "all" && upstreamType == "all"
        val hasClientFilter = scanParams.sinceSec != null || scanParams.untilSec != null || scanParams.keyword.isNotEmpty() || needsClientTypeFilter
        val effectiveMaxPages = if (parsed.stringFlag("max-pages") != null) scanParams.maxPages else if (hasClientFilter) DEFAULT_FILTERED_SCAN_PAGES else 1

        val ua = context.defaultUserAgent
        val result = if (!hasClientFilter && effectiveMaxPages <= 1) {
            apiClient.getFollowingTimeline(upstreamType, offset, limit, cookie, ua)
        } else {
            val kwLower = scanParams.keyword.lowercase()
            val effectiveParams = scanParams.copy(maxPages = effectiveMaxPages)
            scanCursorStream(
                initialCursor = offset,
                limit = limit,
                params = effectiveParams,
                timestampSecOf = { it.pubTs.takeIf { ts -> ts > 0L } },
                isPinnedOf = { it.isTop },
                matchesExtra = { item ->
                    val typeOk = !needsClientTypeFilter || matchesDynamicType(item, rawType)
                    typeOk && dynamicMatchesKeyword(item, kwLower)
                },
                fetchPage = { cursor ->
                    apiClient.getFollowingTimeline(upstreamType, cursor, 20, cookie, ua).map { page ->
                        CursorScanBatch(items = page.items, nextCursor = page.offset, hasMore = page.hasMore)
                    }
                },
            ).map { out ->
                BiliFollowingTimelineResult(
                    type = rawType.ifEmpty { upstreamType },
                    offset = out.nextCursor.orEmpty(),
                    hasMore = out.hasMore,
                    items = out.items,
                    pagesScanned = out.pagesScanned,
                    scannedCount = out.scannedCount,
                    hitScanLimit = out.hitScanLimit,
                )
            }
        }

        return result.fold(
            onSuccess = { res ->
                if (parsed.wantsJson) CliResult.ok(CoreJson.Pretty.encodeToString(res))
                else CliResult.ok(BiliCliFormatters.formatFollowingTimelineOutput(res))
            },
            onFailure = { mapApiError(it, "Failed to fetch following timeline") },
        )
    }

    private suspend fun handleMeInfo(args: List<String>, context: ConnectorExecutionContext): CliResult {
        val parsed = ParsedCliArgs.parse(args, emptySet(), booleanFlags = setOf("help", "h", "json"))
            .getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, it.message.orEmpty()) }
        if (parsed.wantsHelp) return CliResult.ok("Usage: bili me info [--json]")
        if (!context.hasPermission(PERM_ME_INFO)) return denyPermission(PERM_ME_INFO)
        val cookie = context.readCookie()
            ?: return CliResult.error(CliErrorCode.AUTH_REQUIRED, "Bilibili sign-in is required to view account info. Ask the user to sign in under Settings -> Tools -> Connectors -> Bilibili.")

        return apiClient.fetchNavInfo(cookie, context.defaultUserAgent).fold(
            onSuccess = { nav ->
                if (!nav.isLogin) {
                    CliResult.error(CliErrorCode.AUTH_REQUIRED, "Bilibili session expired; ask the user to sign in again.")
                } else if (parsed.wantsJson) {
                    CliResult.ok(CoreJson.Pretty.encodeToString(nav))
                } else {
                    CliResult.ok(buildString {
                        appendLine("账号：${nav.uname.orEmpty()} (UID: ${nav.mid ?: 0})")
                        nav.level?.let { appendLine("等级：Lv$it") }
                        nav.money?.let { appendLine("硬币：$it") }
                        nav.vipLabel?.let { append("会员：$it") }
                    }.trimEnd())
                }
            },
            onFailure = { mapApiError(it, "Failed to fetch account info") },
        )
    }

    private suspend fun handleMeHistory(args: List<String>, context: ConnectorExecutionContext): CliResult {
        val parsed = ParsedCliArgs.parse(
            args = args,
            valueFlags = setOf("limit"),
            shortAliases = mapOf("n" to "limit"),
            booleanFlags = setOf("help", "h", "json"),
        ).getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, it.message.orEmpty()) }
        if (parsed.wantsHelp) return CliResult.ok("Usage: bili me history [--limit 20] [--json]\n  --json  Return JSON array [{bvid, title, author, progressSec, durationSec, viewAt}]")
        if (!context.hasPermission(PERM_ME_HISTORY)) return denyPermission(PERM_ME_HISTORY)
        val limit = parsed.intFlag("limit", default = 15, min = 1, max = 30)
            .getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, it.message.orEmpty()) }

        return apiClient.getHistory(limit, context.readCookie(), context.defaultUserAgent).fold(
            onSuccess = { items ->
                if (parsed.wantsJson) CliResult.ok(CoreJson.Pretty.encodeToString(items))
                else if (items.isEmpty()) CliResult.ok("暂无观看历史记录。")
                else CliResult.ok(buildString {
                    appendLine("最近观看历史（${items.size} 条）：")
                    items.forEachIndexed { idx, h ->
                        val prog = if (h.progressSec < 0) "已看完" else "${BiliCliFormatters.formatDurationSec(h.progressSec)}/${BiliCliFormatters.formatDurationSec(h.durationSec)}"
                        appendLine("${idx + 1}. [${h.bvid}] ${h.title} | UP: ${h.author} | $prog | ${BiliCliFormatters.formatUnixDate(h.viewAt)}")
                    }
                    append("提示：查看详情 -> bili video info <BV号>")
                })
            },
            onFailure = { mapApiError(it, "Failed to fetch watch history") },
        )
    }

    private suspend fun handleMeFavorites(args: List<String>, context: ConnectorExecutionContext): CliResult {
        val parsed = ParsedCliArgs.parse(
            args = args,
            valueFlags = setOf("page", "limit"),
            shortAliases = mapOf("p" to "page", "n" to "limit"),
            booleanFlags = setOf("help", "h", "json"),
        ).getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, it.message.orEmpty()) }
        if (parsed.wantsHelp) return CliResult.ok("Usage: bili me favorites [folder_id] [--page 1] [--limit 20] [--json]\n  --json  Without folder_id returns [{id, title, mediaCount}]; with folder_id returns {folderTitle, folderId, page, totalCount, items: [{bvid, title, upperName, durationSec, play}]}")
        if (!context.hasPermission(PERM_ME_FAVORITES)) return denyPermission(PERM_ME_FAVORITES)

        val folderIdArg = parsed.positionals.firstOrNull()?.trim()
        if (folderIdArg.isNullOrEmpty()) {
            return apiClient.getFavoriteFolders(context.readCookie(), context.defaultUserAgent).fold(
                onSuccess = { folders ->
                    if (parsed.wantsJson) CliResult.ok(CoreJson.Pretty.encodeToString(folders))
                    else if (folders.isEmpty()) CliResult.ok("暂无创建的收藏夹。")
                    else CliResult.ok(buildString {
                        appendLine("收藏夹列表（共 ${folders.size} 个）：")
                        folders.forEachIndexed { idx, f ->
                            appendLine("${idx + 1}. [id:${f.id}] ${f.title}（${f.mediaCount} 个内容）")
                        }
                        append("提示：查看某收藏夹内容 -> bili me favorites <folder_id>")
                    })
                },
                onFailure = { mapApiError(it, "Failed to fetch favorite folders") },
            )
        }

        val folderId = folderIdArg.removePrefix("ml").removePrefix("id:").toLongOrNull()
            ?: return CliResult.error(CliErrorCode.INVALID_ARGS, "Unrecognized favorite folder ID \"$folderIdArg\".")
        val page = parsed.intFlag("page", default = 1, min = 1, max = 50)
            .getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, it.message.orEmpty()) }
        val limit = parsed.intFlag("limit", default = 15, min = 1, max = 20)
            .getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, it.message.orEmpty()) }

        return apiClient.getFavoriteItems(folderId, page, limit, context.readCookie(), context.defaultUserAgent).fold(
            onSuccess = { res ->
                if (parsed.wantsJson) CliResult.ok(CoreJson.Pretty.encodeToString(res))
                else CliResult.ok(buildString {
                    appendLine("收藏夹「${res.folderTitle}」（id:${res.folderId}，第 ${res.page} 页，共 ${res.totalCount} 条）：")
                    res.items.forEachIndexed { idx, item ->
                        appendLine("${idx + 1}. [${item.bvid}] ${item.title} | UP: ${item.upperName} | ${BiliCliFormatters.formatDurationSec(item.durationSec)} | ${BiliCliFormatters.formatCount(item.play)}播放")
                    }
                    if (res.items.isNotEmpty()) {
                        append("提示：查看详情 -> bili video info <BV号>；翻页 -> --page ${res.page + 1}")
                    }
                })
            },
            onFailure = { mapApiError(it, "Failed to fetch favorite folder items") },
        )
    }

    private fun denyPermission(permissionId: String): CliResult = CliResult.error(
        CliErrorCode.PERMISSION_DENIED,
        "Permission \"$permissionId\" is not granted for the Bilibili connector. Ask the user to enable it under Settings -> Tools -> Connectors -> Bilibili.",
    )

    private fun mapApiError(err: Throwable, fallback: String): CliResult {
        if (err is BiliApiException) {
            val code = when {
                err.requiresLoginHint -> CliErrorCode.AUTH_REQUIRED
                err.apiCode == -404 || err.apiCode == 62002 -> CliErrorCode.NOT_FOUND
                err.message?.startsWith("Unrecognized", ignoreCase = true) == true -> CliErrorCode.INVALID_ARGS
                else -> CliErrorCode.UPSTREAM_ERROR
            }
            return CliResult.error(code, err.message ?: fallback)
        }
        return CliResult.error(CliErrorCode.UPSTREAM_ERROR, "$fallback: ${(err.message ?: fallback).take(200)}")
    }

    private fun stateTag(context: ConnectorExecutionContext, perm: String, authNote: Boolean = false): String = when {
        !context.hasPermission(perm) -> "denied"
        authNote && !context.isLoggedIn -> "allowed, sign-in required"
        else -> "allowed"
    }

    private fun formatRootHelp(context: ConnectorExecutionContext): String {
        val auth = if (context.isLoggedIn) "signed in" else "signed out"
        return buildString {
            appendLine("bili — Bilibili connector (status: $auth)")
            appendLine()
            appendLine("Discover & search:")
            appendLine("  search           Search videos and creators [${stateTag(context, PERM_SEARCH)}]")
            appendLine("  recommend        Home recommended videos [${stateTag(context, PERM_RECOMMEND)}]")
            appendLine("  popular          Popular video feed [${stateTag(context, PERM_POPULAR)}]")
            appendLine("Video (bili video -h):")
            appendLine("  video info       Video details and parts [${stateTag(context, PERM_VIDEO_INFO)}]")
            appendLine("  video related    Related videos [${stateTag(context, PERM_RECOMMEND)}]")
            appendLine("  video subtitle   Video subtitles [${stateTag(context, PERM_VIDEO_SUBTITLE, authNote = true)}]")
            appendLine("  video comments   Video comments [${stateTag(context, PERM_VIDEO_COMMENTS)}]")
            appendLine("  video danmaku    Video danmaku [${stateTag(context, PERM_VIDEO_DANMAKU)}]")
            appendLine("Creator (bili user -h):")
            appendLine("  user info        Creator profile [${stateTag(context, PERM_USER_INFO)}]")
            appendLine("  user videos      Creator videos [${stateTag(context, PERM_USER_VIDEOS)}]")
            appendLine("  user search      Search creator videos [${stateTag(context, PERM_USER_VIDEOS)}]")
            appendLine("  user dynamics    Creator dynamics & images [${stateTag(context, PERM_USER_DYNAMICS)}]")
            appendLine("  user followings  User following list (subject to privacy) [${stateTag(context, PERM_USER_FOLLOWINGS)}]")
            appendLine("  dynamic detail   Dynamic detail & images [${stateTag(context, PERM_USER_DYNAMICS)}]")
            appendLine("Account (bili me -h):")
            appendLine("  me info          Signed-in account info [${stateTag(context, PERM_ME_INFO, authNote = true)}]")
            appendLine("  me timeline      Following timeline (dynamics/videos) [${stateTag(context, PERM_ME_TIMELINE, authNote = true)}]")
            appendLine("  me history       Watch history [${stateTag(context, PERM_ME_HISTORY, authNote = true)}]")
            appendLine("  me favorites     Favorite folders and items [${stateTag(context, PERM_ME_FAVORITES, authNote = true)}]")
            appendLine()
            append("Group usage: bili <search|recommend|popular|video|user|me> -h")
        }
    }

    private fun formatVideoHelp(context: ConnectorExecutionContext): String = buildString {
        appendLine("bili video — Video commands")
        appendLine("  info <id|url> [--json]                           [${stateTag(context, PERM_VIDEO_INFO)}] Video details, stats, and parts")
        appendLine("  related <id|url> [--limit 10] [--json]           [${stateTag(context, PERM_RECOMMEND)}] Related videos")
        appendLine("  subtitle <id|url> [flags]                        [${stateTag(context, PERM_VIDEO_SUBTITLE, true)}] Subtitle text (paginated)")
        appendLine("  comments <id|url> [--sort hot|new] [--page 1]    [${stateTag(context, PERM_VIDEO_COMMENTS)}] Comments")
        appendLine("  danmaku <id|url> [--part 1] [--limit 80]         [${stateTag(context, PERM_VIDEO_DANMAKU)}] Danmaku")
        append("Detailed flags: bili video <subcommand> -h")
    }

    private fun formatUserHelp(context: ConnectorExecutionContext): String = buildString {
        appendLine("bili user — Creator commands")
        appendLine("  info <mid|url> [--json]                          [${stateTag(context, PERM_USER_INFO)}] Creator profile and follower count")
        appendLine("  videos <mid|url> [--keyword q] [--sort pubdate]  [${stateTag(context, PERM_USER_VIDEOS)}] Creator video list")
        appendLine("  search <mid|url> \"<query>\" [--sort pubdate]      [${stateTag(context, PERM_USER_VIDEOS)}] Search creator videos")
        appendLine("  followings <mid|url> [--page 1] [--limit 10]    [${stateTag(context, PERM_USER_FOLLOWINGS)}] Following list; respects user privacy")
        append("  dynamics <mid|url> [--offset c] [--limit 10]     [${stateTag(context, PERM_USER_DYNAMICS)}] Creator dynamics and image URLs")
    }

    private fun formatDynamicHelp(context: ConnectorExecutionContext): String = buildString {
        appendLine("bili dynamic — Dynamic commands")
        append("  detail <id|url> [--json]                         [${stateTag(context, PERM_USER_DYNAMICS)}] Dynamic detail, repost origin, and image URLs")
    }

    private fun formatMeHelp(context: ConnectorExecutionContext): String = buildString {
        appendLine("bili me — Account commands (sign-in required)")
        appendLine("  info [--json]                                    [${stateTag(context, PERM_ME_INFO, true)}] Signed-in account info")
        appendLine("  timeline [--type all|video|pgc|article] [flags]  [${stateTag(context, PERM_ME_TIMELINE, true)}] Following timeline")
        appendLine("  history [--limit 15] [--json]                    [${stateTag(context, PERM_ME_HISTORY, true)}] Watch history")
        append("  favorites [folder_id] [--page 1] [--json]        [${stateTag(context, PERM_ME_FAVORITES, true)}] Favorite folders / items")
    }

    companion object {
        const val GROUP_DISCOVER = "discover"
        const val GROUP_VIDEO = "video"
        const val GROUP_USER = "user"
        const val GROUP_ME = "me"

        const val PERM_SEARCH = "search"
        const val PERM_RECOMMEND = "recommend"
        const val PERM_POPULAR = "popular"
        const val PERM_VIDEO_INFO = "video.info"
        const val PERM_VIDEO_SUBTITLE = "video.subtitle"
        const val PERM_VIDEO_COMMENTS = "video.comments"
        const val PERM_VIDEO_DANMAKU = "video.danmaku"
        const val PERM_USER_INFO = "user.info"
        const val PERM_USER_VIDEOS = "user.videos"
        const val PERM_USER_DYNAMICS = "user.dynamics"
        const val PERM_USER_FOLLOWINGS = "user.followings"
        const val PERM_ME_INFO = "me.info"
        const val PERM_ME_TIMELINE = "me.timeline"
        const val PERM_ME_HISTORY = "me.history"
        const val PERM_ME_FAVORITES = "me.favorites"

        private const val USAGE_SEARCH = "bili search \"<query>\" [--type video|user] [--page 1] [--limit 10] [--sort default|pubdate|click|dm] [--json]"
        private const val USAGE_RECOMMEND = "bili recommend [--page 1] [--limit 15] [--json]"
        private const val USAGE_POPULAR = "bili popular [--page 1] [--limit 15] [--json]"
        private const val USAGE_VIDEO_INFO = "bili video info <BV|av|url> [--json]"
        private const val USAGE_VIDEO_RELATED = "bili video related <BV|av|url> [--limit 10] [--json]"
        private const val USAGE_VIDEO_SUBTITLE = "bili video subtitle <BV|av|url> [--part 1] [--lang zh-CN] [--offset 0] [--limit 4000] [--timestamps] [--json]"
        private const val USAGE_VIDEO_COMMENTS = "bili video comments <BV|av|url> [--sort hot|new] [--page 1] [--limit 15] [--json]"
        private const val USAGE_VIDEO_DANMAKU = "bili video danmaku <BV|av|url> [--part 1] [--limit 80] [--json]"
        private const val USAGE_USER_INFO = "bili user info <UID|space_url> [--json]"
        private const val USAGE_USER_VIDEOS = "bili user videos <UID|space_url> [--keyword <query>] [--page 1] [--limit 10] [--sort pubdate|click|stow] [--json]"
        private const val USAGE_USER_SEARCH = "bili user search <UID|space_url> \"<query>\" [--page 1] [--limit 10] [--sort pubdate|click|stow] [--json]"
        private const val USAGE_USER_DYNAMICS = "bili user dynamics <UID|space_url> [--offset <cursor>] [--limit 10] [--since YYYY-MM-DD] [--until YYYY-MM-DD] [--keyword <q>] [--type word|draw|av|forward|article] [--max-pages 5] [--json]"
        private const val USAGE_DYNAMIC_DETAIL = "bili dynamic detail <dynamic_id|url> [--json]"
        private const val USAGE_ME_TIMELINE = "bili me timeline [--type all|video|pgc|article|word|draw|forward] [--offset <cursor>] [--limit 10] [--since YYYY-MM-DD] [--until YYYY-MM-DD] [--keyword <q>] [--max-pages 5] [--json]"

        private const val HELP_ME_TIMELINE = """Usage: $USAGE_ME_TIMELINE
Flags:
  --type, -t      all (default) | video | pgc | article (server-side) | word | draw | forward (client-side)
  --offset, -o    Pagination cursor returned by previous call
  --limit, -n     Max matched items to return (1-20, default 10)
  --since         Include items on/after date (YYYY-MM-DD)
  --until         Include items on/before date (YYYY-MM-DD)
  --keyword, -k   Client-side keyword filter across author/text/title/origin
  --max-pages     Scan budget in pages (1-10; default 1 unfiltered, 5 client-filtered)
  --json          Return {type, offset, hasMore, pagesScanned, scannedCount, hitScanLimit, items: [...]}"""

        private const val HELP_USER_DYNAMICS = """Usage: $USAGE_USER_DYNAMICS
Flags:
  --offset, -o    Pagination cursor returned by previous call
  --limit, -n     Max matched items to return (1-20, default 10)
  --since         Include items on/after date (YYYY-MM-DD)
  --until         Include items on/before date (YYYY-MM-DD)
  --keyword, -k   Client-side keyword filter across text/title/origin
  --type, -t      word | draw | av | forward | article
  --max-pages     Scan budget in pages (1-10; default 1 unfiltered, 5 filtered)
  --json          Return {mid, offset, hasMore, pagesScanned, scannedCount, hitScanLimit, items: [...]}"""

        private const val HELP_SEARCH = """Usage: $USAGE_SEARCH
Flags:
  --type, -t    video (default) | user
  --page, -p    Page number (default 1)
  --limit, -n   Results per page (1-30, default 10)
  --sort, -s    Video sort: default | pubdate | click | dm
  --json        Return JSON: {query, page, totalResults, items: [{bvid, title, author, mid, duration, play, pubdate} | {mid, uname, fans, videos}]}"""

        private const val HELP_VIDEO_INFO = """Usage: $USAGE_VIDEO_INFO
Accepts BV ID, av ID, bilibili.com/video/... URLs, and b23.tv short URLs.
  --json        Return JSON: {bvid, aid, title, ownerName, ownerMid, durationSec, desc, view, like, pages: [{page, cid, partTitle, durationSec}]}"""

        private const val HELP_VIDEO_SUBTITLE = """Usage: $USAGE_VIDEO_SUBTITLE
Accepts BV ID, av ID, bilibili.com/video/... URLs, and b23.tv short URLs.
  --part, -p         Part number (default 1)
  --lang, -l         Language code (e.g. zh-CN / ai-zh / en-US)
  --offset, -o       Start character offset (default 0)
  --limit, -n        Max characters per call (default 4000)
  --timestamps, --ts Include timestamps
  --json             Return JSON: {bvid, title, part, lang, availableLangs, lines: [{fromSec, toSec, content}]} (full subtitle)"""
    }
}
