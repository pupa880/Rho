package app.rho.core.protocol.connectors.bili

import app.rho.core.model.CoreJson
import app.rho.core.model.asArrayOrNull
import app.rho.core.model.asObjectOrNull
import app.rho.core.model.bool
import app.rho.core.model.int
import app.rho.core.model.long
import app.rho.core.model.str
import app.rho.core.protocol.cli.ConnectorTimeFormat
import app.rho.core.protocol.llm.ProtocolJson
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

/**
 * Lightweight Bilibili Web API client covering nav/WBI signing, search, popular, recommend,
 * video details/related/subtitles/comments/danmaku, user profile/videos/search, and personal history/favorites.
 * Pure OkHttp + kotlinx.serialization (no Android dependencies).
 */
class BiliApiClient(
    private val httpClient: OkHttpClient,
    private val json: Json = CoreJson.Default,
    internal val apiBaseUrl: String = "https://api.bilibili.com",
    private val authClient: BiliAuthClient = BiliAuthClient(httpClient, json, apiBaseUrl = apiBaseUrl),
) {
    private val followings = BiliFollowingsApiClient(httpClient, apiBaseUrl)

    suspend fun getUserFollowings(target: String, page: Int, limit: Int, cookie: String?, userAgent: String): Result<BiliUserFollowingsResult> =
        followings.get(target, page, limit, cookie, userAgent)

    internal data class WbiKeys(val imgKey: String, val subKey: String, val fetchedAtMs: Long)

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
    ): Result<BiliSearchResult> = searchVideosImpl(query, page, limit, sort, cookie, userAgent)

    suspend fun searchUsers(
        query: String,
        page: Int,
        limit: Int,
        cookie: String?,
        userAgent: String,
    ): Result<BiliSearchUserResult> = searchUsersImpl(query, page, limit, cookie, userAgent)

    suspend fun getPopularVideos(
        page: Int,
        limit: Int,
        cookie: String?,
        userAgent: String,
    ): Result<List<BiliSearchVideoItem>> = getPopularVideosImpl(page, limit, cookie, userAgent)

    /** Home feed recommendations (`Api.recommendListWeb` from PiliPlus). */
    suspend fun getRecommendVideos(
        page: Int,
        limit: Int,
        cookie: String?,
        userAgent: String,
    ): Result<List<BiliSearchVideoItem>> = getRecommendVideosImpl(page, limit, cookie, userAgent)

    /** Related videos for a given video (`Api.relatedList` from PiliPlus). */
    suspend fun getRelatedVideos(
        target: String,
        limit: Int,
        cookie: String?,
        userAgent: String,
    ): Result<Pair<BiliVideoRef, List<BiliSearchVideoItem>>> = getRelatedVideosImpl(target, limit, cookie, userAgent)

    suspend fun getVideoInfo(
        target: String,
        cookie: String?,
        userAgent: String,
    ): Result<BiliVideoInfo> = getVideoInfoImpl(target, cookie, userAgent)

    suspend fun getVideoSubtitles(
        target: String,
        part: Int,
        preferredLang: String?,
        cookie: String?,
        userAgent: String,
    ): Result<BiliSubtitleResult> = getVideoSubtitlesImpl(target, part, preferredLang, cookie, userAgent)

    suspend fun getVideoComments(
        target: String,
        sort: String,
        page: Int,
        limit: Int,
        cookie: String?,
        userAgent: String,
        full: Boolean = false,
    ): Result<BiliCommentResult> = getVideoCommentsImpl(target, sort, page, limit, cookie, userAgent, full)

    suspend fun getVideoDanmaku(
        target: String,
        part: Int,
        limit: Int,
        cookie: String?,
        userAgent: String,
    ): Result<BiliDanmakuResult> = getVideoDanmakuImpl(target, part, limit, cookie, userAgent)

    suspend fun getUserInfo(
        rawUser: String,
        cookie: String?,
        userAgent: String,
    ): Result<BiliUserInfo> = getUserInfoImpl(rawUser, cookie, userAgent)

    suspend fun getUserVideos(
        rawUser: String,
        page: Int,
        limit: Int,
        sort: String,
        cookie: String?,
        userAgent: String,
        keyword: String? = null,
    ): Result<BiliUserVideosResult> = getUserVideosImpl(rawUser, page, limit, sort, cookie, userAgent, keyword)

    suspend fun getHistory(
        limit: Int,
        cookie: String?,
        userAgent: String,
    ): Result<List<BiliHistoryItem>> = getHistoryImpl(limit, cookie, userAgent)

    suspend fun getFavoriteFolders(
        cookie: String?,
        userAgent: String,
    ): Result<List<BiliFavoriteFolder>> = getFavoriteFoldersImpl(cookie, userAgent)

    suspend fun getFavoriteItems(
        folderId: Long,
        page: Int,
        limit: Int,
        cookie: String?,
        userAgent: String,
    ): Result<BiliFavoriteItemsResult> = getFavoriteItemsImpl(folderId, page, limit, cookie, userAgent)

    suspend fun getUserDynamics(
        rawUser: String,
        offset: String,
        limit: Int,
        cookie: String?,
        userAgent: String,
    ): Result<BiliDynamicFeedResult> = getUserDynamicsImpl(rawUser, offset, limit, cookie, userAgent)

    suspend fun getFollowingTimeline(
        type: String,
        offset: String,
        limit: Int,
        cookie: String?,
        userAgent: String,
    ): Result<BiliFollowingTimelineResult> = getFollowingTimelineImpl(type, offset, limit, cookie, userAgent)

    suspend fun getDynamicDetail(
        rawDynamicId: String,
        cookie: String?,
        userAgent: String,
    ): Result<BiliDynamicItem> = getDynamicDetailImpl(rawDynamicId, cookie, userAgent)

    suspend fun getDynamicComments(
        rawDynamicId: String,
        sort: String,
        page: Int,
        limit: Int,
        cookie: String?,
        userAgent: String,
        full: Boolean = false,
    ): Result<BiliDynamicCommentResult> = getDynamicCommentsImpl(rawDynamicId, sort, page, limit, cookie, userAgent, full)

    internal fun parseCommentItems(replies: JsonArray?, full: Boolean = false): List<BiliCommentItem> =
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

    internal fun pickPage(info: BiliVideoInfo, part: Int): BiliVideoPage {
        if (info.pages.isEmpty()) {
            throw BiliApiException(null, message = "No page (part) info available for this video")
        }
        return info.pages.firstOrNull { it.page == part }
            ?: if (part == 1) info.pages.first()
            else throw BiliApiException(null, message = "Part P$part does not exist (video has ${info.pages.size} part(s))")
    }

    internal fun parseStandardVideoItems(array: JsonArray?, limit: Int): List<BiliSearchVideoItem> =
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

    internal fun compactSnippet(raw: String, maxChars: Int): String {
        val flat = raw.replace(WHITESPACE_RE, " ").trim()
        return if (flat.length <= maxChars) flat else flat.take(maxChars).trimEnd() + "…"
    }

    internal fun ensureNoRiskVoucher(data: JsonObject?) {
        val voucher = data?.str("v_voucher")
        if (!voucher.isNullOrBlank()) {
            throw BiliApiException(-352, requiresLoginHint = true, message = "Blocked by Bilibili risk control verification; retry later or sign in.")
        }
    }

    internal fun ensureOkCode(root: JsonObject, fallback: String) {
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

    internal suspend fun getWbiOrFallback(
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

    internal suspend fun ensureBuvidCookie(cookie: String?, userAgent: String): String? {
        if (!BiliCookieUtils.getCookieValue(cookie, "buvid3").isNullOrBlank()) return cookie
        val now = System.currentTimeMillis()
        val buvid = cachedBuvid?.takeIf { now - it.fetchedAtMs < BUVID_CACHE_TTL_MS }
            ?: authClient.fetchBuvidCookies(userAgent).getOrNull()?.also { cachedBuvid = it }
            ?: return cookie
        return BiliCookieUtils.fillMissingCookies(cookie, buvid.asMap()).ifBlank { cookie }
    }

    internal suspend fun resolveVideoRef(raw: String, userAgent: String): BiliVideoRef {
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

    internal suspend fun getWbiKeys(cookie: String?, userAgent: String): WbiKeys {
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

    internal suspend fun getJson(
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

    internal suspend fun getRawText(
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

    internal fun formatMinSec(sec: Int): String {
        val s = sec.coerceAtLeast(0)
        return "%d:%02d".format(s / 60, s % 60)
    }

    companion object {
        private const val WBI_CACHE_TTL_MS = 30L * 60L * 1000L
        private const val BUVID_CACHE_TTL_MS = 24L * 60L * 60L * 1000L
        internal const val MAX_VIDEO_LIST_DESC_CHARS = 120
        private const val MAX_COMMENT_CHARS = 280
        private const val MAX_SUB_REPLY_CHARS = 140
        private val HTML_TAG_RE = Regex("""<[^>]+>""")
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
