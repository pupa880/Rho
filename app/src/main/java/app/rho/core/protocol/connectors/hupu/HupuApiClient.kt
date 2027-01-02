package app.rho.core.protocol.connectors.hupu

import app.rho.core.model.CoreJson
import app.rho.core.model.asArrayOrNull
import app.rho.core.model.asObjectOrNull
import app.rho.core.model.bool
import app.rho.core.model.int
import app.rho.core.model.long
import app.rho.core.model.str
import app.rho.core.protocol.llm.ProtocolJson.cancellableRunCatching
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import app.rho.core.protocol.llm.ProtocolJson

/**
 * Lightweight Hupu client using `m.hupu.com` SSR (`__NEXT_DATA__`) and JSON endpoints.
 * Public browsing (hot, home, zones, search, post detail, comments, sub-replies) works anonymously.
 */
class HupuApiClient(
    private val httpClient: OkHttpClient,
    private val json: Json = CoreJson.Default,
    private val mobileBaseUrl: String = "https://m.hupu.com",
    private val desktopBaseUrl: String = "https://bbs.hupu.com",
    private val myBaseUrl: String = "https://my.hupu.com",
    private val battleReportBaseUrl: String = "https://games.mobileapi.hupu.com",
) {
    suspend fun fetchHot(limit: Int = 30): Result<List<HupuHotItem>> = withContext(Dispatchers.IO) {
        cancellableRunCatching {
            val html = getText("$mobileBaseUrl/hot", MOBILE_UA)
            val pp = parsePageProps(html)
            val arr = pp.asArrayOrNull("res").orEmpty()
            arr.mapNotNull { elem ->
                val obj = elem as? JsonObject ?: return@mapNotNull null
                val rank = obj.int("rank") ?: return@mapNotNull null
                val tagId = obj.long("tagId") ?: return@mapNotNull null
                HupuHotItem(
                    rank = rank,
                    tagId = tagId,
                    tagName = obj.str("tagName").orEmpty(),
                    heat = obj.long("heat") ?: 0L,
                    competitionType = obj.str("competitionType").orEmpty(),
                )
            }.take(limit.coerceIn(1, 50))
        }
    }

    suspend fun fetchHome(limit: Int = 20): Result<List<HupuPostSummary>> = withContext(Dispatchers.IO) {
        cancellableRunCatching {
            val html = getText("$mobileBaseUrl/", MOBILE_UA)
            val pp = parsePageProps(html)
            val arr = pp.asArrayOrNull("res").orEmpty()
            arr.mapNotNull { elem ->
                val obj = elem as? JsonObject ?: return@mapNotNull null
                val tid = obj.str("tid")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                HupuPostSummary(
                    tid = tid,
                    title = cleanHtmlText(obj.str("title").orEmpty()),
                    url = obj.str("url").orEmpty().ifBlank { "$mobileBaseUrl/bbs/$tid.html" },
                    label = obj.str("label").orEmpty(),
                    lights = obj.str("lights")?.toIntOrNull() ?: obj.int("lights") ?: 0,
                    replies = obj.str("replies")?.toIntOrNull() ?: obj.int("replies") ?: 0,
                )
            }.take(limit.coerceIn(1, 50))
        }
    }

    suspend fun fetchZones(): Result<List<HupuZone>> = withContext(Dispatchers.IO) {
        cancellableRunCatching {
            val html = getText("$mobileBaseUrl/zone", MOBILE_UA)
            val pp = parsePageProps(html)
            val cats = pp.asArrayOrNull("data").orEmpty()
            val zones = ArrayList<HupuZone>()
            cats.forEach { catElem ->
                val catObj = catElem as? JsonObject ?: return@forEach
                val catId = catObj.int("categoryId") ?: 0
                val catName = catObj.str("name").orEmpty()
                if (catId == GAME_CATEGORY_ID) {
                    zones.add(HupuZone(topicId = LOL_TOPIC_ID, name = "英雄联盟", categoryName = catName))
                }
                catObj.asArrayOrNull("topicList").orEmpty().forEach { topicElem ->
                    val t = topicElem as? JsonObject ?: return@forEach
                    val tid = t.int("topicId") ?: return@forEach
                    if (tid == LOL_TOPIC_ID && catId == GAME_CATEGORY_ID) return@forEach
                    zones.add(
                        HupuZone(
                            topicId = tid,
                            name = t.str("topicName").orEmpty(),
                            count = t.str("count").orEmpty(),
                            categoryName = catName,
                        )
                    )
                }
            }
            zones
        }
    }

    suspend fun fetchZoneThreads(
        topicId: Int,
        sort: String = "reply",
        page: Int = 1,
        cursor: String? = null,
        limit: Int = 20,
    ): Result<HupuZonePage> = withContext(Dispatchers.IO) {
        cancellableRunCatching {
            val normalizedSort = sort.lowercase()
            if (normalizedSort == "post" || normalizedSort == "hot") {
                val mode = if (normalizedSort == "hot") "hot" else "postdate"
                val safePage = page.coerceAtLeast(1)
                val suffix = if (safePage > 1) "-$safePage" else ""
                val html = getText("$desktopBaseUrl/$topicId-$mode$suffix", DESKTOP_UA)
                val dataObj = parseDesktopData(html)
                val threads = dataObj.asObjectOrNull("topic")?.asObjectOrNull("threads")
                    ?: return@cancellableRunCatching HupuZonePage(topicId = topicId, sort = normalizedSort, page = safePage, posts = emptyList())
                val posts = threads.asArrayOrNull("list").orEmpty().mapNotNull { elem ->
                    val o = elem as? JsonObject ?: return@mapNotNull null
                    val tid = o.str("tid")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                    HupuPostSummary(
                        tid = tid,
                        title = cleanHtmlText(o.str("title").orEmpty()),
                        url = "$mobileBaseUrl/bbs/$tid.html",
                        author = o.asObjectOrNull("author")?.str("puname").orEmpty(),
                        lights = o.int("lights") ?: 0,
                        replies = o.int("replies") ?: 0,
                        time = o.str("createdAtFormat").orEmpty(),
                    )
                }.take(limit.coerceIn(1, 50))
                val current = threads.int("current") ?: safePage
                val total = threads.int("total") ?: current
                val next = if (current < total && posts.isNotEmpty()) (current + 1).toString() else null
                return@cancellableRunCatching HupuZonePage(
                    topicId = topicId,
                    sort = normalizedSort,
                    page = current,
                    nextCursor = next,
                    posts = posts,
                )
            }

            if (!cursor.isNullOrBlank()) {
                val pipe = cursor.indexOf('|')
                val reqPage = if (pipe > 0) cursor.substring(0, pipe).toIntOrNull() ?: 2 else page.coerceAtLeast(2)
                val rawCursor = if (pipe > 0) cursor.substring(pipe + 1) else cursor
                val url = "$mobileBaseUrl/api/v2/bbs/topicThreads".toHttpUrlOrNull()!!
                    .newBuilder()
                    .addQueryParameter("topicId", topicId.toString())
                    .addQueryParameter("page", reqPage.toString())
                    .addQueryParameter("cursor", rawCursor)
                    .build()
                val data = getJson(url.toString(), MOBILE_UA).asObjectOrNull("data")
                val threads = data?.asArrayOrNull("topicThreads").orEmpty()
                val nextRaw = data?.str("nextCursor")?.takeIf { it.isNotBlank() }
                return@cancellableRunCatching HupuZonePage(
                    topicId = topicId,
                    sort = "reply",
                    page = reqPage,
                    nextCursor = nextRaw?.let { "${reqPage + 1}|$it" },
                    posts = parseZoneThreads(threads).take(limit.coerceIn(1, 50)),
                )
            }

            val html = getText("$mobileBaseUrl/zone/$topicId", MOBILE_UA)
            val pp = parsePageProps(html)
            val zd = pp.asObjectOrNull("zoneData")
            val pl = pp.asObjectOrNull("postList")
            val nextRaw = pl?.str("nextCursor")?.takeIf { it.isNotBlank() }
            HupuZonePage(
                topicId = zd?.int("topicId") ?: topicId,
                zoneName = zd?.str("name").orEmpty(),
                desc = zd?.str("desc").orEmpty(),
                followedNum = zd?.str("followedUserNum").orEmpty(),
                threadNum = zd?.str("allThreadNum").orEmpty(),
                sort = "reply",
                page = 1,
                nextCursor = nextRaw?.let { "2|$it" },
                posts = parseZoneThreads(pl?.asArrayOrNull("topicThreads").orEmpty()).take(limit.coerceIn(1, 50)),
            )
        }
    }

    suspend fun fetchTopicThreads(
        tagId: Long,
        page: Int = 1,
        limit: Int = 20,
    ): Result<HupuTopicPage> = withContext(Dispatchers.IO) {
        cancellableRunCatching {
            val safePage = page.coerceAtLeast(1)
            if (safePage <= 1) {
                val html = getText("$mobileBaseUrl/tag/$tagId", MOBILE_UA)
                val pp = parsePageProps(html)
                val top = pp.asObjectOrNull("topicTopInfo")
                val ttl = pp.asObjectOrNull("topicThreadList")
                return@cancellableRunCatching HupuTopicPage(
                    tagId = top?.long("tagId") ?: tagId,
                    name = top?.str("name").orEmpty(),
                    threadNum = top?.int("tNum") ?: 0,
                    followNum = top?.int("followNum") ?: 0,
                    page = 1,
                    hasNext = ttl?.bool("nextPage") == true,
                    posts = parseTopicThreads(ttl?.asArrayOrNull("threadList").orEmpty()).take(limit.coerceIn(1, 50)),
                )
            }
            val url = "$mobileBaseUrl/api/v2/bbs/tagThreads".toHttpUrlOrNull()!!
                .newBuilder()
                .addQueryParameter("tagId", tagId.toString())
                .addQueryParameter("page", safePage.toString())
                .build()
            val data = getJson(url.toString(), MOBILE_UA).asObjectOrNull("data")
            HupuTopicPage(
                tagId = tagId,
                page = safePage,
                hasNext = data?.bool("nextPage") == true,
                posts = parseTopicThreads(data?.asArrayOrNull("threadList").orEmpty()).take(limit.coerceIn(1, 50)),
            )
        }
    }

    suspend fun searchPosts(
        query: String,
        page: Int = 1,
        limit: Int = 15,
    ): Result<HupuSearchResult> = withContext(Dispatchers.IO) {
        cancellableRunCatching {
            val safePage = page.coerceAtLeast(1)
            val url = "$mobileBaseUrl/api/v2/search2".toHttpUrlOrNull()!!
                .newBuilder()
                .addQueryParameter("keyword", query)
                .addQueryParameter("puid", "0")
                .addQueryParameter("type", "posts")
                .addQueryParameter("topicId", "0")
                .addQueryParameter("page", safePage.toString())
                .build()
            val root = getJson(url.toString(), MOBILE_UA)
            val resultObj = root.asObjectOrNull("data")?.asObjectOrNull("result")
            val posts = resultObj?.asArrayOrNull("data").orEmpty().mapNotNull { elem ->
                val obj = elem as? JsonObject ?: return@mapNotNull null
                val tid = (obj.str("id") ?: obj.long("id")?.toString())?.takeIf { it.isNotBlank() }
                    ?: return@mapNotNull null
                HupuPostSummary(
                    tid = tid,
                    title = cleanHtmlText(obj.str("title").orEmpty()),
                    url = "$mobileBaseUrl/bbs/$tid.html",
                    label = obj.str("topicName").orEmpty().ifBlank { obj.str("forumName").orEmpty() },
                    author = obj.str("userName").orEmpty().ifBlank { obj.str("username").orEmpty() },
                    lights = obj.int("lights") ?: 0,
                    recommendNum = obj.int("recNum") ?: 0,
                    replies = obj.int("replies") ?: 0,
                    time = obj.str("addtime").orEmpty().ifBlank { obj.str("time").orEmpty() },
                    snippet = cleanHtmlText(obj.str("content").orEmpty()).take(140),
                )
            }.take(limit.coerceIn(1, 30))
            HupuSearchResult(
                query = query,
                page = safePage,
                totalCount = resultObj?.int("count") ?: posts.size,
                totalPage = resultObj?.int("totalPage") ?: 1,
                hasNext = (resultObj?.int("hasNextPage") ?: 0) == 1 || resultObj?.bool("hasNextPage") == true,
                posts = posts,
            )
        }
    }

    suspend fun fetchPostDetail(tid: String): Result<HupuPostDetail> = withContext(Dispatchers.IO) {
        cancellableRunCatching {
            validateTid(tid)
            val html = getText("$mobileBaseUrl/bbs/$tid.html", MOBILE_UA)
            val pp = parsePageProps(html)
            val threadData = pp.asObjectOrNull("threadData")?.asObjectOrNull("data")
                ?: throw HupuApiException("not_found", message = "未找到帖子 $tid 的内容")
            val mods = threadData.asObjectOrNull("moduleConfigList")
            val title = mods?.asObjectOrNull("title")?.asObjectOrNull("moduleContent")?.str("title").orEmpty()
            val rawContent = mods?.asObjectOrNull("content")?.asObjectOrNull("moduleContent")?.str("content").orEmpty()
            val expandedContent = expandEmbedIfMatch(rawContent) ?: cleanHtmlText(rawContent)
            val userMod = mods?.asObjectOrNull("user")?.asObjectOrNull("moduleContent")
            val repliesData = pp.asObjectOrNull("initialRepliesData")
            val lightReplies = repliesData?.asArrayOrNull("lightReplies").orEmpty().mapNotNull { parseComment(it as? JsonObject) }
            val initialReplies = repliesData?.asArrayOrNull("initialReplies").orEmpty().mapNotNull { parseComment(it as? JsonObject) }
            HupuPostDetail(
                tid = tid,
                title = cleanHtmlText(title),
                content = expandedContent,
                author = userMod?.str("name").orEmpty(),
                time = userMod?.str("time").orEmpty(),
                views = userMod?.int("view") ?: 0,
                replies = threadData.int("replies") ?: 0,
                topicName = threadData.asObjectOrNull("basicInfo")?.str("topicName").orEmpty(),
                location = threadData.str("location").orEmpty(),
                lightReplies = lightReplies,
                initialReplies = initialReplies,
                hasMoreReplies = repliesData?.bool("initialHasMore") == true,
            )
        }
    }

    suspend fun fetchReplies(tid: String, page: Int = 1, limit: Int = 20): Result<HupuReplyPage> = withContext(Dispatchers.IO) {
        cancellableRunCatching {
            validateTid(tid)
            val safePage = page.coerceAtLeast(1)
            val data = getJson("$mobileBaseUrl/api/v2/reply/list/$tid?page=$safePage", MOBILE_UA).asObjectOrNull("data")
            val comments = data?.asArrayOrNull("list").orEmpty()
                .mapNotNull { parseComment(it as? JsonObject) }
                .take(limit.coerceIn(1, 50))
            HupuReplyPage(
                tid = tid,
                page = data?.int("current") ?: safePage,
                totalPages = data?.int("total") ?: 1,
                totalCount = data?.int("count") ?: comments.size,
                comments = comments,
            )
        }
    }

    suspend fun fetchSubReplies(tid: String, pid: String, limit: Int = 20): Result<List<HupuComment>> = withContext(Dispatchers.IO) {
        cancellableRunCatching {
            validateTid(tid)
            validateTid(pid)
            val detailUrl = "$mobileBaseUrl/api/v2/bbs-reply-detail/$tid-$pid"
            val root = cancellableRunCatching { getJson(detailUrl, MOBILE_UA) }.getOrNull()
            val detailData = root?.asObjectOrNull("data")
            val list = detailData?.asArrayOrNull("replies")
                ?: detailData?.asArrayOrNull("list")
                ?: detailData?.asObjectOrNull("replyList")?.asArrayOrNull("list")
            if (list != null) {
                return@cancellableRunCatching list.mapNotNull { parseSubComment(it as? JsonObject) }.take(limit.coerceIn(1, 50))
            }
            val fallbackUrl = "$mobileBaseUrl/api/v2/reply/sub_list/$tid?pid=$pid&page=1&size=$limit"
            val fbRoot = getJson(fallbackUrl, MOBILE_UA)
            fbRoot.asObjectOrNull("data")?.asArrayOrNull("list").orEmpty()
                .mapNotNull { parseComment(it as? JsonObject) }
                .take(limit.coerceIn(1, 50))
        }
    }

    suspend fun fetchMyInfo(cookie: String): Result<HupuUserInfo> = withContext(Dispatchers.IO) {
        cancellableRunCatching {
            val cleanedCookie = cookie.trim()
            if (cleanedCookie.isEmpty()) throw HupuApiException("auth_required", message = "Cookie 不能为空")
            val euid = extractEuidFromCookie(cleanedCookie)
                ?: throw HupuApiException("invalid_cookie", message = "未能从 Cookie 中识别虎扑用户标识（euid 或 u）")
            val url = "$myBaseUrl/pcmapi/pc/space/v1/getUserInfo".toHttpUrlOrNull()!!
                .newBuilder()
                .addQueryParameter("euid", euid)
                .build()
            val root = getJson(
                url = url.toString(),
                userAgent = DESKTOP_UA,
                cookie = cleanedCookie,
                referer = "$myBaseUrl/",
            )
            val data = root.asObjectOrNull("data")
                ?: throw HupuApiException("auth_required", message = root.str("msg") ?: "获取虎扑账号信息失败，请检查 Cookie 是否有效")
            val nickname = data.str("nickname").orEmpty()
            if (nickname.isBlank()) {
                throw HupuApiException("auth_required", message = "Cookie 未返回有效用户信息，可能已过期")
            }
            HupuUserInfo(
                puid = data.long("puid") ?: 0L,
                euid = euid,
                nickname = nickname,
                levelDesc = data.str("bbsUserLevelDesc").orEmpty(),
                followCount = data.int("follow_count") ?: 0,
                fanCount = data.int("be_follow_count") ?: 0,
                threadCount = data.int("bbs_msg_count") ?: 0,
                lightCount = data.int("be_light_count") ?: 0,
                recommendCount = data.int("be_recommend_count") ?: 0,
                location = data.str("location").orEmpty(),
                regTime = data.str("reg_time_str").orEmpty(),
            )
        }
    }

    private fun parseZoneThreads(arr: List<kotlinx.serialization.json.JsonElement>): List<HupuPostSummary> =
        arr.mapNotNull { elem ->
            val o = elem as? JsonObject ?: return@mapNotNull null
            val tid = (o.str("tid") ?: o.int("tid")?.toString() ?: o.long("tid")?.toString())
                ?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            HupuPostSummary(
                tid = tid,
                title = cleanHtmlText(o.str("title").orEmpty()),
                url = o.str("url").orEmpty().ifBlank { "$mobileBaseUrl/bbs/$tid.html" },
                author = o.str("username").orEmpty(),
                recommendNum = o.int("recommendNum") ?: 0,
                replies = o.int("replies") ?: 0,
                time = o.str("time").orEmpty(),
            )
        }

    private fun parseTopicThreads(arr: List<kotlinx.serialization.json.JsonElement>): List<HupuPostSummary> =
        arr.mapNotNull { elem ->
            val o = elem as? JsonObject ?: return@mapNotNull null
            val tid = (o.long("tid")?.toString() ?: o.str("tid"))?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            HupuPostSummary(
                tid = tid,
                title = cleanHtmlText(o.str("title").orEmpty()),
                url = "$mobileBaseUrl/bbs/$tid.html",
                author = o.str("userName").orEmpty(),
                recommendNum = o.int("recommendCount") ?: 0,
                replies = o.int("replies") ?: 0,
                time = o.str("time").orEmpty(),
            )
        }

    private fun parseComment(obj: JsonObject?): HupuComment? {
        if (obj == null) return null
        val user = obj.asObjectOrNull("user")
        val quote = obj.asObjectOrNull("quote_info")
        val content = cleanHtmlText(obj.str("content").orEmpty())
        if (content.isBlank()) return null
        return HupuComment(
            pid = obj.str("pid").orEmpty(),
            author = user?.str("username").orEmpty().ifBlank { "虎扑JR" },
            content = content,
            lights = obj.str("light")?.toIntOrNull() ?: obj.int("light") ?: obj.int("allLightCount") ?: 0,
            replyCount = obj.str("replies")?.toIntOrNull() ?: obj.int("replies") ?: 0,
            time = obj.str("createDt").orEmpty(),
            location = obj.str("location").orEmpty(),
            isLz = (obj.int("is_lz") ?: 0) == 1,
            quoteAuthor = quote?.str("username").orEmpty(),
            quoteContent = cleanHtmlText(quote?.str("content").orEmpty()),
        )
    }

    private fun parseSubComment(obj: JsonObject?): HupuComment? {
        if (obj == null) return null
        val user = obj.asObjectOrNull("user") ?: obj.asObjectOrNull("author")
        val content = cleanHtmlText(
            obj.str("dealContent").orEmpty()
                .ifBlank { obj.str("content").orEmpty() }
        )
        if (content.isBlank()) return null
        return HupuComment(
            pid = obj.str("pid").orEmpty().ifBlank { obj.long("pid")?.toString().orEmpty() },
            author = user?.str("username").orEmpty()
                .ifBlank { user?.str("puname").orEmpty() }
                .ifBlank { obj.str("username").orEmpty() }
                .ifBlank { "虎扑JR" },
            content = content,
            lights = obj.int("lights") ?: obj.int("allLightCount") ?: obj.str("light")?.toIntOrNull() ?: 0,
            time = obj.str("createDt").orEmpty().ifBlank { obj.str("createdAtFormat").orEmpty() },
            location = obj.str("location").orEmpty(),
        )
    }

    private suspend fun expandEmbedIfMatch(raw: String): String? {
        val t = raw.trim()
        if (!t.startsWith("{") || !t.contains("\"iframe-match\"")) return null
        return cancellableRunCatching {
            val embed = json.parseToJsonElement(t) as? JsonObject ?: return null
            val matchId = embed.str("matchId") ?: return null
            val relationId = matchId.substringBefore('-')
            val relationType = matchId.substringAfter('-', "")
            if (relationId.isEmpty() || relationType.isEmpty()) return null
            val url = "$battleReportBaseUrl/1/7.5.36/basketballapi/news/battleReport" +
                "?relationId=$relationId&relationType=$relationType"
            val result = getJson(url, MOBILE_UA).asObjectOrNull("result") ?: return null
            buildString {
                result.str("beginContent")?.takeIf { it.isNotBlank() }?.let { appendLine(it) }
                listOf("关键事件" to "keyEvent", "常规事件" to "normalEvent").forEach { (heading, key) ->
                    val events = result.asArrayOrNull(key).orEmpty().mapNotNull { it as? JsonObject }
                        .filter { !it.str("title").isNullOrBlank() }
                    if (events.isNotEmpty()) {
                        appendLine()
                        appendLine("[$heading]")
                        events.forEach { e ->
                            val time = e.str("eventTimeStr").orEmpty()
                            appendLine("${if (time.isNotBlank()) "$time " else ""}${e.str("title").orEmpty()}")
                        }
                    }
                }
                result.str("teamLineup")?.takeIf { it.isNotBlank() }?.let {
                    appendLine()
                    appendLine("[出场阵容]")
                    append(it)
                }
            }.trim().takeIf { it.isNotEmpty() }
        }.getOrNull()
    }

    private fun parsePageProps(html: String): JsonObject {
        val raw = NEXT_DATA_REGEX.find(html)?.groupValues?.get(1)
            ?: throw HupuApiException("parse_error", message = "未能解析虎扑页面数据（__NEXT_DATA__ 缺失）")
        val root = runCatching { json.parseToJsonElement(raw) as? JsonObject }.getOrNull()
            ?: throw HupuApiException("parse_error", message = "虎扑页面 JSON 格式异常")
        return root.asObjectOrNull("props")?.asObjectOrNull("pageProps")
            ?: throw HupuApiException("parse_error", message = "虎扑页面缺少 pageProps")
    }

    private fun parseDesktopData(html: String): JsonObject {
        val raw = DESKTOP_DATA_REGEX.find(html)?.groupValues?.get(1)
            ?: throw HupuApiException("parse_error", message = "未能解析虎扑桌面端页面数据")
        return runCatching { json.parseToJsonElement(raw) as? JsonObject }.getOrNull()
            ?: throw HupuApiException("parse_error", message = "虎扑桌面端 JSON 格式异常")
    }

    private suspend fun getText(url: String, userAgent: String, cookie: String? = null, referer: String? = null): String {
        val builder = Request.Builder()
            .url(url)
            .header("User-Agent", userAgent)
            .header("Accept-Language", "zh-CN,zh;q=0.9")
        if (!cookie.isNullOrBlank()) builder.header("Cookie", cookie)
        if (!referer.isNullOrBlank()) builder.header("Referer", referer)
        ProtocolJson.executeCancellable(httpClient.newCall(builder.build())) { resp ->
            if (!resp.isSuccessful) {
                throw HupuApiException(
                    code = "http_${resp.code}",
                    httpStatus = resp.code,
                    message = "虎扑请求失败（HTTP ${resp.code}）",
                )
            }
            return resp.body?.string().orEmpty()
        }
    }

    private suspend fun getJson(url: String, userAgent: String, cookie: String? = null, referer: String? = null): JsonObject {
        val body = getText(url, userAgent, cookie = cookie, referer = referer)
        val parsed = runCatching { json.parseToJsonElement(body) as? JsonObject }.getOrNull()
            ?: throw HupuApiException("parse_error", message = "虎扑接口返回了非 JSON 对象")
        return parsed
    }

    private fun extractEuidFromCookie(cookie: String): String? {
        val map = cookie.split(';')
            .mapNotNull { part ->
                val idx = part.indexOf('=')
                if (idx <= 0) return@mapNotNull null
                part.substring(0, idx).trim() to part.substring(idx + 1).trim()
            }
            .toMap()
        map["euid"]?.takeIf { it.isNotBlank() }?.let { return it }
        val uVal = map["u"]?.takeIf { it.isNotBlank() } ?: return null
        val decoded = runCatching { URLDecoder.decode(uVal, StandardCharsets.UTF_8.name()) }.getOrDefault(uVal)
        return decoded.substringBefore('|').takeIf { it.isNotBlank() }
    }

    private fun validateTid(tid: String) {
        if (!NUMERIC_ID_REGEX.matches(tid.trim())) {
            throw HupuApiException("invalid_id", message = "帖子/回复 ID 必须为数字：$tid")
        }
    }

    companion object {
        private const val MOBILE_UA =
            "Mozilla/5.0 (Linux; Android 12; Pixel 6) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/112.0.0.0 Mobile Safari/537.36"
        private const val DESKTOP_UA =
            "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"
        private const val GAME_CATEGORY_ID = 7
        private const val LOL_TOPIC_ID = 85

        private val NEXT_DATA_REGEX = Regex(
            """<script id="__NEXT_DATA__" type="application/json">(.*?)</script>""",
            RegexOption.DOT_MATCHES_ALL,
        )
        private val DESKTOP_DATA_REGEX = Regex(
            """window\.\$\$\Qdata\E=(\{.*?\})</script>""",
            RegexOption.DOT_MATCHES_ALL,
        )
        private val NUMERIC_ID_REGEX = Regex("^[0-9]{1,20}$")
        private val BR_OR_P_REGEX = Regex("""<\s*(?:br\s*/?|/p\s*|/div\s*)>""", RegexOption.IGNORE_CASE)
        private val HTML_TAG_REGEX = Regex("""<[^>]+>""")
        private val NUMERIC_ENTITY_REGEX = Regex("""&#(\d+);""")
        private val HEX_ENTITY_REGEX = Regex("""&#[xX]([0-9a-fA-F]+);""")
        private val MULTI_NEWLINE_REGEX = Regex("""\n{3,}""")

        internal fun cleanHtmlText(raw: String): String {
            if (raw.isEmpty()) return ""
            var text = BR_OR_P_REGEX.replace(raw, "\n")
            text = HTML_TAG_REGEX.replace(text, "")
            text = text
                .replace("&nbsp;", " ")
                .replace("&amp;", "&")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&quot;", "\"")
                .replace("&#39;", "'")
            text = NUMERIC_ENTITY_REGEX.replace(text) { m ->
                m.groupValues[1].toIntOrNull()?.toChar()?.toString() ?: m.value
            }
            text = HEX_ENTITY_REGEX.replace(text) { m ->
                m.groupValues[1].toIntOrNull(16)?.toChar()?.toString() ?: m.value
            }
            text = text.lines().joinToString("\n") { it.trim() }
            return MULTI_NEWLINE_REGEX.replace(text, "\n\n").trim()
        }
    }
}
