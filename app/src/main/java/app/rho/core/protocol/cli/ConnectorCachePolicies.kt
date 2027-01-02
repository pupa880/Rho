package app.rho.core.protocol.cli

import app.rho.core.protocol.connectors.bili.BiliConnector
import app.rho.core.protocol.connectors.bili.BiliDynamicIdParser
import app.rho.core.protocol.connectors.bili.BiliUserIdParser
import app.rho.core.protocol.connectors.bili.BiliVideoIdParser
import app.rho.core.protocol.connectors.bili.BiliVideoRef
import app.rho.core.protocol.connectors.douban.DoubanConnector
import app.rho.core.protocol.connectors.hupu.HupuConnector
import app.rho.core.protocol.connectors.weibo.WeiboConnector
import app.rho.core.protocol.connectors.weibo.WeiboIdParser

/**
 * Centralized cache policy and canonical-key resolvers for read-only built-in connectors.
 *
 * Every resolver MUST:
 * 1. Return `null` for help invocations, invalid arguments, denied permissions, or missing auth
 *    so the connector's normal `execute()` path produces standard help/error responses.
 * 2. Return `null` for dynamic/random feeds or fast-changing personal state (`bili recommend`,
 *    `bili me history`, `hupu home`).
 * 3. Normalize equivalent arguments (short/long flags, defaults, video/user URLs) into a stable key.
 */
internal object ConnectorCachePolicies {

    fun resolveReadOnly(args: List<String>, context: ConnectorExecutionContext, connector: ReadOnlyConnector): ConnectorCachePolicy? =
        connector.cachePolicy(args, context)

    private const val MIN_MS: Long = 60_000L

    fun resolveBili(args: List<String>, context: ConnectorExecutionContext): ConnectorCachePolicy? {
        if (args.isEmpty() || isHelpToken(args.first())) return null
        val group = args.first().lowercase()
        val rest = args.drop(1)
        return when (group) {
            "search" -> resolveBiliSearch(rest, context)
            "popular", "hot" -> resolveBiliPopular(rest, context)
            "recommend", "rcmd", "feed" -> null
            "video" -> resolveBiliVideo(rest, context)
            "user", "up" -> resolveBiliUser(rest, context)
            "dynamic", "dyn" -> resolveBiliDynamic(rest, context)
            "me", "account" -> resolveBiliMe(rest, context)
            else -> null
        }
    }

    private fun resolveBiliSearch(args: List<String>, context: ConnectorExecutionContext): ConnectorCachePolicy? {
        if (!context.hasPermission(BiliConnector.PERM_SEARCH)) return null
        val parsed = ParsedCliArgs.parse(
            args = args,
            valueFlags = setOf("type", "page", "limit", "sort"),
            shortAliases = mapOf("t" to "type", "p" to "page", "n" to "limit", "s" to "sort"),
            booleanFlags = setOf("help", "h", "json"),
        ).getOrNull() ?: return null
        if (parsed.wantsHelp) return null
        val query = parsed.positionals.joinToString(" ").trim()
        if (query.isEmpty()) return null
        val rawType = (parsed.stringFlag("type") ?: "video").lowercase()
        val type = if (rawType == "user" || rawType == "up") "user" else "video"
        val page = parsed.intFlag("page", default = 1, min = 1, max = 50).getOrNull() ?: return null
        val limit = parsed.intFlag("limit", default = 8, min = 1, max = 20).getOrNull() ?: return null
        val sort = if (type == "video") (parsed.stringFlag("sort") ?: "default").lowercase() else ""
        return ConnectorCachePolicy(
            canonicalKey = "search|type=$type|q=$query|p=$page|n=$limit|s=$sort|json=${parsed.wantsJson}",
            ttlMs = 5 * MIN_MS,
            scopeByAuth = true,
        )
    }

    private fun resolveBiliPopular(args: List<String>, context: ConnectorExecutionContext): ConnectorCachePolicy? {
        if (!context.hasPermission(BiliConnector.PERM_POPULAR)) return null
        val parsed = ParsedCliArgs.parse(
            args = args,
            valueFlags = setOf("page", "limit"),
            shortAliases = mapOf("p" to "page", "n" to "limit"),
            booleanFlags = setOf("help", "h", "json"),
        ).getOrNull() ?: return null
        if (parsed.wantsHelp) return null
        val page = parsed.intFlag("page", default = 1, min = 1, max = 20).getOrNull() ?: return null
        val limit = parsed.intFlag("limit", default = 10, min = 1, max = 20).getOrNull() ?: return null
        return ConnectorCachePolicy(
            canonicalKey = "popular|p=$page|n=$limit|json=${parsed.wantsJson}",
            ttlMs = 5 * MIN_MS,
            scopeByAuth = false,
        )
    }

