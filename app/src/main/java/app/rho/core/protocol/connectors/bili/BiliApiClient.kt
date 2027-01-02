package app.rho.core.protocol.connectors.bili

import app.rho.core.model.CoreJson
import app.rho.core.model.asArrayOrNull
import app.rho.core.model.asObjectOrNull
import app.rho.core.model.bool
import app.rho.core.model.int
import app.rho.core.model.long
import app.rho.core.model.str
import app.rho.core.protocol.llm.ProtocolJson.cancellableRunCatching
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import app.rho.core.protocol.cli.ConnectorTimeFormat
import app.rho.core.protocol.llm.ProtocolJson
/**
 * Lightweight Bilibili Web API client covering nav/WBI signing, search, popular, recommend,
 * video details/related/subtitles/comments/danmaku, user profile/videos/search, and personal history/favorites.
 * Pure OkHttp + kotlinx.serialization (no Android dependencies).
 */
class BiliApiClient(
    private val httpClient: OkHttpClient,
    private val json: Json = CoreJson.Default,
    private val apiBaseUrl: String = "https://api.bilibili.com",
    private val authClient: BiliAuthClient = BiliAuthClient(httpClient, json, apiBaseUrl = apiBaseUrl),
) {
    private val followings = BiliFollowingsApiClient(httpClient, apiBaseUrl)

    suspend fun getUserFollowings(target: String, page: Int, limit: Int, cookie: String?, userAgent: String): Result<BiliUserFollowingsResult> =
        followings.get(target, page, limit, cookie, userAgent)

    private data class WbiKeys(val imgKey: String, val subKey: String, val fetchedAtMs: Long)

    @Volatile
    private var cachedWbiKeys: WbiKeys? = null

    @Volatile
    private var cachedBuvid: BiliBuvidCookies? = null

    suspend fun fetchNavInfo(
        cookie: String?,
        userAgent: String,
    ): Result<BiliNavInfo> = withContext(Dispatchers.IO) {
        cancellableRunCatching {
            val root = getJson(
                url = "$apiBaseUrl/x/web-interface/nav",
                cookie = cookie,
                userAgent = userAgent,
                referer = "https://www.bilibili.com/",
            )
            val data = root.asObjectOrNull("data")
            val code = root.int("code") ?: 0
            if (code != 0 && code != -101) {
                throw BiliApiException(code, message = root.str("message") ?: "Failed to fetch account info (code=$code)")
            }
            val wbi = data?.asObjectOrNull("wbi_img")
            val imgKey = BiliWbiSigner.extractKey(wbi?.str("img_url"))
            val subKey = BiliWbiSigner.extractKey(wbi?.str("sub_url"))
            if (!imgKey.isNullOrBlank() && !subKey.isNullOrBlank()) {
                cachedWbiKeys = WbiKeys(imgKey, subKey, System.currentTimeMillis())
            }
            val levelInfo = data?.asObjectOrNull("level_info")
            val vipLabelObj = data?.asObjectOrNull("vip")?.asObjectOrNull("label")
            BiliNavInfo(
                isLogin = data?.bool("isLogin") == true,
                mid = data?.long("mid")?.takeIf { it > 0L },
                uname = data?.str("uname")?.takeIf { it.isNotBlank() },
                level = levelInfo?.int("current_level"),
                money = data?.str("money"),
                vipLabel = vipLabelObj?.str("text")?.takeIf { it.isNotBlank() },
                imgKey = imgKey,
                subKey = subKey,
            )
        }
    }

    suspend fun searchVideos(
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
                    title = cleanHtmlText(obj.str("title").orEmpty()),
                    author = obj.str("author").orEmpty(),
                    mid = obj.long("mid") ?: 0L,
                    duration = obj.str("duration").orEmpty(),
                    play = obj.long("play") ?: 0L,
                    danmaku = obj.long("video_review") ?: obj.long("danmaku") ?: 0L,
                    pubdate = ConnectorTimeFormat.formatUnixSec(obj.long("pubdate") ?: 0L),
                    description = compactSnippet(cleanHtmlText(obj.str("description").orEmpty()), MAX_VIDEO_LIST_DESC_CHARS),
                )
            }.take(limit.coerceIn(1, 50))
            BiliSearchResult(query = query, page = page.coerceAtLeast(1), totalResults = total, items = items)
        }
    }

    suspend fun searchUsers(
        query: String,
        page: Int,
        limit: Int,
        cookie: String?,
        userAgent: String,
    ): Result<BiliSearchUserResult> = withContext(Dispatchers.IO) {
        cancellableRunCatching {
            val effectiveCookie = ensureBuvidCookie(cookie, userAgent)
            val params = mapOf(
                "search_type" to "bili_user",
                "keyword" to query,
                "page" to page.coerceAtLeast(1).toString(),
                "page_size" to limit.coerceIn(1, 50).toString(),
                "platform" to "pc",
                "web_location" to "1430654",
            )
            val root = getWbiOrFallback(
                wbiPath = "/x/web-interface/wbi/search/type",
                fallbackPath = "/x/web-interface/search/type",
                params = params,
                cookie = effectiveCookie,
                userAgent = userAgent,
                referer = "https://search.bilibili.com/bili_user?keyword=${BiliWbiSigner.urlEncode(query)}",
                origin = "https://search.bilibili.com",
            )
            ensureOkCode(root, "Failed to search creators")
            val data = root.asObjectOrNull("data")
            ensureNoRiskVoucher(data)
            val total = data?.int("numResults") ?: 0
            val items = data?.asArrayOrNull("result").orEmpty().mapNotNull { elem ->
                val obj = elem as? JsonObject ?: return@mapNotNull null
                val mid = obj.long("mid") ?: return@mapNotNull null
                BiliSearchUserItem(
                    mid = mid,
                    uname = cleanHtmlText(obj.str("uname").orEmpty()),
                    sign = obj.str("usign").orEmpty().trim(),
                    fans = obj.long("fans") ?: 0L,
                    videos = obj.int("videos") ?: 0,
                    level = obj.int("level") ?: 0,
                )
            }.take(limit.coerceIn(1, 50))
            BiliSearchUserResult(query = query, page = page.coerceAtLeast(1), totalResults = total, items = items)
        }
    }

    suspend fun getPopularVideos(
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

    /** Home feed recommendations (`Api.recommendListWeb` from PiliPlus). */
    suspend fun getRecommendVideos(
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
                    title = cleanHtmlText(obj.str("title").orEmpty()),
                    author = owner?.str("name").orEmpty(),
                    mid = owner?.long("mid") ?: 0L,
                    duration = formatMinSec(obj.int("duration") ?: 0),
                    play = stat?.long("view") ?: 0L,
                    danmaku = stat?.long("danmaku") ?: 0L,
                    pubdate = ConnectorTimeFormat.formatUnixSec(obj.long("pubdate") ?: 0L),
                    description = compactSnippet(obj.str("desc").orEmpty(), MAX_VIDEO_LIST_DESC_CHARS),
                )
            }.take(limit.coerceIn(1, 30))
        }
    }

    /** Related videos for a given video (`Api.relatedList` from PiliPlus). */
    suspend fun getRelatedVideos(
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

    suspend fun getVideoInfo(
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

    suspend fun getVideoSubtitles(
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

    suspend fun getVideoComments(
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

    suspend fun getVideoDanmaku(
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
                val text = cleanHtmlText(m.groupValues[2])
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

    suspend fun getUserInfo(
        rawUser: String,
        cookie: String?,
        userAgent: String,
    ): Result<BiliUserInfo> = withContext(Dispatchers.IO) {
        cancellableRunCatching {
            val mid = BiliUserIdParser.parse(rawUser)
                ?: throw BiliApiException(null, message = "Unrecognized creator identifier \"$rawUser\". Expected a numeric UID or space.bilibili.com URL.")
            // Prefer public card endpoint (reliable even without login); fall back to WBI space info.
            val cardRoot = cancellableRunCatching {
                getJson(
                    url = "https://api.bilibili.com/x/web-interface/card?mid=$mid",
                    cookie = cookie,
                    userAgent = userAgent,
                    referer = "https://space.bilibili.com/$mid",
                )
            }.getOrNull()

            if (cardRoot != null && (cardRoot.int("code") ?: -1) == 0) {
                val data = cardRoot.asObjectOrNull("data")
                val card = data?.asObjectOrNull("card")
                if (card != null) {
                    return@cancellableRunCatching BiliUserInfo(
                        mid = mid,
                        name = card.str("name").orEmpty(),
                        sign = card.str("sign").orEmpty().trim(),
                        level = card.asObjectOrNull("level_info")?.int("current_level") ?: 0,
                        follower = data.long("follower") ?: card.long("fans") ?: 0L,
                        following = card.long("attention") ?: 0L,
                        archiveCount = data.int("archive_count") ?: 0,
                        officialTitle = card.asObjectOrNull("Official")?.str("title").orEmpty(),
                    )
                }
            }

            val keys = getWbiKeys(cookie, userAgent)
            val signed = BiliWbiSigner.sign(mapOf("mid" to mid.toString()), keys.imgKey, keys.subKey)
            val root = getJson(
                url = "https://api.bilibili.com/x/space/wbi/acc/info?$signed",
                cookie = cookie,
                userAgent = userAgent,
                referer = "https://space.bilibili.com/$mid",
            )
            ensureOkCode(root, "Failed to fetch creator info")
            val d = root.asObjectOrNull("data")
                ?: throw BiliApiException(null, message = "Creator info not found")
            val stat = cancellableRunCatching {
                getJson(
                    url = "https://api.bilibili.com/x/relation/stat?vmid=$mid",
                    cookie = cookie,
                    userAgent = userAgent,
                    referer = "https://space.bilibili.com/$mid",
                ).asObjectOrNull("data")
            }.getOrNull()
            BiliUserInfo(
                mid = mid,
                name = d.str("name").orEmpty(),
                sign = d.str("sign").orEmpty().trim(),
                level = d.int("level") ?: 0,
                follower = stat?.long("follower") ?: 0L,
                following = stat?.long("following") ?: 0L,
                officialTitle = d.asObjectOrNull("official")?.str("title").orEmpty(),
            )
        }
    }

    suspend fun getUserVideos(
        rawUser: String,
        page: Int,
        limit: Int,
        sort: String,
        cookie: String?,
        userAgent: String,
        keyword: String? = null,
    ): Result<BiliUserVideosResult> = withContext(Dispatchers.IO) {
        cancellableRunCatching {
            val mid = BiliUserIdParser.parse(rawUser)
                ?: throw BiliApiException(null, message = "Unrecognized creator identifier \"$rawUser\". Expected a numeric UID or space.bilibili.com URL.")
            val effectiveCookie = ensureBuvidCookie(cookie, userAgent)
            val order = when (sort.lowercase()) {
                "click", "play", "views" -> "click"
                "stow", "fav", "favorite" -> "stow"
                else -> "pubdate"
            }
            val cleanedKeyword = keyword?.trim().orEmpty()
            val params = LinkedHashMap<String, String>().apply {
                put("mid", mid.toString())
                put("pn", page.coerceAtLeast(1).toString())
                put("ps", limit.coerceIn(1, 30).toString())
                put("tid", "0")
                if (cleanedKeyword.isNotEmpty()) put("keyword", cleanedKeyword)
                put("order", order)
                put("platform", "web")
                put("web_location", "333.1387")
                put("order_avoided", "true")
                // Anti-risk-control params aligned with PiliPlus's MemberHttp.searchArchive.
                put("dm_img_list", "[]")
                put("dm_img_str", BiliCookieUtils.randomBase64Param(16, 64))
                put("dm_cover_img_str", BiliCookieUtils.randomBase64Param(32, 128))
                put("dm_img_inter", """{"ds":[],"wh":[0,0,0],"of":[0,0,0]}""")
            }
            val keys = getWbiKeys(effectiveCookie, userAgent)
            val signed = BiliWbiSigner.sign(params, keys.imgKey, keys.subKey)
            val root = getJson(
                url = "$apiBaseUrl/x/space/wbi/arc/search?$signed",
                cookie = effectiveCookie,
                userAgent = userAgent,
                referer = "https://space.bilibili.com/$mid",
                origin = "https://space.bilibili.com",
            )
            ensureOkCode(root, if (cleanedKeyword.isNotEmpty()) "Failed to search creator videos" else "Failed to fetch creator videos")
            val data = root.asObjectOrNull("data")
            val total = data?.asObjectOrNull("page")?.int("count") ?: 0
            val vlist = data?.asObjectOrNull("list")?.asArrayOrNull("vlist").orEmpty()
            val items = vlist.mapNotNull { elem ->
                val obj = elem as? JsonObject ?: return@mapNotNull null
                val bvid = obj.str("bvid")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                BiliUserVideoItem(
                    bvid = bvid,
                    title = obj.str("title").orEmpty(),
                    length = obj.str("length").orEmpty(),
                    play = obj.long("play") ?: 0L,
                    comment = obj.long("comment") ?: 0L,
                    created = ConnectorTimeFormat.formatUnixSec(obj.long("created") ?: 0L),
                )
            }
            BiliUserVideosResult(
                mid = mid,
                page = page.coerceAtLeast(1),
                totalCount = total,
                items = items,
                keyword = cleanedKeyword,
            )
        }
    }

    suspend fun getHistory(
        limit: Int,
        cookie: String?,
        userAgent: String,
    ): Result<List<BiliHistoryItem>> = withContext(Dispatchers.IO) {
        cancellableRunCatching {
            if (cookie.isNullOrBlank()) {
                throw BiliApiException(-101, requiresLoginHint = true, message = "Signing in to Bilibili is required to view watch history.")
            }
            val root = getJson(
                url = "https://api.bilibili.com/x/web-interface/history/cursor?ps=${limit.coerceIn(1, 30)}&type=archive",
                cookie = cookie,
                userAgent = userAgent,
                referer = "https://www.bilibili.com/account/history",
            )
            ensureOkCode(root, "Failed to fetch watch history")
            root.asObjectOrNull("data")?.asArrayOrNull("list").orEmpty().mapNotNull { elem ->
                val obj = elem as? JsonObject ?: return@mapNotNull null
                val hist = obj.asObjectOrNull("history")
                val bvid = hist?.str("bvid")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                BiliHistoryItem(
                    bvid = bvid,
                    title = obj.str("title").orEmpty(),
                    author = obj.str("author_name").orEmpty(),
                    progressSec = obj.int("progress") ?: 0,
                    durationSec = obj.int("duration") ?: 0,
                    viewAt = ConnectorTimeFormat.formatUnixSec(obj.long("view_at") ?: 0L),
                )
            }
        }
    }

    suspend fun getFavoriteFolders(
        cookie: String?,
        userAgent: String,
    ): Result<List<BiliFavoriteFolder>> = withContext(Dispatchers.IO) {
        cancellableRunCatching {
            if (cookie.isNullOrBlank()) {
                throw BiliApiException(-101, requiresLoginHint = true, message = "Signing in to Bilibili is required to view favorites.")
            }
            val nav = fetchNavInfo(cookie, userAgent).getOrThrow()
            val mid = nav.mid
                ?: throw BiliApiException(-101, requiresLoginHint = true, message = "Signed-in account not detected; ask the user to sign in again.")
            val root = getJson(
                url = "https://api.bilibili.com/x/v3/fav/folder/created/list-all?up_mid=$mid",
                cookie = cookie,
                userAgent = userAgent,
                referer = "https://space.bilibili.com/$mid/favlist",
            )
            ensureOkCode(root, "Failed to fetch favorite folders")
            root.asObjectOrNull("data")?.asArrayOrNull("list").orEmpty().mapNotNull { elem ->
                val obj = elem as? JsonObject ?: return@mapNotNull null
                val id = obj.long("id") ?: return@mapNotNull null
                BiliFavoriteFolder(
                    id = id,
                    title = obj.str("title").orEmpty(),
                    mediaCount = obj.int("media_count") ?: 0,
                )
            }
        }
    }

    suspend fun getFavoriteItems(
        folderId: Long,
        page: Int,
        limit: Int,
        cookie: String?,
        userAgent: String,
    ): Result<BiliFavoriteItemsResult> = withContext(Dispatchers.IO) {
        cancellableRunCatching {
            if (cookie.isNullOrBlank()) {
                throw BiliApiException(-101, requiresLoginHint = true, message = "Signing in to Bilibili is required to view favorite folder items.")
            }
            val root = getJson(
                url = "https://api.bilibili.com/x/v3/fav/resource/list?media_id=$folderId&pn=${page.coerceAtLeast(1)}&ps=${limit.coerceIn(1, 20)}",
                cookie = cookie,
                userAgent = userAgent,
                referer = "https://www.bilibili.com/medialist/detail/ml$folderId",
            )
            ensureOkCode(root, "Failed to fetch favorite folder items")
            val data = root.asObjectOrNull("data")
            val info = data?.asObjectOrNull("info")
            val items = data?.asArrayOrNull("medias").orEmpty().mapNotNull { elem ->
                val obj = elem as? JsonObject ?: return@mapNotNull null
                val bvid = obj.str("bvid")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                BiliFavoriteVideoItem(
                    bvid = bvid,
                    title = obj.str("title").orEmpty(),
                    upperName = obj.asObjectOrNull("upper")?.str("name").orEmpty(),
                    durationSec = obj.int("duration") ?: 0,
                    play = obj.asObjectOrNull("cnt_info")?.long("play") ?: 0L,
                    favTime = ConnectorTimeFormat.formatUnixSec(obj.long("fav_time") ?: 0L),
                )
            }
            BiliFavoriteItemsResult(
                folderTitle = info?.str("title").orEmpty(),
                folderId = folderId,
                page = page.coerceAtLeast(1),
                totalCount = info?.int("media_count") ?: items.size,
                items = items,
            )
        }
    }

    suspend fun getUserDynamics(
        rawUser: String,
        offset: String,
        limit: Int,
        cookie: String?,
        userAgent: String,
    ): Result<BiliDynamicFeedResult> = withContext(Dispatchers.IO) {
        cancellableRunCatching {
            val mid = BiliUserIdParser.parse(rawUser)
                ?: throw BiliApiException(null, message = "Unrecognized creator identifier \"$rawUser\". Expected a numeric UID or space.bilibili.com URL.")
            val effectiveCookie = ensureBuvidCookie(cookie, userAgent)
            val params = LinkedHashMap<String, String>().apply {
                put("host_mid", mid.toString())
                put("offset", offset.trim())
                put("timezone_offset", "-480")
                put("features", BiliDynamicParser.DYNAMIC_FEATURES)
            }
            val root = getWbiOrFallback(
                wbiPath = "/x/polymer/web-dynamic/v1/feed/space",
                fallbackPath = "/x/polymer/web-dynamic/v1/feed/space",
                params = params,
                cookie = effectiveCookie,
                userAgent = userAgent,
                referer = "https://space.bilibili.com/$mid/dynamic",
                origin = "https://space.bilibili.com",
            )
            ensureOkCode(root, "Failed to fetch creator dynamics")
            val data = root.asObjectOrNull("data")
            ensureNoRiskVoucher(data)
            val items = data?.asArrayOrNull("items").orEmpty()
                .mapNotNull { elem -> (elem as? JsonObject)?.let(BiliDynamicParser::parseItem) }
                .take(limit.coerceIn(1, 20))
            BiliDynamicFeedResult(
                mid = mid,
                offset = data?.str("offset").orEmpty(),
                hasMore = data?.bool("has_more") == true,
                items = items,
            )
        }
    }

    suspend fun getFollowingTimeline(
        type: String,
        offset: String,
        limit: Int,
        cookie: String?,
        userAgent: String,
    ): Result<BiliFollowingTimelineResult> = withContext(Dispatchers.IO) {
        cancellableRunCatching {
            if (cookie.isNullOrBlank()) {
                throw BiliApiException(-101, requiresLoginHint = true, message = "Signing in to Bilibili is required to view the following timeline.")
            }
            val safeType = when (type.lowercase()) {
                "video", "av" -> "video"
                "pgc", "bangumi" -> "pgc"
                "article" -> "article"
                else -> "all"
            }
            val effectiveCookie = ensureBuvidCookie(cookie, userAgent)
            val params = LinkedHashMap<String, String>().apply {
                put("type", safeType)
                put("offset", offset.trim())
                put("timezone_offset", "-480")
                put("platform", "web")
                put("features", BiliDynamicParser.DYNAMIC_FEATURES)
            }
            val root = getJson(
                url = "$apiBaseUrl/x/polymer/web-dynamic/v1/feed/all?${BiliWbiSigner.buildQueryString(params)}",
                cookie = effectiveCookie,
                userAgent = userAgent,
                referer = "https://t.bilibili.com/",
                origin = "https://t.bilibili.com",
            )
            ensureOkCode(root, "Failed to fetch following timeline")
            val data = root.asObjectOrNull("data")
            ensureNoRiskVoucher(data)
            val items = data?.asArrayOrNull("items").orEmpty()
                .mapNotNull { elem -> (elem as? JsonObject)?.let(BiliDynamicParser::parseItem) }
                .take(limit.coerceIn(1, 20))
            BiliFollowingTimelineResult(
                type = safeType,
                offset = data?.str("offset").orEmpty(),
                hasMore = data?.bool("has_more") == true,
                items = items,
            )
        }
    }

    suspend fun getDynamicDetail(
        rawDynamicId: String,
        cookie: String?,
        userAgent: String,
    ): Result<BiliDynamicItem> = withContext(Dispatchers.IO) {
        cancellableRunCatching {
            val dynId = BiliDynamicIdParser.parse(rawDynamicId)
                ?: throw BiliApiException(null, message = "Unrecognized dynamic identifier \"$rawDynamicId\". Expected a numeric dynamic ID, t.bilibili.com/<id>, or bilibili.com/opus/<id>.")
            val effectiveCookie = ensureBuvidCookie(cookie, userAgent)
            val params = LinkedHashMap<String, String>().apply {
                put("id", dynId)
                put("timezone_offset", "-480")
                put("features", BiliDynamicParser.DYNAMIC_FEATURES)
            }
            val root = getJson(
                url = "$apiBaseUrl/x/polymer/web-dynamic/v1/detail?${BiliWbiSigner.buildQueryString(params)}",
                cookie = effectiveCookie,
                userAgent = userAgent,
                referer = "https://t.bilibili.com/$dynId",
                origin = "https://t.bilibili.com",
            )
            ensureOkCode(root, "Failed to fetch dynamic detail")
            val data = root.asObjectOrNull("data")
            ensureNoRiskVoucher(data)
            val itemObj = data?.asObjectOrNull("item")
                ?: throw BiliApiException(null, message = "Dynamic item not found")
            BiliDynamicParser.parseItem(itemObj)
                ?: throw BiliApiException(null, message = "Failed to parse dynamic detail")
        }
    }

    suspend fun getDynamicComments(
        rawDynamicId: String,
        sort: String,
        page: Int,
        limit: Int,
        cookie: String?,
        userAgent: String,
        full: Boolean = false,
    ): Result<BiliDynamicCommentResult> = withContext(Dispatchers.IO) {
        cancellableRunCatching {
            val dynId = BiliDynamicIdParser.parse(rawDynamicId)
                ?: throw BiliApiException(null, message = "Unrecognized dynamic identifier \"$rawDynamicId\". Expected a numeric dynamic ID, t.bilibili.com/<id>, or bilibili.com/opus/<id>.")
            val effectiveCookie = ensureBuvidCookie(cookie, userAgent)
            val detailParams = LinkedHashMap<String, String>().apply {
                put("id", dynId)
                put("timezone_offset", "-480")
                put("features", BiliDynamicParser.DYNAMIC_FEATURES)
            }
            val detailRoot = getJson(
                url = "$apiBaseUrl/x/polymer/web-dynamic/v1/detail?${BiliWbiSigner.buildQueryString(detailParams)}",
                cookie = effectiveCookie,
                userAgent = userAgent,
                referer = "https://t.bilibili.com/$dynId",
                origin = "https://t.bilibili.com",
            )
            ensureOkCode(detailRoot, "Failed to fetch dynamic detail")
            val detailData = detailRoot.asObjectOrNull("data")
            ensureNoRiskVoucher(detailData)
            val basic = detailData?.asObjectOrNull("item")?.asObjectOrNull("basic")
            val commentType = basic?.int("comment_type")?.takeIf { it > 0 } ?: 17
            val commentOid = basic?.str("comment_id_str")?.trim()?.takeIf { it.isNotEmpty() } ?: dynId
            val sortCode = when (sort.lowercase()) {
                "new", "time", "latest" -> 0
                else -> 2
            }
            val root = getJson(
                url = "$apiBaseUrl/x/v2/reply?type=$commentType&oid=$commentOid&sort=$sortCode&pn=${page.coerceAtLeast(1)}&ps=${limit.coerceIn(1, 20)}",
                cookie = effectiveCookie,
                userAgent = userAgent,
                referer = "https://t.bilibili.com/$dynId",
            )
            ensureOkCode(root, "Failed to fetch dynamic comments")
            val data = root.asObjectOrNull("data")
            val totalCount = data?.asObjectOrNull("page")?.int("count") ?: 0
            BiliDynamicCommentResult(
                dynamicId = dynId,
                page = page.coerceAtLeast(1),
                totalCount = totalCount,
                sort = if (sortCode == 0) "new" else "hot",
                items = parseCommentItems(data?.asArrayOrNull("replies"), full = full),
            )
        }
    }

    private fun parseCommentItems(replies: JsonArray?, full: Boolean = false): List<BiliCommentItem> =
        replies.orEmpty().mapNotNull { elem ->
            val obj = elem as? JsonObject ?: return@mapNotNull null
            val member = obj.asObjectOrNull("member")
            val content = obj.asObjectOrNull("content")
            val msg = content?.str("message")?.trim().orEmpty()
            if (msg.isEmpty()) return@mapNotNull null
            var anySubTruncated = false
            val topSubs = obj.asArrayOrNull("replies").orEmpty().take(2).mapNotNull { sub ->
                val s = sub as? JsonObject ?: return@mapNotNull null
                val sAuthor = s.asObjectOrNull("member")?.str("uname").orEmpty()
                val rawSub = s.asObjectOrNull("content")?.str("message")?.trim().orEmpty()
                if (rawSub.isEmpty()) return@mapNotNull null
                val sMsg = if (full) rawSub else {
                    val flat = rawSub.replace(WHITESPACE_RE, " ").trim()
                    if (flat.length > MAX_SUB_REPLY_CHARS) {
                        anySubTruncated = true
                        flat.take(MAX_SUB_REPLY_CHARS).trimEnd() + "…"
                    } else {
                        flat
                    }
                }
                "$sAuthor: $sMsg"
            }
            val msgTruncated = !full && msg.replace(WHITESPACE_RE, " ").trim().length > MAX_COMMENT_CHARS
            val finalMsg = if (full) msg else compactSnippet(msg, MAX_COMMENT_CHARS)
            BiliCommentItem(
                rpid = obj.long("rpid") ?: 0L,
                author = member?.str("uname").orEmpty(),
                mid = member?.long("mid") ?: 0L,
                message = finalMsg,
                like = obj.long("like") ?: 0L,
                replyCount = obj.int("rcount") ?: 0,
                ctime = ConnectorTimeFormat.formatUnixSec(obj.long("ctime") ?: 0L),
                topReplies = topSubs,
                isTruncated = msgTruncated || anySubTruncated,
            )
        }

    private fun pickPage(info: BiliVideoInfo, part: Int): BiliVideoPage {
        if (info.pages.isEmpty()) {
            throw BiliApiException(null, message = "No page (part) info available for this video")
        }
        return info.pages.firstOrNull { it.page == part }
            ?: if (part == 1) info.pages.first()
            else throw BiliApiException(null, message = "Part P$part does not exist (video has ${info.pages.size} part(s))")
    }

    private fun parseStandardVideoItems(array: JsonArray?, limit: Int): List<BiliSearchVideoItem> =
        array.orEmpty().mapNotNull { elem ->
            val obj = elem as? JsonObject ?: return@mapNotNull null
            val bvid = obj.str("bvid")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val owner = obj.asObjectOrNull("owner")
            val stat = obj.asObjectOrNull("stat")
            BiliSearchVideoItem(
                bvid = bvid,
                title = obj.str("title").orEmpty(),
                author = owner?.str("name").orEmpty(),
                mid = owner?.long("mid") ?: 0L,
                duration = formatMinSec(obj.int("duration") ?: 0),
                play = stat?.long("view") ?: 0L,
                danmaku = stat?.long("danmaku") ?: 0L,
                pubdate = ConnectorTimeFormat.formatUnixSec(obj.long("pubdate") ?: 0L),
                description = compactSnippet(obj.str("desc").orEmpty(), MAX_VIDEO_LIST_DESC_CHARS),
            )
        }.take(limit.coerceIn(1, 50))

    private fun compactSnippet(raw: String, maxChars: Int): String {
        val flat = raw.replace(WHITESPACE_RE, " ").trim()
        return if (flat.length <= maxChars) flat else flat.take(maxChars).trimEnd() + "…"
    }

    private fun ensureNoRiskVoucher(data: JsonObject?) {
        val voucher = data?.str("v_voucher")
        if (!voucher.isNullOrBlank()) {
            throw BiliApiException(-352, requiresLoginHint = true, message = "Blocked by Bilibili risk control verification; retry later or sign in.")
        }
    }

    private fun ensureOkCode(root: JsonObject, fallback: String) {
        val code = root.int("code") ?: 0
        if (code == 0) return
        val hint = code == -101 || code == -412 || code == -352
        val msg = when (code) {
            -101 -> "Bilibili sign-in required (-101)"
            -352 -> "Triggered Bilibili risk control verification (-352); retry later"
            -412 -> "Request blocked by Bilibili risk control (-412); retry later"
            -404 -> "Target not found (-404)"
            else -> root.str("message") ?: "$fallback (code=$code)"
        }
        throw BiliApiException(code, requiresLoginHint = hint, message = msg)
    }

    private suspend fun getWbiOrFallback(
        wbiPath: String,
        fallbackPath: String,
        params: Map<String, String>,
        cookie: String?,
        userAgent: String,
        referer: String,
        origin: String? = null,
    ): JsonObject = try {
        val keys = getWbiKeys(cookie, userAgent)
        val signedQuery = BiliWbiSigner.sign(params, keys.imgKey, keys.subKey)
        getJson("$apiBaseUrl$wbiPath?$signedQuery", cookie, userAgent, referer, origin)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        cachedWbiKeys = null
        getJson("$apiBaseUrl$fallbackPath?${BiliWbiSigner.buildQueryString(params)}", cookie, userAgent, referer, origin)
    }

    private suspend fun ensureBuvidCookie(cookie: String?, userAgent: String): String? {
        if (!BiliCookieUtils.getCookieValue(cookie, "buvid3").isNullOrBlank()) return cookie
        val now = System.currentTimeMillis()
        val buvid = cachedBuvid?.takeIf { now - it.fetchedAtMs < BUVID_CACHE_TTL_MS }
            ?: authClient.fetchBuvidCookies(userAgent).getOrNull()?.also { cachedBuvid = it }
            ?: return cookie
        return BiliCookieUtils.fillMissingCookies(cookie, buvid.asMap()).ifBlank { cookie }
    }

    private suspend fun resolveVideoRef(raw: String, userAgent: String): BiliVideoRef {
        val parsed = BiliVideoIdParser.parse(raw)
            ?: throw BiliApiException(null, message = "Unrecognized video identifier \"$raw\". Expected a BV ID, av ID, or Bilibili video URL.")
        if (parsed !is BiliVideoRef.ShortUrl) return parsed

        val noRedirectClient = httpClient.newBuilder()
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
        val req = Request.Builder().url(parsed.url).header("User-Agent", userAgent).get().build()
        val location = ProtocolJson.executeCancellable(noRedirectClient.newCall(req)) { resp -> resp.header("Location").orEmpty() }
        val next = BiliVideoIdParser.parse(location)
        if (next == null || next is BiliVideoRef.ShortUrl) {
            throw BiliApiException(null, message = "Failed to resolve video ID from short URL: ${parsed.url}")
        }
        return next
    }

    private suspend fun getWbiKeys(cookie: String?, userAgent: String): WbiKeys {
        val cached = cachedWbiKeys
        val now = System.currentTimeMillis()
        if (cached != null && now - cached.fetchedAtMs < WBI_CACHE_TTL_MS) {
            return cached
        }
        val nav = fetchNavInfo(cookie, userAgent).getOrThrow()
        val img = nav.imgKey
        val sub = nav.subKey
        if (img.isNullOrBlank() || sub.isNullOrBlank()) {
            throw BiliApiException(null, message = "Failed to fetch WBI signing keys from Bilibili nav endpoint")
        }
        return WbiKeys(img, sub, now).also { cachedWbiKeys = it }
    }

    private suspend fun getJson(
        url: String,
        cookie: String?,
        userAgent: String,
        referer: String,
        origin: String? = null,
    ): JsonObject {
        val body = getRawText(url, cookie, userAgent, referer, origin)
        return CoreJson.parseObjectOrNull(body)
            ?: throw BiliApiException(null, message = "Bilibili endpoint returned non-JSON content")
    }

    private suspend fun getRawText(
        url: String,
        cookie: String?,
        userAgent: String,
        referer: String,
        origin: String? = null,
    ): String {
        val parsedUrl = url.toHttpUrlOrNull() ?: throw BiliApiException(null, message = "Invalid request URL")
        val builder = Request.Builder()
            .url(parsedUrl)
            .header("User-Agent", userAgent)
            .header("Referer", referer)
            .header("Accept", "application/json, text/plain, */*")
            .get()
        if (!origin.isNullOrBlank()) {
            builder.header("Origin", origin)
        }
        if (!cookie.isNullOrBlank()) {
            builder.header("Cookie", cookie)
        }
        return ProtocolJson.executeCancellable(httpClient.newCall(builder.build())) { resp ->
            val body = resp.body.string()
            if (!resp.isSuccessful) {
                throw BiliApiException(resp.code, message = "Bilibili API HTTP ${resp.code}")
            }
            body
        }
    }

    private fun formatMinSec(sec: Int): String {
        val s = sec.coerceAtLeast(0)
        return "%d:%02d".format(s / 60, s % 60)
    }

    companion object {
        private const val WBI_CACHE_TTL_MS = 30L * 60L * 1000L
        private const val BUVID_CACHE_TTL_MS = 24L * 60L * 60L * 1000L
        private const val MAX_VIDEO_LIST_DESC_CHARS = 120
        private const val MAX_COMMENT_CHARS = 280
        private const val MAX_SUB_REPLY_CHARS = 140
        private val HTML_TAG_RE = Regex("""<[^>]+>""")
        private val DANMAKU_TAG_RE = Regex("""<d\s+p="([^"]+)">([^<]*)</d>""")
        private val WHITESPACE_RE = Regex("""\s+""")

        internal fun cleanHtmlText(raw: String): String = raw
            .replace(HTML_TAG_RE, "")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&apos;", "'")
            .trim()
    }
}
