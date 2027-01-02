package app.rho.core.protocol.connectors.bili

import app.rho.core.model.CoreJson
import app.rho.core.protocol.cli.CliErrorCode
import app.rho.core.protocol.cli.CliResult
import app.rho.core.protocol.cli.ConnectorExecutionContext
import app.rho.core.protocol.cli.ParsedCliArgs
import app.rho.core.protocol.cli.suggestClosestCommand
import kotlinx.serialization.encodeToString

internal suspend fun BiliConnector.handleSearch(args: List<String>, context: ConnectorExecutionContext): CliResult {
    val parsed = ParsedCliArgs.parse(
        args = args,
        valueFlags = setOf("type", "page", "limit", "sort"),
        shortAliases = mapOf("t" to "type", "p" to "page", "n" to "limit", "s" to "sort"),
        booleanFlags = setOf("help", "h", "json"),
    ).getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, "${it.message}\nUsage: ${BiliCliHelp.USAGE_SEARCH}") }

    if (parsed.wantsHelp) return CliResult.ok(BiliCliHelp.HELP_SEARCH)
    if (!context.hasPermission(BiliConnector.PERM_SEARCH)) return denyPermission(BiliConnector.PERM_SEARCH)

    val query = parsed.positionals.joinToString(" ").trim()
    if (query.isEmpty()) return CliResult.error(CliErrorCode.INVALID_ARGS, "Missing search query.\nUsage: ${BiliCliHelp.USAGE_SEARCH}")

    val type = (parsed.stringFlag("type") ?: "video").lowercase()
    val page = parsed.intFlag("page", default = 1, min = 1, max = 50)
        .getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, it.message.orEmpty()) }
    val limit = parsed.intFlag("limit", default = 8, min = 1, max = 20)
        .getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, it.message.orEmpty()) }

    return if (type == "user" || type == "up") {
        apiClient.searchUsers(query, page, limit, context.readCookie(), context.defaultUserAgent).fold(
            onSuccess = { res ->
                if (parsed.wantsJson) CliResult.ok(CoreJson.Default.encodeToString(res))
                else CliResult.ok(BiliCliFormatters.formatSearchUsersOutput(res))
            },
            onFailure = { mapApiError(it, "Failed to search creators") },
        )
    } else {
        val sort = parsed.stringFlag("sort") ?: "default"
        apiClient.searchVideos(query, page, limit, sort, context.readCookie(), context.defaultUserAgent).fold(
            onSuccess = { res ->
                if (parsed.wantsJson) CliResult.ok(CoreJson.Default.encodeToString(res))
                else CliResult.ok(BiliCliFormatters.formatSearchOutput(res))
            },
            onFailure = { mapApiError(it, "Failed to search videos") },
        )
    }
}

internal suspend fun BiliConnector.handleRecommend(args: List<String>, context: ConnectorExecutionContext): CliResult {
    val parsed = ParsedCliArgs.parse(
        args = args,
        valueFlags = setOf("page", "limit"),
        shortAliases = mapOf("p" to "page", "n" to "limit"),
        booleanFlags = setOf("help", "h", "json"),
    ).getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, "${it.message}\nUsage: ${BiliCliHelp.USAGE_RECOMMEND}") }

    if (parsed.wantsHelp) return CliResult.ok(BiliCliHelp.HELP_RECOMMEND)
    if (!context.hasPermission(BiliConnector.PERM_RECOMMEND)) return denyPermission(BiliConnector.PERM_RECOMMEND)

    val page = parsed.intFlag("page", default = 1, min = 1, max = 20)
        .getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, it.message.orEmpty()) }
    val limit = parsed.intFlag("limit", default = 10, min = 1, max = 20)
        .getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, it.message.orEmpty()) }

    return apiClient.getRecommendVideos(page, limit, context.readCookie(), context.defaultUserAgent).fold(
        onSuccess = { items ->
            if (parsed.wantsJson) CliResult.ok(CoreJson.Default.encodeToString(items))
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

internal suspend fun BiliConnector.handlePopular(args: List<String>, context: ConnectorExecutionContext): CliResult {
    val parsed = ParsedCliArgs.parse(
        args = args,
        valueFlags = setOf("page", "limit"),
        shortAliases = mapOf("p" to "page", "n" to "limit"),
        booleanFlags = setOf("help", "h", "json"),
    ).getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, "${it.message}\nUsage: ${BiliCliHelp.USAGE_POPULAR}") }

    if (parsed.wantsHelp) return CliResult.ok(BiliCliHelp.HELP_POPULAR)
    if (!context.hasPermission(BiliConnector.PERM_POPULAR)) return denyPermission(BiliConnector.PERM_POPULAR)

    val page = parsed.intFlag("page", default = 1, min = 1, max = 20)
        .getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, it.message.orEmpty()) }
    val limit = parsed.intFlag("limit", default = 10, min = 1, max = 20)
        .getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, it.message.orEmpty()) }

    return apiClient.getPopularVideos(page, limit, context.readCookie(), context.defaultUserAgent).fold(
        onSuccess = { items ->
            if (parsed.wantsJson) CliResult.ok(CoreJson.Default.encodeToString(items))
            else CliResult.ok(BiliCliFormatters.formatVideoListOutput("综合热门（第 $page 页，共 ${items.size} 条）", items, "bili popular --page ${page + 1}"))
        },
        onFailure = { mapApiError(it, "Failed to fetch popular videos") },
    )
}

