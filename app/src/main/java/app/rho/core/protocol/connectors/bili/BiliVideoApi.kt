package app.rho.core.protocol.connectors.bili

import app.rho.core.model.asArrayOrNull
import app.rho.core.model.asObjectOrNull
import app.rho.core.model.bool
import app.rho.core.model.int
import app.rho.core.model.long
import app.rho.core.model.str
import app.rho.core.protocol.cli.ConnectorTimeFormat
import app.rho.core.protocol.llm.ProtocolJson.cancellableRunCatching
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject

private val DANMAKU_TAG_RE = Regex("""<d\s+p="([^"]+)">([^<]*)</d>""")

internal suspend fun BiliApiClient.searchVideosImpl(
    query: String,
    page: Int,
    limit: Int,
    sort: String,
    cookie: String?,
    userAgent: String,
): Result<BiliSearchResult> = withContext(Dispatchers.IO) {
    cancellableRunCatching {
        val order = when (sort.lowercase()) {
            "pubdate", "new", "newest" -> "pubdate"
            "click", "play", "views" -> "click"
            "dm", "danmaku" -> "dm"
            "stow", "fav", "favorite" -> "stow"
            else -> "totalrank"
        }
        val effectiveCookie = ensureBuvidCookie(cookie, userAgent)
        val params = mapOf(
            "search_type" to "video",
            "keyword" to query,
            "page" to page.coerceAtLeast(1).toString(),
            "page_size" to limit.coerceIn(1, 50).toString(),
            "order" to order,
            "platform" to "pc",
            "web_location" to "1430654",
        )
        val root = getWbiOrFallback(
            wbiPath = "/x/web-interface/wbi/search/type",
            fallbackPath = "/x/web-interface/search/type",
            params = params,
            cookie = effectiveCookie,
            userAgent = userAgent,
            referer = "https://search.bilibili.com/video?keyword=${BiliWbiSigner.urlEncode(query)}",
            origin = "https://search.bilibili.com",
        )
        ensureOkCode(root, "Search failed")
        val data = root.asObjectOrNull("data")
        ensureNoRiskVoucher(data)
        val total = data?.int("numResults") ?: 0
        val items = data?.asArrayOrNull("result").orEmpty().mapNotNull { elem ->
            val obj = elem as? JsonObject ?: return@mapNotNull null
            val bvid = obj.str("bvid")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            BiliSearchVideoItem(
                bvid = bvid,
                title = BiliApiClient.cleanHtmlText(obj.str("title").orEmpty()),
                author = obj.str("author").orEmpty(),
                mid = obj.long("mid") ?: 0L,
                duration = obj.str("duration").orEmpty(),
                play = obj.long("play") ?: 0L,
                danmaku = obj.long("video_review") ?: obj.long("danmaku") ?: 0L,
                pubdate = ConnectorTimeFormat.formatUnixSec(obj.long("pubdate") ?: 0L),
                description = compactSnippet(BiliApiClient.cleanHtmlText(obj.str("description").orEmpty()), BiliApiClient.MAX_VIDEO_LIST_DESC_CHARS),
            )
        }.take(limit.coerceIn(1, 50))
        BiliSearchResult(query = query, page = page.coerceAtLeast(1), totalResults = total, items = items)
    }
}

internal suspend fun BiliApiClient.getPopularVideosImpl(
    page: Int,
    limit: Int,
    cookie: String?,
    userAgent: String,
): Result<List<BiliSearchVideoItem>> = withContext(Dispatchers.IO) {
    cancellableRunCatching {
        val root = getJson(
            url = "$apiBaseUrl/x/web-interface/popular?pn=${page.coerceAtLeast(1)}&ps=${limit.coerceIn(1, 50)}",
            cookie = cookie,
            userAgent = userAgent,
            referer = "https://www.bilibili.com/v/popular/all",
        )
        ensureOkCode(root, "Failed to fetch popular videos")
        parseStandardVideoItems(root.asObjectOrNull("data")?.asArrayOrNull("list"), limit)
    }
}