    private fun resolveBiliVideo(args: List<String>, context: ConnectorExecutionContext): ConnectorCachePolicy? {
        if (args.isEmpty() || isHelpToken(args.first())) return null
        val action = args.first().lowercase()
        val rest = args.drop(1)
        return when (action) {
            "info" -> {
                if (!context.hasPermission(BiliConnector.PERM_VIDEO_INFO)) return null
                val parsed = ParsedCliArgs.parse(rest, emptySet(), booleanFlags = setOf("help", "h", "json"))
                    .getOrNull() ?: return null
                if (parsed.wantsHelp) return null
                val target = parsed.positionals.firstOrNull()?.trim().orEmpty()
                if (target.isEmpty()) return null
                val normTarget = normalizeBiliVideoRef(target)
                ConnectorCachePolicy(
                    canonicalKey = "video.info|t=$normTarget|json=${parsed.wantsJson}",
                    ttlMs = 30 * MIN_MS,
                    scopeByAuth = false,
                )
            }
            "related", "rcmd" -> {
                if (!context.hasPermission(BiliConnector.PERM_RECOMMEND)) return null
                val parsed = ParsedCliArgs.parse(
                    args = rest,
                    valueFlags = setOf("limit"),
                    shortAliases = mapOf("n" to "limit"),
                    booleanFlags = setOf("help", "h", "json"),
                ).getOrNull() ?: return null
                if (parsed.wantsHelp) return null
                val target = parsed.positionals.firstOrNull()?.trim().orEmpty()
                if (target.isEmpty()) return null
                val limit = parsed.intFlag("limit", default = 8, min = 1, max = 20).getOrNull() ?: return null
                val normTarget = normalizeBiliVideoRef(target)
                ConnectorCachePolicy(
                    canonicalKey = "video.related|t=$normTarget|n=$limit|json=${parsed.wantsJson}",
                    ttlMs = 10 * MIN_MS,
                    scopeByAuth = false,
                )
            }
            "subtitle", "sub" -> {
                if (!context.hasPermission(BiliConnector.PERM_VIDEO_SUBTITLE)) return null
                val parsed = ParsedCliArgs.parse(
                    args = rest,
                    valueFlags = setOf("part", "lang", "offset", "limit"),
                    shortAliases = mapOf("p" to "part", "l" to "lang", "n" to "limit", "o" to "offset"),
                    booleanFlags = setOf("help", "h", "json", "timestamps", "ts"),
                ).getOrNull() ?: return null
                if (parsed.wantsHelp) return null
                val target = parsed.positionals.firstOrNull()?.trim().orEmpty()
                if (target.isEmpty()) return null
                val part = parsed.intFlag("part", default = 1, min = 1, max = 999).getOrNull() ?: return null
                val offset = parsed.intFlag("offset", default = 0, min = 0).getOrNull() ?: return null
                val limit = parsed.intFlag("limit", default = 4000, min = 100, max = 20_000).getOrNull() ?: return null
                val lang = parsed.stringFlag("lang").orEmpty().lowercase()
                val withTs = parsed.hasFlag("timestamps", "ts")
                val normTarget = normalizeBiliVideoRef(target)
                ConnectorCachePolicy(
                    canonicalKey = "video.subtitle|t=$normTarget|p=$part|l=$lang|o=$offset|n=$limit|ts=$withTs|json=${parsed.wantsJson}",
                    ttlMs = 60 * MIN_MS,
                    scopeByAuth = true,
                )
            }
            "comments", "comment" -> {
                if (!context.hasPermission(BiliConnector.PERM_VIDEO_COMMENTS)) return null
                val parsed = ParsedCliArgs.parse(
                    args = rest,
                    valueFlags = setOf("sort", "page", "limit"),
                    shortAliases = mapOf("s" to "sort", "p" to "page", "n" to "limit"),
                    booleanFlags = setOf("help", "h", "json", "full"),
                ).getOrNull() ?: return null
                if (parsed.wantsHelp) return null
                val target = parsed.positionals.firstOrNull()?.trim().orEmpty()
                if (target.isEmpty()) return null
                val sort = (parsed.stringFlag("sort") ?: "hot").lowercase()
                val page = parsed.intFlag("page", default = 1, min = 1, max = 50).getOrNull() ?: return null
                val limit = parsed.intFlag("limit", default = 10, min = 1, max = 20).getOrNull() ?: return null
                val normTarget = normalizeBiliVideoRef(target)
                val fullSuffix = if (parsed.hasFlag("full")) "|full=true" else ""
                ConnectorCachePolicy(
                    canonicalKey = "video.comments|t=$normTarget|s=$sort|p=$page|n=$limit|json=${parsed.wantsJson}$fullSuffix",
                    ttlMs = 5 * MIN_MS,
                    scopeByAuth = false,
                )
            }
            "danmaku", "dm" -> {
                if (!context.hasPermission(BiliConnector.PERM_VIDEO_DANMAKU)) return null
                val parsed = ParsedCliArgs.parse(
                    args = rest,
                    valueFlags = setOf("part", "limit"),
                    shortAliases = mapOf("p" to "part", "n" to "limit"),
                    booleanFlags = setOf("help", "h", "json"),
                ).getOrNull() ?: return null
                if (parsed.wantsHelp) return null
                val target = parsed.positionals.firstOrNull()?.trim().orEmpty()
                if (target.isEmpty()) return null
                val part = parsed.intFlag("part", default = 1, min = 1, max = 999).getOrNull() ?: return null
                val limit = parsed.intFlag("limit", default = 80, min = 1, max = 300).getOrNull() ?: return null
                val normTarget = normalizeBiliVideoRef(target)
                ConnectorCachePolicy(
                    canonicalKey = "video.danmaku|t=$normTarget|p=$part|n=$limit|json=${parsed.wantsJson}",
                    ttlMs = 5 * MIN_MS,
                    scopeByAuth = false,
                )
            }
            else -> null
        }
    }

