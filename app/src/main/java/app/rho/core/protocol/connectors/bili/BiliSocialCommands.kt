package app.rho.core.protocol.connectors.bili

import app.rho.core.model.CoreJson
import app.rho.core.protocol.cli.CliErrorCode
import app.rho.core.protocol.cli.CliResult
import app.rho.core.protocol.cli.ConnectorExecutionContext
import app.rho.core.protocol.cli.CursorScanBatch
import app.rho.core.protocol.cli.DEFAULT_FILTERED_SCAN_PAGES
import app.rho.core.protocol.cli.ParsedCliArgs
import app.rho.core.protocol.cli.parseCursorScanParams
import app.rho.core.protocol.cli.scanCursorStream
import app.rho.core.protocol.cli.suggestClosestCommand
import kotlinx.serialization.encodeToString

internal suspend fun BiliConnector.handleUser(args: List<String>, context: ConnectorExecutionContext): CliResult {
    if (args.isEmpty() || args.first() == "-h" || args.first() == "--help" || args.first() == "help") {
        return CliResult.ok(BiliCliHelp.formatUserHelp(context))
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

private suspend fun BiliConnector.handleUserInfo(args: List<String>, context: ConnectorExecutionContext): CliResult {
    val parsed = ParsedCliArgs.parse(args, emptySet(), booleanFlags = setOf("help", "h", "json"))
        .getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, "${it.message}\nUsage: ${BiliCliHelp.USAGE_USER_INFO}") }
    if (parsed.wantsHelp) return CliResult.ok(BiliCliHelp.HELP_USER_INFO)
    if (!context.hasPermission(BiliConnector.PERM_USER_INFO)) return denyPermission(BiliConnector.PERM_USER_INFO)
    val target = parsed.positionals.firstOrNull()?.trim().orEmpty()
    if (target.isEmpty()) return CliResult.error(CliErrorCode.INVALID_ARGS, "Missing creator UID or profile URL.\nUsage: ${BiliCliHelp.USAGE_USER_INFO}")

    return apiClient.getUserInfo(target, context.readCookie(), context.defaultUserAgent).fold(
        onSuccess = { u ->
            if (parsed.wantsJson) CliResult.ok(CoreJson.Default.encodeToString(u))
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

private suspend fun BiliConnector.handleUserVideos(args: List<String>, context: ConnectorExecutionContext): CliResult {
    val parsed = ParsedCliArgs.parse(
        args = args,
        valueFlags = setOf("page", "limit", "sort", "keyword"),
        shortAliases = mapOf("p" to "page", "n" to "limit", "s" to "sort", "k" to "keyword"),
        booleanFlags = setOf("help", "h", "json"),
    ).getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, "${it.message}\nUsage: ${BiliCliHelp.USAGE_USER_VIDEOS}") }
    if (parsed.wantsHelp) return CliResult.ok(BiliCliHelp.HELP_USER_VIDEOS)
    if (!context.hasPermission(BiliConnector.PERM_USER_VIDEOS)) return denyPermission(BiliConnector.PERM_USER_VIDEOS)
    val target = parsed.positionals.firstOrNull()?.trim().orEmpty()
    if (target.isEmpty()) return CliResult.error(CliErrorCode.INVALID_ARGS, "Missing creator UID or profile URL.\nUsage: ${BiliCliHelp.USAGE_USER_VIDEOS}")

    val page = parsed.intFlag("page", default = 1, min = 1, max = 50)
        .getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, it.message.orEmpty()) }
    val limit = parsed.intFlag("limit", default = 8, min = 1, max = 20)
        .getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, it.message.orEmpty()) }
    val sort = parsed.stringFlag("sort") ?: "pubdate"
    val keyword = parsed.stringFlag("keyword")

    return apiClient.getUserVideos(target, page, limit, sort, context.readCookie(), context.defaultUserAgent, keyword = keyword).fold(
        onSuccess = { res ->
            if (parsed.wantsJson) CliResult.ok(CoreJson.Default.encodeToString(res))
            else CliResult.ok(BiliCliFormatters.formatUserVideosOutput(res))
        },
        onFailure = { mapApiError(it, "Failed to fetch creator videos") },
    )
}