internal suspend fun BiliApiClient.getRecommendVideosImpl(
    page: Int,
    limit: Int,
    cookie: String?,
    userAgent: String,
): Result<List<BiliSearchVideoItem>> = withContext(Dispatchers.IO) {
    cancellableRunCatching {
        val effectiveCookie = ensureBuvidCookie(cookie, userAgent)
        val safePage = page.coerceAtLeast(1)
        val params = mapOf(
            "version" to "1",
            "feed_version" to "V8",
            "homepage_ver" to "1",
            "ps" to limit.coerceIn(1, 30).toString(),
            "fresh_idx" to safePage.toString(),
            "brush" to safePage.toString(),
            "fresh_type" to "4",
        )
        val keys = getWbiKeys(effectiveCookie, userAgent)
        val signed = BiliWbiSigner.sign(params, keys.imgKey, keys.subKey)
        val root = getJson(
            url = "$apiBaseUrl/x/web-interface/wbi/index/top/feed/rcmd?$signed",
            cookie = effectiveCookie,
            userAgent = userAgent,
            referer = "https://www.bilibili.com/",
            origin = "https://www.bilibili.com",
        )
        ensureOkCode(root, "Failed to fetch recommended videos")
        val rawItems = root.asObjectOrNull("data")?.asArrayOrNull("item").orEmpty()
        rawItems.mapNotNull { elem ->
            val obj = elem as? JsonObject ?: return@mapNotNull null
            // Filter out live rooms and ads, matching PiliPlus's `_filterWebRcmd`.
            val gotoType = obj.str("goto")
            if (!gotoType.isNullOrBlank() && gotoType != "av") return@mapNotNull null
            val bvid = obj.str("bvid")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val owner = obj.asObjectOrNull("owner")
            val stat = obj.asObjectOrNull("stat")
            BiliSearchVideoItem(
                bvid = bvid,
                title = BiliApiClient.cleanHtmlText(obj.str("title").orEmpty()),
                author = owner?.str("name").orEmpty(),
                mid = owner?.long("mid") ?: 0L,
                duration = formatMinSec(obj.int("duration") ?: 0),
                play = stat?.long("view") ?: 0L,
                danmaku = stat?.long("danmaku") ?: 0L,
                pubdate = ConnectorTimeFormat.formatUnixSec(obj.long("pubdate") ?: 0L),
                description = compactSnippet(obj.str("desc").orEmpty(), BiliApiClient.MAX_VIDEO_LIST_DESC_CHARS),
            )
        }.take(limit.coerceIn(1, 30))
    }
}

internal suspend fun BiliApiClient.getRelatedVideosImpl(
    target: String,
    limit: Int,
    cookie: String?,
    userAgent: String,
): Result<Pair<BiliVideoRef, List<BiliSearchVideoItem>>> = withContext(Dispatchers.IO) {
    cancellableRunCatching {
        val resolved = resolveVideoRef(target, userAgent)
        val query = when (resolved) {
            is BiliVideoRef.Bvid -> "bvid=${BiliWbiSigner.urlEncode(resolved.bvid)}"
            is BiliVideoRef.Aid -> "aid=${resolved.aid}"
            is BiliVideoRef.ShortUrl -> throw BiliApiException(null, message = "Failed to resolve short URL: ${resolved.url}")
        }
        val referer = when (resolved) {
            is BiliVideoRef.Bvid -> "https://www.bilibili.com/video/${resolved.bvid}"
            is BiliVideoRef.Aid -> "https://www.bilibili.com/video/av${resolved.aid}"
            is BiliVideoRef.ShortUrl -> "https://www.bilibili.com/"
        }
        val root = getJson(
            url = "$apiBaseUrl/x/web-interface/archive/related?$query",
            cookie = cookie,
            userAgent = userAgent,
            referer = referer,
        )
        ensureOkCode(root, "Failed to fetch related videos")
        resolved to parseStandardVideoItems(root.asArrayOrNull("data"), limit)
    }
}