    private fun resolveBiliUser(args: List<String>, context: ConnectorExecutionContext): ConnectorCachePolicy? {
        if (args.isEmpty() || isHelpToken(args.first())) return null
        val action = args.first().lowercase()
        val rest = args.drop(1)
        return when (action) {
            "followings" -> null // Always check current server privacy; never serve an older public list.
            "info" -> {
                if (!context.hasPermission(BiliConnector.PERM_USER_INFO)) return null
                val parsed = ParsedCliArgs.parse(rest, emptySet(), booleanFlags = setOf("help", "h", "json"))
                    .getOrNull() ?: return null
                if (parsed.wantsHelp) return null
                val target = parsed.positionals.firstOrNull()?.trim().orEmpty()
                if (target.isEmpty()) return null
                val normTarget = normalizeBiliUserRef(target)
                ConnectorCachePolicy(
                    canonicalKey = "user.info|u=$normTarget|json=${parsed.wantsJson}",
                    ttlMs = 15 * MIN_MS,
                    scopeByAuth = false,
                )
            }
            "videos", "video" -> {
                if (!context.hasPermission(BiliConnector.PERM_USER_VIDEOS)) return null
                val parsed = ParsedCliArgs.parse(
                    args = rest,
                    valueFlags = setOf("page", "limit", "sort", "keyword"),
                    shortAliases = mapOf("p" to "page", "n" to "limit", "s" to "sort", "k" to "keyword"),
                    booleanFlags = setOf("help", "h", "json"),
                ).getOrNull() ?: return null
                if (parsed.wantsHelp) return null
                val target = parsed.positionals.firstOrNull()?.trim().orEmpty()
                if (target.isEmpty()) return null
                val page = parsed.intFlag("page", default = 1, min = 1, max = 50).getOrNull() ?: return null
                val limit = parsed.intFlag("limit", default = 8, min = 1, max = 20).getOrNull() ?: return null
                val sort = (parsed.stringFlag("sort") ?: "pubdate").lowercase()
                val keyword = parsed.stringFlag("keyword")?.trim().orEmpty()
                val normTarget = normalizeBiliUserRef(target)
                ConnectorCachePolicy(
                    canonicalKey = "user.videos|u=$normTarget|p=$page|n=$limit|s=$sort|k=$keyword|json=${parsed.wantsJson}",
                    ttlMs = 5 * MIN_MS,
                    scopeByAuth = false,
                )
            }
            "search" -> {
                if (!context.hasPermission(BiliConnector.PERM_USER_VIDEOS)) return null
                val parsed = ParsedCliArgs.parse(
                    args = rest,
                    valueFlags = setOf("page", "limit", "sort"),
                    shortAliases = mapOf("p" to "page", "n" to "limit", "s" to "sort"),
                    booleanFlags = setOf("help", "h", "json"),
                ).getOrNull() ?: return null
                if (parsed.wantsHelp) return null
                val target = parsed.positionals.firstOrNull()?.trim().orEmpty()
                val query = parsed.positionals.drop(1).joinToString(" ").trim()
                if (target.isEmpty() || query.isEmpty()) return null
                val page = parsed.intFlag("page", default = 1, min = 1, max = 50).getOrNull() ?: return null
                val limit = parsed.intFlag("limit", default = 8, min = 1, max = 20).getOrNull() ?: return null
                val sort = (parsed.stringFlag("sort") ?: "pubdate").lowercase()
                val normTarget = normalizeBiliUserRef(target)
                ConnectorCachePolicy(
                    canonicalKey = "user.videos|u=$normTarget|p=$page|n=$limit|s=$sort|k=$query|json=${parsed.wantsJson}",
                    ttlMs = 5 * MIN_MS,
                    scopeByAuth = false,
                )
            }
            "dynamics", "dynamic", "dyn" -> {
                if (!context.hasPermission(BiliConnector.PERM_USER_DYNAMICS)) return null
                val parsed = ParsedCliArgs.parse(
                    args = rest,
                    valueFlags = setOf("offset", "limit", "since", "until", "keyword", "type", "max-pages"),
                    shortAliases = mapOf("o" to "offset", "n" to "limit", "k" to "keyword", "t" to "type"),
                    booleanFlags = setOf("help", "h", "json"),
                ).getOrNull() ?: return null
                if (parsed.wantsHelp) return null
                val target = parsed.positionals.firstOrNull()?.trim().orEmpty()
                if (target.isEmpty()) return null
                val offset = parsed.stringFlag("offset").orEmpty()
                val limit = parsed.intFlag("limit", default = 10, min = 1, max = 20).getOrNull() ?: return null
                val scan = parseCursorScanParams(parsed, supportsType = true).getOrNull() ?: return null
                val normTarget = normalizeBiliUserRef(target)
                ConnectorCachePolicy(
                    canonicalKey = "user.dynamics|u=$normTarget|o=$offset|n=$limit|s=${scan.sinceSec}|un=${scan.untilSec}|k=${scan.keyword}|t=${scan.typeFilter}|mp=${scan.maxPages}|json=${parsed.wantsJson}",
                    ttlMs = 5 * MIN_MS,
                    scopeByAuth = true,
                )
            }
            else -> null
        }
    }

    private fun resolveBiliDynamic(args: List<String>, context: ConnectorExecutionContext): ConnectorCachePolicy? {
        if (args.isEmpty() || isHelpToken(args.first())) return null
        if (!context.hasPermission(BiliConnector.PERM_USER_DYNAMICS)) return null
        val firstLower = args.first().lowercase()
        if (firstLower == "comments" || firstLower == "comment") {
            val parsed = ParsedCliArgs.parse(
                args = args.drop(1),
                valueFlags = setOf("sort", "page", "limit"),
                shortAliases = mapOf("s" to "sort", "p" to "page", "n" to "limit"),
                booleanFlags = setOf("help", "h", "json", "full"),
            ).getOrNull() ?: return null
            if (parsed.wantsHelp) return null
            val target = parsed.positionals.firstOrNull()?.trim().orEmpty()
            val dynId = BiliDynamicIdParser.parse(target) ?: return null
            val sort = (parsed.stringFlag("sort") ?: "hot").lowercase()
            val page = parsed.intFlag("page", default = 1, min = 1, max = 50).getOrNull() ?: return null
            val limit = parsed.intFlag("limit", default = 10, min = 1, max = 20).getOrNull() ?: return null
            val fullSuffix = if (parsed.hasFlag("full")) "|full=true" else ""
            return ConnectorCachePolicy(
                canonicalKey = "dynamic.comments|id=$dynId|s=$sort|p=$page|n=$limit|json=${parsed.wantsJson}$fullSuffix",
                ttlMs = 5 * MIN_MS,
                scopeByAuth = false,
            )
        }
        val tail = if (firstLower == "detail" || firstLower == "info" || firstLower == "show") args.drop(1) else args
        val parsed = ParsedCliArgs.parse(tail, emptySet(), booleanFlags = setOf("help", "h", "json"))
            .getOrNull() ?: return null
        if (parsed.wantsHelp) return null
        val target = parsed.positionals.firstOrNull()?.trim().orEmpty()
        val dynId = BiliDynamicIdParser.parse(target) ?: return null
        return ConnectorCachePolicy(
            canonicalKey = "dynamic.detail|id=$dynId|json=${parsed.wantsJson}",
            ttlMs = 10 * MIN_MS,
            scopeByAuth = false,
        )
    }

