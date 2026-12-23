package app.rho.core.protocol

import app.rho.core.model.ConnectorId
import app.rho.core.model.ConnectorPermission
import app.rho.core.model.CoreJson
import kotlinx.serialization.encodeToString

/**
 * Douban virtual CLI connector (`douban`) backed by the Frodo API.
 * Public search (movie/book), charts, subject details/ratings, short comments, reviews,
 * and public user profiles work anonymously; `search --type all` and `me` use an optional token.
 */
class DoubanConnector(
    private val apiClient: DoubanApiClient,
) : VirtualCliConnector {

    override val id: ConnectorId = ConnectorId.DOUBAN

    override val permissions: List<ConnectorPermission> = listOf(
        ConnectorPermission(
            id = PERM_SEARCH,
            label = "搜索与建议",
            description = "搜索电影、剧集与图书，或获取搜索联想词（综合搜索需登录）",
            groupId = GROUP_DISCOVER,
            groupLabel = "发现与搜索",
        ),
        ConnectorPermission(
            id = PERM_CHART,
            label = "榜单",
            description = "查看 Top250、实时热门等豆瓣榜单",
            groupId = GROUP_DISCOVER,
            groupLabel = "发现与搜索",
        ),
        ConnectorPermission(
            id = PERM_SUBJECT_INFO,
            label = "条目详情与评分",
            description = "查看电影/剧集/图书/音乐简介、演职人员与星级评分分布",
            groupId = GROUP_SUBJECT,
            groupLabel = "书影音",
        ),
        ConnectorPermission(
            id = PERM_COMMENTS,
            label = "短评",
            description = "读取条目热门或最新公开短评",
            groupId = GROUP_SUBJECT,
            groupLabel = "书影音",
        ),
        ConnectorPermission(
            id = PERM_REVIEWS,
            label = "长评",
            description = "读取条目下的公开长评摘要与评分",
            groupId = GROUP_SUBJECT,
            groupLabel = "书影音",
        ),
        ConnectorPermission(
            id = PERM_USER_INFO,
            label = "用户主页与标记",
            description = "查看豆瓣用户公开资料、书影音标记及长评",
            groupId = GROUP_USER,
            groupLabel = "用户",
        ),
        ConnectorPermission(
            id = PERM_ME,
            label = "个人账号",
            description = "查看当前登录账号资料及对指定条目的标记",
            groupId = GROUP_ME,
            groupLabel = "个人账号",
            requiresAuth = true,
        ),
    )

    override fun howItWorksText(): String = buildString {
        appendLine("豆瓣连接器通过统一的虚拟 CLI 工具 `run_command`（命令前缀：`douban`）按需调用豆瓣公开接口与移动网页接口，不会运行系统 shell。")
        appendLine()
        appendLine("命令分组：")
        appendLine("• douban search / douban suggest / douban chart（搜索、联想与榜单）")
        appendLine("• douban info / douban rating / douban comments / douban reviews")
        appendLine("• douban user info | interests | reviews")
        appendLine("• douban me info | interest（需登录豆瓣账号）")
        appendLine()
        append("公开读操作无需登录即可使用；网页登录后保存的凭证仅在本地加密存储并注入请求头，不会发送给模型。")
    }

    override fun quickPrompt(context: ConnectorExecutionContext): String {
        val status = if (context.isLoggedIn) "signed in" else "anonymous (public read available)"
        val lines = buildList {
            if (context.hasPermission(PERM_SEARCH)) {
                add("douban search <query> [--type movie|book${if (context.isLoggedIn) "|all" else ""}] [--start N] [--count N] [--json] | douban suggest <query>")
            }
            if (context.hasPermission(PERM_CHART)) {
                add("douban chart [movie_top250|movie_hot|tv_hot|book_top250|book_hot|<collectionId>] [--start N] [--count N] [--json]")
            }
            if (context.hasPermission(PERM_SUBJECT_INFO)) {
                add("douban info [movie|tv|book|music] <id> [--json] | douban rating [movie|tv|book|music] <id> [--json]")
            }
            if (context.hasPermission(PERM_COMMENTS)) {
                add("douban comments [movie|tv|book|music] <id> [--sort hot|latest] [--start N] [--count N] [--json]")
            }
            if (context.hasPermission(PERM_REVIEWS)) {
                add("douban reviews [movie|tv|book|music] <id> [--start N] [--count N] [--json]")
            }
            if (context.hasPermission(PERM_USER_INFO)) {
                add("douban user info <userId> | interests <userId> [--type movie|tv|book|music] [--status mark|doing|done] | reviews <userId>")
            }
            if (context.hasPermission(PERM_ME) && context.isLoggedIn) {
                add("douban me info | douban me interest [movie|tv|book|music] <id>")
            }
        }
        return buildString {
            appendLine("### Douban (`douban`) — $status")
            if (lines.isEmpty()) {
                appendLine("All Douban permissions are currently disabled.")
            } else {
                lines.forEach { appendLine("- $it") }
            }
            append("Help: `douban -h`")
        }
    }

    override fun resolveCachePolicy(args: List<String>, context: ConnectorExecutionContext): ConnectorCachePolicy? =
        ConnectorCachePolicies.resolveDouban(args, context)

    override suspend fun execute(args: List<String>, context: ConnectorExecutionContext): CliResult {
        if (args.isEmpty() || args.first() == "-h" || args.first() == "--help" || args.first() == "help") {
            return CliResult.ok(formatHelp(context), displaySummary = "查看豆瓣命令帮助")
        }

        val token = context.readCookie()
        val sub = args.first().lowercase()
        val rest = args.drop(1)

        return when (sub) {
            "search" -> handleSearch(rest, token, context)
            "suggest", "suggestion" -> handleSuggest(rest, token, context)
            "chart", "top", "collection" -> handleChart(rest, token, context)
            "info", "detail", "subject" -> handleSubjectInfo(rest, token, context)
            "rating", "score" -> handleRating(rest, token, context)
            "comments", "comment" -> handleComments(rest, token, context)
            "reviews", "review" -> handleReviews(rest, token, context)
            "user" -> handleUser(rest, token, context)
            "me" -> handleMe(rest, token, context)
            else -> {
                val hint = suggestClosestCommand(sub, ALL_COMMANDS)
                val suffix = if (hint != null) " Did you mean `$hint`?" else ""
                CliResult.error(CliErrorCode.UNKNOWN_COMMAND, "Unknown douban subcommand \"$sub\".$suffix\n${formatHelp(context)}")
            }
        }
    }

    private suspend fun handleSearch(
        args: List<String>,
        token: String?,
        context: ConnectorExecutionContext,
    ): CliResult {
        if (!context.hasPermission(PERM_SEARCH)) return denied(PERM_SEARCH)
        val parsed = ParsedCliArgs.parse(
            args = args,
            valueFlags = setOf("type", "start", "count", "limit"),
            shortAliases = mapOf("t" to "type", "n" to "count"),
        ).getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, it.message ?: "Invalid args") }
        if (parsed.wantsHelp) {
            return CliResult.ok("Usage: douban search <query> [--type movie|book|all] [--start N] [--count N] [--json]")
        }
        val query = parsed.positionals.joinToString(" ").trim()
        if (query.isEmpty()) {
            return CliResult.error(CliErrorCode.INVALID_ARGS, "Missing search query. Usage: douban search <query> [--type movie|book|all]")
        }
        val category = parsed.stringFlag("type")?.lowercase() ?: "movie"
        if (category == "all" && (!context.isLoggedIn || token.isNullOrBlank())) {
            return CliResult.error(CliErrorCode.AUTH_REQUIRED, "综合搜索（--type all）需要登录豆瓣账号；可改用 --type movie 或 --type book 进行匿名搜索。")
        }
        val start = parsed.intFlag("start", default = 0, min = 0, max = 5000).getOrElse {
            return CliResult.error(CliErrorCode.INVALID_ARGS, it.message ?: "Invalid --start")
        }
        val count = parsed.intFlag("count", "limit", default = 10, min = 1, max = 50).getOrElse {
            return CliResult.error(CliErrorCode.INVALID_ARGS, it.message ?: "Invalid --count")
        }
        return apiClient.search(query, category, start, count, accessToken = token).fold(
            onSuccess = { res ->
                val out = if (parsed.wantsJson) CoreJson.Default.encodeToString(res) else DoubanCliFormatters.formatSearchOutput(res)
                CliResult.ok(out, displaySummary = "豆瓣搜索「$query」（${res.items.size} 条）")
            },
            onFailure = { mapError(it) },
        )
    }

    private suspend fun handleSuggest(
        args: List<String>,
        token: String?,
        context: ConnectorExecutionContext,
    ): CliResult {
        if (!context.hasPermission(PERM_SEARCH)) return denied(PERM_SEARCH)
        val parsed = ParsedCliArgs.parse(args, valueFlags = emptySet()).getOrElse {
            return CliResult.error(CliErrorCode.INVALID_ARGS, it.message ?: "Invalid args")
        }
        val query = parsed.positionals.joinToString(" ").trim()
        if (query.isEmpty()) {
            return CliResult.error(CliErrorCode.INVALID_ARGS, "Usage: douban suggest <query> [--json]")
        }
        return apiClient.searchSuggestions(query, accessToken = token).fold(
            onSuccess = { list ->
                val out = if (parsed.wantsJson) CoreJson.Default.encodeToString(list) else DoubanCliFormatters.formatSuggestionsOutput(query, list)
                CliResult.ok(out, displaySummary = "豆瓣联想「$query」（${list.size} 条）")
            },
            onFailure = { mapError(it) },
        )
    }

    private suspend fun handleChart(
        args: List<String>,
        token: String?,
        context: ConnectorExecutionContext,
    ): CliResult {
        if (!context.hasPermission(PERM_CHART)) return denied(PERM_CHART)
        val parsed = ParsedCliArgs.parse(
            args = args,
            valueFlags = setOf("start", "count", "limit"),
            shortAliases = mapOf("n" to "count"),
        ).getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, it.message ?: "Invalid args") }
        val colId = parsed.positionals.firstOrNull()?.takeIf { it.isNotBlank() } ?: "movie_top250"
        val start = parsed.intFlag("start", default = 0, min = 0, max = 5000).getOrElse {
            return CliResult.error(CliErrorCode.INVALID_ARGS, it.message ?: "Invalid --start")
        }
        val count = parsed.intFlag("count", "limit", default = 15, min = 1, max = 50).getOrElse {
            return CliResult.error(CliErrorCode.INVALID_ARGS, it.message ?: "Invalid --count")
        }
        return apiClient.fetchCollection(colId, start, count, accessToken = token).fold(
            onSuccess = { res ->
                val out = if (parsed.wantsJson) CoreJson.Default.encodeToString(res) else DoubanCliFormatters.formatCollectionOutput(res)
                CliResult.ok(out, displaySummary = "豆瓣榜单 ${res.collectionId}（${res.items.size} 条）")
            },
            onFailure = { mapError(it) },
        )
    }

    private suspend fun handleSubjectInfo(
        args: List<String>,
        token: String?,
        context: ConnectorExecutionContext,
    ): CliResult {
        if (!context.hasPermission(PERM_SUBJECT_INFO)) return denied(PERM_SUBJECT_INFO)
        val parsed = ParsedCliArgs.parse(args, valueFlags = emptySet()).getOrElse {
            return CliResult.error(CliErrorCode.INVALID_ARGS, it.message ?: "Invalid args")
        }
        val (type, subjectId) = resolveTypeAndId(parsed.positionals)
            ?: return CliResult.error(CliErrorCode.INVALID_ARGS, "Usage: douban info [movie|tv|book|music] <id> [--json]")
        return apiClient.fetchSubject(type, subjectId, accessToken = token).fold(
            onSuccess = { detail ->
                val out = if (parsed.wantsJson) CoreJson.Default.encodeToString(detail) else DoubanCliFormatters.formatSubjectDetail(detail)
                CliResult.ok(out, displaySummary = "豆瓣详情：${detail.title.ifBlank { subjectId }}")
            },
            onFailure = { mapError(it) },
        )
    }

    private suspend fun handleRating(
        args: List<String>,
        token: String?,
        context: ConnectorExecutionContext,
    ): CliResult {
        if (!context.hasPermission(PERM_SUBJECT_INFO)) return denied(PERM_SUBJECT_INFO)
        val parsed = ParsedCliArgs.parse(args, valueFlags = emptySet()).getOrElse {
            return CliResult.error(CliErrorCode.INVALID_ARGS, it.message ?: "Invalid args")
        }
        val (type, subjectId) = resolveTypeAndId(parsed.positionals)
            ?: return CliResult.error(CliErrorCode.INVALID_ARGS, "Usage: douban rating [movie|tv|book|music] <id> [--json]")
        return apiClient.fetchRating(type, subjectId, accessToken = token).fold(
            onSuccess = { rating ->
                val out = if (parsed.wantsJson) CoreJson.Default.encodeToString(rating) else DoubanCliFormatters.formatRatingDistribution(rating)
                CliResult.ok(out, displaySummary = "豆瓣评分 $type:$subjectId")
            },
            onFailure = { mapError(it) },
        )
    }

    private suspend fun handleComments(
        args: List<String>,
        token: String?,
        context: ConnectorExecutionContext,
    ): CliResult {
        if (!context.hasPermission(PERM_COMMENTS)) return denied(PERM_COMMENTS)
        val parsed = ParsedCliArgs.parse(
            args = args,
            valueFlags = setOf("sort", "start", "count", "limit"),
            shortAliases = mapOf("n" to "count"),
        ).getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, it.message ?: "Invalid args") }
        val (type, subjectId) = resolveTypeAndId(parsed.positionals)
            ?: return CliResult.error(CliErrorCode.INVALID_ARGS, "Usage: douban comments [movie|tv|book|music] <id> [--sort hot|latest] [--start N] [--count N]")
        val sort = parsed.stringFlag("sort")?.lowercase() ?: "hot"
        val start = parsed.intFlag("start", default = 0, min = 0, max = 5000).getOrElse {
            return CliResult.error(CliErrorCode.INVALID_ARGS, it.message ?: "Invalid --start")
        }
        val count = parsed.intFlag("count", "limit", default = 15, min = 1, max = 50).getOrElse {
            return CliResult.error(CliErrorCode.INVALID_ARGS, it.message ?: "Invalid --count")
        }
        return apiClient.fetchComments(type, subjectId, start, count, sort, accessToken = token).fold(
            onSuccess = { list ->
                val out = if (parsed.wantsJson) CoreJson.Default.encodeToString(list) else DoubanCliFormatters.formatComments(list)
                CliResult.ok(out, displaySummary = "豆瓣短评 $type:$subjectId（${list.items.size} 条）")
            },
            onFailure = { mapError(it) },
        )
    }

    private suspend fun handleReviews(
        args: List<String>,
        token: String?,
        context: ConnectorExecutionContext,
    ): CliResult {
        if (!context.hasPermission(PERM_REVIEWS)) return denied(PERM_REVIEWS)
        val parsed = ParsedCliArgs.parse(
            args = args,
            valueFlags = setOf("start", "count", "limit"),
            shortAliases = mapOf("n" to "count"),
        ).getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, it.message ?: "Invalid args") }
        val (type, subjectId) = resolveTypeAndId(parsed.positionals)
            ?: return CliResult.error(CliErrorCode.INVALID_ARGS, "Usage: douban reviews [movie|tv|book|music] <id> [--start N] [--count N]")
        val start = parsed.intFlag("start", default = 0, min = 0, max = 5000).getOrElse {
            return CliResult.error(CliErrorCode.INVALID_ARGS, it.message ?: "Invalid --start")
        }
        val count = parsed.intFlag("count", "limit", default = 10, min = 1, max = 50).getOrElse {
            return CliResult.error(CliErrorCode.INVALID_ARGS, it.message ?: "Invalid --count")
        }
        return apiClient.fetchReviews(type, subjectId, start, count, accessToken = token).fold(
            onSuccess = { list ->
                val out = if (parsed.wantsJson) CoreJson.Default.encodeToString(list) else DoubanCliFormatters.formatReviews(list)
                CliResult.ok(out, displaySummary = "豆瓣长评 $type:$subjectId（${list.items.size} 篇）")
            },
            onFailure = { mapError(it) },
        )
    }

    private suspend fun handleUser(
        args: List<String>,
        token: String?,
        context: ConnectorExecutionContext,
    ): CliResult {
        if (!context.hasPermission(PERM_USER_INFO)) return denied(PERM_USER_INFO)
        val action = args.firstOrNull()?.lowercase()
            ?: return CliResult.error(CliErrorCode.INVALID_ARGS, "Usage: douban user <info|interests|reviews> <userId>")
        val rest = args.drop(1)
        val parsed = ParsedCliArgs.parse(
            args = rest,
            valueFlags = setOf("type", "status", "start", "count", "limit"),
            shortAliases = mapOf("t" to "type", "n" to "count"),
        ).getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, it.message ?: "Invalid args") }
        val userId = parsed.positionals.firstOrNull()?.takeIf { it.isNotBlank() }
            ?: return CliResult.error(CliErrorCode.INVALID_ARGS, "Missing <userId>.")
        return when (action) {
            "info" -> apiClient.fetchUser(userId, accessToken = token).fold(
                onSuccess = { u ->
                    val out = if (parsed.wantsJson) CoreJson.Default.encodeToString(u) else DoubanCliFormatters.formatUser(u)
                    CliResult.ok(out, displaySummary = "豆瓣用户：${u.name}")
                },
                onFailure = { mapError(it) },
            )
            "interests", "marks" -> {
                val type = parsed.stringFlag("type") ?: "movie"
                val status = parsed.stringFlag("status")
                val start = parsed.intFlag("start", default = 0, min = 0, max = 5000).getOrElse {
                    return CliResult.error(CliErrorCode.INVALID_ARGS, it.message ?: "Invalid --start")
                }
                val count = parsed.intFlag("count", "limit", default = 15, min = 1, max = 50).getOrElse {
                    return CliResult.error(CliErrorCode.INVALID_ARGS, it.message ?: "Invalid --count")
                }
                apiClient.fetchUserInterests(userId, type, status, start, count, accessToken = token).fold(
                    onSuccess = { list ->
                        val out = if (parsed.wantsJson) CoreJson.Default.encodeToString(list) else DoubanCliFormatters.formatUserInterests(list)
                        CliResult.ok(out, displaySummary = "豆瓣用户标记（${list.items.size} 条）")
                    },
                    onFailure = { mapError(it) },
                )
            }
            "reviews" -> {
                val type = parsed.stringFlag("type") ?: "movie"
                val start = parsed.intFlag("start", default = 0, min = 0, max = 5000).getOrElse {
                    return CliResult.error(CliErrorCode.INVALID_ARGS, it.message ?: "Invalid --start")
                }
                val count = parsed.intFlag("count", "limit", default = 10, min = 1, max = 50).getOrElse {
                    return CliResult.error(CliErrorCode.INVALID_ARGS, it.message ?: "Invalid --count")
                }
                apiClient.fetchUserReviews(userId, type, start, count, accessToken = token).fold(
                    onSuccess = { list ->
                        val out = if (parsed.wantsJson) CoreJson.Default.encodeToString(list) else DoubanCliFormatters.formatReviews(list)
                        CliResult.ok(out, displaySummary = "豆瓣用户长评（${list.items.size} 篇）")
                    },
                    onFailure = { mapError(it) },
                )
            }
            else -> CliResult.error(CliErrorCode.UNKNOWN_COMMAND, "Unknown `douban user` action \"$action\". Use info | interests | reviews.")
        }
    }

    private suspend fun handleMe(
        args: List<String>,
        token: String?,
        context: ConnectorExecutionContext,
    ): CliResult {
        if (!context.hasPermission(PERM_ME)) return denied(PERM_ME)
        if (!context.isLoggedIn || token.isNullOrBlank()) {
            return CliResult.error(CliErrorCode.AUTH_REQUIRED, "未登录豆瓣账号，请先在「设置 → 连接器 → 豆瓣」中登录。")
        }
        val action = args.firstOrNull()?.lowercase() ?: "info"
        val rest = args.drop(1)
        return when (action) {
            "info" -> apiClient.fetchMe(token).fold(
                onSuccess = { u ->
                    val wantJson = rest.any { it == "--json" }
                    val out = if (wantJson) CoreJson.Default.encodeToString(u) else DoubanCliFormatters.formatUser(u)
                    CliResult.ok(out, displaySummary = "豆瓣当前账号：${u.name}")
                },
                onFailure = { mapError(it) },
            )
            "interest", "mark" -> {
                val parsed = ParsedCliArgs.parse(rest, valueFlags = emptySet()).getOrElse {
                    return CliResult.error(CliErrorCode.INVALID_ARGS, it.message ?: "Invalid args")
                }
                val (type, subjectId) = resolveTypeAndId(parsed.positionals)
                    ?: return CliResult.error(CliErrorCode.INVALID_ARGS, "Usage: douban me interest [movie|tv|book|music] <id>")
                apiClient.fetchSubject(type, subjectId, accessToken = token).fold(
                    onSuccess = { d ->
                        val out = if (d.myStatus.isBlank()) {
                            "尚未标记《${d.title}》[$type:$subjectId]。"
                        } else {
                            val score = if (d.myRating > 0) " · ${d.myRating}星" else ""
                            val cmt = if (d.myComment.isNotBlank()) "\n短评：${d.myComment}" else ""
                            "《${d.title}》[$type:$subjectId]：${d.myStatus}$score$cmt"
                        }
                        CliResult.ok(out, displaySummary = "豆瓣个人标记：$type:$subjectId")
                    },
                    onFailure = { mapError(it) },
                )
            }
            else -> CliResult.error(CliErrorCode.UNKNOWN_COMMAND, "Unknown `douban me` action \"$action\". Use info | interest.")
        }
    }

    private fun resolveTypeAndId(positionals: List<String>): Pair<String, String>? {
        if (positionals.isEmpty()) return null
        if (positionals.size == 1) {
            val raw = positionals[0].trim()
            if (raw.contains(':')) {
                val type = raw.substringBefore(':').lowercase()
                val id = raw.substringAfter(':').trim()
                if (id.isNotBlank()) return type to id
            }
            return "movie" to raw
        }
        return positionals[0].trim().lowercase() to positionals[1].trim()
    }

    private fun denied(permId: String): CliResult =
        CliResult.error(
            CliErrorCode.PERMISSION_DENIED,
            "Permission \"$permId\" is disabled for Douban connector. Ask the user to enable it in Settings → Connectors → Douban.",
        )

    private fun mapError(err: Throwable): CliResult = when (err) {
        is DoubanApiException -> when {
            err.httpStatus == 401 -> CliResult.error(CliErrorCode.AUTH_REQUIRED, err.message)
            err.httpStatus == 404 -> CliResult.error(CliErrorCode.NOT_FOUND, err.message)
            err.code in setOf("invalid_id", "invalid_type") -> CliResult.error(CliErrorCode.INVALID_ARGS, err.message)
            else -> CliResult.error(CliErrorCode.UPSTREAM_ERROR, "${err.message} (code=${err.code})")
        }
        else -> CliResult.error(CliErrorCode.UPSTREAM_ERROR, err.message ?: "豆瓣请求失败")
    }

    private fun formatHelp(context: ConnectorExecutionContext): String = buildString {
        appendLine("Douban virtual CLI (`douban`) — ${if (context.isLoggedIn) "signed in" else "anonymous"}")
        appendLine("Commands:")
        appendLine("  douban search <query> [--type movie|book|all] [--start N] [--count N] [--json]")
        appendLine("  douban suggest <query> [--json]")
        appendLine("  douban chart [movie_top250|movie_hot|tv_hot|book_top250|book_hot|<id>] [--start N] [--count N]")
        appendLine("  douban info [movie|tv|book|music] <id> [--json]")
        appendLine("  douban rating [movie|tv|book|music] <id> [--json]")
        appendLine("  douban comments [movie|tv|book|music] <id> [--sort hot|latest] [--start N] [--count N]")
        appendLine("  douban reviews [movie|tv|book|music] <id> [--start N] [--count N]")
        appendLine("  douban user <info|interests|reviews> <userId> [--type ...] [--status mark|doing|done]")
        append("  douban me <info|interest [type] <id>>  (requires login)")
    }

    companion object {
        const val GROUP_DISCOVER = "discover"
        const val GROUP_SUBJECT = "subject"
        const val GROUP_USER = "user"
        const val GROUP_ME = "me"

        const val PERM_SEARCH = "search"
        const val PERM_CHART = "chart"
        const val PERM_SUBJECT_INFO = "subject_info"
        const val PERM_COMMENTS = "comments"
        const val PERM_REVIEWS = "reviews"
        const val PERM_USER_INFO = "user_info"
        const val PERM_ME = "me"

        private val ALL_COMMANDS = listOf(
            "search", "suggest", "chart", "info", "rating", "comments", "reviews", "user", "me",
        )
    }
}