private suspend fun BiliConnector.handleUserSearch(args: List<String>, context: ConnectorExecutionContext): CliResult {
    val parsed = ParsedCliArgs.parse(
        args = args,
        valueFlags = setOf("page", "limit", "sort"),
        shortAliases = mapOf("p" to "page", "n" to "limit", "s" to "sort"),
        booleanFlags = setOf("help", "h", "json"),
    ).getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, "${it.message}\nUsage: ${BiliCliHelp.USAGE_USER_SEARCH}") }
    if (parsed.wantsHelp) return CliResult.ok(BiliCliHelp.HELP_USER_SEARCH)
    if (!context.hasPermission(BiliConnector.PERM_USER_VIDEOS)) return denyPermission(BiliConnector.PERM_USER_VIDEOS)
    val target = parsed.positionals.firstOrNull()?.trim().orEmpty()
    val query = parsed.positionals.drop(1).joinToString(" ").trim()
    if (target.isEmpty() || query.isEmpty()) {
        return CliResult.error(CliErrorCode.INVALID_ARGS, "Missing creator identifier or search query.\nUsage: ${BiliCliHelp.USAGE_USER_SEARCH}")
    }

    val page = parsed.intFlag("page", default = 1, min = 1, max = 50)
        .getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, it.message.orEmpty()) }
    val limit = parsed.intFlag("limit", default = 8, min = 1, max = 20)
        .getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, it.message.orEmpty()) }
    val sort = parsed.stringFlag("sort") ?: "pubdate"

    return apiClient.getUserVideos(target, page, limit, sort, context.readCookie(), context.defaultUserAgent, keyword = query).fold(
        onSuccess = { res ->
            if (parsed.wantsJson) CliResult.ok(CoreJson.Default.encodeToString(res))
            else CliResult.ok(BiliCliFormatters.formatUserVideosOutput(res))
        },
        onFailure = { mapApiError(it, "Failed to search creator videos") },
    )
}

private suspend fun BiliConnector.handleUserDynamics(args: List<String>, context: ConnectorExecutionContext): CliResult {
    val parsed = ParsedCliArgs.parse(
        args = args,
        valueFlags = setOf("offset", "limit", "since", "until", "keyword", "type", "max-pages"),
        shortAliases = mapOf("o" to "offset", "n" to "limit", "k" to "keyword", "t" to "type"),
        booleanFlags = setOf("help", "h", "json"),
    ).getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, "${it.message}\nUsage: ${BiliCliHelp.USAGE_USER_DYNAMICS}") }
    if (parsed.wantsHelp) return CliResult.ok(BiliCliHelp.HELP_USER_DYNAMICS)
    if (!context.hasPermission(BiliConnector.PERM_USER_DYNAMICS)) return denyPermission(BiliConnector.PERM_USER_DYNAMICS)
    val target = parsed.positionals.firstOrNull()?.trim().orEmpty()
    if (target.isEmpty()) return CliResult.error(CliErrorCode.INVALID_ARGS, "Missing creator UID or profile URL.\nUsage: ${BiliCliHelp.USAGE_USER_DYNAMICS}")

    val offset = parsed.stringFlag("offset").orEmpty()
    val limit = parsed.intFlag("limit", default = 10, min = 1, max = 20)
        .getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, it.message.orEmpty()) }
    val scanParams = parseCursorScanParams(parsed, supportsType = true)
        .getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, "${it.message}\nUsage: ${BiliCliHelp.USAGE_USER_DYNAMICS}") }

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
            if (parsed.wantsJson) CliResult.ok(CoreJson.Default.encodeToString(res))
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

internal suspend fun BiliConnector.handleDynamic(args: List<String>, context: ConnectorExecutionContext): CliResult {
    if (args.isEmpty() || args.first() == "-h" || args.first() == "--help" || args.first() == "help") {
        return CliResult.ok(BiliCliHelp.formatDynamicHelp(context))
    }
    val firstLower = args.first().lowercase()
    if (firstLower == "comments" || firstLower == "comment") {
        return handleDynamicComments(args.drop(1), context)
    }
    val tail = if (firstLower == "detail" || firstLower == "info" || firstLower == "show") args.drop(1) else args
    val parsed = ParsedCliArgs.parse(tail, emptySet(), booleanFlags = setOf("help", "h", "json"))
        .getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, "${it.message}\nUsage: ${BiliCliHelp.USAGE_DYNAMIC_DETAIL}") }
    if (parsed.wantsHelp) return CliResult.ok(BiliCliHelp.HELP_DYNAMIC_DETAIL)
    if (!context.hasPermission(BiliConnector.PERM_USER_DYNAMICS)) return denyPermission(BiliConnector.PERM_USER_DYNAMICS)
    val target = parsed.positionals.firstOrNull()?.trim().orEmpty()
    if (target.isEmpty()) return CliResult.error(CliErrorCode.INVALID_ARGS, "Missing dynamic ID or URL.\nUsage: ${BiliCliHelp.USAGE_DYNAMIC_DETAIL}")

    return apiClient.getDynamicDetail(target, context.readCookie(), context.defaultUserAgent).fold(
        onSuccess = { item ->
            if (parsed.wantsJson) CliResult.ok(CoreJson.Default.encodeToString(item))
            else CliResult.ok(BiliCliFormatters.formatDynamicDetailOutput(item))
        },
        onFailure = { mapApiError(it, "Failed to fetch dynamic detail") },
    )
}