    private fun resolveBiliMe(args: List<String>, context: ConnectorExecutionContext): ConnectorCachePolicy? {
        if (args.isEmpty() || isHelpToken(args.first()) || !context.isLoggedIn) return null
        val action = args.first().lowercase()
        val rest = args.drop(1)
        return when (action) {
            "info" -> {
                if (!context.hasPermission(BiliConnector.PERM_ME_INFO)) return null
                val parsed = ParsedCliArgs.parse(rest, emptySet(), booleanFlags = setOf("help", "h", "json"))
                    .getOrNull() ?: return null
                if (parsed.wantsHelp) return null
                ConnectorCachePolicy(
                    canonicalKey = "me.info|json=${parsed.wantsJson}",
                    ttlMs = 5 * MIN_MS,
                    scopeByAuth = true,
                )
            }
            "history", "timeline", "following", "dynamics", "dyn" -> null
            "favorites", "fav", "favs" -> {
                if (!context.hasPermission(BiliConnector.PERM_ME_FAVORITES)) return null
                val parsed = ParsedCliArgs.parse(
                    args = rest,
                    valueFlags = setOf("page", "limit"),
                    shortAliases = mapOf("p" to "page", "n" to "limit"),
                    booleanFlags = setOf("help", "h", "json"),
                ).getOrNull() ?: return null
                if (parsed.wantsHelp) return null
                val folderIdArg = parsed.positionals.firstOrNull()?.trim()
                if (folderIdArg.isNullOrEmpty()) {
                    ConnectorCachePolicy(
                        canonicalKey = "me.favorites.folders|json=${parsed.wantsJson}",
                        ttlMs = 3 * MIN_MS,
                        scopeByAuth = true,
                    )
                } else {
                    val folderId = folderIdArg.removePrefix("ml").removePrefix("id:").toLongOrNull() ?: return null
                    val page = parsed.intFlag("page", default = 1, min = 1, max = 50).getOrNull() ?: return null
                    val limit = parsed.intFlag("limit", default = 15, min = 1, max = 20).getOrNull() ?: return null
                    ConnectorCachePolicy(
                        canonicalKey = "me.favorites.items|f=$folderId|p=$page|n=$limit|json=${parsed.wantsJson}",
                        ttlMs = 3 * MIN_MS,
                        scopeByAuth = true,
                    )
                }
            }
            else -> null
        }
    }