internal suspend fun BiliConnector.handleVideo(args: List<String>, context: ConnectorExecutionContext): CliResult {
    if (args.isEmpty() || args.first() == "-h" || args.first() == "--help" || args.first() == "help") {
        return CliResult.ok(BiliCliHelp.formatVideoHelp(context))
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

private suspend fun BiliConnector.handleVideoRelated(args: List<String>, context: ConnectorExecutionContext): CliResult {
    val parsed = ParsedCliArgs.parse(
        args = args,
        valueFlags = setOf("limit"),
        shortAliases = mapOf("n" to "limit"),
        booleanFlags = setOf("help", "h", "json"),
    ).getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, "${it.message}\nUsage: ${BiliCliHelp.USAGE_VIDEO_RELATED}") }
    if (parsed.wantsHelp) return CliResult.ok(BiliCliHelp.HELP_VIDEO_RELATED)
    if (!context.hasPermission(BiliConnector.PERM_RECOMMEND)) return denyPermission(BiliConnector.PERM_RECOMMEND)
    val target = parsed.positionals.firstOrNull()?.trim().orEmpty()
    if (target.isEmpty()) return CliResult.error(CliErrorCode.INVALID_ARGS, "Missing video identifier.\nUsage: ${BiliCliHelp.USAGE_VIDEO_RELATED}")

    val limit = parsed.intFlag("limit", default = 8, min = 1, max = 20)
        .getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, it.message.orEmpty()) }

    return apiClient.getRelatedVideos(target, limit, context.readCookie(), context.defaultUserAgent).fold(
        onSuccess = { (ref, items) ->
            if (parsed.wantsJson) CliResult.ok(CoreJson.Default.encodeToString(items))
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

private suspend fun BiliConnector.handleVideoInfo(args: List<String>, context: ConnectorExecutionContext): CliResult {
    val parsed = ParsedCliArgs.parse(args, emptySet(), booleanFlags = setOf("help", "h", "json"))
        .getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, "${it.message}\nUsage: ${BiliCliHelp.USAGE_VIDEO_INFO}") }
    if (parsed.wantsHelp) return CliResult.ok(BiliCliHelp.HELP_VIDEO_INFO)
    if (!context.hasPermission(BiliConnector.PERM_VIDEO_INFO)) return denyPermission(BiliConnector.PERM_VIDEO_INFO)
    val target = parsed.positionals.firstOrNull()?.trim().orEmpty()
    if (target.isEmpty()) return CliResult.error(CliErrorCode.INVALID_ARGS, "Missing video identifier.\nUsage: ${BiliCliHelp.USAGE_VIDEO_INFO}")

    return apiClient.getVideoInfo(target, context.readCookie(), context.defaultUserAgent).fold(
        onSuccess = { info ->
            if (parsed.wantsJson) CliResult.ok(CoreJson.Default.encodeToString(info))
            else CliResult.ok(BiliCliFormatters.formatVideoInfoOutput(info))
        },
        onFailure = { mapApiError(it, "Failed to fetch video info") },
    )
}

