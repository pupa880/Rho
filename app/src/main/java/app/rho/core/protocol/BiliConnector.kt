package app.rho.core.protocol

import app.rho.core.model.ConnectorId
import app.rho.core.model.ConnectorPermission
import app.rho.core.model.CoreJson
import kotlinx.serialization.encodeToString
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Bilibili virtual CLI connector (`bili`).
 * Covers discover/search, video info/subtitle/comments/danmaku, user profile/videos, and personal history/favorites.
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
            description = "浏览指定 UP 主发布的视频列表",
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
        appendLine("• bili search / bili popular（搜索与热门）")
        appendLine("• bili video info | subtitle | comments | danmaku")
        appendLine("• bili user info | videos")
        appendLine("• bili me info | history | favorites")
        appendLine()
        appendLine("模型可通过 `bili -h` 查看当前实时授权状态与参数用法；关闭某项权限后，即使模型尝试调用也会在本地被拦截。")
        append("登录态使用 Android Keystore 在本地加密保存，仅在请求时注入，不会发送给模型。")
    }

    override fun quickPrompt(context: ConnectorExecutionContext): String {
        val authStatus = if (context.isLoggedIn) "已登录" else "未登录"
        val groups = buildList {
            if (context.hasPermission(PERM_SEARCH)) add("search")
            if (context.hasPermission(PERM_POPULAR)) add("popular")
            if (listOf(PERM_VIDEO_INFO, PERM_VIDEO_SUBTITLE, PERM_VIDEO_COMMENTS, PERM_VIDEO_DANMAKU).any { context.hasPermission(it) }) {
                add("video")
            }
            if (listOf(PERM_USER_INFO, PERM_USER_VIDEOS).any { context.hasPermission(it) }) add("user")
            if (listOf(PERM_ME_INFO, PERM_ME_HISTORY, PERM_ME_FAVORITES).any { context.hasPermission(it) }) add("me")
        }.joinToString(" | ").ifEmpty { "无" }
        return buildString {
            appendLine("### `bili` — B站连接器（状态：$authStatus；可用分组：$groups）")
            if (context.hasPermission(PERM_SEARCH)) {
                appendLine("- `bili search \"关键词\" [--type video|user] [--page 1] [--limit 10]`")
            }
            if (context.hasPermission(PERM_VIDEO_INFO) || context.hasPermission(PERM_VIDEO_SUBTITLE) ||
                context.hasPermission(PERM_VIDEO_COMMENTS) || context.hasPermission(PERM_VIDEO_DANMAKU)
            ) {
                appendLine("- `bili video info|subtitle|comments|danmaku <BV号|av号|链接>`")
            }
            if (context.hasPermission(PERM_USER_INFO) || context.hasPermission(PERM_USER_VIDEOS)) {
                appendLine("- `bili user info|videos <UID|主页链接>`")
            }
            if (context.hasPermission(PERM_ME_INFO) || context.hasPermission(PERM_ME_HISTORY) || context.hasPermission(PERM_ME_FAVORITES)) {
                appendLine("- `bili me info|history|favorites [folder_id]`")
            }
            if (context.hasPermission(PERM_POPULAR)) {
                appendLine("- `bili popular [--page 1] [--limit 15]`")
            }
            append("- 查看各分组参数与权限状态：`bili -h` / `bili <分组> -h`")
        }
    }

    override suspend fun execute(args: List<String>, context: ConnectorExecutionContext): CliResult {
        if (args.isEmpty() || args.first() == "-h" || args.first() == "--help" || args.first() == "help") {
            return CliResult.ok(formatRootHelp(context))
        }
        return when (val group = args.first().lowercase()) {
            "search" -> handleSearch(args.drop(1), context)
            "popular", "hot" -> handlePopular(args.drop(1), context)
            "video" -> handleVideo(args.drop(1), context)
            "user", "up" -> handleUser(args.drop(1), context)
            "me", "account" -> handleMe(args.drop(1), context)
            else -> {
                val hint = suggestClosestCommand(group, listOf("search", "popular", "video", "user", "me"))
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
                    else CliResult.ok(formatSearchUsersOutput(res))
                },
                onFailure = { mapApiError(it, "搜索 UP 主失败") },
            )
        } else {
            val sort = parsed.stringFlag("sort") ?: "default"
            apiClient.searchVideos(query, page, limit, sort, context.readCookie(), context.defaultUserAgent).fold(
                onSuccess = { res ->
                    if (parsed.wantsJson) CliResult.ok(CoreJson.Pretty.encodeToString(res))
                    else CliResult.ok(formatSearchOutput(res))
                },
                onFailure = { mapApiError(it, "搜索视频失败") },
            )
        }
    }

    private suspend fun handlePopular(args: List<String>, context: ConnectorExecutionContext): CliResult {
        val parsed = ParsedCliArgs.parse(
            args = args,
            valueFlags = setOf("page", "limit"),
            shortAliases = mapOf("p" to "page", "n" to "limit"),
            booleanFlags = setOf("help", "h", "json"),
        ).getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, "${it.message}\n用法：$USAGE_POPULAR") }

        if (parsed.wantsHelp) return CliResult.ok("用法：$USAGE_POPULAR")
        if (!context.hasPermission(PERM_POPULAR)) return denyPermission("热门视频")

        val page = parsed.intFlag("page", default = 1, min = 1, max = 20)
            .getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, it.message.orEmpty()) }
        val limit = parsed.intFlag("limit", default = 15, min = 1, max = 50)
            .getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, it.message.orEmpty()) }

        return apiClient.getPopularVideos(page, limit, context.readCookie(), context.defaultUserAgent).fold(
            onSuccess = { items ->
                if (parsed.wantsJson) CliResult.ok(CoreJson.Pretty.encodeToString(items))
                else CliResult.ok(formatVideoListOutput("综合热门（第 $page 页，共 ${items.size} 条）", items, "bili popular --page ${page + 1}"))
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
            "subtitle", "sub" -> handleVideoSubtitle(args.drop(1), context)
            "comments", "comment" -> handleVideoComments(args.drop(1), context)
            "danmaku", "dm" -> handleVideoDanmaku(args.drop(1), context)
            else -> {
                val hint = suggestClosestCommand(action, listOf("info", "subtitle", "comments", "danmaku"))
                val suggestion = if (hint != null) " 你是不是想用：$hint？" else ""
                CliResult.error(CliErrorCode.UNKNOWN_COMMAND, "未知子命令 \"bili video $action\"。$suggestion\n查看帮助：bili video -h")
            }
        }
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
                else CliResult.ok(formatVideoInfoOutput(info))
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
                else CliResult.ok(formatSubtitleOutput(sub, offset, limit, withTimestamps))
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
        if (parsed.wantsHelp) return CliResult.ok("用法：$USAGE_VIDEO_COMMENTS")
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
                else CliResult.ok(formatCommentsOutput(res))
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
        if (parsed.wantsHelp) return CliResult.ok("用法：$USAGE_VIDEO_DANMAKU")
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
                else CliResult.ok(formatDanmakuOutput(res))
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
            else -> {
                val hint = suggestClosestCommand(action, listOf("info", "videos"))
                val suggestion = if (hint != null) " 你是不是想用：$hint？" else ""
                CliResult.error(CliErrorCode.UNKNOWN_COMMAND, "未知子命令 \"bili user $action\"。$suggestion\n查看帮助：bili user -h")
            }
        }
    }

    private suspend fun handleUserInfo(args: List<String>, context: ConnectorExecutionContext): CliResult {
        val parsed = ParsedCliArgs.parse(args, emptySet(), booleanFlags = setOf("help", "h", "json"))
            .getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, "${it.message}\n用法：$USAGE_USER_INFO") }
        if (parsed.wantsHelp) return CliResult.ok("用法：$USAGE_USER_INFO")
        if (!context.hasPermission(PERM_USER_INFO)) return denyPermission("UP 主主页")
        val target = parsed.positionals.firstOrNull()?.trim().orEmpty()
        if (target.isEmpty()) return CliResult.error(CliErrorCode.INVALID_ARGS, "缺少 UP 主 UID 或主页链接。\n用法：$USAGE_USER_INFO")

        return apiClient.getUserInfo(target, context.readCookie(), context.defaultUserAgent).fold(
            onSuccess = { u ->
                if (parsed.wantsJson) CliResult.ok(CoreJson.Pretty.encodeToString(u))
                else CliResult.ok(buildString {
                    appendLine("UP主：${u.name} (mid:${u.mid}) | Lv${u.level}")
                    if (u.officialTitle.isNotBlank()) appendLine("认证：${u.officialTitle}")
                    appendLine("粉丝：${formatCount(u.follower)} | 关注：${formatCount(u.following)}" + if (u.archiveCount > 0) " | 投稿：${u.archiveCount}" else "")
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
            valueFlags = setOf("page", "limit", "sort"),
            shortAliases = mapOf("p" to "page", "n" to "limit", "s" to "sort"),
            booleanFlags = setOf("help", "h", "json"),
        ).getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, "${it.message}\n用法：$USAGE_USER_VIDEOS") }
        if (parsed.wantsHelp) return CliResult.ok("用法：$USAGE_USER_VIDEOS")
        if (!context.hasPermission(PERM_USER_VIDEOS)) return denyPermission("UP 主投稿")
        val target = parsed.positionals.firstOrNull()?.trim().orEmpty()
        if (target.isEmpty()) return CliResult.error(CliErrorCode.INVALID_ARGS, "缺少 UP 主 UID 或主页链接。\n用法：$USAGE_USER_VIDEOS")

        val page = parsed.intFlag("page", default = 1, min = 1, max = 50)
            .getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, it.message.orEmpty()) }
        val limit = parsed.intFlag("limit", default = 10, min = 1, max = 30)
            .getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, it.message.orEmpty()) }
        val sort = parsed.stringFlag("sort") ?: "pubdate"

        return apiClient.getUserVideos(target, page, limit, sort, context.readCookie(), context.defaultUserAgent).fold(
            onSuccess = { res ->
                if (parsed.wantsJson) CliResult.ok(CoreJson.Pretty.encodeToString(res))
                else CliResult.ok(buildString {
                    if (res.items.isEmpty()) {
                        append("未找到该 UP 主的投稿视频（第 ${res.page} 页）。")
                    } else {
                        appendLine("UP主 mid:${res.mid} 投稿（第 ${res.page} 页，共 ${res.totalCount} 个，显示 ${res.items.size} 条）：")
                        res.items.forEachIndexed { idx, v ->
                            appendLine("${idx + 1}. [${v.bvid}] ${v.title} | ${v.length} | ${formatCount(v.play)}播放 | ${formatUnixDate(v.created)}")
                        }
                        append("提示：查看详情 -> bili video info <BV号>；翻页 -> --page ${res.page + 1}")
                    }
                })
            },
            onFailure = { mapApiError(it, "获取 UP 主投稿失败") },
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
        if (parsed.wantsHelp) return CliResult.ok("用法：bili me history [--limit 20] [--json]")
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
                        val prog = if (h.progressSec < 0) "已看完" else "${formatDurationSec(h.progressSec)}/${formatDurationSec(h.durationSec)}"
                        appendLine("${idx + 1}. [${h.bvid}] ${h.title} | UP: ${h.author} | $prog | ${formatUnixDate(h.viewAt)}")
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
        if (parsed.wantsHelp) return CliResult.ok("用法：bili me favorites [folder_id] [--page 1] [--limit 20] [--json]")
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
                        appendLine("${idx + 1}. [${item.bvid}] ${item.title} | UP: ${item.upperName} | ${formatDurationSec(item.durationSec)} | ${formatCount(item.play)}播放")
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
            appendLine("  popular          综合热门视频 [${stateTag(context, PERM_POPULAR)}]")
            appendLine("视频（bili video -h）：")
            appendLine("  video info       视频详情与分 P [${stateTag(context, PERM_VIDEO_INFO)}]")
            appendLine("  video subtitle   视频字幕读取 [${stateTag(context, PERM_VIDEO_SUBTITLE, authNote = true)}]")
            appendLine("  video comments   视频评论 [${stateTag(context, PERM_VIDEO_COMMENTS)}]")
            appendLine("  video danmaku    视频弹幕 [${stateTag(context, PERM_VIDEO_DANMAKU)}]")
            appendLine("UP 主（bili user -h）：")
            appendLine("  user info        UP 主主页资料 [${stateTag(context, PERM_USER_INFO)}]")
            appendLine("  user videos      UP 主投稿列表 [${stateTag(context, PERM_USER_VIDEOS)}]")
            appendLine("个人账号（bili me -h）：")
            appendLine("  me info          当前账号信息 [${stateTag(context, PERM_ME_INFO, authNote = true)}]")
            appendLine("  me history       观看历史 [${stateTag(context, PERM_ME_HISTORY, authNote = true)}]")
            appendLine("  me favorites     收藏夹列表/内容 [${stateTag(context, PERM_ME_FAVORITES, authNote = true)}]")
            appendLine()
            append("查看分组用法：bili <search|popular|video|user|me> -h")
        }
    }

    private fun formatVideoHelp(context: ConnectorExecutionContext): String = buildString {
        appendLine("bili video — 视频相关命令")
        appendLine("  info <id|url> [--json]                           [${stateTag(context, PERM_VIDEO_INFO)}] 视频详情、数据与分P")
        appendLine("  subtitle <id|url> [flags]                        [${stateTag(context, PERM_VIDEO_SUBTITLE, true)}] 读取字幕文本（支持分段续读）")
        appendLine("  comments <id|url> [--sort hot|new] [--page 1]    [${stateTag(context, PERM_VIDEO_COMMENTS)}] 查看评论")
        appendLine("  danmaku <id|url> [--part 1] [--limit 80]         [${stateTag(context, PERM_VIDEO_DANMAKU)}] 读取弹幕")
        append("查看详细参数：bili video <子命令> -h")
    }

    private fun formatUserHelp(context: ConnectorExecutionContext): String = buildString {
        appendLine("bili user — UP 主相关命令")
        appendLine("  info <mid|url> [--json]                          [${stateTag(context, PERM_USER_INFO)}] 主页资料与粉丝数")
        append("  videos <mid|url> [--page 1] [--sort pubdate]     [${stateTag(context, PERM_USER_VIDEOS)}] 投稿视频列表")
    }

    private fun formatMeHelp(context: ConnectorExecutionContext): String = buildString {
        appendLine("bili me — 个人账号相关命令（需登录）")
        appendLine("  info [--json]                                    [${stateTag(context, PERM_ME_INFO, true)}] 当前账号信息")
        appendLine("  history [--limit 15] [--json]                    [${stateTag(context, PERM_ME_HISTORY, true)}] 观看历史")
        append("  favorites [folder_id] [--page 1] [--json]        [${stateTag(context, PERM_ME_FAVORITES, true)}] 收藏夹列表/内容")
    }

    private fun formatSearchOutput(res: BiliSearchResult): String {
        if (res.items.isEmpty()) return "未找到与「${res.query}」相关的视频（第 ${res.page} 页）。"
        return formatVideoListOutput(
            header = "搜索「${res.query}」（第 ${res.page} 页，共约 ${res.totalResults} 条，显示 ${res.items.size} 条）",
            items = res.items,
            nextHint = "--page ${res.page + 1}",
        )
    }

    private fun formatVideoListOutput(header: String, items: List<BiliSearchVideoItem>, nextHint: String): String =
        buildString {
            appendLine("$header：")
            items.forEachIndexed { idx, item ->
                appendLine(
                    "${idx + 1}. [${item.bvid}] ${item.title} | UP: ${item.author} (mid:${item.mid}) | ${item.duration} | ${formatCount(item.play)}播放 | ${formatUnixDate(item.pubdate)}"
                )
            }
            append("提示：查看详情 -> bili video info <BV号>；翻页 -> $nextHint")
        }

    private fun formatSearchUsersOutput(res: BiliSearchUserResult): String {
        if (res.items.isEmpty()) return "未找到与「${res.query}」相关的 UP 主（第 ${res.page} 页）。"
        return buildString {
            appendLine("搜索 UP 主「${res.query}」（第 ${res.page} 页，共约 ${res.totalResults} 个，显示 ${res.items.size} 个）：")
            res.items.forEachIndexed { idx, u ->
                val sign = if (u.sign.isNotBlank()) " | ${u.sign.take(40)}" else ""
                appendLine("${idx + 1}. [mid:${u.mid}] ${u.uname} | ${formatCount(u.fans)}粉丝 | ${u.videos}投稿 | Lv${u.level}$sign")
            }
            append("提示：查看主页 -> bili user info <mid>；查看投稿 -> bili user videos <mid>")
        }
    }

    private fun formatVideoInfoOutput(info: BiliVideoInfo): String = buildString {
        appendLine("标题：${info.title}")
        appendLine("标识：${info.bvid} (av${info.aid})")
        appendLine("UP主：${info.ownerName} (mid:${info.ownerMid})")
        if (info.tname.isNotBlank()) appendLine("分区：${info.tname}")
        appendLine("发布：${formatUnixDate(info.pubdate)} | 时长：${formatDurationSec(info.durationSec)}")
        appendLine(
            "数据：${formatCount(info.view)}播放 · ${formatCount(info.like)}点赞 · " +
                "${formatCount(info.coin)}投币 · ${formatCount(info.favorite)}收藏 · " +
                "${formatCount(info.danmaku)}弹幕 · ${formatCount(info.reply)}评论"
        )
        if (info.desc.isNotBlank()) {
            val descPreview = if (info.desc.length > 600) info.desc.take(600) + "…" else info.desc
            appendLine("简介：$descPreview")
        }
        if (info.pages.size > 1) {
            appendLine("分P（共 ${info.pages.size} P）：")
            info.pages.take(20).forEach { p ->
                appendLine("  P${p.page}: ${p.partTitle} (${formatDurationSec(p.durationSec)})")
            }
            if (info.pages.size > 20) appendLine("  ...其余 ${info.pages.size - 20} P 已省略")
        }
        append("提示：字幕 -> bili video subtitle ${info.bvid}；评论 -> bili video comments ${info.bvid}")
    }

    private fun formatSubtitleOutput(sub: BiliSubtitleResult, offset: Int, limit: Int, withTimestamps: Boolean): String {
        val fullText = if (withTimestamps) {
            sub.lines.joinToString("\n") { "[${formatDurationSec(it.fromSec.toInt())}] ${it.content}" }
        } else {
            sub.lines.joinToString("\n") { it.content }
        }
        val totalLen = fullText.length
        val safeOffset = offset.coerceIn(0, totalLen)
        val safeEnd = (safeOffset + limit).coerceAtMost(totalLen)
        val slice = fullText.substring(safeOffset, safeEnd)
        val langsNote = if (sub.availableLangs.size > 1) " | 可选语言: ${sub.availableLangs.joinToString(", ")}" else ""
        return buildString {
            appendLine("字幕：${sub.title} [${sub.bvid} P${sub.part}] (${sub.langDoc.ifBlank { sub.lang }}$langsNote)")
            appendLine("字符范围：$safeOffset..$safeEnd / $totalLen")
            appendLine(slice)
            if (safeEnd < totalLen) {
                val tsFlag = if (withTimestamps) " --timestamps" else ""
                append("[未完，继续读取：bili video subtitle ${sub.bvid} --part ${sub.part} --offset $safeEnd --limit $limit$tsFlag]")
            }
        }
    }

    private fun formatCommentsOutput(res: BiliCommentResult): String {
        if (res.items.isEmpty()) return "该视频暂无评论（第 ${res.page} 页）。"
        return buildString {
            appendLine("评论：${res.title} [${res.bvid}]（${if (res.sort == "new") "最新" else "热门"} · 第 ${res.page} 页，共约 ${res.totalCount} 条）：")
            res.items.forEachIndexed { idx, c ->
                val text = c.message.replace('\n', ' ').take(220)
                appendLine("${idx + 1}. ${c.author} (👍${formatCount(c.like)}, ${c.replyCount}回复)：$text")
                c.topReplies.forEach { sub ->
                    appendLine("   ↳ ${sub.replace('\n', ' ').take(120)}")
                }
            }
            append("提示：翻页 -> bili video comments ${res.bvid} --sort ${res.sort} --page ${res.page + 1}")
        }
    }

    private fun formatDanmakuOutput(res: BiliDanmakuResult): String {
        if (res.items.isEmpty()) return "该视频（P${res.part}）暂无弹幕。"
        return buildString {
            appendLine("弹幕：${res.title} [${res.bvid} P${res.part}]（共 ${res.totalCount} 条，按时间展示前 ${res.items.size} 条）：")
            res.items.forEach { d ->
                appendLine("[${formatDurationSec(d.timeSec.toInt())}] ${d.text}")
            }
        }
    }

    private fun formatCount(n: Long): String = when {
        n >= 100_000_000L -> String.format(Locale.US, "%.1f亿", n / 100_000_000.0)
        n >= 10_000L -> String.format(Locale.US, "%.1f万", n / 10_000.0)
        else -> n.toString()
    }

    private fun formatDurationSec(totalSec: Int): String {
        val s = totalSec.coerceAtLeast(0)
        val h = s / 3600
        val m = (s % 3600) / 60
        val sec = s % 60
        return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, sec)
        else String.format(Locale.US, "%02d:%02d", m, sec)
    }

    private fun formatUnixDate(unixSec: Long): String {
        if (unixSec <= 0L) return "未知日期"
        return SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(unixSec * 1000L))
    }

    companion object {
        const val GROUP_DISCOVER = "discover"
        const val GROUP_VIDEO = "video"
        const val GROUP_USER = "user"
        const val GROUP_ME = "me"

        const val PERM_SEARCH = "search"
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
        private const val USAGE_POPULAR = "bili popular [--page 1] [--limit 15] [--json]"
        private const val USAGE_VIDEO_INFO = "bili video info <BV号|av号|链接> [--json]"
        private const val USAGE_VIDEO_SUBTITLE = "bili video subtitle <BV号|av号|链接> [--part 1] [--lang zh-CN] [--offset 0] [--limit 4000] [--timestamps] [--json]"
        private const val USAGE_VIDEO_COMMENTS = "bili video comments <BV号|av号|链接> [--sort hot|new] [--page 1] [--limit 15] [--json]"
        private const val USAGE_VIDEO_DANMAKU = "bili video danmaku <BV号|av号|链接> [--part 1] [--limit 80] [--json]"
        private const val USAGE_USER_INFO = "bili user info <UID|space链接> [--json]"
        private const val USAGE_USER_VIDEOS = "bili user videos <UID|space链接> [--page 1] [--limit 10] [--sort pubdate|click|stow] [--json]"

        private const val HELP_SEARCH = """用法：$USAGE_SEARCH
参数：
  --type, -t    video（默认）| user（UP主）
  --page, -p    页码（默认 1）
  --limit, -n   每页条数（1-30，默认 10）
  --sort, -s    视频排序：default | pubdate | click | dm
  --json        输出结构化 JSON"""

        private const val HELP_VIDEO_INFO = """用法：$USAGE_VIDEO_INFO
支持 BV 号、av 号、bilibili.com/video/... 链接与 b23.tv 短链。
  --json        输出结构化 JSON"""

        private const val HELP_VIDEO_SUBTITLE = """用法：$USAGE_VIDEO_SUBTITLE
支持 BV 号、av 号、bilibili.com/video/... 链接与 b23.tv 短链。
  --part, -p        分 P 编号（默认 1）
  --lang, -l        指定语言代码（如 zh-CN / ai-zh / en-US）
  --offset, -o      起始字符偏移（默认 0）
  --limit, -n       单次返回最大字符数（默认 4000）
  --timestamps, --ts 附带时间戳
  --json            输出结构化 JSON"""
    }
}