    fun resolveDouban(args: List<String>, context: ConnectorExecutionContext): ConnectorCachePolicy? {
        if (args.isEmpty() || isHelpToken(args.first())) return null
        val sub = args.first().lowercase()
        val rest = args.drop(1)
        return when (sub) {
            "search" -> {
                if (!context.hasPermission(DoubanConnector.PERM_SEARCH)) return null
                val parsed = ParsedCliArgs.parse(
                    args = rest,
                    valueFlags = setOf("type", "start", "count", "limit"),
                    shortAliases = mapOf("t" to "type", "n" to "count"),
                ).getOrNull() ?: return null
                if (parsed.wantsHelp) return null
                val query = parsed.positionals.joinToString(" ").trim()
                if (query.isEmpty()) return null
                val category = parsed.stringFlag("type")?.lowercase() ?: "movie"
                if (category == "all" && !context.isLoggedIn) return null
                val start = parsed.intFlag("start", default = 0, min = 0, max = 5000).getOrNull() ?: return null
                val count = parsed.intFlag("count", "limit", default = 10, min = 1, max = 50).getOrNull() ?: return null
                ConnectorCachePolicy(
                    canonicalKey = "search|type=$category|q=$query|s=$start|n=$count|json=${parsed.wantsJson}",
                    ttlMs = 10 * MIN_MS,
                    scopeByAuth = category == "all",
                )
            }
            "suggest", "suggestion" -> {
                if (!context.hasPermission(DoubanConnector.PERM_SEARCH)) return null
                val parsed = ParsedCliArgs.parse(rest, valueFlags = emptySet()).getOrNull() ?: return null
                if (parsed.wantsHelp) return null
                val query = parsed.positionals.joinToString(" ").trim()
                if (query.isEmpty()) return null
                ConnectorCachePolicy(
                    canonicalKey = "suggest|q=$query|json=${parsed.wantsJson}",
                    ttlMs = 10 * MIN_MS,
                    scopeByAuth = false,
                )
            }
            "chart", "top", "collection" -> {
                if (!context.hasPermission(DoubanConnector.PERM_CHART)) return null
                val parsed = ParsedCliArgs.parse(
                    args = rest,
                    valueFlags = setOf("start", "count", "limit"),
                    shortAliases = mapOf("n" to "count"),
                ).getOrNull() ?: return null
                if (parsed.wantsHelp) return null
                val colId = parsed.positionals.firstOrNull()?.takeIf { it.isNotBlank() } ?: "movie_top250"
                val start = parsed.intFlag("start", default = 0, min = 0, max = 5000).getOrNull() ?: return null
                val count = parsed.intFlag("count", "limit", default = 15, min = 1, max = 50).getOrNull() ?: return null
                val ttl = if (colId.contains("top250", ignoreCase = true)) 60 * MIN_MS else 10 * MIN_MS
                ConnectorCachePolicy(
                    canonicalKey = "chart|id=${colId.lowercase()}|s=$start|n=$count|json=${parsed.wantsJson}",
                    ttlMs = ttl,
                    scopeByAuth = false,
                )
            }
            "info", "detail", "subject" -> {
                if (!context.hasPermission(DoubanConnector.PERM_SUBJECT_INFO)) return null
                val parsed = ParsedCliArgs.parse(rest, valueFlags = emptySet()).getOrNull() ?: return null
                if (parsed.wantsHelp) return null
                val (type, subjectId) = resolveDoubanTypeAndId(parsed.positionals) ?: return null
                ConnectorCachePolicy(
                    canonicalKey = "info|$type:$subjectId|json=${parsed.wantsJson}",
                    ttlMs = 30 * MIN_MS,
                    scopeByAuth = true,
                )
            }
            "rating", "score" -> {
                if (!context.hasPermission(DoubanConnector.PERM_SUBJECT_INFO)) return null
                val parsed = ParsedCliArgs.parse(rest, valueFlags = emptySet()).getOrNull() ?: return null
                if (parsed.wantsHelp) return null
                val (type, subjectId) = resolveDoubanTypeAndId(parsed.positionals) ?: return null
                ConnectorCachePolicy(
                    canonicalKey = "rating|$type:$subjectId|json=${parsed.wantsJson}",
                    ttlMs = 30 * MIN_MS,
                    scopeByAuth = false,
                )
            }
            "comments", "comment" -> {
                if (!context.hasPermission(DoubanConnector.PERM_COMMENTS)) return null
                val parsed = ParsedCliArgs.parse(
                    args = rest,
                    valueFlags = setOf("sort", "start", "count", "limit"),
                    shortAliases = mapOf("n" to "count"),
                ).getOrNull() ?: return null
                if (parsed.wantsHelp) return null
                val (type, subjectId) = resolveDoubanTypeAndId(parsed.positionals) ?: return null
                val sort = parsed.stringFlag("sort")?.lowercase() ?: "hot"
                val start = parsed.intFlag("start", default = 0, min = 0, max = 5000).getOrNull() ?: return null
                val count = parsed.intFlag("count", "limit", default = 15, min = 1, max = 50).getOrNull() ?: return null
                ConnectorCachePolicy(
                    canonicalKey = "comments|$type:$subjectId|sort=$sort|s=$start|n=$count|json=${parsed.wantsJson}",
                    ttlMs = 10 * MIN_MS,
                    scopeByAuth = false,
                )
            }
            "reviews", "review" -> {
                if (!context.hasPermission(DoubanConnector.PERM_REVIEWS)) return null
                val parsed = ParsedCliArgs.parse(
                    args = rest,
                    valueFlags = setOf("start", "count", "limit"),
                    shortAliases = mapOf("n" to "count"),
                ).getOrNull() ?: return null
                if (parsed.wantsHelp) return null
                val (type, subjectId) = resolveDoubanTypeAndId(parsed.positionals) ?: return null
                val start = parsed.intFlag("start", default = 0, min = 0, max = 5000).getOrNull() ?: return null
                val count = parsed.intFlag("count", "limit", default = 10, min = 1, max = 50).getOrNull() ?: return null
                ConnectorCachePolicy(
                    canonicalKey = "reviews|$type:$subjectId|s=$start|n=$count|json=${parsed.wantsJson}",
                    ttlMs = 10 * MIN_MS,
                    scopeByAuth = false,
                )
            }
            "user" -> resolveDoubanUser(rest, context)
            "me" -> resolveDoubanMe(rest, context)
            else -> null
        }
    }

    private fun resolveDoubanUser(args: List<String>, context: ConnectorExecutionContext): ConnectorCachePolicy? {
        if (!context.hasPermission(DoubanConnector.PERM_USER_INFO)) return null
        val action = args.firstOrNull()?.lowercase() ?: return null
        val parsed = ParsedCliArgs.parse(
            args = args.drop(1),
            valueFlags = setOf("type", "status", "start", "count", "limit"),
            shortAliases = mapOf("t" to "type", "n" to "count"),
        ).getOrNull() ?: return null
        if (parsed.wantsHelp) return null
        val userId = parsed.positionals.firstOrNull()?.takeIf { it.isNotBlank() } ?: return null
        return when (action) {
            "info" -> ConnectorCachePolicy(
                canonicalKey = "user.info|u=$userId|json=${parsed.wantsJson}",
                ttlMs = 10 * MIN_MS,
                scopeByAuth = false,
            )
            "interests", "marks" -> {
                val type = (parsed.stringFlag("type") ?: "movie").lowercase()
                val status = parsed.stringFlag("status")?.lowercase().orEmpty()
                val start = parsed.intFlag("start", default = 0, min = 0, max = 5000).getOrNull() ?: return null
                val count = parsed.intFlag("count", "limit", default = 15, min = 1, max = 50).getOrNull() ?: return null
                ConnectorCachePolicy(
                    canonicalKey = "user.interests|u=$userId|t=$type|st=$status|s=$start|n=$count|json=${parsed.wantsJson}",
                    ttlMs = 10 * MIN_MS,
                    scopeByAuth = false,
                )
            }
            "reviews" -> {
                val type = (parsed.stringFlag("type") ?: "movie").lowercase()
                val start = parsed.intFlag("start", default = 0, min = 0, max = 5000).getOrNull() ?: return null
                val count = parsed.intFlag("count", "limit", default = 10, min = 1, max = 50).getOrNull() ?: return null
                ConnectorCachePolicy(
                    canonicalKey = "user.reviews|u=$userId|t=$type|s=$start|n=$count|json=${parsed.wantsJson}",
                    ttlMs = 10 * MIN_MS,
                    scopeByAuth = false,
                )
            }
            else -> null
        }
    }

