package app.rho.core.protocol

import app.rho.core.model.CoreJson
import app.rho.core.model.asArrayOrNull
import app.rho.core.model.asObjectOrNull
import app.rho.core.model.bool
import app.rho.core.model.int
import app.rho.core.model.long
import app.rho.core.model.str
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.TreeMap

sealed interface BiliVideoRef {
    data class Bvid(val bvid: String) : BiliVideoRef
    data class Aid(val aid: Long) : BiliVideoRef
    data class ShortUrl(val url: String) : BiliVideoRef
}

object BiliVideoIdParser {
    private val BVID_RE = Regex("""\b(BV[0-9A-Za-z]{10})\b""", RegexOption.IGNORE_CASE)
    private val AID_RE = Regex("""\bav(\d+)\b""", RegexOption.IGNORE_CASE)
    private val SHORT_URL_RE = Regex("""https?://b23\.tv/[0-9A-Za-z]+""", RegexOption.IGNORE_CASE)
    private val PURE_DIGITS_RE = Regex("""^\d{3,15}$""")

    fun parse(raw: String): BiliVideoRef? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        BVID_RE.find(trimmed)?.groupValues?.get(1)?.let { match ->
            return BiliVideoRef.Bvid("BV" + match.substring(2))
        }
        AID_RE.find(trimmed)?.groupValues?.get(1)?.toLongOrNull()?.let { aid ->
            return BiliVideoRef.Aid(aid)
        }
        SHORT_URL_RE.find(trimmed)?.value?.let { shortUrl ->
            return BiliVideoRef.ShortUrl(shortUrl)
        }
        if (PURE_DIGITS_RE.matches(trimmed)) {
            trimmed.toLongOrNull()?.let { return BiliVideoRef.Aid(it) }
        }
        return null
    }
}

object BiliUserIdParser {
    private val SPACE_URL_RE = Regex("""space\.bilibili\.com/(\d+)""", RegexOption.IGNORE_CASE)
    private val MID_PREFIX_RE = Regex("""^(?:mid|uid)[:=]?(\d+)$""", RegexOption.IGNORE_CASE)
    private val PURE_DIGITS_RE = Regex("""^\d+$""")

    fun parse(raw: String): Long? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        SPACE_URL_RE.find(trimmed)?.groupValues?.get(1)?.toLongOrNull()?.let { return it }
        MID_PREFIX_RE.find(trimmed)?.groupValues?.get(1)?.toLongOrNull()?.let { return it }
        if (PURE_DIGITS_RE.matches(trimmed)) {
            return trimmed.toLongOrNull()
        }
        return null
    }
}

@Serializable
data class BiliNavInfo(
    val isLogin: Boolean,
    val mid: Long? = null,
    val uname: String? = null,
    val level: Int? = null,
    val money: String? = null,
    val vipLabel: String? = null,
    val imgKey: String? = null,
    val subKey: String? = null,
)

@Serializable
data class BiliSearchVideoItem(
    val bvid: String,
    val aid: Long,
    val title: String,
    val author: String,
    val mid: Long,
    val duration: String,
    val play: Long,
    val danmaku: Long,
    val pubdate: Long,
    val description: String = "",
)

@Serializable
data class BiliSearchResult(
    val query: String,
    val page: Int,
    val totalResults: Int,
    val items: List<BiliSearchVideoItem>,
)

@Serializable
data class BiliSearchUserItem(
    val mid: Long,
    val uname: String,
    val sign: String = "",
    val fans: Long = 0L,
    val videos: Int = 0,
    val level: Int = 0,
)

@Serializable
data class BiliSearchUserResult(
    val query: String,
    val page: Int,
    val totalResults: Int,
    val items: List<BiliSearchUserItem>,
)

@Serializable
data class BiliVideoPage(
    val page: Int,
    val cid: Long,
    val partTitle: String,
    val durationSec: Int,
)