private suspend fun BiliConnector.handleDynamicComments(args: List<String>, context: ConnectorExecutionContext): CliResult {
    val parsed = ParsedCliArgs.parse(
        args = args,
        valueFlags = setOf("sort", "page", "limit"),
        shortAliases = mapOf("s" to "sort", "p" to "page", "n" to "limit"),
        booleanFlags = setOf("help", "h", "json", "full"),
    ).getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, "${it.message}\nUsage: ${BiliCliHelp.USAGE_DYNAMIC_COMMENTS}") }
    if (parsed.wantsHelp) return CliResult.ok(BiliCliHelp.HELP_DYNAMIC_COMMENTS)
    if (!context.hasPermission(BiliConnector.PERM_USER_DYNAMICS)) return denyPermission(BiliConnector.PERM_USER_DYNAMICS)
    val target = parsed.positionals.firstOrNull()?.trim().orEmpty()
    if (target.isEmpty()) return CliResult.error(CliErrorCode.INVALID_ARGS, "Missing dynamic ID or URL.\nUsage: ${BiliCliHelp.USAGE_DYNAMIC_COMMENTS}")

    val sort = parsed.stringFlag("sort") ?: "hot"
    val page = parsed.intFlag("page", default = 1, min = 1, max = 50)
        .getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, it.message.orEmpty()) }
    val limit = parsed.intFlag("limit", default = 10, min = 1, max = 20)
        .getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, it.message.orEmpty()) }
    val full = parsed.hasFlag("full")

    return apiClient.getDynamicComments(target, sort, page, limit, context.readCookie(), context.defaultUserAgent, full = full).fold(
        onSuccess = { res ->
            if (parsed.wantsJson) CliResult.ok(CoreJson.Default.encodeToString(res))
            else CliResult.ok(BiliCliFormatters.formatDynamicCommentsOutput(res, full = full))
        },
        onFailure = { mapApiError(it, "Failed to fetch dynamic comments") },
    )
}

internal suspend fun BiliConnector.handleMe(args: List<String>, context: ConnectorExecutionContext): CliResult {
    if (args.isEmpty() || args.first() == "-h" || args.first() == "--help" || args.first() == "help") {
        return CliResult.ok(BiliCliHelp.formatMeHelp(context))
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

private suspend fun BiliConnector.handleMeTimeline(args: List<String>, context: ConnectorExecutionContext): CliResult {
    val parsed = ParsedCliArgs.parse(
        args = args,
        valueFlags = setOf("type", "offset", "limit", "since", "until", "keyword", "max-pages"),
        shortAliases = mapOf("t" to "type", "o" to "offset", "n" to "limit", "k" to "keyword"),
        booleanFlags = setOf("help", "h", "json"),
    ).getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, "${it.message}\nUsage: ${BiliCliHelp.USAGE_ME_TIMELINE}") }
    if (parsed.wantsHelp) return CliResult.ok(BiliCliHelp.HELP_ME_TIMELINE)
    if (!context.hasPermission(BiliConnector.PERM_ME_TIMELINE)) return denyPermission(BiliConnector.PERM_ME_TIMELINE)
    val cookie = context.readCookie()
        ?: return CliResult.error(CliErrorCode.AUTH_REQUIRED, "Bilibili sign-in is required to view the following timeline. Ask the user to sign in under Settings -> Tools -> Connectors -> Bilibili.")

    val offset = parsed.stringFlag("offset").orEmpty()
    val limit = parsed.intFlag("limit", default = 10, min = 1, max = 20)
        .getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, it.message.orEmpty()) }
    val scanParams = parseCursorScanParams(parsed, supportsType = true)
        .getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, "${it.message}\nUsage: ${BiliCliHelp.USAGE_ME_TIMELINE}") }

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
            if (parsed.wantsJson) CliResult.ok(CoreJson.Default.encodeToString(res))
            else CliResult.ok(BiliCliFormatters.formatFollowingTimelineOutput(res))
        },
        onFailure = { mapApiError(it, "Failed to fetch following timeline") },
    )
}