    private fun resolveDoubanMe(args: List<String>, context: ConnectorExecutionContext): ConnectorCachePolicy? {
        if (!context.hasPermission(DoubanConnector.PERM_ME) || !context.isLoggedIn) return null
        val action = args.firstOrNull()?.lowercase() ?: "info"
        val rest = args.drop(1)
        return when (action) {
            "info" -> {
                val wantJson = rest.any { it == "--json" }
                ConnectorCachePolicy(
                    canonicalKey = "me.info|json=$wantJson",
                    ttlMs = 3 * MIN_MS,
                    scopeByAuth = true,
                )
            }
            "interest", "mark" -> {
                val parsed = ParsedCliArgs.parse(rest, valueFlags = emptySet()).getOrNull() ?: return null
                if (parsed.wantsHelp) return null
                val (type, subjectId) = resolveDoubanTypeAndId(parsed.positionals) ?: return null
                ConnectorCachePolicy(
                    canonicalKey = "me.interest|$type:$subjectId",
                    ttlMs = 3 * MIN_MS,
                    scopeByAuth = true,
                )
            }
            else -> null
        }
    }

    fun resolveHupu(args: List<String>, context: ConnectorExecutionContext): ConnectorCachePolicy? {
        if (args.isEmpty() || isHelpToken(args.first())) return null
        val sub = args.first().lowercase()
        val rest = args.drop(1)
        return when (sub) {
            "hot" -> {
                if (!context.hasPermission(HupuConnector.PERM_HOT)) return null
                val parsed = ParsedCliArgs.parse(rest, valueFlags = setOf("limit"), shortAliases = mapOf("n" to "limit"))
                    .getOrNull() ?: return null
                if (parsed.wantsHelp) return null
                val limit = parsed.intFlag("limit", default = 20, min = 1, max = 50).getOrNull() ?: return null
                ConnectorCachePolicy(
                    canonicalKey = "hot|n=$limit|json=${parsed.wantsJson}",
                    ttlMs = 3 * MIN_MS,
                    scopeByAuth = false,
                )
            }
            "topic", "tag" -> {
                if (!context.hasPermission(HupuConnector.PERM_HOT)) return null
                val parsed = ParsedCliArgs.parse(
                    args = rest,
                    valueFlags = setOf("page", "limit"),
                    shortAliases = mapOf("p" to "page", "n" to "limit"),
                ).getOrNull() ?: return null
                if (parsed.wantsHelp) return null
                val tagId = parsed.positionals.firstOrNull()?.toLongOrNull() ?: return null
                val page = parsed.intFlag("page", default = 1, min = 1, max = 100).getOrNull() ?: return null
                val limit = parsed.intFlag("limit", default = 15, min = 1, max = 50).getOrNull() ?: return null
                ConnectorCachePolicy(
                    canonicalKey = "topic|id=$tagId|p=$page|n=$limit|json=${parsed.wantsJson}",
                    ttlMs = 5 * MIN_MS,
                    scopeByAuth = false,
                )
            }
            "home", "feed" -> null
            "search" -> {
                if (!context.hasPermission(HupuConnector.PERM_SEARCH)) return null
                val parsed = ParsedCliArgs.parse(
                    args = rest,
                    valueFlags = setOf("page", "limit"),
                    shortAliases = mapOf("p" to "page", "n" to "limit"),
                ).getOrNull() ?: return null
                if (parsed.wantsHelp) return null
                val query = parsed.positionals.joinToString(" ").trim()
                if (query.isEmpty()) return null
                val page = parsed.intFlag("page", default = 1, min = 1, max = 50).getOrNull() ?: return null
                val limit = parsed.intFlag("limit", default = 15, min = 1, max = 30).getOrNull() ?: return null
                ConnectorCachePolicy(
                    canonicalKey = "search|q=$query|p=$page|n=$limit|json=${parsed.wantsJson}",
                    ttlMs = 5 * MIN_MS,
                    scopeByAuth = false,
                )
            }
            "zones", "forums" -> {
                if (!context.hasPermission(HupuConnector.PERM_ZONES)) return null
                val parsed = ParsedCliArgs.parse(rest, valueFlags = emptySet()).getOrNull() ?: return null
                if (parsed.wantsHelp) return null
                ConnectorCachePolicy(
                    canonicalKey = "zones|json=${parsed.wantsJson}",
                    ttlMs = 60 * MIN_MS,
                    scopeByAuth = false,
                )
            }
            "zone", "forum" -> {
                if (!context.hasPermission(HupuConnector.PERM_ZONES)) return null
                val parsed = ParsedCliArgs.parse(
                    args = rest,
                    valueFlags = setOf("sort", "page", "cursor", "limit"),
                    shortAliases = mapOf("p" to "page", "n" to "limit"),
                ).getOrNull() ?: return null
                if (parsed.wantsHelp) return null
                val topicId = parsed.positionals.firstOrNull()?.toIntOrNull() ?: return null
                val sort = parsed.stringFlag("sort")?.lowercase() ?: "reply"
                val page = parsed.intFlag("page", default = 1, min = 1, max = 20).getOrNull() ?: return null
                val limit = parsed.intFlag("limit", default = 15, min = 1, max = 50).getOrNull() ?: return null
                val cursor = parsed.stringFlag("cursor").orEmpty()
                ConnectorCachePolicy(
                    canonicalKey = "zone|id=$topicId|s=$sort|p=$page|c=$cursor|n=$limit|json=${parsed.wantsJson}",
                    ttlMs = 5 * MIN_MS,
                    scopeByAuth = false,
                )
            }
            "post", "thread", "detail" -> {
                if (!context.hasPermission(HupuConnector.PERM_POST_INFO)) return null
                val parsed = ParsedCliArgs.parse(rest, valueFlags = emptySet()).getOrNull() ?: return null
                if (parsed.wantsHelp) return null
                val tid = parsed.positionals.firstOrNull()?.trim().orEmpty()
                if (tid.isEmpty()) return null
                ConnectorCachePolicy(
                    canonicalKey = "post|tid=$tid|json=${parsed.wantsJson}",
                    ttlMs = 15 * MIN_MS,
                    scopeByAuth = false,
                )
            }
            "comments", "comment" -> {
                if (!context.hasPermission(HupuConnector.PERM_COMMENTS)) return null
                val parsed = ParsedCliArgs.parse(
                    args = rest,
                    valueFlags = setOf("page", "limit"),
                    shortAliases = mapOf("p" to "page", "n" to "limit"),
                ).getOrNull() ?: return null
                if (parsed.wantsHelp) return null
                val tid = parsed.positionals.firstOrNull()?.trim().orEmpty()
                if (tid.isEmpty()) return null
                val page = parsed.intFlag("page", default = 1, min = 1, max = 500).getOrNull() ?: return null
                val limit = parsed.intFlag("limit", default = 20, min = 1, max = 50).getOrNull() ?: return null
                ConnectorCachePolicy(
                    canonicalKey = "comments|tid=$tid|p=$page|n=$limit|json=${parsed.wantsJson}",
                    ttlMs = 5 * MIN_MS,
                    scopeByAuth = false,
                )
            }
            "replies", "subreplies" -> {
                if (!context.hasPermission(HupuConnector.PERM_COMMENTS)) return null
                val parsed = ParsedCliArgs.parse(rest, valueFlags = setOf("limit"), shortAliases = mapOf("n" to "limit"))
                    .getOrNull() ?: return null
                if (parsed.wantsHelp || parsed.positionals.size < 2) return null
                val tid = parsed.positionals[0].trim()
                val pid = parsed.positionals[1].trim()
                val limit = parsed.intFlag("limit", default = 20, min = 1, max = 50).getOrNull() ?: return null
                ConnectorCachePolicy(
                    canonicalKey = "replies|tid=$tid|pid=$pid|n=$limit|json=${parsed.wantsJson}",
                    ttlMs = 5 * MIN_MS,
                    scopeByAuth = false,
                )
            }
            "me" -> {
                if (!context.hasPermission(HupuConnector.PERM_ME) || !context.isLoggedIn) return null
                val wantJson = rest.any { it == "--json" }
                ConnectorCachePolicy(
                    canonicalKey = "me.info|json=$wantJson",
                    ttlMs = 5 * MIN_MS,
                    scopeByAuth = true,
                )
            }
            else -> null
        }
    }

