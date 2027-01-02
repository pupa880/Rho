package app.rho.core.protocol.connectors.bili

import app.rho.core.model.ConnectorId
import app.rho.core.model.ConnectorPermission
import app.rho.core.protocol.cli.CliErrorCode
import app.rho.core.protocol.cli.CliResult
import app.rho.core.protocol.cli.ConnectorCachePolicies
import app.rho.core.protocol.cli.ConnectorCachePolicy
import app.rho.core.protocol.cli.ConnectorExecutionContext
import app.rho.core.protocol.cli.VirtualCliConnector
import app.rho.core.protocol.cli.suggestClosestCommand

/**
 * Bilibili virtual CLI connector (`bili`).
 * Covers discover/search/recommend, video info/related/subtitle/comments/danmaku,
 * user profile/videos/search, and personal history/favorites.
 */
class BiliConnector(
    internal val apiClient: BiliApiClient,
) : VirtualCliConnector {

    internal val followingsCommand = BiliFollowingsCommand(apiClient)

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
            description = "查看 UP 主动态列表、动态详情、动态评论及图片链接",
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
        appendLine("• bili dynamic detail | comments <动态ID|链接>")
        appendLine("• bili me info | timeline | history | favorites")
        appendLine()
        appendLine("模型可通过 `bili -h` 查看当前实时授权状态与参数用法；关闭某项权限后，即使模型尝试调用也会在本地被拦截。")
        append("登录态（含刷新令牌）使用 Android Keystore 在本地加密保存，并自动按 B 站风控周期续期，不会发送给模型。")
    }

    override fun quickPrompt(context: ConnectorExecutionContext): String {
        val authStatus = if (context.isLoggedIn) "signed in" else "signed out"
        return "Bilibili videos, subtitles, comments, danmaku, creators, dynamics, and account data ($authStatus)."
    }

    override fun resolveCachePolicy(args: List<String>, context: ConnectorExecutionContext): ConnectorCachePolicy? =
        ConnectorCachePolicies.resolveBili(args, context)

    override suspend fun execute(args: List<String>, context: ConnectorExecutionContext): CliResult {
        if (args.isEmpty() || args.first() == "-h" || args.first() == "--help" || args.first() == "help") {
            return CliResult.ok(BiliCliHelp.formatRootHelp(context))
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

    internal fun denyPermission(permissionId: String): CliResult = CliResult.error(
        CliErrorCode.PERMISSION_DENIED,
        "Permission \"$permissionId\" is not granted for the Bilibili connector. Ask the user to enable it under Settings -> Tools -> Connectors -> Bilibili.",
    )

    internal fun mapApiError(err: Throwable, fallback: String): CliResult {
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
    }
}