internal suspend fun BiliApiClient.getVideoInfoImpl(
    target: String,
    cookie: String?,
    userAgent: String,
): Result<BiliVideoInfo> = withContext(Dispatchers.IO) {
    cancellableRunCatching {
        val resolved = resolveVideoRef(target, userAgent)
        val query = when (resolved) {
            is BiliVideoRef.Bvid -> "bvid=${BiliWbiSigner.urlEncode(resolved.bvid)}"
            is BiliVideoRef.Aid -> "aid=${resolved.aid}"
            is BiliVideoRef.ShortUrl -> throw BiliApiException(null, message = "Failed to resolve short URL: ${resolved.url}")
        }
        val root = getJson(
            url = "https://api.bilibili.com/x/web-interface/view?$query",
            cookie = cookie,
            userAgent = userAgent,
            referer = "https://www.bilibili.com/",
        )
        val code = root.int("code") ?: 0
        if (code != 0) {
            val msg = when (code) {
                -404 -> "Video not found (-404)"
                62002 -> "Video is unavailable or deleted (62002)"
                else -> root.str("message") ?: "Failed to fetch video info (code=$code)"
            }
            throw BiliApiException(code, message = msg)
        }
        val d = root.asObjectOrNull("data")
            ?: throw BiliApiException(null, message = "Video info response is missing data field")
        val owner = d.asObjectOrNull("owner")
        val stat = d.asObjectOrNull("stat")
        val pages = d.asArrayOrNull("pages").orEmpty().mapNotNull { elem ->
            val p = elem as? JsonObject ?: return@mapNotNull null
            val cid = p.long("cid") ?: return@mapNotNull null
            BiliVideoPage(
                page = p.int("page") ?: 1,
                cid = cid,
                partTitle = p.str("part").orEmpty(),
                durationSec = p.int("duration") ?: 0,
            )
        }
        BiliVideoInfo(
            bvid = d.str("bvid").orEmpty(),
            aid = d.long("aid") ?: 0L,
            title = d.str("title").orEmpty(),
            ownerName = owner?.str("name").orEmpty(),
            ownerMid = owner?.long("mid") ?: 0L,
            tname = d.str("tname").orEmpty(),
            pubdate = ConnectorTimeFormat.formatUnixSec(d.long("pubdate") ?: 0L),
            durationSec = d.int("duration") ?: 0,
            cover = BiliDynamicParser.normalizeHttpsUrl(d.str("pic")).orEmpty(),
            desc = d.str("desc").orEmpty(),
            view = stat?.long("view") ?: 0L,
            like = stat?.long("like") ?: 0L,
            coin = stat?.long("coin") ?: 0L,
            favorite = stat?.long("favorite") ?: 0L,
            danmaku = stat?.long("danmaku") ?: 0L,
            reply = stat?.long("reply") ?: 0L,
            share = stat?.long("share") ?: 0L,
            isUpowerExclusive = d.bool("is_upower_exclusive") == true,
            pages = pages,
        )
    }
}

internal suspend fun BiliApiClient.getVideoSubtitlesImpl(
    target: String,
    part: Int,
    preferredLang: String?,
    cookie: String?,
    userAgent: String,
): Result<BiliSubtitleResult> = withContext(Dispatchers.IO) {
    cancellableRunCatching {
        val info = getVideoInfo(target, cookie, userAgent).getOrThrow()
        val selectedPage = pickPage(info, part)
        val root = getWbiOrFallback(
            wbiPath = "/x/player/wbi/v2",
            fallbackPath = "/x/player/v2",
            params = mapOf("bvid" to info.bvid, "cid" to selectedPage.cid.toString()),
            cookie = cookie,
            userAgent = userAgent,
            referer = "https://www.bilibili.com/video/${info.bvid}",
        )
        ensureOkCode(root, "Failed to fetch subtitle info")

        val tracks = root.asObjectOrNull("data")?.asObjectOrNull("subtitle")
            ?.asArrayOrNull("subtitles").orEmpty()
            .mapNotNull { it as? JsonObject }
            .filter { !it.str("subtitle_url").isNullOrBlank() }

        if (tracks.isEmpty()) {
            if (info.isUpowerExclusive) {
                if (cookie.isNullOrBlank()) {
                    throw BiliApiException(
                        apiCode = null,
                        requiresLoginHint = true,
                        message = "No subtitles returned. This video is charging-exclusive (充电专属), which requires signing in and an active charging membership (or the video has no subtitles). Ask the user to sign in under Settings -> Tools -> Connectors -> Bilibili.",
                    )
                }
                throw BiliApiException(
                    apiCode = null,
                    message = "No subtitle tracks available for P${selectedPage.page}. This video is charging-exclusive (充电专属); subtitles may be unavailable without an active charging membership, or the video has no subtitles.",
                )
            }
            if (cookie.isNullOrBlank()) {
                throw BiliApiException(
                    apiCode = null,
                    requiresLoginHint = true,
                    message = "No subtitles returned. Most Bilibili AI/CC subtitles require signing in; ask the user to sign in under Settings -> Tools -> Connectors -> Bilibili.",
                )
            }
            throw BiliApiException(null, message = "No subtitle tracks available for P${selectedPage.page}.")
        }

        val availableLangs = tracks.mapNotNull { it.str("lan") }
        val chosen = if (!preferredLang.isNullOrBlank()) {
            tracks.firstOrNull { it.str("lan").equals(preferredLang, ignoreCase = true) }
                ?: tracks.firstOrNull { it.str("lan")?.contains(preferredLang, ignoreCase = true) == true }
                ?: tracks.first()
        } else {
            tracks.firstOrNull { it.str("lan") == "zh-CN" }
                ?: tracks.firstOrNull { it.str("lan")?.startsWith("zh") == true }
                ?: tracks.first()
        }
        val rawSubUrl = chosen.str("subtitle_url").orEmpty()
        val fullSubUrl = when {
            rawSubUrl.startsWith("//") -> "https:$rawSubUrl"
            rawSubUrl.startsWith("http://") || rawSubUrl.startsWith("https://") -> rawSubUrl
            else -> "https://$rawSubUrl"
        }
        val subJson = getJson(fullSubUrl, cookie = null, userAgent = userAgent, referer = "https://www.bilibili.com/video/${info.bvid}")
        val lines = subJson.asArrayOrNull("body").orEmpty().mapNotNull { elem ->
            val obj = elem as? JsonObject ?: return@mapNotNull null
            val content = obj.str("content")?.trim().orEmpty()
            if (content.isEmpty()) return@mapNotNull null
            val fromSec = obj.str("from")?.toDoubleOrNull() ?: obj.int("from")?.toDouble() ?: 0.0
            BiliSubtitleLine(
                sec = fromSec.toInt().coerceAtLeast(0),
                text = content,
            )
        }
        BiliSubtitleResult(
            bvid = info.bvid,
            title = info.title,
            part = selectedPage.page,
            partTitle = selectedPage.partTitle,
            lang = chosen.str("lan").orEmpty(),
            langDoc = chosen.str("lan_doc").orEmpty(),
            availableLangs = availableLangs,
            lines = lines,
        )
    }
}

