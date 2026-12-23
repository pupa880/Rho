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
            id = PERM_ME_FAVORITES,
            label = "收藏夹",
            description = "查看收藏夹列表及夹内视频",
            groupId = GROUP_ME,
            groupLabel = "个人账号",
            requiresAuth = true,
        ),
    )

    override fun howItWorksText(): String = buildString {
        appendLine("B 站连接器通过统一的虚拟 CLI 工具 `run_command`（命令前缀：`bili`）按需调用 B 站接口，不会运行系统 shell。")
        appendLine()
        appendLine("命令分组：")
        appendLine("• bili search / bili recommend / bili popular（搜索、推荐与热门）")
        appendLine("• bili video info | related | subtitle | comments | danmaku")
        appendLine("• bili user info | videos | search")
        appendLine("• bili me info | history | favorites")
        appendLine()
        appendLine("模型可通过 `bili -h` 查看当前实时授权状态与参数用法；关闭某项权限后，即使模型尝试调用也会在本地被拦截。")
        append("登录态（含刷新令牌）使用 Android Keystore 在本地加密保存，并自动按 B 站风控周期续期，不会发送给模型。")
    }

    override fun quickPrompt(context: ConnectorExecutionContext): String {
        val authStatus = if (context.isLoggedIn) "signed in" else "signed out"
        val hasVideo = listOf(PERM_VIDEO_INFO, PERM_RECOMMEND, PERM_VIDEO_SUBTITLE, PERM_VIDEO_COMMENTS, PERM_VIDEO_DANMAKU)
            .any { context.hasPermission(it) }
        val hasUser = listOf(PERM_USER_INFO, PERM_USER_VIDEOS).any { context.hasPermission(it) }
        val hasMe = listOf(PERM_ME_INFO, PERM_ME_HISTORY, PERM_ME_FAVORITES).any { context.hasPermission(it) }
        val groups = buildList {
            if (context.hasPermission(PERM_SEARCH)) add("search")
            if (context.hasPermission(PERM_RECOMMEND)) add("recommend")
            if (context.hasPermission(PERM_POPULAR)) add("popular")
            if (hasVideo) add("video")
            if (hasUser) add("user")
            if (hasMe) add("me")
        }.joinToString(" | ").ifEmpty { "none" }

        val syntaxLines = buildList {
            if (context.hasPermission(PERM_SEARCH)) {
                add("""- `bili search "<query>" [--type video|user] [--page 1] [--limit 10]`""")
            }
            if (context.hasPermission(PERM_RECOMMEND)) {
                add("- `bili recommend [--page 1] [--limit 15]`")
            }
            if (context.hasPermission(PERM_POPULAR)) {
                add("- `bili popular [--page 1] [--limit 15]`")
            }
            if (hasVideo) {
                val subs = buildList {
                    if (context.hasPermission(PERM_VIDEO_INFO)) add("info")
                    if (context.hasPermission(PERM_RECOMMEND)) add("related")
                    if (context.hasPermission(PERM_VIDEO_SUBTITLE)) add("subtitle")
                    if (context.hasPermission(PERM_VIDEO_COMMENTS)) add("comments")
                    if (context.hasPermission(PERM_VIDEO_DANMAKU)) add("danmaku")
                }.joinToString("|")
                add("- `bili video $subs <BV|av|url>`")
            }
            if (hasUser) {
                val subs = buildList {
                    if (context.hasPermission(PERM_USER_INFO)) add("info")
                    if (context.hasPermission(PERM_USER_VIDEOS)) add("videos|search")
                }.joinToString("|")
                add("- `bili user $subs <UID|profile_url> [query]`")
            }
            if (hasMe) {
                val subs = buildList {
                    if (context.hasPermission(PERM_ME_INFO)) add("info")
                    if (context.hasPermission(PERM_ME_HISTORY)) add("history")
                    if (context.hasPermission(PERM_ME_FAVORITES)) add("favorites")
                }.joinToString("|")
                val suffix = if (context.hasPermission(PERM_ME_FAVORITES)) " [folder_id]" else ""
                add("- `bili me $subs$suffix`")
            }
        }

        val exampleLines = buildList {
            if (context.hasPermission(PERM_SEARCH)) {
                add("""- Search videos: `bili search "Kotlin coroutines" --limit 5`""")
            }
            if (context.hasPermission(PERM_RECOMMEND)) {
                add("- Recommended feed: `bili recommend --limit 10`")
            }
            if (context.hasPermission(PERM_POPULAR)) {
                add("- Popular feed: `bili popular --limit 10`")
            }
            if (context.hasPermission(PERM_VIDEO_INFO) || context.hasPermission(PERM_VIDEO_SUBTITLE)) {
                val videoExamples = buildList {
                    if (context.hasPermission(PERM_VIDEO_INFO)) add("`bili video info BV1xx411c7mD`")
                    if (context.hasPermission(PERM_RECOMMEND)) add("`bili video related BV1xx411c7mD`")
                    if (context.hasPermission(PERM_VIDEO_SUBTITLE)) add("`bili video subtitle BV1xx411c7mD`")
                }.joinToString(", ")
                add("- Inspect a video: $videoExamples")
            }
            if (context.hasPermission(PERM_USER_INFO) || context.hasPermission(PERM_USER_VIDEOS)) {
                val userExamples = buildList {
                    if (context.hasPermission(PERM_USER_INFO)) add("`bili user info <UID>`")
                    if (context.hasPermission(PERM_USER_VIDEOS)) add("`bili user videos <UID>`")
                    if (context.hasPermission(PERM_USER_VIDEOS)) add("""`bili user search <UID> "<query>"`""")
                }.joinToString(", ")
                add("- Inspect a creator: $userExamples")
            }
            if (context.hasPermission(PERM_ME_INFO) || context.hasPermission(PERM_ME_HISTORY) || context.hasPermission(PERM_ME_FAVORITES)) {
                val meExamples = buildList {
                    if (context.hasPermission(PERM_ME_INFO)) add("`bili me info`")
                    if (context.hasPermission(PERM_ME_HISTORY)) add("`bili me history`")
                    if (context.hasPermission(PERM_ME_FAVORITES)) add("`bili me favorites`")
                }.joinToString(", ")
                add("- Account records: $meExamples")
            }
        }

        return buildString {
            appendLine("### `bili` — Bilibili Connector")
            appendLine("**Overview**: Query Bilibili public videos, creators, and personal account records (status: $authStatus; enabled groups: $groups).")
            if (syntaxLines.isNotEmpty()) {
                appendLine("**Command syntax**:")
                syntaxLines.forEach { appendLine(it) }
            }
            if (exampleLines.isNotEmpty()) {
                appendLine("**Common examples**:")
                exampleLines.forEach { appendLine(it) }
            }
        }.trimEnd()
    }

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
            "me", "account" -> handleMe(args.drop(1), context)
            else -> {
                val hint = suggestClosestCommand(group, listOf("search", "recommend", "popular", "video", "user", "me"))
                val suggestion = if (hint != null) " 你是不是想用：$hint？" else ""
                CliResult.error(
                    CliErrorCode.UNKNOWN_COMMAND,
                    "未知命令 \"bili $group\"。$suggestion\n查看帮助：bili -h",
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
        ).getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, "${it.message}\n用法：$USAGE_SEARCH") }

        if (parsed.wantsHelp) return CliResult.ok(HELP_SEARCH)
        if (!context.hasPermission(PERM_SEARCH)) return denyPermission("搜索")

        val query = parsed.positionals.joinToString(" ").trim()
        if (query.isEmpty()) return CliResult.error(CliErrorCode.INVALID_ARGS, "缺少搜索关键词。\n用法：$USAGE_SEARCH")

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
                onFailure = { mapApiError(it, "搜索 UP 主失败") },
            )
        } else {
            val sort = parsed.stringFlag("sort") ?: "default"
            apiClient.searchVideos(query, page, limit, sort, context.readCookie(), context.defaultUserAgent).fold(
                onSuccess = { res ->
                    if (parsed.wantsJson) CliResult.ok(CoreJson.Pretty.encodeToString(res))
                    else CliResult.ok(BiliCliFormatters.formatSearchOutput(res))
                },
                onFailure = { mapApiError(it, "搜索视频失败") },
            )
        }
    }

    private suspend fun handleRecommend(args: List<String>, context: ConnectorExecutionContext): CliResult {
        val parsed = ParsedCliArgs.parse(
            args = args,
            valueFlags = setOf("page", "limit"),
            shortAliases = mapOf("p" to "page", "n" to "limit"),
            booleanFlags = setOf("help", "h", "json"),
        ).getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, "${it.message}\n用法：$USAGE_RECOMMEND") }

        if (parsed.wantsHelp) return CliResult.ok("用法：$USAGE_RECOMMEND\n  --json  返回视频数组 [{bvid, aid, title, author, mid, duration, play, pubdate}]")
        if (!context.hasPermission(PERM_RECOMMEND)) return denyPermission("推荐视频")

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
            onFailure = { mapApiError(it, "获取推荐视频失败") },
        )
    }

    private suspend fun handlePopular(args: List<String>, context: ConnectorExecutionContext): CliResult {
        val parsed = ParsedCliArgs.parse(
            args = args,
            valueFlags = setOf("page", "limit"),
            shortAliases = mapOf("p" to "page", "n" to "limit"),
            booleanFlags = setOf("help", "h", "json"),
        ).getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, "${it.message}\n用法：$USAGE_POPULAR") }

        if (parsed.wantsHelp) return CliResult.ok("用法：$USAGE_POPULAR\n  --json  返回视频数组 [{bvid, aid, title, author, mid, duration, play, pubdate}]")
        if (!context.hasPermission(PERM_POPULAR)) return denyPermission("热门视频")

        val page = parsed.intFlag("page", default = 1, min = 1, max = 20)
            .getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, it.message.orEmpty()) }
        val limit = parsed.intFlag("limit", default = 15, min = 1, max = 50)
            .getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, it.message.orEmpty()) }

        return apiClient.getPopularVideos(page, limit, context.readCookie(), context.defaultUserAgent).fold(
            onSuccess = { items ->
                if (parsed.wantsJson) CliResult.ok(CoreJson.Pretty.encodeToString(items))
                else CliResult.ok(BiliCliFormatters.formatVideoListOutput("综合热门（第 $page 页，共 ${items.size} 条）", items, "bili popular --page ${page + 1}"))
            },
            onFailure = { mapApiError(it, "获取热门视频失败") },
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
                val suggestion = if (hint != null) " 你是不是想用：$hint？" else ""
                CliResult.error(CliErrorCode.UNKNOWN_COMMAND, "未知子命令 \"bili video $action\"。$suggestion\n查看帮助：bili video -h")
            }
        }
    }

    private suspend fun handleVideoRelated(args: List<String>, context: ConnectorExecutionContext): CliResult {
        val parsed = ParsedCliArgs.parse(
            args = args,
            valueFlags = setOf("limit"),
            shortAliases = mapOf("n" to "limit"),
            booleanFlags = setOf("help", "h", "json"),
        ).getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, "${it.message}\n用法：$USAGE_VIDEO_RELATED") }
        if (parsed.wantsHelp) return CliResult.ok("用法：$USAGE_VIDEO_RELATED\n  --json  返回视频数组 [{bvid, aid, title, author, mid, duration, play, pubdate}]")
        if (!context.hasPermission(PERM_RECOMMEND)) return denyPermission("推荐视频")
        val target = parsed.positionals.firstOrNull()?.trim().orEmpty()
        if (target.isEmpty()) return CliResult.error(CliErrorCode.INVALID_ARGS, "缺少视频标识。\n用法：$USAGE_VIDEO_RELATED")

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
            onFailure = { mapApiError(it, "获取相关推荐视频失败") },
        )
    }

    private suspend fun handleVideoInfo(args: List<String>, context: ConnectorExecutionContext): CliResult {
        val parsed = ParsedCliArgs.parse(args, emptySet(), booleanFlags = setOf("help", "h", "json"))
            .getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, "${it.message}\n用法：$USAGE_VIDEO_INFO") }
        if (parsed.wantsHelp) return CliResult.ok(HELP_VIDEO_INFO)
        if (!context.hasPermission(PERM_VIDEO_INFO)) return denyPermission("视频详情")
        val target = parsed.positionals.firstOrNull()?.trim().orEmpty()
        if (target.isEmpty()) return CliResult.error(CliErrorCode.INVALID_ARGS, "缺少视频标识。\n用法：$USAGE_VIDEO_INFO")

        return apiClient.getVideoInfo(target, context.readCookie(), context.defaultUserAgent).fold(
            onSuccess = { info ->
                if (parsed.wantsJson) CliResult.ok(CoreJson.Pretty.encodeToString(info))
                else CliResult.ok(BiliCliFormatters.formatVideoInfoOutput(info))
            },
            onFailure = { mapApiError(it, "获取视频详情失败") },
        )
    }

    private suspend fun handleVideoSubtitle(args: List<String>, context: ConnectorExecutionContext): CliResult {
        val parsed = ParsedCliArgs.parse(
            args = args,
            valueFlags = setOf("part", "lang", "offset", "limit"),
            shortAliases = mapOf("p" to "part", "l" to "lang", "n" to "limit", "o" to "offset"),
            booleanFlags = setOf("help", "h", "json", "timestamps", "ts"),
        ).getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, "${it.message}\n用法：$USAGE_VIDEO_SUBTITLE") }
        if (parsed.wantsHelp) return CliResult.ok(HELP_VIDEO_SUBTITLE)
        if (!context.hasPermission(PERM_VIDEO_SUBTITLE)) return denyPermission("视频字幕")
        val target = parsed.positionals.firstOrNull()?.trim().orEmpty()
        if (target.isEmpty()) return CliResult.error(CliErrorCode.INVALID_ARGS, "缺少视频标识。\n用法：$USAGE_VIDEO_SUBTITLE")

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
            onFailure = { mapApiError(it, "获取字幕失败") },
        )
    }

    private suspend fun handleVideoComments(args: List<String>, context: ConnectorExecutionContext): CliResult {
        val parsed = ParsedCliArgs.parse(
            args = args,
            valueFlags = setOf("sort", "page", "limit"),
            shortAliases = mapOf("s" to "sort", "p" to "page", "n" to "limit"),
            booleanFlags = setOf("help", "h", "json"),
        ).getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, "${it.message}\n用法：$USAGE_VIDEO_COMMENTS") }
        if (parsed.wantsHelp) return CliResult.ok("用法：$USAGE_VIDEO_COMMENTS\n  --json  返回 {bvid, title, page, totalCount, sort, items: [{rpid, author, mid, message, like, replyCount, topReplies}]}")
        if (!context.hasPermission(PERM_VIDEO_COMMENTS)) return denyPermission("视频评论")
        val target = parsed.positionals.firstOrNull()?.trim().orEmpty()
        if (target.isEmpty()) return CliResult.error(CliErrorCode.INVALID_ARGS, "缺少视频标识。\n用法：$USAGE_VIDEO_COMMENTS")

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
            onFailure = { mapApiError(it, "获取视频评论失败") },
        )
    }

    private suspend fun handleVideoDanmaku(args: List<String>, context: ConnectorExecutionContext): CliResult {
        val parsed = ParsedCliArgs.parse(
            args = args,
            valueFlags = setOf("part", "limit"),
            shortAliases = mapOf("p" to "part", "n" to "limit"),
            booleanFlags = setOf("help", "h", "json"),
        ).getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, "${it.message}\n用法：$USAGE_VIDEO_DANMAKU") }
        if (parsed.wantsHelp) return CliResult.ok("用法：$USAGE_VIDEO_DANMAKU\n  --json  返回 {bvid, title, part, totalCount, items: [{timeSec, text}]}")
        if (!context.hasPermission(PERM_VIDEO_DANMAKU)) return denyPermission("视频弹幕")
        val target = parsed.positionals.firstOrNull()?.trim().orEmpty()
        if (target.isEmpty()) return CliResult.error(CliErrorCode.INVALID_ARGS, "缺少视频标识。\n用法：$USAGE_VIDEO_DANMAKU")

        val part = parsed.intFlag("part", default = 1, min = 1, max = 999)
            .getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, it.message.orEmpty()) }
        val limit = parsed.intFlag("limit", default = 80, min = 1, max = 300)
            .getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, it.message.orEmpty()) }

        return apiClient.getVideoDanmaku(target, part, limit, context.readCookie(), context.defaultUserAgent).fold(
            onSuccess = { res ->
                if (parsed.wantsJson) CliResult.ok(CoreJson.Pretty.encodeToString(res))
                else CliResult.ok(BiliCliFormatters.formatDanmakuOutput(res))
            },
            onFailure = { mapApiError(it, "获取视频弹幕失败") },
        )
    }

    private suspend fun handleUser(args: List<String>, context: ConnectorExecutionContext): CliResult {
        if (args.isEmpty() || args.first() == "-h" || args.first() == "--help" || args.first() == "help") {
            return CliResult.ok(formatUserHelp(context))
        }
        return when (val action = args.first().lowercase()) {
            "info" -> handleUserInfo(args.drop(1), context)
            "videos", "video" -> handleUserVideos(args.drop(1), context)
            "search" -> handleUserSearch(args.drop(1), context)
            else -> {
                val hint = suggestClosestCommand(action, listOf("info", "videos", "search"))
                val suggestion = if (hint != null) " 你是不是想用：$hint？" else ""
                CliResult.error(CliErrorCode.UNKNOWN_COMMAND, "未知子命令 \"bili user $action\"。$suggestion\n查看帮助：bili user -h")
            }
        }
    }

    private suspend fun handleUserInfo(args: List<String>, context: ConnectorExecutionContext): CliResult {
        val parsed = ParsedCliArgs.parse(args, emptySet(), booleanFlags = setOf("help", "h", "json"))
            .getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, "${it.message}\n用法：$USAGE_USER_INFO") }
        if (parsed.wantsHelp) return CliResult.ok("用法：$USAGE_USER_INFO\n  --json  返回 {mid, name, sign, level, follower, following, archiveCount, officialTitle}")
        if (!context.hasPermission(PERM_USER_INFO)) return denyPermission("UP 主主页")
        val target = parsed.positionals.firstOrNull()?.trim().orEmpty()
        if (target.isEmpty()) return CliResult.error(CliErrorCode.INVALID_ARGS, "缺少 UP 主 UID 或主页链接。\n用法：$USAGE_USER_INFO")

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
            onFailure = { mapApiError(it, "获取 UP 主信息失败") },
        )
    }

    private suspend fun handleUserVideos(args: List<String>, context: ConnectorExecutionContext): CliResult {
        val parsed = ParsedCliArgs.parse(
            args = args,
            valueFlags = setOf("page", "limit", "sort", "keyword"),
            shortAliases = mapOf("p" to "page", "n" to "limit", "s" to "sort", "k" to "keyword"),
            booleanFlags = setOf("help", "h", "json"),
        ).getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, "${it.message}\n用法：$USAGE_USER_VIDEOS") }
        if (parsed.wantsHelp) return CliResult.ok("用法：$USAGE_USER_VIDEOS\n  --keyword, -k  按关键词筛选该 UP 主的投稿\n  --json         返回 {mid, page, totalCount, keyword, items: [{bvid, title, length, play, comment, created}]}")
        if (!context.hasPermission(PERM_USER_VIDEOS)) return denyPermission("UP 主投稿")
        val target = parsed.positionals.firstOrNull()?.trim().orEmpty()
        if (target.isEmpty()) return CliResult.error(CliErrorCode.INVALID_ARGS, "缺少 UP 主 UID 或主页链接。\n用法：$USAGE_USER_VIDEOS")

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
            onFailure = { mapApiError(it, "获取 UP 主投稿失败") },
        )
    }

    private suspend fun handleUserSearch(args: List<String>, context: ConnectorExecutionContext): CliResult {
        val parsed = ParsedCliArgs.parse(
            args = args,
            valueFlags = setOf("page", "limit", "sort"),
            shortAliases = mapOf("p" to "page", "n" to "limit", "s" to "sort"),
            booleanFlags = setOf("help", "h", "json"),
        ).getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, "${it.message}\n用法：$USAGE_USER_SEARCH") }
        if (parsed.wantsHelp) return CliResult.ok("用法：$USAGE_USER_SEARCH\n  --json  返回 {mid, page, totalCount, keyword, items: [{bvid, title, length, play, comment, created}]}")
        if (!context.hasPermission(PERM_USER_VIDEOS)) return denyPermission("UP 主投稿")
        val target = parsed.positionals.firstOrNull()?.trim().orEmpty()
        val query = parsed.positionals.drop(1).joinToString(" ").trim()
        if (target.isEmpty() || query.isEmpty()) {
            return CliResult.error(CliErrorCode.INVALID_ARGS, "缺少 UP 主标识或搜索关键词。\n用法：$USAGE_USER_SEARCH")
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
            onFailure = { mapApiError(it, "搜索 UP 主投稿失败") },
        )
    }

    private suspend fun handleMe(args: List<String>, context: ConnectorExecutionContext): CliResult {
        if (args.isEmpty() || args.first() == "-h" || args.first() == "--help" || args.first() == "help") {
            return CliResult.ok(formatMeHelp(context))
        }
        return when (val action = args.first().lowercase()) {
            "info" -> handleMeInfo(args.drop(1), context)
            "history" -> handleMeHistory(args.drop(1), context)
            "favorites", "fav", "favs" -> handleMeFavorites(args.drop(1), context)
            else -> {
                val hint = suggestClosestCommand(action, listOf("info", "history", "favorites"))
                val suggestion = if (hint != null) " 你是不是想用：$hint？" else ""
                CliResult.error(CliErrorCode.UNKNOWN_COMMAND, "未知子命令 \"bili me $action\"。$suggestion\n查看帮助：bili me -h")
            }
        }
    }

    private suspend fun handleMeInfo(args: List<String>, context: ConnectorExecutionContext): CliResult {
        val parsed = ParsedCliArgs.parse(args, emptySet(), booleanFlags = setOf("help", "h", "json"))
            .getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, it.message.orEmpty()) }
        if (parsed.wantsHelp) return CliResult.ok("用法：bili me info [--json]")
        if (!context.hasPermission(PERM_ME_INFO)) return denyPermission("账号信息")
        val cookie = context.readCookie()
            ?: return CliResult.error(CliErrorCode.AUTH_REQUIRED, "查看账号信息需要登录 B 站。请提示用户在「设置 → 工具 → 连接器 → B站」登录。")

        return apiClient.fetchNavInfo(cookie, context.defaultUserAgent).fold(
            onSuccess = { nav ->
                if (!nav.isLogin) {
                    CliResult.error(CliErrorCode.AUTH_REQUIRED, "B 站登录态已失效，请提示用户重新登录。")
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
            onFailure = { mapApiError(it, "获取账号信息失败") },
        )
    }

    private suspend fun handleMeHistory(args: List<String>, context: ConnectorExecutionContext): CliResult {
        val parsed = ParsedCliArgs.parse(
            args = args,
            valueFlags = setOf("limit"),
            shortAliases = mapOf("n" to "limit"),
            booleanFlags = setOf("help", "h", "json"),
        ).getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, it.message.orEmpty()) }
        if (parsed.wantsHelp) return CliResult.ok("用法：bili me history [--limit 20] [--json]\n  --json  返回数组 [{bvid, title, author, progressSec, durationSec, viewAt}]")
        if (!context.hasPermission(PERM_ME_HISTORY)) return denyPermission("观看历史")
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
            onFailure = { mapApiError(it, "获取观看历史失败") },
        )
    }

    private suspend fun handleMeFavorites(args: List<String>, context: ConnectorExecutionContext): CliResult {
        val parsed = ParsedCliArgs.parse(
            args = args,
            valueFlags = setOf("page", "limit"),
            shortAliases = mapOf("p" to "page", "n" to "limit"),
            booleanFlags = setOf("help", "h", "json"),
        ).getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, it.message.orEmpty()) }
        if (parsed.wantsHelp) return CliResult.ok("用法：bili me favorites [folder_id] [--page 1] [--limit 20] [--json]\n  --json  不传 folder_id 返回 [{id, title, mediaCount}]；传 folder_id 返回 {folderTitle, folderId, page, totalCount, items: [{bvid, title, upperName, durationSec, play}]}")
        if (!context.hasPermission(PERM_ME_FAVORITES)) return denyPermission("收藏夹")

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
                onFailure = { mapApiError(it, "获取收藏夹列表失败") },
            )
        }

        val folderId = folderIdArg.removePrefix("ml").removePrefix("id:").toLongOrNull()
            ?: return CliResult.error(CliErrorCode.INVALID_ARGS, "无法识别的收藏夹 ID \"$folderIdArg\"。")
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
            onFailure = { mapApiError(it, "获取收藏夹内容失败") },
        )
    }

    private fun denyPermission(label: String): CliResult = CliResult.error(
        CliErrorCode.PERMISSION_DENIED,
        "当前 B 站连接器未授权「$label」。请提示用户在「设置 → 工具 → 连接器 → B站」开启对应权限。",
    )

    private fun mapApiError(err: Throwable, fallback: String): CliResult {
        if (err is BiliApiException) {
            val code = when {
                err.requiresLoginHint -> CliErrorCode.AUTH_REQUIRED
                err.apiCode == -404 || err.apiCode == 62002 -> CliErrorCode.NOT_FOUND
                err.message?.contains("无法识别") == true -> CliErrorCode.INVALID_ARGS
                else -> CliErrorCode.UPSTREAM_ERROR
            }
            return CliResult.error(code, err.message ?: fallback)
        }
        return CliResult.error(CliErrorCode.UPSTREAM_ERROR, "$fallback：${(err.message ?: fallback).take(200)}")
    }

    private fun stateTag(context: ConnectorExecutionContext, perm: String, authNote: Boolean = false): String = when {
        !context.hasPermission(perm) -> "未授权"
        authNote && !context.isLoggedIn -> "已授权 · 需登录"
        else -> "已授权"
    }

    private fun formatRootHelp(context: ConnectorExecutionContext): String {
        val auth = if (context.isLoggedIn) "已登录" else "未登录"
        return buildString {
            appendLine("bili — B 站连接器（当前状态：$auth）")
            appendLine()
            appendLine("发现与搜索：")
            appendLine("  search           搜索视频与 UP 主 [${stateTag(context, PERM_SEARCH)}]")
            appendLine("  recommend        首页推荐视频 [${stateTag(context, PERM_RECOMMEND)}]")
            appendLine("  popular          综合热门视频 [${stateTag(context, PERM_POPULAR)}]")
            appendLine("视频（bili video -h）：")
            appendLine("  video info       视频详情与分 P [${stateTag(context, PERM_VIDEO_INFO)}]")
            appendLine("  video related    相关推荐视频 [${stateTag(context, PERM_RECOMMEND)}]")
            appendLine("  video subtitle   视频字幕读取 [${stateTag(context, PERM_VIDEO_SUBTITLE, authNote = true)}]")
            appendLine("  video comments   视频评论 [${stateTag(context, PERM_VIDEO_COMMENTS)}]")
            appendLine("  video danmaku    视频弹幕 [${stateTag(context, PERM_VIDEO_DANMAKU)}]")
            appendLine("UP 主（bili user -h）：")
            appendLine("  user info        UP 主主页资料 [${stateTag(context, PERM_USER_INFO)}]")
            appendLine("  user videos      UP 主投稿列表 [${stateTag(context, PERM_USER_VIDEOS)}]")
            appendLine("  user search      搜索 UP 主投稿 [${stateTag(context, PERM_USER_VIDEOS)}]")
            appendLine("个人账号（bili me -h）：")
            appendLine("  me info          当前账号信息 [${stateTag(context, PERM_ME_INFO, authNote = true)}]")
            appendLine("  me history       观看历史 [${stateTag(context, PERM_ME_HISTORY, authNote = true)}]")
            appendLine("  me favorites     收藏夹列表/内容 [${stateTag(context, PERM_ME_FAVORITES, authNote = true)}]")
            appendLine()
            append("查看分组用法：bili <search|recommend|popular|video|user|me> -h")
        }
    }

    private fun formatVideoHelp(context: ConnectorExecutionContext): String = buildString {
        appendLine("bili video — 视频相关命令")
        appendLine("  info <id|url> [--json]                           [${stateTag(context, PERM_VIDEO_INFO)}] 视频详情、数据与分P")
        appendLine("  related <id|url> [--limit 10] [--json]           [${stateTag(context, PERM_RECOMMEND)}] 相关推荐视频")
        appendLine("  subtitle <id|url> [flags]                        [${stateTag(context, PERM_VIDEO_SUBTITLE, true)}] 读取字幕文本（支持分段续读）")
        appendLine("  comments <id|url> [--sort hot|new] [--page 1]    [${stateTag(context, PERM_VIDEO_COMMENTS)}] 查看评论")
        appendLine("  danmaku <id|url> [--part 1] [--limit 80]         [${stateTag(context, PERM_VIDEO_DANMAKU)}] 读取弹幕")
        append("查看详细参数：bili video <子命令> -h")
    }

    private fun formatUserHelp(context: ConnectorExecutionContext): String = buildString {
        appendLine("bili user — UP 主相关命令")
        appendLine("  info <mid|url> [--json]                          [${stateTag(context, PERM_USER_INFO)}] 主页资料与粉丝数")
        appendLine("  videos <mid|url> [--keyword q] [--sort pubdate]  [${stateTag(context, PERM_USER_VIDEOS)}] 投稿视频列表")
        append("  search <mid|url> \"<query>\" [--sort pubdate]      [${stateTag(context, PERM_USER_VIDEOS)}] 搜索指定 UP 主投稿")
    }

    private fun formatMeHelp(context: ConnectorExecutionContext): String = buildString {
        appendLine("bili me — 个人账号相关命令（需登录）")
        appendLine("  info [--json]                                    [${stateTag(context, PERM_ME_INFO, true)}] 当前账号信息")
        appendLine("  history [--limit 15] [--json]                    [${stateTag(context, PERM_ME_HISTORY, true)}] 观看历史")
        append("  favorites [folder_id] [--page 1] [--json]        [${stateTag(context, PERM_ME_FAVORITES, true)}] 收藏夹列表/内容")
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
        const val PERM_ME_INFO = "me.info"
        const val PERM_ME_HISTORY = "me.history"
        const val PERM_ME_FAVORITES = "me.favorites"

        private const val USAGE_SEARCH = "bili search \"关键词\" [--type video|user] [--page 1] [--limit 10] [--sort default|pubdate|click|dm] [--json]"
        private const val USAGE_RECOMMEND = "bili recommend [--page 1] [--limit 15] [--json]"
        private const val USAGE_POPULAR = "bili popular [--page 1] [--limit 15] [--json]"
        private const val USAGE_VIDEO_INFO = "bili video info <BV号|av号|链接> [--json]"
        private const val USAGE_VIDEO_RELATED = "bili video related <BV号|av号|链接> [--limit 10] [--json]"
        private const val USAGE_VIDEO_SUBTITLE = "bili video subtitle <BV号|av号|链接> [--part 1] [--lang zh-CN] [--offset 0] [--limit 4000] [--timestamps] [--json]"
        private const val USAGE_VIDEO_COMMENTS = "bili video comments <BV号|av号|链接> [--sort hot|new] [--page 1] [--limit 15] [--json]"
        private const val USAGE_VIDEO_DANMAKU = "bili video danmaku <BV号|av号|链接> [--part 1] [--limit 80] [--json]"
        private const val USAGE_USER_INFO = "bili user info <UID|space链接> [--json]"
        private const val USAGE_USER_VIDEOS = "bili user videos <UID|space链接> [--keyword 关键词] [--page 1] [--limit 10] [--sort pubdate|click|stow] [--json]"
        private const val USAGE_USER_SEARCH = "bili user search <UID|space链接> \"关键词\" [--page 1] [--limit 10] [--sort pubdate|click|stow] [--json]"

        private const val HELP_SEARCH = """用法：$USAGE_SEARCH
参数：
  --type, -t    video（默认）| user（UP主）
  --page, -p    页码（默认 1）
  --limit, -n   每页条数（1-30，默认 10）
  --sort, -s    视频排序：default | pubdate | click | dm
  --json        输出结构化 JSON：{query, page, totalResults, items: [{bvid, title, author, mid, duration, play, pubdate} | {mid, uname, fans, videos}]}"""

        private const val HELP_VIDEO_INFO = """用法：$USAGE_VIDEO_INFO
支持 BV 号、av 号、bilibili.com/video/... 链接与 b23.tv 短链。
  --json        输出结构化 JSON：{bvid, aid, title, ownerName, ownerMid, durationSec, desc, view, like, pages: [{page, cid, partTitle, durationSec}]}"""

        private const val HELP_VIDEO_SUBTITLE = """用法：$USAGE_VIDEO_SUBTITLE
支持 BV 号、av 号、bilibili.com/video/... 链接与 b23.tv 短链。
  --part, -p        分 P 编号（默认 1）
  --lang, -l        指定语言代码（如 zh-CN / ai-zh / en-US）
  --offset, -o      起始字符偏移（默认 0）
  --limit, -n       单次返回最大字符数（默认 4000）
  --timestamps, --ts 附带时间戳
  --json            输出结构化 JSON：{bvid, title, part, lang, availableLangs, lines: [{fromSec, toSec, content}]}（含完整字幕）"""
    }
}
