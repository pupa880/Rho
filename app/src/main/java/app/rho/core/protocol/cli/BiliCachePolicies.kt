package app.rho.core.protocol.cli

import app.rho.core.protocol.connectors.bili.BiliConnector
import app.rho.core.protocol.connectors.bili.BiliDynamicIdParser
import app.rho.core.protocol.connectors.bili.BiliUserIdParser
import app.rho.core.protocol.connectors.bili.BiliVideoIdParser
import app.rho.core.protocol.connectors.bili.BiliVideoRef

internal object BiliCachePolicies {

    private const val MIN_MS: Long = ConnectorCachePolicies.MIN_MS

    fun resolve(args: List<String>, context: ConnectorExecutionContext): ConnectorCachePolicy? {
        if (args.isEmpty() || ConnectorCachePolicies.isHelpToken(args.first())) return null
        val group = args.first().lowercase()
        val rest = args.drop(1)
        return when (group) {
            "search" -> resolveSearch(rest, context)
            "popular", "hot" -> resolvePopular(rest, context)
            "recommend", "rcmd", "feed" -> null
            "video" -> resolveVideo(rest, context)
            "user", "up" -> resolveUser(rest, context)
            "dynamic", "dyn" -> resolveDynamic(rest, context)
            "me", "account" -> resolveMe(rest, context)
            else -> null
        }
    }

    private fun resolveSearch(args: List<String>, context: ConnectorExecutionContext): ConnectorCachePolicy? {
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

    private fun resolvePopular(args: List<String>, context: ConnectorExecutionContext): ConnectorCachePolicy? {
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

    private fun resolveVideo(args: List<String>, context: ConnectorExecutionContext): ConnectorCachePolicy? {
        if (args.isEmpty() || ConnectorCachePolicies.isHelpToken(args.first())) return null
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

    private fun resolveUser(args: List<String>, context: ConnectorExecutionContext): ConnectorCachePolicy? {
        if (args.isEmpty() || ConnectorCachePolicies.isHelpToken(args.first())) return null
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

    private fun resolveDynamic(args: List<String>, context: ConnectorExecutionContext): ConnectorCachePolicy? {
        if (args.isEmpty() || ConnectorCachePolicies.isHelpToken(args.first())) return null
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

    private fun resolveMe(args: List<String>, context: ConnectorExecutionContext): ConnectorCachePolicy? {
        if (args.isEmpty() || ConnectorCachePolicies.isHelpToken(args.first()) || !context.isLoggedIn) return null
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

    private fun normalizeBiliVideoRef(raw: String): String = when (val parsed = BiliVideoIdParser.parse(raw)) {
        is BiliVideoRef.Bvid -> parsed.bvid
        is BiliVideoRef.Aid -> "av${parsed.aid}"
        is BiliVideoRef.ShortUrl -> parsed.url
        null -> raw.trim()
    }

    private fun normalizeBiliUserRef(raw: String): String =
        BiliUserIdParser.parse(raw)?.toString() ?: raw.trim()
}