private suspend fun BiliConnector.handleMeInfo(args: List<String>, context: ConnectorExecutionContext): CliResult {
    val parsed = ParsedCliArgs.parse(args, emptySet(), booleanFlags = setOf("help", "h", "json"))
        .getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, it.message.orEmpty()) }
    if (parsed.wantsHelp) return CliResult.ok(BiliCliHelp.HELP_ME_INFO)
    if (!context.hasPermission(BiliConnector.PERM_ME_INFO)) return denyPermission(BiliConnector.PERM_ME_INFO)
    val cookie = context.readCookie()
        ?: return CliResult.error(CliErrorCode.AUTH_REQUIRED, "Bilibili sign-in is required to view account info. Ask the user to sign in under Settings -> Tools -> Connectors -> Bilibili.")

    return apiClient.fetchNavInfo(cookie, context.defaultUserAgent).fold(
        onSuccess = { nav ->
            if (!nav.isLogin) {
                CliResult.error(CliErrorCode.AUTH_REQUIRED, "Bilibili session expired; ask the user to sign in again.")
            } else if (parsed.wantsJson) {
                CliResult.ok(CoreJson.Default.encodeToString(nav))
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

private suspend fun BiliConnector.handleMeHistory(args: List<String>, context: ConnectorExecutionContext): CliResult {
    val parsed = ParsedCliArgs.parse(
        args = args,
        valueFlags = setOf("limit"),
        shortAliases = mapOf("n" to "limit"),
        booleanFlags = setOf("help", "h", "json"),
    ).getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, it.message.orEmpty()) }
    if (parsed.wantsHelp) return CliResult.ok(BiliCliHelp.HELP_ME_HISTORY)
    if (!context.hasPermission(BiliConnector.PERM_ME_HISTORY)) return denyPermission(BiliConnector.PERM_ME_HISTORY)
    val limit = parsed.intFlag("limit", default = 10, min = 1, max = 20)
        .getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, it.message.orEmpty()) }

    return apiClient.getHistory(limit, context.readCookie(), context.defaultUserAgent).fold(
        onSuccess = { items ->
            if (parsed.wantsJson) CliResult.ok(CoreJson.Default.encodeToString(items))
            else if (items.isEmpty()) CliResult.ok("暂无观看历史记录。")
            else CliResult.ok(buildString {
                appendLine("最近观看历史（${items.size} 条）：")
                items.forEachIndexed { idx, h ->
                    val prog = if (h.progressSec < 0) "已看完" else "${BiliCliFormatters.formatDurationSec(h.progressSec)}/${BiliCliFormatters.formatDurationSec(h.durationSec)}"
                    appendLine("${idx + 1}. [${h.bvid}] ${h.title} | UP: ${h.author} | $prog | ${h.viewAt.ifBlank { "未知时间" }}")
                }
                append("提示：查看详情 -> bili video info <BV号>")
            })
        },
        onFailure = { mapApiError(it, "Failed to fetch watch history") },
    )
}

private suspend fun BiliConnector.handleMeFavorites(args: List<String>, context: ConnectorExecutionContext): CliResult {
    val parsed = ParsedCliArgs.parse(
        args = args,
        valueFlags = setOf("page", "limit"),
        shortAliases = mapOf("p" to "page", "n" to "limit"),
        booleanFlags = setOf("help", "h", "json"),
    ).getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, it.message.orEmpty()) }
    if (parsed.wantsHelp) return CliResult.ok(BiliCliHelp.HELP_ME_FAVORITES)
    if (!context.hasPermission(BiliConnector.PERM_ME_FAVORITES)) return denyPermission(BiliConnector.PERM_ME_FAVORITES)

    val folderIdArg = parsed.positionals.firstOrNull()?.trim()
    if (folderIdArg.isNullOrEmpty()) {
        return apiClient.getFavoriteFolders(context.readCookie(), context.defaultUserAgent).fold(
            onSuccess = { folders ->
                if (parsed.wantsJson) CliResult.ok(CoreJson.Default.encodeToString(folders))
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
    val limit = parsed.intFlag("limit", default = 10, min = 1, max = 20)
        .getOrElse { return CliResult.error(CliErrorCode.INVALID_ARGS, it.message.orEmpty()) }

    return apiClient.getFavoriteItems(folderId, page, limit, context.readCookie(), context.defaultUserAgent).fold(
        onSuccess = { res ->
            if (parsed.wantsJson) CliResult.ok(CoreJson.Default.encodeToString(res))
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