@Serializable
data class BiliVideoInfo(
    val bvid: String,
    val aid: Long,
    val title: String,
    val ownerName: String,
    val ownerMid: Long,
    val tname: String = "",
    val pubdate: Long = 0L,
    val durationSec: Int = 0,
    val desc: String = "",
    val view: Long = 0L,
    val like: Long = 0L,
    val coin: Long = 0L,
    val favorite: Long = 0L,
    val danmaku: Long = 0L,
    val reply: Long = 0L,
    val share: Long = 0L,
    val pages: List<BiliVideoPage> = emptyList(),
)

@Serializable
data class BiliSubtitleLine(
    val fromSec: Double,
    val toSec: Double,
    val content: String,
)

@Serializable
data class BiliSubtitleResult(
    val bvid: String,
    val title: String,
    val part: Int,
    val partTitle: String,
    val lang: String,
    val langDoc: String,
    val availableLangs: List<String>,
    val lines: List<BiliSubtitleLine>,
)

@Serializable
data class BiliCommentItem(
    val rpid: Long,
    val author: String,
    val mid: Long,
    val message: String,
    val like: Long,
    val replyCount: Int,
    val ctime: Long,
    val topReplies: List<String> = emptyList(),
)

@Serializable
data class BiliCommentResult(
    val bvid: String,
    val title: String,
    val page: Int,
    val totalCount: Int,
    val sort: String,
    val items: List<BiliCommentItem>,
)

@Serializable
data class BiliDanmakuItem(
    val timeSec: Double,
    val text: String,
)

@Serializable
data class BiliDanmakuResult(
    val bvid: String,
    val title: String,
    val part: Int,
    val totalCount: Int,
    val items: List<BiliDanmakuItem>,
)

@Serializable
data class BiliUserInfo(
    val mid: Long,
    val name: String,
    val sign: String = "",
    val level: Int = 0,
    val follower: Long = 0L,
    val following: Long = 0L,
    val archiveCount: Int = 0,
    val officialTitle: String = "",
)

@Serializable
data class BiliUserVideoItem(
    val bvid: String,
    val title: String,
    val length: String,
    val play: Long,
    val comment: Long,
    val created: Long,
)

@Serializable
data class BiliUserVideosResult(
    val mid: Long,
    val page: Int,
    val totalCount: Int,
    val items: List<BiliUserVideoItem>,
)

@Serializable
data class BiliHistoryItem(
    val bvid: String,
    val title: String,
    val author: String,
    val progressSec: Int,
    val durationSec: Int,
    val viewAt: Long,
)

@Serializable
data class BiliFavoriteFolder(
    val id: Long,
    val title: String,
    val mediaCount: Int,
)

@Serializable
data class BiliFavoriteVideoItem(
    val bvid: String,
    val title: String,
    val upperName: String,
    val durationSec: Int,
    val play: Long,
    val favTime: Long,
)

@Serializable
data class BiliFavoriteItemsResult(
    val folderTitle: String,
    val folderId: Long,
    val page: Int,
    val totalCount: Int,
    val items: List<BiliFavoriteVideoItem>,
)

class BiliApiException(
    val apiCode: Int?,
    val requiresLoginHint: Boolean = false,
    message: String,
) : Exception(message)

/**
 * Lightweight Bilibili Web API client covering nav/WBI signing, search, popular,
 * video details/subtitles/comments/danmaku, user profile/videos, and personal history/favorites.
 * Pure OkHttp + kotlinx.serialization (no Android dependencies).
 */
