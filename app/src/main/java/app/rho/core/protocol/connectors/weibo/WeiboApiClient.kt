package app.rho.core.protocol.connectors.weibo

import app.rho.core.model.CoreJson
import app.rho.core.protocol.llm.ProtocolJson.cancellableRunCatching
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URLEncoder
import app.rho.core.protocol.llm.ProtocolJson

/**
 * Pure Kotlin HTTP client for Weibo public hot-search (`weibo.com/ajax/...`)
 * and mobile web APIs (`m.weibo.cn/...`).
 */
class WeiboApiClient(
    private val httpClient: OkHttpClient,
    private val pcBaseUrl: String = "https://weibo.com",
    private val mobileBaseUrl: String = "https://m.weibo.cn",
) {

    suspend fun fetchHot(limit: Int = 20): Result<List<WeiboHotItem>> = withContext(Dispatchers.IO) {
        cancellableRunCatching {
            val clamped = limit.coerceIn(1, 50)
            val primary = cancellableRunCatching {
                val root = getJson("$pcBaseUrl/ajax/statuses/hot_band", cookie = null, mobile = false)
                val list = root.obj("data")?.arr("band_list") ?: JsonArray(emptyList())
                parseHotItems(list, clamped)
            }.getOrNull().orEmpty()

            if (primary.isNotEmpty()) return@cancellableRunCatching primary

            val fallbackRoot = getJson("$pcBaseUrl/ajax/side/hotSearch", cookie = null, mobile = false)
            val fallbackList = fallbackRoot.obj("data")?.arr("realtime") ?: JsonArray(emptyList())
            parseHotItems(fallbackList, clamped)
        }
    }

    suspend fun fetchMe(cookie: String): Result<WeiboUser> = withContext(Dispatchers.IO) {
        cancellableRunCatching {
            val cleaned = cookie.trim()
            if (cleaned.isEmpty() || !cleaned.contains("SUB=")) {
                throw WeiboApiException("auth_required", message = "未检测到微博登录态（SUB），请先登录。")
            }
            val root = getJson("$mobileBaseUrl/api/config", cookie = cleaned, mobile = true)
            val data = root.obj("data")
                ?: throw WeiboApiException("auth_required", message = "微博登录态校验失败，请重新登录。")
            val loggedIn = data.bool("login") == true
            val uid = data.str("uid").orEmpty().trim()
            if (!loggedIn || uid.isEmpty()) {
                throw WeiboApiException("auth_required", message = "微博登录态无效或已过期，请重新登录。")
            }
            fetchUser(uid, cleaned).getOrElse {
                WeiboUser(id = uid, screenName = "微博用户 $uid")
            }
        }
    }

    suspend fun fetchHotFeed(
        page: Int = 1,
        limit: Int = 15,
        cookie: String? = null,
    ): Result<WeiboStatusPage> = withContext(Dispatchers.IO) {
        cancellableRunCatching {
            val p = page.coerceAtLeast(1)
            val url = "$mobileBaseUrl/api/container/getIndex?containerid=102803&openApp=0&since_id=$p"
            val root = getJson(url, cookie = cookie, mobile = true)
            checkMobileOk(root)
            val data = root.obj("data") ?: JsonObject(emptyMap())
            val statuses = extractStatusesFromCards(data.arr("cards")).take(limit.coerceIn(1, 30))
            val nextSince = data.obj("cardlistInfo")?.str("since_id")?.takeIf { it.isNotBlank() }
            WeiboStatusPage(
                title = "微博热门流（第 $p 页）",
                page = p,
                nextCursor = nextSince,
                hasMore = statuses.isNotEmpty(),
                statuses = statuses,
            )
        }
    }

    suspend fun fetchFriendsTimeline(
        cursor: String? = null,
        limit: Int = 15,
        cookie: String,
    ): Result<WeiboStatusPage> = withContext(Dispatchers.IO) {
        cancellableRunCatching {
            val maxParam = cursor?.trim()?.takeIf { it.isNotEmpty() && it != "0" }?.let { "?max_id=${urlEncode(it)}" }.orEmpty()
            val root = getJson("$mobileBaseUrl/feed/friends$maxParam", cookie = cookie, mobile = true)
            checkMobileOk(root)
            val data = root.obj("data") ?: JsonObject(emptyMap())
            val rawList = data.arr("statuses")
            val statuses = rawList.mapNotNull { (it as? JsonObject)?.let(::parseStatus) }.take(limit.coerceIn(1, 30))
            val nextCursor = data.str("max_id")?.takeIf { it.isNotBlank() && it != "0" }
            WeiboStatusPage(
                title = "微博关注时间线",
                page = 1,
                nextCursor = nextCursor,
                hasMore = nextCursor != null,
                statuses = statuses,
            )
        }
    }

    suspend fun searchStatuses(
        query: String,
        type: String = "all",
        page: Int = 1,
        limit: Int = 15,
        cookie: String? = null,
    ): Result<WeiboStatusPage> = withContext(Dispatchers.IO) {
        cancellableRunCatching {
            val q = query.trim()
            if (q.isEmpty()) throw WeiboApiException("invalid_args", message = "搜索关键词不能为空")
            val searchTypeCode = when (type.lowercase()) {
                "realtime", "time", "latest" -> "61"
                "hot" -> "60"
                else -> "1"
            }
            val p = page.coerceAtLeast(1)
            val containerId = urlEncode("100103type=$searchTypeCode&q=$q")
            val url = "$mobileBaseUrl/api/container/getIndex?containerid=$containerId&page_type=searchall&page=$p"
            val root = getJson(url, cookie = cookie, mobile = true)
            checkMobileOk(root)
            val data = root.obj("data") ?: JsonObject(emptyMap())
            val statuses = extractStatusesFromCards(data.arr("cards")).take(limit.coerceIn(1, 30))
            val label = when (searchTypeCode) {
                "61" -> "实时"
                "60" -> "热门"
                else -> "综合"
            }
            WeiboStatusPage(
                title = "微博${label}搜索「$q」（第 $p 页）",
                page = p,
                hasMore = statuses.isNotEmpty(),
                statuses = statuses,
            )
        }
    }

    suspend fun searchUsers(
        query: String,
        page: Int = 1,
        limit: Int = 15,
        cookie: String? = null,
    ): Result<WeiboUserSearchPage> = withContext(Dispatchers.IO) {
        cancellableRunCatching {
            val q = query.trim()
            if (q.isEmpty()) throw WeiboApiException("invalid_args", message = "搜索关键词不能为空")
            val p = page.coerceAtLeast(1)
            val containerId = urlEncode("100103type=3&q=$q")
            val url = "$mobileBaseUrl/api/container/getIndex?containerid=$containerId&page_type=searchall&page=$p"
            val root = getJson(url, cookie = cookie, mobile = true)
            checkMobileOk(root)
            val data = root.obj("data") ?: JsonObject(emptyMap())
            val users = extractUsersFromCards(data.arr("cards")).take(limit.coerceIn(1, 30))
            WeiboUserSearchPage(
                query = q,
                page = p,
                hasMore = users.isNotEmpty(),
                users = users,
            )
        }
    }

    suspend fun fetchStatusDetail(
        ref: String,
        cookie: String? = null,
    ): Result<WeiboStatus> = withContext(Dispatchers.IO) {
        cancellableRunCatching {
            val cleanRef = WeiboIdParser.parseStatusRef(ref)
                ?: throw WeiboApiException("invalid_args", message = "无法识别的微博 ID 或链接：$ref")
            val root = getJson("$mobileBaseUrl/statuses/show?id=${urlEncode(cleanRef)}", cookie = cookie, mobile = true)
            checkMobileOk(root)
            val data = root.obj("data")
                ?: throw WeiboApiException("not_found", message = "未找到该微博（$cleanRef）")
            var status = parseStatus(data)
            if (status.isLongText && status.id.isNotBlank()) {
                val fullText = cancellableRunCatching {
                    val extRoot = getJson(
                        "$mobileBaseUrl/statuses/extend?id=${urlEncode(status.id)}",
                        cookie = cookie,
                        mobile = true,
                    )
                    if (extRoot.int("ok") == 1) {
                        extRoot.obj("data")?.str("longTextContent")?.let(::cleanWeiboHtml)
                    } else {
                        null
                    }
                }.getOrNull()
                if (!fullText.isNullOrBlank()) {
                    status = status.copy(text = fullText)
                }
            }
            status
        }
    }

    suspend fun fetchComments(
        ref: String,
        cursor: Long = 0L,
        maxIdType: Int = 0,
        limit: Int = 20,
        cookie: String? = null,
        full: Boolean = false,
    ): Result<WeiboCommentPage> = withContext(Dispatchers.IO) {
        cancellableRunCatching {
            val cleanRef = WeiboIdParser.parseStatusRef(ref)
                ?: throw WeiboApiException("invalid_args", message = "无法识别的微博 ID 或链接：$ref")
            val numericId = if (WeiboIdParser.isNumericId(cleanRef)) {
                cleanRef
            } else {
                fetchStatusDetail(cleanRef, cookie).getOrThrow().id
            }
            val url = buildString {
                append("$mobileBaseUrl/comments/hotflow?id=$numericId&mid=$numericId&max_id_type=$maxIdType")
                if (cursor > 0L) append("&max_id=$cursor")
            }
            val root = getJson(url, cookie = cookie, mobile = true)
            if (root.int("ok") == 0 && root.obj("data") == null) {
                return@cancellableRunCatching WeiboCommentPage(targetId = numericId, comments = emptyList())
            }
            checkMobileOk(root)
            val data = root.obj("data") ?: JsonObject(emptyMap())
            val list = data.arr("data").mapNotNull { (it as? JsonObject)?.let { o -> parseComment(o, full = full) } }.take(limit.coerceIn(1, 50))
            WeiboCommentPage(
                targetId = numericId,
                totalNumber = data.int("total_number") ?: list.size,
                maxId = data.long("max_id") ?: 0L,
                maxIdType = data.int("max_id_type") ?: 0,
                comments = list,
            )
        }
    }

    suspend fun fetchChildComments(
        cid: String,
        cursor: Long = 0L,
        maxIdType: Int = 0,
        limit: Int = 20,
        cookie: String? = null,
        full: Boolean = false,
    ): Result<WeiboCommentPage> = withContext(Dispatchers.IO) {
        cancellableRunCatching {
            val cleanCid = cid.trim().removePrefix("cid:")
            if (!WeiboIdParser.isNumericId(cleanCid)) {
                throw WeiboApiException("invalid_args", message = "无效的评论 ID：$cid")
            }
            val url = buildString {
                append("$mobileBaseUrl/comments/hotFlowChild?cid=$cleanCid&max_id=$cursor&max_id_type=$maxIdType")
            }
            val root = getJson(url, cookie = cookie, mobile = true)
            if (root.int("ok") == 0 && root.arr("data").isEmpty()) {
                return@cancellableRunCatching WeiboCommentPage(targetId = cleanCid, comments = emptyList())
            }
            checkMobileOk(root)
            val list = root.arr("data").mapNotNull { (it as? JsonObject)?.let { o -> parseComment(o, full = full) } }.take(limit.coerceIn(1, 50))
            WeiboCommentPage(
                targetId = cleanCid,
                totalNumber = root.int("total_number") ?: list.size,
                maxId = root.long("max_id") ?: 0L,
                maxIdType = root.int("max_id_type") ?: 0,
                comments = list,
            )
        }
    }

    suspend fun fetchUser(
        uidOrUrl: String,
        cookie: String? = null,
    ): Result<WeiboUser> = withContext(Dispatchers.IO) {
        cancellableRunCatching {
            val uid = WeiboIdParser.parseUid(uidOrUrl)
                ?: throw WeiboApiException("invalid_args", message = "无法识别的用户 UID 或主页链接：$uidOrUrl")
            val url = "$mobileBaseUrl/api/container/getIndex?type=uid&value=$uid"
            val root = getJson(url, cookie = cookie, mobile = true)
            checkMobileOk(root)
            val data = root.obj("data")
                ?: throw WeiboApiException("not_found", message = "未找到用户 uid:$uid")
            val userObj = data.obj("userInfo")
                ?: throw WeiboApiException("not_found", message = "未找到用户 uid:$uid")
            val weiboTabContainerId = data.obj("tabsInfo")?.arr("tabs")
                ?.mapNotNull { it as? JsonObject }
                ?.firstOrNull { it.str("tabKey") == "weibo" || it.str("tab_type") == "weibo" }
                ?.str("containerid")
                .orEmpty()
                .ifBlank { "107603$uid" }
            parseUser(userObj, weiboTabContainerId)
        }
    }

    suspend fun fetchUserPosts(
        uidOrUrl: String,
        page: Int = 1,
        limit: Int = 15,
        cookie: String? = null,
    ): Result<WeiboStatusPage> = withContext(Dispatchers.IO) {
        cancellableRunCatching {
            val uid = WeiboIdParser.parseUid(uidOrUrl)
                ?: throw WeiboApiException("invalid_args", message = "无法识别的用户 UID 或主页链接：$uidOrUrl")
            val p = page.coerceAtLeast(1)
            val containerId = "107603$uid"
            val url = "$mobileBaseUrl/api/container/getIndex?type=uid&value=$uid&containerid=$containerId&page=$p"
            val root = getJson(url, cookie = cookie, mobile = true)
            checkMobileOk(root)
            val data = root.obj("data") ?: JsonObject(emptyMap())
            val statuses = extractStatusesFromCards(data.arr("cards")).take(limit.coerceIn(1, 30))
            val authorName = statuses.firstOrNull()?.authorName?.takeIf { it.isNotBlank() } ?: "uid:$uid"
            val nextSince = data.obj("cardlistInfo")?.str("since_id")?.takeIf { it.isNotBlank() }
            WeiboStatusPage(
                title = "微博用户 $authorName 的微博（第 $p 页）",
                page = p,
                nextCursor = nextSince,
                hasMore = statuses.isNotEmpty(),
                statuses = statuses,
            )
        }
    }

    private suspend fun getJson(url: String, cookie: String?, mobile: Boolean): JsonObject {
        val builder = Request.Builder()
            .url(url)
            .header("User-Agent", if (mobile) MOBILE_USER_AGENT else PC_USER_AGENT)
            .header("Accept", "application/json, text/plain, */*")
            .header("Referer", if (mobile) "$mobileBaseUrl/" else "$pcBaseUrl/")
        if (mobile) {
            builder.header("MWeibo-Pwa", "1")
            builder.header("X-Requested-With", "XMLHttpRequest")
        }
        if (!cookie.isNullOrBlank()) {
            builder.header("Cookie", cookie)
        }
        ProtocolJson.executeCancellable(httpClient.newCall(builder.build())) { resp ->
            val body = resp.body.string()
            if (resp.code == 401 || resp.code == 403 || resp.code == 432) {
                throw WeiboApiException(
                    code = "auth_required",
                    httpStatus = resp.code,
                    message = "该微博接口需要登录态（HTTP ${resp.code}），请在「设置 → 连接器 → 微博」中登录后重试。",
                )
            }
            if (!resp.isSuccessful) {
                throw WeiboApiException(
                    code = "http_${resp.code}",
                    httpStatus = resp.code,
                    message = "微博请求失败（HTTP ${resp.code}）",
                )
            }
            val parsed = CoreJson.parseObjectOrNull(body)
            if (parsed == null) {
                if (body.contains("passport.weibo.com", ignoreCase = true) || body.contains("login.php", ignoreCase = true)) {
                    throw WeiboApiException("auth_required", message = "需要登录微博账号，请在「设置 → 连接器 → 微博」中登录。")
                }
                throw WeiboApiException("invalid_response", message = "微博返回了非 JSON 响应，可能需要重新登录。")
            }
            return parsed
        }
    }

    private fun checkMobileOk(root: JsonObject) {
        val ok = root.int("ok")
        if (ok == 1) return
        val redirectUrl = root.str("url").orEmpty()
        if (ok == -100 || redirectUrl.contains("passport.weibo.com", ignoreCase = true) || redirectUrl.contains("login", ignoreCase = true)) {
            throw WeiboApiException(
                code = "auth_required",
                message = "需要登录微博账号或登录态已过期，请在「设置 → 连接器 → 微博」中登录。",
            )
        }
        val errno = root.str("errno").orEmpty()
        val msg = root.str("msg").orEmpty().ifBlank { "微博接口返回错误（ok=$ok）" }
        if (errno == "20101" || msg.contains("不存在") || msg.contains("已删除")) {
            throw WeiboApiException("not_found", message = msg)
        }
        if (ok != null && ok != 1) {
            throw WeiboApiException("upstream_error", message = msg)
        }
    }

    private fun parseHotItems(array: JsonArray, limit: Int): List<WeiboHotItem> {
        val out = ArrayList<WeiboHotItem>(limit)
        for (elem in array) {
            val obj = elem as? JsonObject ?: continue
            if (obj.int("is_ad") == 1 || obj.int("ad_channel") == 1) continue
            val word = obj.str("word").orEmpty().ifBlank { obj.str("note").orEmpty() }.trim()
            if (word.isEmpty()) continue
            val rank = obj.int("realpos")?.takeIf { it > 0 } ?: (out.size + 1)
            val label = obj.str("label_name").orEmpty()
                .ifBlank { obj.str("icon_desc").orEmpty() }
                .ifBlank { obj.str("small_icon_desc").orEmpty() }
                .trim()
            out.add(
                WeiboHotItem(
                    rank = rank,
                    word = word,
                    note = obj.str("note").orEmpty().trim(),
                    topic = obj.str("word_scheme").orEmpty().trim(),
                    heat = obj.long("num") ?: obj.long("raw_hot") ?: 0L,
                    category = obj.str("category").orEmpty().trim(),
                    label = label,
                ),
            )
            if (out.size >= limit) break
        }
        return out
    }

    private fun extractStatusesFromCards(cards: JsonArray): List<WeiboStatus> {
        val out = ArrayList<WeiboStatus>()
        fun collect(list: JsonArray) {
            for (elem in list) {
                val card = elem as? JsonObject ?: continue
                val mblog = card.obj("mblog")
                if (mblog != null) {
                    out.add(parseStatus(mblog))
                }
                val group = card["card_group"] as? JsonArray
                if (group != null) collect(group)
            }
        }
        collect(cards)
        return out
    }

    private fun extractUsersFromCards(cards: JsonArray): List<WeiboUser> {
        val out = ArrayList<WeiboUser>()
        val seen = HashSet<String>()
        fun collect(list: JsonArray) {
            for (elem in list) {
                val card = elem as? JsonObject ?: continue
                val userObj = card.obj("user")
                if (userObj != null) {
                    val parsed = parseUser(userObj)
                    if (parsed.id.isNotBlank() && seen.add(parsed.id)) {
                        out.add(parsed)
                    }
                }
                val group = card["card_group"] as? JsonArray
                if (group != null) collect(group)
            }
        }
        collect(cards)
        return out
    }

    private fun parseStatus(obj: JsonObject): WeiboStatus {
        val user = obj.obj("user")
        val rawText = obj.str("raw_text")?.takeIf { it.isNotBlank() }
            ?: obj.obj("longText")?.str("longTextContent")?.takeIf { it.isNotBlank() }
            ?: obj.str("text").orEmpty()
        val pics = obj.arr("pics").mapNotNull { elem ->
            val p = elem as? JsonObject ?: return@mapNotNull null
            p.obj("large")?.str("url") ?: p.str("url")
        }
        val picCount = maxOf(pics.size, obj.int("pic_num") ?: 0)
        val pageInfo = obj.obj("page_info")
        val pageTitle = pageInfo?.str("page_title").orEmpty().ifBlank { pageInfo?.str("title").orEmpty() }
        val pageUrl = pageInfo?.str("page_url").orEmpty()
        val retweeted = obj.obj("retweeted_status")?.let { parseStatus(it) }
        val verifiedReason = user?.str("verified_reason").orEmpty()
        val rawSource = cleanWeiboHtml(obj.str("source").orEmpty())
        return WeiboStatus(
            id = obj.str("id").orEmpty().ifBlank { obj.str("mid").orEmpty() },
            bid = obj.str("bid").orEmpty().ifBlank { obj.str("mblogid").orEmpty() },
            authorId = user?.str("id").orEmpty(),
            authorName = user?.str("screen_name").orEmpty(),
            verifiedReason = verifiedReason,
            text = cleanWeiboHtml(rawText),
            createdAt = obj.str("created_at").orEmpty(),
            source = if (rawSource == verifiedReason) "" else rawSource,
            regionName = obj.str("region_name").orEmpty().removePrefix("发布于 ").trim(),
            repostsCount = obj.int("reposts_count") ?: 0,
            commentsCount = obj.int("comments_count") ?: 0,
            attitudesCount = obj.int("attitudes_count") ?: 0,
            isLongText = obj.bool("isLongText") == true,
            picCount = picCount,
            picUrls = pics,
            pageTitle = pageTitle,
            pageUrl = pageUrl,
            retweeted = retweeted,
        )
    }

    private fun parseComment(obj: JsonObject, full: Boolean = false): WeiboComment {
        val user = obj.obj("user")
        val replyTo = obj.obj("reply_comment")?.obj("user")?.str("screen_name").orEmpty()
        val cleanedComment = cleanWeiboHtml(obj.str("text").orEmpty())
        val truncated = !full && cleanedComment.length > 280
        val trimmedComment = if (truncated) cleanedComment.take(280).trimEnd() + "…" else cleanedComment
        return WeiboComment(
            id = obj.str("id").orEmpty(),
            authorId = user?.str("id").orEmpty(),
            authorName = user?.str("screen_name").orEmpty(),
            text = trimmedComment,
            createdAt = obj.str("created_at").orEmpty(),
            source = cleanWeiboHtml(obj.str("source").orEmpty()).removePrefix("来自").trim(),
            likeCount = obj.int("like_count") ?: obj.int("like_counts") ?: 0,
            totalReplyCount = obj.int("total_number") ?: 0,
            replyToAuthor = replyTo,
            isTruncated = truncated,
        )
    }

    private fun parseUser(obj: JsonObject, containerId: String = ""): WeiboUser {
        val uid = obj.str("id").orEmpty()
        val gender = when (obj.str("gender")?.lowercase()) {
            "m" -> "男"
            "f" -> "女"
            else -> ""
        }
        return WeiboUser(
            id = uid,
            screenName = obj.str("screen_name").orEmpty(),
            description = cleanWeiboHtml(obj.str("description").orEmpty()),
            followersCount = obj.str("followers_count_str").orEmpty().ifBlank { obj.str("followers_count").orEmpty() },
            followCount = obj.str("follow_count").orEmpty(),
            statusesCount = obj.int("statuses_count") ?: 0,
            verified = obj.bool("verified") == true,
            verifiedReason = obj.str("verified_reason").orEmpty(),
            gender = gender,
            profileUrl = obj.str("profile_url").orEmpty(),
            weiboContainerId = containerId.ifBlank { if (uid.isNotBlank()) "107603$uid" else "" },
        )
    }

    private fun urlEncode(value: String): String = URLEncoder.encode(value, "UTF-8")

    private fun JsonObject.obj(key: String): JsonObject? =
        (this[key] as? JsonObject)

    private fun JsonObject.arr(key: String): JsonArray =
        (this[key] as? JsonArray) ?: JsonArray(emptyList())

    private fun JsonObject.str(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull

    private fun JsonObject.int(key: String): Int? =
        (this[key] as? JsonPrimitive)?.let { it.intOrNull ?: it.contentOrNull?.toIntOrNull() }

    private fun JsonObject.long(key: String): Long? =
        (this[key] as? JsonPrimitive)?.let { it.longOrNull ?: it.contentOrNull?.toLongOrNull() }

    private fun JsonObject.bool(key: String): Boolean? =
        (this[key] as? JsonPrimitive)?.booleanOrNull

    companion object {
        private const val PC_USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
        private const val MOBILE_USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

        private val IMG_ALT_REGEX = Regex("""<img\b[^>]*\balt\s*=\s*["']([^"']+)["'][^>]*>""", RegexOption.IGNORE_CASE)
        private val BR_REGEX = Regex("""<br\s*/?>""", RegexOption.IGNORE_CASE)
        private val TAG_REGEX = Regex("""<[^>]+>""")
        private val MULTI_BLANK_LINES = Regex("""\n{3,}""")

        internal fun cleanWeiboHtml(raw: String): String {
            if (raw.isEmpty()) return ""
            var s = IMG_ALT_REGEX.replace(raw) { it.groupValues[1] }
            s = BR_REGEX.replace(s, "\n")
            s = TAG_REGEX.replace(s, "")
            s = s.replace("&nbsp;", " ")
                .replace("&amp;", "&")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&quot;", "\"")
                .replace("&#39;", "'")
                .replace("&apos;", "'")
            return MULTI_BLANK_LINES.replace(s, "\n\n").trim()
        }
    }
}