internal suspend fun BiliApiClient.getVideoCommentsImpl(
    target: String,
    sort: String,
    page: Int,
    limit: Int,
    cookie: String?,
    userAgent: String,
    full: Boolean = false,
): Result<BiliCommentResult> = withContext(Dispatchers.IO) {
    cancellableRunCatching {
        val info = getVideoInfo(target, cookie, userAgent).getOrThrow()
        val sortCode = when (sort.lowercase()) {
            "new", "time", "latest" -> 0
            else -> 2
        }
        val root = getJson(
            url = "https://api.bilibili.com/x/v2/reply?type=1&oid=${info.aid}&sort=$sortCode&pn=${page.coerceAtLeast(1)}&ps=${limit.coerceIn(1, 20)}",
            cookie = cookie,
            userAgent = userAgent,
            referer = "https://www.bilibili.com/video/${info.bvid}",
        )
        ensureOkCode(root, "Failed to fetch comments")
        val data = root.asObjectOrNull("data")
        val totalCount = data?.asObjectOrNull("page")?.int("count") ?: 0
        val items = parseCommentItems(data?.asArrayOrNull("replies"), full = full)
        BiliCommentResult(
            bvid = info.bvid,
            title = info.title,
            page = page.coerceAtLeast(1),
            totalCount = totalCount,
            sort = if (sortCode == 0) "new" else "hot",
            items = items,
        )
    }
}

internal suspend fun BiliApiClient.getVideoDanmakuImpl(
    target: String,
    part: Int,
    limit: Int,
    cookie: String?,
    userAgent: String,
): Result<BiliDanmakuResult> = withContext(Dispatchers.IO) {
    cancellableRunCatching {
        val info = getVideoInfo(target, cookie, userAgent).getOrThrow()
        val selectedPage = pickPage(info, part)
        val xml = getRawText(
            url = "https://comment.bilibili.com/${selectedPage.cid}.xml",
            cookie = null,
            userAgent = userAgent,
            referer = "https://www.bilibili.com/video/${info.bvid}",
        )
        val all = ArrayList<BiliDanmakuItem>()
        DANMAKU_TAG_RE.findAll(xml).forEach { m ->
            val attr = m.groupValues[1]
            val sec = attr.substringBefore(',').toDoubleOrNull() ?: 0.0
            val text = BiliApiClient.cleanHtmlText(m.groupValues[2])
            if (text.isNotEmpty()) {
                all.add(BiliDanmakuItem(sec = sec.toInt().coerceAtLeast(0), text = text))
            }
        }
        val sorted = all.sortedBy { it.sec }
        BiliDanmakuResult(
            bvid = info.bvid,
            title = info.title,
            part = selectedPage.page,
            totalCount = sorted.size,
            items = sorted.take(limit.coerceIn(1, 300)),
        )
    }
}