    fun resolveWeibo(args: List<String>, context: ConnectorExecutionContext): ConnectorCachePolicy? {
        if (args.isEmpty() || isHelpToken(args.first())) return null
        val sub = args.first().lowercase()
        val rest = args.drop(1)
        return when (sub) {
            "hot", "hotsearch", "trending" -> {
                if (!context.hasPermission(WeiboConnector.PERM_HOT)) return null
                val parsed = ParsedCliArgs.parse(rest, valueFlags = setOf("limit"), shortAliases = mapOf("n" to "limit"))
                    .getOrNull() ?: return null
                if (parsed.wantsHelp) return null
                val limit = parsed.intFlag("limit", default = 20, min = 1, max = 50).getOrNull() ?: return null
                ConnectorCachePolicy(
                    canonicalKey = "hot|n=$limit|json=${parsed.wantsJson}",
                    ttlMs = 3 * MIN_MS,
                    scopeByAuth = false,
                )
            }
            "search" -> {
                if (!context.hasPermission(WeiboConnector.PERM_SEARCH) || !context.isLoggedIn) return null
                val parsed = ParsedCliArgs.parse(
                    args = rest,
                    valueFlags = setOf("type", "page", "limit"),
                    shortAliases = mapOf("t" to "type", "p" to "page", "n" to "limit"),
                ).getOrNull() ?: return null
                if (parsed.wantsHelp) return null
                val query = parsed.positionals.joinToString(" ").trim()
                if (query.isEmpty()) return null
                val type = (parsed.stringFlag("type") ?: "all").lowercase()
                val page = parsed.intFlag("page", default = 1, min = 1, max = 50).getOrNull() ?: return null
                val limit = parsed.intFlag("limit", default = 8, min = 1, max = 20).getOrNull() ?: return null
                ConnectorCachePolicy(
                    canonicalKey = "search|type=$type|q=$query|p=$page|n=$limit|json=${parsed.wantsJson}",
                    ttlMs = 5 * MIN_MS,
                    scopeByAuth = true,
                )
            }
            "feed", "home", "discover" -> null
            "post", "status", "detail", "show" -> {
                if (!context.hasPermission(WeiboConnector.PERM_POST_INFO)) return null
                val parsed = ParsedCliArgs.parse(rest, valueFlags = emptySet()).getOrNull() ?: return null
                if (parsed.wantsHelp) return null
                val raw = parsed.positionals.firstOrNull()?.trim().orEmpty()
                val ref = WeiboIdParser.parseStatusRef(raw) ?: return null
                ConnectorCachePolicy(
                    canonicalKey = "post|ref=$ref|json=${parsed.wantsJson}",
                    ttlMs = 15 * MIN_MS,
                    scopeByAuth = false,
                )
            }
            "comments", "comment" -> {
                if (!context.hasPermission(WeiboConnector.PERM_COMMENTS)) return null
                val parsed = ParsedCliArgs.parse(
                    args = rest,
                    valueFlags = setOf("cursor", "max-id-type", "limit"),
                    shortAliases = mapOf("c" to "cursor", "n" to "limit"),
                    booleanFlags = setOf("help", "h", "json", "full"),
                ).getOrNull() ?: return null
                if (parsed.wantsHelp) return null
                val raw = parsed.positionals.firstOrNull()?.trim().orEmpty()
                val ref = WeiboIdParser.parseStatusRef(raw) ?: return null
                val cursor = parsed.stringFlag("cursor")?.toLongOrNull() ?: 0L
                val maxIdType = parsed.intFlag("max-id-type", default = 0, min = 0, max = 10).getOrNull() ?: return null
                val limit = parsed.intFlag("limit", default = 10, min = 1, max = 20).getOrNull() ?: return null
                val fullSuffix = if (parsed.hasFlag("full")) "|full=true" else ""
                ConnectorCachePolicy(
                    canonicalKey = "comments|ref=$ref|c=$cursor|t=$maxIdType|n=$limit|json=${parsed.wantsJson}$fullSuffix",
                    ttlMs = 5 * MIN_MS,
                    scopeByAuth = false,
                )
            }
            "replies", "subreplies", "child" -> {
                if (!context.hasPermission(WeiboConnector.PERM_COMMENTS)) return null
                val parsed = ParsedCliArgs.parse(
                    args = rest,
                    valueFlags = setOf("cursor", "max-id-type", "limit"),
                    shortAliases = mapOf("c" to "cursor", "n" to "limit"),
                    booleanFlags = setOf("help", "h", "json", "full"),
                ).getOrNull() ?: return null
                if (parsed.wantsHelp) return null
                val cid = parsed.positionals.firstOrNull()?.trim()?.removePrefix("cid:").orEmpty()
                if (!WeiboIdParser.isNumericId(cid)) return null
                val cursor = parsed.stringFlag("cursor")?.toLongOrNull() ?: 0L
                val maxIdType = parsed.intFlag("max-id-type", default = 0, min = 0, max = 10).getOrNull() ?: return null
                val limit = parsed.intFlag("limit", default = 10, min = 1, max = 20).getOrNull() ?: return null
                val fullSuffix = if (parsed.hasFlag("full")) "|full=true" else ""
                ConnectorCachePolicy(
                    canonicalKey = "replies|cid=$cid|c=$cursor|t=$maxIdType|n=$limit|json=${parsed.wantsJson}$fullSuffix",
                    ttlMs = 5 * MIN_MS,
                    scopeByAuth = false,
                )
            }
            "user" -> {
                if (!context.isLoggedIn) return null
                val action = rest.firstOrNull()?.lowercase() ?: return null
                val tail = rest.drop(1)
                when (action) {
                    "info", "profile" -> {
                        if (!context.hasPermission(WeiboConnector.PERM_USER_INFO)) return null
                        val parsed = ParsedCliArgs.parse(tail, valueFlags = emptySet()).getOrNull() ?: return null
                        if (parsed.wantsHelp) return null
                        val uid = WeiboIdParser.parseUid(parsed.positionals.firstOrNull().orEmpty()) ?: return null
                        ConnectorCachePolicy(
                            canonicalKey = "user.info|uid=$uid|json=${parsed.wantsJson}",
                            ttlMs = 10 * MIN_MS,
                            scopeByAuth = true,
                        )
                    }
                    "posts", "statuses", "weibo" -> {
                        if (!context.hasPermission(WeiboConnector.PERM_USER_POSTS)) return null
                        val parsed = ParsedCliArgs.parse(
                            args = tail,
                            valueFlags = setOf("page", "limit", "since", "until", "keyword", "max-pages"),
                            shortAliases = mapOf("p" to "page", "n" to "limit", "k" to "keyword"),
                        ).getOrNull() ?: return null
                        if (parsed.wantsHelp) return null
                        val uid = WeiboIdParser.parseUid(parsed.positionals.firstOrNull().orEmpty()) ?: return null
                        val page = parsed.intFlag("page", default = 1, min = 1, max = 50).getOrNull() ?: return null
                        val limit = parsed.intFlag("limit", default = 8, min = 1, max = 20).getOrNull() ?: return null
                        val scan = parseCursorScanParams(parsed).getOrNull() ?: return null
                        ConnectorCachePolicy(
                            canonicalKey = "user.posts|uid=$uid|p=$page|n=$limit|s=${scan.sinceSec}|un=${scan.untilSec}|k=${scan.keyword}|mp=${scan.maxPages}|json=${parsed.wantsJson}",
                            ttlMs = 5 * MIN_MS,
                            scopeByAuth = true,
                        )
                    }
                    else -> null
                }
            }
            "me" -> {
                if (!context.isLoggedIn) return null
                val action = rest.firstOrNull()?.lowercase() ?: "info"
                if (action == "info" || action == "profile") {
                    if (!context.hasPermission(WeiboConnector.PERM_ME_INFO)) return null
                    val wantJson = rest.drop(1).any { it == "--json" }
                    ConnectorCachePolicy(
                        canonicalKey = "me.info|json=$wantJson",
                        ttlMs = 5 * MIN_MS,
                        scopeByAuth = true,
                    )
                } else {
                    null
                }
            }
            else -> null
        }
    }

    private fun isHelpToken(token: String): Boolean =
        token == "-h" || token == "--help" || token.equals("help", ignoreCase = true)

    private fun normalizeBiliVideoRef(raw: String): String = when (val parsed = BiliVideoIdParser.parse(raw)) {
        is BiliVideoRef.Bvid -> parsed.bvid
        is BiliVideoRef.Aid -> "av${parsed.aid}"
        is BiliVideoRef.ShortUrl -> parsed.url
        null -> raw.trim()
    }

    private fun normalizeBiliUserRef(raw: String): String =
        BiliUserIdParser.parse(raw)?.toString() ?: raw.trim()

    private fun resolveDoubanTypeAndId(positionals: List<String>): Pair<String, String>? {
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
}