private suspend fun BiliConnector.handleVideoSubtitle(args: List<String>, context: ConnectorExecutionContext): CliResult {
    val parsed = ParsedCliArgs.parse(
        args = args,
        valueFlags = setOf("part", "lang", "offset", "limit"),
        shortAliases = mapOf("p" to "part", "l" to "lang", "n" to "limit", "o" to "offset"),
        booleanFlags = setOf("help", "h", "json", "timestamps", "ts"),
    ).getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, "${it.message}\nUsage: ${BiliCliHelp.USAGE_VIDEO_SUBTITLE}") }
    if (parsed.wantsHelp) return CliResult.ok(BiliCliHelp.HELP_VIDEO_SUBTITLE)
    if (!context.hasPermission(BiliConnector.PERM_VIDEO_SUBTITLE)) return denyPermission(BiliConnector.PERM_VIDEO_SUBTITLE)
    val target = parsed.positionals.firstOrNull()?.trim().orEmpty()
    if (target.isEmpty()) return CliResult.error(CliErrorCode.INVALID_ARGS, "Missing video identifier.\nUsage: ${BiliCliHelp.USAGE_VIDEO_SUBTITLE}")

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
            if (parsed.wantsJson) {
                CliResult.ok(CoreJson.Default.encodeToString(BiliCliFormatters.sliceSubtitleJsonPage(sub, offset, limit)))
            } else {
                CliResult.ok(BiliCliFormatters.formatSubtitleOutput(sub, offset, limit, withTimestamps))
            }
        },
        onFailure = { mapApiError(it, "Failed to fetch subtitles") },
    )
}

private suspend fun BiliConnector.handleVideoComments(args: List<String>, context: ConnectorExecutionContext): CliResult {
    val parsed = ParsedCliArgs.parse(
        args = args,
        valueFlags = setOf("sort", "page", "limit"),
        shortAliases = mapOf("s" to "sort", "p" to "page", "n" to "limit"),
        booleanFlags = setOf("help", "h", "json", "full"),
    ).getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, "${it.message}\nUsage: ${BiliCliHelp.USAGE_VIDEO_COMMENTS}") }
    if (parsed.wantsHelp) return CliResult.ok(BiliCliHelp.HELP_VIDEO_COMMENTS)
    if (!context.hasPermission(BiliConnector.PERM_VIDEO_COMMENTS)) return denyPermission(BiliConnector.PERM_VIDEO_COMMENTS)
    val target = parsed.positionals.firstOrNull()?.trim().orEmpty()
    if (target.isEmpty()) return CliResult.error(CliErrorCode.INVALID_ARGS, "Missing video identifier.\nUsage: ${BiliCliHelp.USAGE_VIDEO_COMMENTS}")

    val sort = parsed.stringFlag("sort") ?: "hot"
    val page = parsed.intFlag("page", default = 1, min = 1, max = 50)
        .getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, it.message.orEmpty()) }
    val limit = parsed.intFlag("limit", default = 10, min = 1, max = 20)
        .getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, it.message.orEmpty()) }
    val full = parsed.hasFlag("full")

    return apiClient.getVideoComments(target, sort, page, limit, context.readCookie(), context.defaultUserAgent, full = full).fold(
        onSuccess = { res ->
            if (parsed.wantsJson) CliResult.ok(CoreJson.Default.encodeToString(res))
            else CliResult.ok(BiliCliFormatters.formatCommentsOutput(res, full = full))
        },
        onFailure = { mapApiError(it, "Failed to fetch comments") },
    )
}

private suspend fun BiliConnector.handleVideoDanmaku(args: List<String>, context: ConnectorExecutionContext): CliResult {
    val parsed = ParsedCliArgs.parse(
        args = args,
        valueFlags = setOf("part", "limit"),
        shortAliases = mapOf("p" to "part", "n" to "limit"),
        booleanFlags = setOf("help", "h", "json"),
    ).getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, "${it.message}\nUsage: ${BiliCliHelp.USAGE_VIDEO_DANMAKU}") }
    if (parsed.wantsHelp) return CliResult.ok(BiliCliHelp.HELP_VIDEO_DANMAKU)
    if (!context.hasPermission(BiliConnector.PERM_VIDEO_DANMAKU)) return denyPermission(BiliConnector.PERM_VIDEO_DANMAKU)
    val target = parsed.positionals.firstOrNull()?.trim().orEmpty()
    if (target.isEmpty()) return CliResult.error(CliErrorCode.INVALID_ARGS, "Missing video identifier.\nUsage: ${BiliCliHelp.USAGE_VIDEO_DANMAKU}")

    val part = parsed.intFlag("part", default = 1, min = 1, max = 999)
        .getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, it.message.orEmpty()) }
    val limit = parsed.intFlag("limit", default = 80, min = 1, max = 300)
        .getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, it.message.orEmpty()) }

    return apiClient.getVideoDanmaku(target, part, limit, context.readCookie(), context.defaultUserAgent).fold(
        onSuccess = { res ->
            if (parsed.wantsJson) CliResult.ok(CoreJson.Default.encodeToString(res))
            else CliResult.ok(BiliCliFormatters.formatDanmakuOutput(res))
        },
        onFailure = { mapApiError(it, "Failed to fetch danmaku") },
    )
}