class BiliApiClient(
    private val httpClient: OkHttpClient,
    private val json: Json = CoreJson.Default,
) {
    private data class WbiKeys(val imgKey: String, val subKey: String, val fetchedAtMs: Long)

    @Volatile
    private var cachedWbiKeys: WbiKeys? = null

    suspend fun fetchNavInfo(
        cookie: String?,
        userAgent: String,
    ): Result<BiliNavInfo> = withContext(Dispatchers.IO) {
        runCatching {
            val root = getJson(
                url = "https://api.bilibili.com/x/web-interface/nav",
                cookie = cookie,
                userAgent = userAgent,
                referer = "https://www.bilibili.com/",
            )
            val data = root.asObjectOrNull("data")
            val code = root.int("code") ?: 0
            if (code != 0 && code != -101) {
                throw BiliApiException(code, message = root.str("message") ?: "获取账号信息失败 (code=$code)")
            }
            val wbi = data?.asObjectOrNull("wbi_img")
            val imgKey = extractWbiKey(wbi?.str("img_url"))
            val subKey = extractWbiKey(wbi?.str("sub_url"))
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
        runCatching {
            val order = when (sort.lowercase()) {
                "pubdate", "new", "newest" -> "pubdate"
                "click", "play", "views" -> "click"
                "dm", "danmaku" -> "dm"
                "stow", "fav", "favorite" -> "stow"
                else -> "totalrank"
            }
            val params = mapOf(
                "search_type" to "video",
                "keyword" to query,
                "page" to page.coerceAtLeast(1).toString(),
                "page_size" to limit.coerceIn(1, 50).toString(),
                "order" to order,
            )
            val root = getWbiOrFallback(
                wbiPath = "/x/web-interface/wbi/search/type",
                fallbackPath = "/x/web-interface/search/type",
                params = params,
                cookie = cookie,
                userAgent = userAgent,
                referer = "https://search.bilibili.com/all?keyword=${urlEncode(query)}",
            )
            ensureOkCode(root, "搜索失败")
            val data = root.asObjectOrNull("data")
            val total = data?.int("numResults") ?: 0
            val items = data?.asArrayOrNull("result").orEmpty().mapNotNull { elem ->
                val obj = elem as? JsonObject ?: return@mapNotNull null
                val bvid = obj.str("bvid")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                BiliSearchVideoItem(
                    bvid = bvid,
                    aid = obj.long("aid") ?: 0L,
                    title = cleanHtmlText(obj.str("title").orEmpty()),
                    author = obj.str("author").orEmpty(),
                    mid = obj.long("mid") ?: 0L,
                    duration = obj.str("duration").orEmpty(),
                    play = obj.long("play") ?: 0L,
                    danmaku = obj.long("video_review") ?: obj.long("danmaku") ?: 0L,
                    pubdate = obj.long("pubdate") ?: 0L,
                    description = cleanHtmlText(obj.str("description").orEmpty()),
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
        runCatching {
            val params = mapOf(
                "search_type" to "bili_user",
                "keyword" to query,
                "page" to page.coerceAtLeast(1).toString(),
                "page_size" to limit.coerceIn(1, 50).toString(),
            )
            val root = getWbiOrFallback(
                wbiPath = "/x/web-interface/wbi/search/type",
                fallbackPath = "/x/web-interface/search/type",
                params = params,
                cookie = cookie,
                userAgent = userAgent,
                referer = "https://search.bilibili.com/upuser?keyword=${urlEncode(query)}",
            )
            ensureOkCode(root, "搜索 UP 主失败")
            val data = root.asObjectOrNull("data")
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
        runCatching {
            val root = getJson(
                url = "https://api.bilibili.com/x/web-interface/popular?pn=${page.coerceAtLeast(1)}&ps=${limit.coerceIn(1, 50)}",
                cookie = cookie,
                userAgent = userAgent,
                referer = "https://www.bilibili.com/v/popular/all",
            )
            ensureOkCode(root, "获取热门视频失败")
            root.asObjectOrNull("data")?.asArrayOrNull("list").orEmpty().mapNotNull { elem ->
                val obj = elem as? JsonObject ?: return@mapNotNull null
                val bvid = obj.str("bvid")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                val owner = obj.asObjectOrNull("owner")
                val stat = obj.asObjectOrNull("stat")
                val durSec = obj.int("duration") ?: 0
                BiliSearchVideoItem(
                    bvid = bvid,
                    aid = obj.long("aid") ?: 0L,
                    title = obj.str("title").orEmpty(),
                    author = owner?.str("name").orEmpty(),
                    mid = owner?.long("mid") ?: 0L,
                    duration = formatMinSec(durSec),
                    play = stat?.long("view") ?: 0L,
                    danmaku = stat?.long("danmaku") ?: 0L,
                    pubdate = obj.long("pubdate") ?: 0L,
                    description = obj.str("desc").orEmpty(),
                )
            }.take(limit.coerceIn(1, 50))
        }
    }

    suspend fun getVideoInfo(
        target: String,
        cookie: String?,
        userAgent: String,
    ): Result<BiliVideoInfo> = withContext(Dispatchers.IO) {
        runCatching {
            val resolved = resolveVideoRef(target, userAgent)
            val query = when (resolved) {
                is BiliVideoRef.Bvid -> "bvid=${urlEncode(resolved.bvid)}"
                is BiliVideoRef.Aid -> "aid=${resolved.aid}"
                is BiliVideoRef.ShortUrl -> throw BiliApiException(null, message = "无法解析短链：${resolved.url}")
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
                    -404 -> "未找到该视频 (-404)"
                    62002 -> "该视频不可见或已删除 (62002)"
                    else -> root.str("message") ?: "获取视频详情失败 (code=$code)"
                }
                throw BiliApiException(code, message = msg)
            }
            val d = root.asObjectOrNull("data")
                ?: throw BiliApiException(null, message = "视频详情响应缺少 data 字段")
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
                pubdate = d.long("pubdate") ?: 0L,
                durationSec = d.int("duration") ?: 0,
                desc = d.str("desc").orEmpty(),
                view = stat?.long("view") ?: 0L,
                like = stat?.long("like") ?: 0L,
                coin = stat?.long("coin") ?: 0L,
                favorite = stat?.long("favorite") ?: 0L,
                danmaku = stat?.long("danmaku") ?: 0L,
                reply = stat?.long("reply") ?: 0L,
                share = stat?.long("share") ?: 0L,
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
        runCatching {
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
            ensureOkCode(root, "获取字幕信息失败")

            val tracks = root.asObjectOrNull("data")?.asObjectOrNull("subtitle")
                ?.asArrayOrNull("subtitles").orEmpty()
                .mapNotNull { it as? JsonObject }
                .filter { !it.str("subtitle_url").isNullOrBlank() }

            if (tracks.isEmpty()) {
                if (cookie.isNullOrBlank()) {
                    throw BiliApiException(
                        apiCode = null,
                        requiresLoginHint = true,
                        message = "未能获取到字幕。B 站大多数 AI/CC 字幕需要登录后才会返回，请提示用户在「设置 → 工具 → 连接器 → B站」登录账号后重试。",
                    )
                }
                throw BiliApiException(null, message = "该视频（P${selectedPage.page}）没有可用的字幕轨。")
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
                BiliSubtitleLine(
                    fromSec = obj.str("from")?.toDoubleOrNull() ?: obj.int("from")?.toDouble() ?: 0.0,
                    toSec = obj.str("to")?.toDoubleOrNull() ?: obj.int("to")?.toDouble() ?: 0.0,
                    content = content,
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
    ): Result<BiliCommentResult> = withContext(Dispatchers.IO) {
        runCatching {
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
            ensureOkCode(root, "获取评论失败")
            val data = root.asObjectOrNull("data")
            val totalCount = data?.asObjectOrNull("page")?.int("count") ?: 0
            val items = data?.asArrayOrNull("replies").orEmpty().mapNotNull { elem ->
                val obj = elem as? JsonObject ?: return@mapNotNull null
                val member = obj.asObjectOrNull("member")
                val content = obj.asObjectOrNull("content")
                val msg = content?.str("message")?.trim().orEmpty()
                if (msg.isEmpty()) return@mapNotNull null
                val topSubs = obj.asArrayOrNull("replies").orEmpty().take(2).mapNotNull { sub ->
                    val s = sub as? JsonObject ?: return@mapNotNull null
                    val sAuthor = s.asObjectOrNull("member")?.str("uname").orEmpty()
                    val sMsg = s.asObjectOrNull("content")?.str("message")?.trim().orEmpty()
                    if (sMsg.isEmpty()) null else "$sAuthor: $sMsg"
                }
                BiliCommentItem(
                    rpid = obj.long("rpid") ?: 0L,
                    author = member?.str("uname").orEmpty(),
                    mid = member?.long("mid") ?: 0L,
                    message = msg,
                    like = obj.long("like") ?: 0L,
                    replyCount = obj.int("rcount") ?: 0,
                    ctime = obj.long("ctime") ?: 0L,
                    topReplies = topSubs,
                )
            }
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
        runCatching {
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
                    all.add(BiliDanmakuItem(timeSec = sec, text = text))
                }
            }
            val sorted = all.sortedBy { it.timeSec }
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
        runCatching {
            val mid = BiliUserIdParser.parse(rawUser)
                ?: throw BiliApiException(null, message = "无法识别的 UP 主标识 \"$rawUser\"。期望数字 UID 或 space.bilibili.com 链接。")
            // Prefer public card endpoint (reliable even without login); fall back to WBI space info.
            val cardRoot = runCatching {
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
                    return@runCatching BiliUserInfo(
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
            val signed = signWbi(mapOf("mid" to mid.toString()), keys.imgKey, keys.subKey)
            val root = getJson(
                url = "https://api.bilibili.com/x/space/wbi/acc/info?$signed",
                cookie = cookie,
                userAgent = userAgent,
                referer = "https://space.bilibili.com/$mid",
            )
            ensureOkCode(root, "获取 UP 主信息失败")
            val d = root.asObjectOrNull("data")
                ?: throw BiliApiException(null, message = "未找到 UP 主信息")
            val stat = runCatching {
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
    ): Result<BiliUserVideosResult> = withContext(Dispatchers.IO) {
        runCatching {
            val mid = BiliUserIdParser.parse(rawUser)
                ?: throw BiliApiException(null, message = "无法识别的 UP 主标识 \"$rawUser\"。期望数字 UID 或 space.bilibili.com 链接。")
            val order = when (sort.lowercase()) {
                "click", "play", "views" -> "click"
                "stow", "fav", "favorite" -> "stow"
                else -> "pubdate"
            }
            val keys = getWbiKeys(cookie, userAgent)
            val signed = signWbi(
                mapOf(
                    "mid" to mid.toString(),
                    "pn" to page.coerceAtLeast(1).toString(),
                    "ps" to limit.coerceIn(1, 30).toString(),
                    "order" to order,
                ),
                keys.imgKey,
                keys.subKey,
            )
            val root = getJson(
                url = "https://api.bilibili.com/x/space/wbi/arc/search?$signed",
                cookie = cookie,
                userAgent = userAgent,
                referer = "https://space.bilibili.com/$mid/video",
            )
            ensureOkCode(root, "获取 UP 主投稿失败")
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
                    created = obj.long("created") ?: 0L,
                )
            }
            BiliUserVideosResult(mid = mid, page = page.coerceAtLeast(1), totalCount = total, items = items)
        }
    }

    suspend fun getHistory(
        limit: Int,
        cookie: String?,
        userAgent: String,
    ): Result<List<BiliHistoryItem>> = withContext(Dispatchers.IO) {
        runCatching {
            if (cookie.isNullOrBlank()) {
                throw BiliApiException(-101, requiresLoginHint = true, message = "查看观看历史需要登录 B 站。")
            }
            val root = getJson(
                url = "https://api.bilibili.com/x/web-interface/history/cursor?ps=${limit.coerceIn(1, 30)}&type=archive",
                cookie = cookie,
                userAgent = userAgent,
                referer = "https://www.bilibili.com/account/history",
            )
            ensureOkCode(root, "获取观看历史失败")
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
                    viewAt = obj.long("view_at") ?: 0L,
                )
            }
        }
    }

    suspend fun getFavoriteFolders(
        cookie: String?,
        userAgent: String,
    ): Result<List<BiliFavoriteFolder>> = withContext(Dispatchers.IO) {
        runCatching {
            if (cookie.isNullOrBlank()) {
                throw BiliApiException(-101, requiresLoginHint = true, message = "查看收藏夹需要登录 B 站。")
            }
            val nav = fetchNavInfo(cookie, userAgent).getOrThrow()
            val mid = nav.mid
                ?: throw BiliApiException(-101, requiresLoginHint = true, message = "未检测到登录账号，请重新登录 B 站。")
            val root = getJson(
                url = "https://api.bilibili.com/x/v3/fav/folder/created/list-all?up_mid=$mid",
                cookie = cookie,
                userAgent = userAgent,
                referer = "https://space.bilibili.com/$mid/favlist",
            )
            ensureOkCode(root, "获取收藏夹列表失败")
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
        runCatching {
            if (cookie.isNullOrBlank()) {
                throw BiliApiException(-101, requiresLoginHint = true, message = "查看收藏夹内容需要登录 B 站。")
            }
            val root = getJson(
                url = "https://api.bilibili.com/x/v3/fav/resource/list?media_id=$folderId&pn=${page.coerceAtLeast(1)}&ps=${limit.coerceIn(1, 20)}",
                cookie = cookie,
                userAgent = userAgent,
                referer = "https://www.bilibili.com/medialist/detail/ml$folderId",
            )
            ensureOkCode(root, "获取收藏夹视频失败")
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
                    favTime = obj.long("fav_time") ?: 0L,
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

    private fun pickPage(info: BiliVideoInfo, part: Int): BiliVideoPage {
        if (info.pages.isEmpty()) {
            throw BiliApiException(null, message = "该视频没有可用的分 P 信息")
        }
        return info.pages.firstOrNull { it.page == part }
            ?: if (part == 1) info.pages.first()
            else throw BiliApiException(null, message = "分 P $part 不存在（该视频共 ${info.pages.size} P）")
    }

    private fun ensureOkCode(root: JsonObject, fallback: String) {
        val code = root.int("code") ?: 0
        if (code == 0) return
        val hint = code == -101 || code == -412
        val msg = when (code) {
            -101 -> "需要登录 B 站账号 (-101)"
            -412 -> "请求被 B 站风控拦截 (-412)，请稍后重试"
            -404 -> "目标内容不存在 (-404)"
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
    ): JsonObject = try {
        val keys = getWbiKeys(cookie, userAgent)
        val signedQuery = signWbi(params, keys.imgKey, keys.subKey)
        getJson("https://api.bilibili.com$wbiPath?$signedQuery", cookie, userAgent, referer)
    } catch (_: Exception) {
        cachedWbiKeys = null
        getJson("https://api.bilibili.com$fallbackPath?${buildQueryString(params)}", cookie, userAgent, referer)
    }

    private suspend fun resolveVideoRef(raw: String, userAgent: String): BiliVideoRef {
        val parsed = BiliVideoIdParser.parse(raw)
            ?: throw BiliApiException(null, message = "无法识别的视频标识 \"$raw\"。期望 BV 号、av 号或 B 站视频链接。")
        if (parsed !is BiliVideoRef.ShortUrl) return parsed

        val noRedirectClient = httpClient.newBuilder()
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
        val req = Request.Builder().url(parsed.url).header("User-Agent", userAgent).get().build()
        val location = noRedirectClient.newCall(req).execute().use { resp -> resp.header("Location").orEmpty() }
        val next = BiliVideoIdParser.parse(location)
        if (next == null || next is BiliVideoRef.ShortUrl) {
            throw BiliApiException(null, message = "未能从短链 ${parsed.url} 解析出视频 ID")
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
            throw BiliApiException(null, message = "未能从 B 站 nav 接口获取 WBI 签名密钥")
        }
        return WbiKeys(img, sub, now).also { cachedWbiKeys = it }
    }

    private fun getJson(url: String, cookie: String?, userAgent: String, referer: String): JsonObject {
        val body = getRawText(url, cookie, userAgent, referer)
        return CoreJson.parseObjectOrNull(body)
            ?: throw BiliApiException(null, message = "B 站接口返回了非 JSON 内容")
    }

    private fun getRawText(url: String, cookie: String?, userAgent: String, referer: String): String {
        val parsedUrl = url.toHttpUrlOrNull() ?: throw BiliApiException(null, message = "无效的请求地址")
        val builder = Request.Builder()
            .url(parsedUrl)
            .header("User-Agent", userAgent)
            .header("Referer", referer)
            .header("Accept", "application/json, text/plain, */*")
            .get()
        if (!cookie.isNullOrBlank()) {
            builder.header("Cookie", cookie)
        }
        return httpClient.newCall(builder.build()).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw BiliApiException(resp.code, message = "B 站接口 HTTP ${resp.code}")
            }
            body
        }
    }

    private fun signWbi(params: Map<String, String>, imgKey: String, subKey: String): String {
        val mixinKey = getMixinKey(imgKey + subKey)
        val wts = (System.currentTimeMillis() / 1000L).toString()
        val sorted = TreeMap<String, String>()
        for ((k, v) in params) {
            sorted[k] = v.filterNot { it in WBI_FILTER_CHARS }
        }
        sorted["wts"] = wts
        val query = buildQueryString(sorted)
        val wRid = md5Hex(query + mixinKey)
        return "$query&w_rid=$wRid"
    }

    private fun getMixinKey(orig: String): String {
        val sb = StringBuilder(32)
        for (idx in MIXIN_KEY_ENC_TAB) {
            if (idx < orig.length) sb.append(orig[idx])
            if (sb.length == 32) break
        }
        return sb.toString()
    }

    private fun extractWbiKey(url: String?): String? {
        if (url.isNullOrBlank()) return null
        return url.substringAfterLast('/').substringBefore('.').takeIf { it.isNotBlank() }
    }

    private fun buildQueryString(params: Map<String, String>): String =
        params.entries.joinToString("&") { (k, v) -> "${urlEncode(k)}=${urlEncode(v)}" }

    private fun urlEncode(value: String): String =
        URLEncoder.encode(value, StandardCharsets.UTF_8.name())
            .replace("+", "%20")
            .replace("%7E", "~")

    private fun md5Hex(input: String): String {
        val digest = MessageDigest.getInstance("MD5").digest(input.toByteArray(StandardCharsets.UTF_8))
        return buildString(digest.size * 2) {
            for (b in digest) {
                append(HEX_CHARS[(b.toInt() shr 4) and 0xF])
                append(HEX_CHARS[b.toInt() and 0xF])
            }
        }
    }

    private fun formatMinSec(sec: Int): String {
        val s = sec.coerceAtLeast(0)
        return "%d:%02d".format(s / 60, s % 60)
    }

    companion object {
        private const val WBI_CACHE_TTL_MS = 30L * 60L * 1000L
        private val WBI_FILTER_CHARS = setOf('!', '\'', '(', ')', '*')
        private val HEX_CHARS = "0123456789abcdef".toCharArray()
        private val HTML_TAG_RE = Regex("""<[^>]+>""")
        private val DANMAKU_TAG_RE = Regex("""<d\s+p="([^"]+)">([^<]*)</d>""")
        private val MIXIN_KEY_ENC_TAB = intArrayOf(
            46, 47, 18, 2, 53, 8, 23, 32, 15, 50, 10, 31, 58, 3, 45, 35,
            27, 43, 5, 49, 33, 9, 42, 19, 29, 28, 14, 39, 12, 38, 41, 13,
            37, 48, 7, 16, 24, 55, 40, 61, 26, 17, 0, 1, 60, 51, 30, 4,
            22, 25, 54, 21, 56, 59, 6, 63, 57, 62, 11, 36, 20, 34, 44, 52,
        )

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
