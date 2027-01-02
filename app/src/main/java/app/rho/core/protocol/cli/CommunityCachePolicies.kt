package app.rho.core.protocol.cli

import app.rho.core.protocol.connectors.douban.DoubanConnector
import app.rho.core.protocol.connectors.hupu.HupuConnector
import app.rho.core.protocol.connectors.weibo.WeiboConnector
import app.rho.core.protocol.connectors.weibo.WeiboIdParser

internal object CommunityCachePolicies {

    private const val MIN_MS: Long = ConnectorCachePolicies.MIN_MS

    fun resolveDouban(args: List<String>, context: ConnectorExecutionContext): ConnectorCachePolicy? {
        if (args.isEmpty() || ConnectorCachePolicies.isHelpToken(args.first())) return null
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
        if (args.isEmpty() || ConnectorCachePolicies.isHelpToken(args.first())) return null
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
        if (args.isEmpty() || ConnectorCachePolicies.isHelpToken(args.first())) return null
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
