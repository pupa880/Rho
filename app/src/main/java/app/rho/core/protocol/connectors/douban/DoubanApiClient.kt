package app.rho.core.protocol.connectors.douban

import app.rho.core.model.CoreJson
import app.rho.core.model.asArrayOrNull
import app.rho.core.model.asObjectOrNull
import app.rho.core.model.int
import app.rho.core.model.str
import app.rho.core.protocol.llm.ProtocolJson.cancellableRunCatching
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.HttpUrl.Companion.toHttpUrl
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import app.rho.core.protocol.llm.ProtocolJson
/**
 * HMAC-SHA1 signer for Douban Frodo Android API requests.
 */
object DoubanFrodoSigner {
    fun sign(
        method: String,
        path: String,
        timestampSec: String,
        secret: String = DEFAULT_API_SECRET,
        accessToken: String = "",
    ): String {
        val encodedPath = urlEncode(path)
        val payload = buildString {
            append(method.uppercase())
            append('&')
            append(encodedPath)
            if (accessToken.isNotBlank()) {
                append('&')
                append(accessToken)
            }
            append('&')
            append(timestampSec)
        }
        val mac = Mac.getInstance("HmacSHA1")
        mac.init(SecretKeySpec(secret.toByteArray(StandardCharsets.UTF_8), "HmacSHA1"))
        val digest = mac.doFinal(payload.toByteArray(StandardCharsets.UTF_8))
        return Base64.getEncoder().encodeToString(digest)
    }

    internal fun urlEncode(value: String): String =
        URLEncoder.encode(value, StandardCharsets.UTF_8.name())
            .replace("+", "%20")
            .replace("*", "%2A")
            .replace("%7E", "~")

    const val DEFAULT_API_KEY: String = "0dad551ec0f84ed02907ff5c42e8ec70"
    const val DEFAULT_API_SECRET: String = "bf7dddc7c9cfe6f7"
    const val DEFAULT_USER_AGENT: String =
        "api-client/1 com.douban.frodo/7.22.0.beta9(231) Android/23 " +
            "product/Mate40 vendor/HUAWEI model/Mate40 brand/HUAWEI " +
            "rom/android network/wifi platform/AndroidPad"
}

/**
 * Lightweight Douban API client (pure OkHttp + kotlinx.serialization).
 * Public reads work anonymously via Frodo API; authenticated requests (`~me`, `search --type all`,
 * personal subject interest, user interests) automatically use Douban mobile web Rexxar API when
 * given a WebView Cookie (`dbcl2`/`ck`), while remaining backward-compatible with Frodo Bearer tokens.
 */
class DoubanApiClient(
    private val httpClient: OkHttpClient,
    private val json: Json = CoreJson.Default,
    private val apiBaseUrl: String = "https://frodo.douban.com",
    private val webBaseUrl: String = "https://m.douban.com",
    private val apiKey: String = DoubanFrodoSigner.DEFAULT_API_KEY,
    private val apiSecret: String = DoubanFrodoSigner.DEFAULT_API_SECRET,
    private val frodoUserAgent: String = DoubanFrodoSigner.DEFAULT_USER_AGENT,
    private val webUserAgent: String = DEFAULT_WEB_USER_AGENT,
    private val clockEpochSeconds: () -> Long = { System.currentTimeMillis() / 1000L },
) {
    private val sessionClient = httpClient.newBuilder().followRedirects(false).followSslRedirects(false).build()
    private sealed interface DoubanAuth {
        data object None : DoubanAuth
        data class WebCookie(val cookie: String) : DoubanAuth
        data class FrodoToken(val token: String) : DoubanAuth
    }

    private fun resolveAuth(raw: String?): DoubanAuth {
        val cred = DoubanCredential.decode(raw) ?: return DoubanAuth.None
        cred.effectiveCookie?.let { return DoubanAuth.WebCookie(it) }
        cred.effectiveAccessToken?.let { return DoubanAuth.FrodoToken(it) }
        return DoubanAuth.None
    }

    suspend fun search(
        query: String,
        category: String = "movie",
        start: Int = 0,
        count: Int = 20,
        accessToken: String? = null,
    ): Result<DoubanSearchResult> = withContext(Dispatchers.IO) {
        cancellableRunCatching {
            val normalizedCat = when (category.lowercase()) {
                "book", "books" -> "book"
                "all" -> "all"
                else -> "movie"
            }
            val auth = resolveAuth(accessToken)
            val root = if (normalizedCat == "all" && auth is DoubanAuth.WebCookie) {
                getRexxarJson(
                    path = "/api/v2/search",
                    params = mapOf(
                        "q" to query,
                        "type" to "all",
                        "start" to start.coerceAtLeast(0).toString(),
                        "count" to count.coerceIn(1, 50).toString(),
                    ),
                    cookie = auth.cookie,
                    referer = "$webBaseUrl/search/?query=${DoubanFrodoSigner.urlEncode(query)}",
                )
            } else {
                val path = if (normalizedCat == "all") "/api/v2/search" else "/api/v2/search/$normalizedCat"
                getJson(
                    path = path,
                    params = mapOf(
                        "q" to query,
                        "start" to start.coerceAtLeast(0).toString(),
                        "count" to count.coerceIn(1, 50).toString(),
                    ),
                    accessToken = accessToken,
                )
            }
            val subjectsObj = root.asObjectOrNull("subjects")
            val rawItems = subjectsObj?.asArrayOrNull("items")
                ?: root.asArrayOrNull("items").orEmpty()
            val items = rawItems.mapNotNull { elem ->
                val obj = elem as? JsonObject ?: return@mapNotNull null
                val target = obj.asObjectOrNull("target") ?: obj
                val fallback = obj.str("target_type")?.takeIf { it.isNotBlank() }
                    ?: if (normalizedCat == "book") "book" else "movie"
                parseSubjectSummary(target, fallbackType = fallback)
            }.take(count.coerceIn(1, 50))
            val total = root.int("total") ?: subjectsObj?.int("total") ?: items.size
            DoubanSearchResult(
                query = query,
                category = normalizedCat,
                start = start.coerceAtLeast(0),
                total = total,
                items = items,
            )
        }
    }

    suspend fun searchSuggestions(
        query: String,
        accessToken: String? = null,
    ): Result<List<DoubanSuggestion>> = withContext(Dispatchers.IO) {
        cancellableRunCatching {
            val root = getJsonElement(
                path = "/api/v2/search/suggestion",
                params = mapOf("q" to query),
                accessToken = accessToken,
            )
            val arr = when (root) {
                is JsonArray -> root
                is JsonObject -> root.asArrayOrNull("cards")
                    ?: root.asArrayOrNull("items")
                    ?: root.asArrayOrNull("words")
                    ?: JsonArray(emptyList())
                else -> JsonArray(emptyList())
            }
            arr.mapNotNull { elem ->
                val obj = elem as? JsonObject ?: return@mapNotNull null
                val target = obj.asObjectOrNull("target") ?: obj
                val id = target.str("id")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                val title = target.str("title")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                DoubanSuggestion(
                    id = id,
                    type = target.str("type").orEmpty().ifBlank { "movie" },
                    title = title,
                    year = target.str("year").orEmpty(),
                    subtitle = target.str("card_subtitle").orEmpty().ifBlank { target.str("abstract").orEmpty() },
                )
            }
        }
    }

    suspend fun fetchCollection(
        collectionId: String,
        start: Int = 0,
        count: Int = 20,
        accessToken: String? = null,
    ): Result<DoubanCollectionResult> = withContext(Dispatchers.IO) {
        cancellableRunCatching {
            val safeId = resolveCollectionId(collectionId)
            validateSegment(safeId)
            val root = getJson(
                path = "/api/v2/subject_collection/$safeId/items",
                params = mapOf(
                    "start" to start.coerceAtLeast(0).toString(),
                    "count" to count.coerceIn(1, 50).toString(),
                ),
                accessToken = accessToken,
            )
            val colTitle = root.asObjectOrNull("subject_collection")?.str("title").orEmpty()
            val total = root.int("total") ?: 0
            val arr = root.asArrayOrNull("subject_collection_items")
                ?: root.asArrayOrNull("items")
                ?: JsonArray(emptyList())
            val items = arr.mapNotNull { elem ->
                val obj = elem as? JsonObject ?: return@mapNotNull null
                parseSubjectSummary(obj, fallbackType = if (safeId.startsWith("book")) "book" else "movie")
            }
            DoubanCollectionResult(
                collectionId = safeId,
                title = colTitle,
                start = start.coerceAtLeast(0),
                total = total,
                items = items,
            )
        }
    }

    suspend fun fetchSubject(
        type: String,
        subjectId: String,
        accessToken: String? = null,
    ): Result<DoubanSubjectDetail> = withContext(Dispatchers.IO) {
        cancellableRunCatching {
            val safeType = normalizeSubjectType(type)
            validateSegment(subjectId)
            val auth = resolveAuth(accessToken)
            val root = if (auth is DoubanAuth.WebCookie) {
                getRexxarJson(
                    path = "/api/v2/$safeType/$subjectId",
                    params = mapOf("for_mobile" to "1"),
                    cookie = auth.cookie,
                    referer = "$webBaseUrl/$safeType/subject/$subjectId/",
                )
            } else {
                getJson(
                    path = "/api/v2/$safeType/$subjectId",
                    accessToken = accessToken,
                )
            }
            val interest = root.asObjectOrNull("interest")
            val myRatingObj = interest?.asObjectOrNull("rating")
            DoubanSubjectDetail(
                id = root.str("id").orEmpty().ifBlank { subjectId },
                type = root.str("type").orEmpty().ifBlank { safeType },
                title = root.str("title").orEmpty(),
                originalTitle = root.str("original_title").orEmpty(),
                year = root.str("year").orEmpty(),
                pubdate = root.stringList("pubdate"),
                genres = root.stringList("genres"),
                countries = root.stringList("countries"),
                languages = root.stringList("languages"),
                durations = root.stringList("durations"),
                episodesCount = root.str("episodes_count").orEmpty(),
                directors = root.nameList("directors"),
                actors = root.nameList("actors").take(12),
                authors = root.stringList("author").ifEmpty { root.nameList("authors") },
                publishers = root.stringList("press").ifEmpty { root.stringList("publishers") },
                subtitle = root.str("card_subtitle").orEmpty(),
                intro = root.str("intro").orEmpty(),
                rating = parseRating(root.asObjectOrNull("rating"), root.str("null_rating_reason").orEmpty()),
                commentCount = root.int("comment_count") ?: 0,
                reviewCount = root.int("review_count") ?: 0,
                myStatus = interest?.str("status").orEmpty(),
                myRating = myRatingObj?.int("value") ?: interest?.int("rating") ?: 0,
                myComment = interest?.str("comment").orEmpty(),
                url = root.str("url").orEmpty(),
            )
        }
    }

    suspend fun fetchRating(
        type: String,
        subjectId: String,
        accessToken: String? = null,
    ): Result<DoubanRatingDistribution> = withContext(Dispatchers.IO) {
        cancellableRunCatching {
            val safeType = normalizeSubjectType(type)
            validateSegment(subjectId)
            val root = getJson(
                path = "/api/v2/$safeType/$subjectId/rating",
                accessToken = accessToken,
            )
            val stats = root.asArrayOrNull("stats").orEmpty().mapNotNull {
                (it as? JsonPrimitive)?.doubleOrNull
            }
            val ratingObj = root.asObjectOrNull("rating")
            DoubanRatingDistribution(
                id = subjectId,
                type = safeType,
                value = ratingObj?.doubleValue("value") ?: root.doubleValue("value") ?: 0.0,
                count = ratingObj?.int("count") ?: root.int("count") ?: 0,
                stats = stats,
                wishCount = root.int("wish_count") ?: 0,
                doingCount = root.int("doing_count") ?: 0,
                doneCount = root.int("done_count") ?: 0,
            )
        }
    }

    suspend fun fetchComments(
        type: String,
        subjectId: String,
        start: Int = 0,
        count: Int = 20,
        orderBy: String = "hot",
        accessToken: String? = null,
    ): Result<DoubanCommentList> = withContext(Dispatchers.IO) {
        cancellableRunCatching {
            val safeType = normalizeSubjectType(type)
            validateSegment(subjectId)
            val order = if (orderBy.equals("latest", ignoreCase = true) || orderBy.equals("new", ignoreCase = true)) {
                "latest"
            } else {
                "hot"
            }
            val root = getJson(
                path = "/api/v2/$safeType/$subjectId/interests",
                params = mapOf(
                    "start" to start.coerceAtLeast(0).toString(),
                    "count" to count.coerceIn(1, 50).toString(),
                    "order_by" to order,
                ),
                accessToken = accessToken,
            )
            val items = root.asArrayOrNull("interests").orEmpty().mapNotNull { elem ->
                val obj = elem as? JsonObject ?: return@mapNotNull null
                val user = obj.asObjectOrNull("user")
                val commentText = obj.str("comment").orEmpty()
                if (commentText.isBlank()) return@mapNotNull null
                DoubanComment(
                    id = obj.str("id").orEmpty(),
                    author = user?.str("name").orEmpty().ifBlank { "匿名用户" },
                    authorId = user?.str("id").orEmpty(),
                    rating = obj.asObjectOrNull("rating")?.int("value") ?: 0,
                    voteCount = obj.int("vote_count") ?: 0,
                    createTime = obj.str("create_time").orEmpty(),
                    ipLocation = obj.str("ip_location").orEmpty(),
                    comment = commentText,
                )
            }
            DoubanCommentList(
                subjectId = subjectId,
                subjectType = safeType,
                orderBy = order,
                start = start.coerceAtLeast(0),
                total = root.int("total") ?: items.size,
                items = items,
            )
        }
    }

    suspend fun fetchReviews(
        type: String,
        subjectId: String,
        start: Int = 0,
        count: Int = 15,
        accessToken: String? = null,
    ): Result<DoubanReviewList> = withContext(Dispatchers.IO) {
        cancellableRunCatching {
            val safeType = normalizeSubjectType(type)
            validateSegment(subjectId)
            val root = getJson(
                path = "/api/v2/$safeType/$subjectId/reviews",
                params = mapOf(
                    "start" to start.coerceAtLeast(0).toString(),
                    "count" to count.coerceIn(1, 50).toString(),
                ),
                accessToken = accessToken,
            )
            parseReviewList(root, scope = "$safeType:$subjectId", start = start)
        }
    }

    suspend fun fetchUser(
        userId: String,
        accessToken: String? = null,
    ): Result<DoubanUser> = withContext(Dispatchers.IO) {
        cancellableRunCatching {
            validateSegment(userId)
            val auth = resolveAuth(accessToken)
            val root = if (auth is DoubanAuth.WebCookie) {
                getRexxarJson(path = "/api/v2/user/$userId", cookie = auth.cookie)
            } else {
                getJson(path = "/api/v2/user/$userId", accessToken = accessToken)
            }
            parseUser(root)
        }
    }

    suspend fun fetchMe(authCredential: String): Result<DoubanUser> = withContext(Dispatchers.IO) {
        cancellableRunCatching {
            when (val auth = resolveAuth(authCredential)) {
                is DoubanAuth.WebCookie -> {
                    fetchWebSessionUser(auth.cookie)
                }
                is DoubanAuth.FrodoToken -> {
                    val root = getJson(path = "/api/v2/~me", accessToken = auth.token)
                    parseUser(root)
                }
                DoubanAuth.None -> throw DoubanApiException("auth_required", httpStatus = 401, message = "未检测到有效的豆瓣登录凭证")
            }
        }
    }

    private suspend fun fetchWebSessionUser(cookie: String): DoubanUser {
        // ~me is an app-token endpoint: a valid browser dbcl2 can still get code=103 there.
        // /mine/ verifies the signed browser session server-side and redirects to its own profile.
        val mine = (webBaseUrl.trimEnd('/') + "/mine/").toHttpUrl()
        val request = Request.Builder().url(mine).header("Cookie", cookie).header("User-Agent", webUserAgent)
            .header("Referer", "$webBaseUrl/").build()
        val userId = ProtocolJson.executeCancellable(sessionClient.newCall(request)) { response ->
            val location = response.header("Location")?.let(mine::resolve)
            val allowedHost = location?.host == mine.host || (mine.host == "m.douban.com" && location?.host == "www.douban.com")
            val profile = location?.encodedPath?.let(WEB_PROFILE_PATH::matchEntire)?.groupValues?.get(1)
            if (response.code in setOf(301, 302, 303, 307, 308) && allowedHost && location?.scheme == mine.scheme && profile != null) {
                profile
            } else if (response.code == 401 || location?.host == "accounts.douban.com" || location?.encodedPath?.contains("login") == true) {
                throw DoubanApiException("auth_required", 401, "Douban browser session has expired. Sign in again.")
            } else {
                throw DoubanApiException("session_check_failed", response.code, "Could not confirm the Douban browser session. Retry later.")
            }
        }
        // Once /mine/ confirms the session, a public profile failure must not be reported as an expired login.
        return cancellableRunCatching {
            parseUser(getRexxarJson("/api/v2/user/$userId", cookie = cookie, referer = "$webBaseUrl/people/$userId/"))
                .let { it.copy(id = it.id.ifBlank { userId }, name = it.name.ifBlank { "豆瓣用户 $userId" }) }
        }.getOrElse { DoubanUser(id = userId, name = "豆瓣用户 $userId") }
    }

    suspend fun fetchUserInterests(
        userId: String,
        type: String = "movie",
        status: String? = null,
        start: Int = 0,
        count: Int = 20,
        accessToken: String? = null,
    ): Result<DoubanUserInterestList> = withContext(Dispatchers.IO) {
        cancellableRunCatching {
            validateSegment(userId)
            val safeType = normalizeSubjectType(type)
            val normalizedStatus = status?.lowercase()?.takeIf { it in setOf("mark", "doing", "done") }
            val params = LinkedHashMap<String, String>()
            params["type"] = safeType
            if (normalizedStatus != null) params["status"] = normalizedStatus
            params["start"] = start.coerceAtLeast(0).toString()
            params["count"] = count.coerceIn(1, 50).toString()
            val auth = resolveAuth(accessToken)
            val root = if (auth is DoubanAuth.WebCookie) {
                getRexxarJson(
                    path = "/api/v2/user/$userId/interests",
                    params = params,
                    cookie = auth.cookie,
                    referer = "$webBaseUrl/mine/",
                )
            } else {
                getJson(
                    path = "/api/v2/user/$userId/interests",
                    params = params,
                    accessToken = accessToken,
                )
            }
            val items = root.asArrayOrNull("interests").orEmpty().mapNotNull { elem ->
                val obj = elem as? JsonObject ?: return@mapNotNull null
                val subjectObj = obj.asObjectOrNull("subject") ?: return@mapNotNull null
                val summary = parseSubjectSummary(subjectObj, fallbackType = safeType) ?: return@mapNotNull null
                DoubanUserInterest(
                    subject = summary,
                    status = obj.str("status").orEmpty(),
                    rating = obj.asObjectOrNull("rating")?.int("value") ?: 0,
                    createTime = obj.str("create_time").orEmpty(),
                    comment = obj.str("comment").orEmpty(),
                    tags = obj.stringList("tags"),
                )
            }
            DoubanUserInterestList(
                userId = userId,
                subjectType = safeType,
                status = normalizedStatus.orEmpty(),
                start = start.coerceAtLeast(0),
                total = root.int("total") ?: items.size,
                items = items,
            )
        }
    }

    suspend fun fetchUserReviews(
        userId: String,
        type: String = "movie",
        start: Int = 0,
        count: Int = 15,
        accessToken: String? = null,
    ): Result<DoubanReviewList> = withContext(Dispatchers.IO) {
        cancellableRunCatching {
            validateSegment(userId)
            val safeType = normalizeSubjectType(type)
            val params = mapOf(
                "type" to safeType,
                "start" to start.coerceAtLeast(0).toString(),
                "count" to count.coerceIn(1, 50).toString(),
            )
            val auth = resolveAuth(accessToken)
            val root = if (auth is DoubanAuth.WebCookie) {
                getRexxarJson(
                    path = "/api/v2/user/$userId/reviews",
                    params = params,
                    cookie = auth.cookie,
                    referer = "$webBaseUrl/mine/",
                )
            } else {
                getJson(
                    path = "/api/v2/user/$userId/reviews",
                    params = params,
                    accessToken = accessToken,
                )
            }
            parseReviewList(root, scope = "user:$userId/$safeType", start = start)
        }
    }

    private fun parseUser(root: JsonObject): DoubanUser = DoubanUser(
        id = root.str("id").orEmpty(),
        uid = root.str("uid").orEmpty(),
        name = root.str("name").orEmpty(),
        locName = root.asObjectOrNull("loc")?.str("name").orEmpty(),
        intro = root.str("intro").orEmpty(),
        regTime = root.str("reg_time").orEmpty(),
        followersCount = root.int("followers_count") ?: 0,
        followingCount = root.int("following_count") ?: 0,
        url = root.str("url").orEmpty(),
    )

    private fun parseReviewList(root: JsonObject, scope: String, start: Int): DoubanReviewList {
        val items = root.asArrayOrNull("reviews").orEmpty().mapNotNull { elem ->
            val obj = elem as? JsonObject ?: return@mapNotNull null
            val title = obj.str("title").orEmpty().trim()
            if (title.isBlank()) return@mapNotNull null
            DoubanReview(
                id = obj.str("id").orEmpty(),
                title = title,
                author = obj.asObjectOrNull("user")?.str("name").orEmpty().ifBlank { "匿名用户" },
                rating = obj.asObjectOrNull("rating")?.int("value") ?: 0,
                usefulCount = obj.int("useful_count") ?: 0,
                commentsCount = obj.int("comments_count") ?: 0,
                createTime = obj.str("create_time").orEmpty(),
                abstractText = obj.str("abstract").orEmpty().trim(),
                subjectTitle = obj.asObjectOrNull("subject")?.str("title").orEmpty(),
                url = obj.str("url").orEmpty(),
            )
        }
        return DoubanReviewList(
            scope = scope,
            start = start.coerceAtLeast(0),
            total = root.int("total") ?: items.size,
            items = items,
        )
    }

    private fun parseSubjectSummary(obj: JsonObject, fallbackType: String): DoubanSubjectSummary? {
        val id = obj.str("id")?.takeIf { it.isNotBlank() } ?: return null
        val title = obj.str("title")?.takeIf { it.isNotBlank() } ?: return null
        return DoubanSubjectSummary(
            id = id,
            type = obj.str("type").orEmpty().ifBlank { fallbackType },
            title = title,
            year = obj.str("year").orEmpty(),
            subtitle = obj.str("card_subtitle").orEmpty().ifBlank { obj.str("info").orEmpty() },
            rating = parseRating(obj.asObjectOrNull("rating"), obj.str("null_rating_reason").orEmpty()),
            url = obj.str("url").orEmpty(),
        )
    }

    private fun parseRating(obj: JsonObject?, nullReason: String): DoubanRating =
        if (obj == null) {
            DoubanRating(nullReason = nullReason)
        } else {
            DoubanRating(
                value = obj.doubleValue("value") ?: 0.0,
                max = obj.doubleValue("max") ?: 10.0,
                count = obj.int("count") ?: 0,
                starCount = obj.doubleValue("star_count") ?: 0.0,
                nullReason = nullReason,
            )
        }

    private suspend fun getRexxarJson(
        path: String,
        params: Map<String, String> = emptyMap(),
        cookie: String,
        referer: String = "$webBaseUrl/",
    ): JsonObject {
        val baseUrl = (webBaseUrl.trimEnd('/') + "/rexxar" + path).toHttpUrlOrNull()
            ?: throw DoubanApiException("invalid_url", message = "无效的豆瓣网页接口地址")
        val urlBuilder = baseUrl.newBuilder()
        params.forEach { (k, v) -> urlBuilder.addQueryParameter(k, v) }
        val req = Request.Builder()
            .url(urlBuilder.build())
            .header("User-Agent", webUserAgent)
            .header("Referer", referer)
            .header("Accept", "application/json, text/plain, */*")
            .header("Cookie", cookie)
            .get()
            .build()
        val elem = executeDoubanJson(req, tokenToRedact = cookie, sigToRedact = "")
        return elem as? JsonObject
            ?: throw DoubanApiException("invalid_response", message = "豆瓣网页接口返回了非对象 JSON 响应")
    }

    private suspend fun getJson(
        path: String,
        params: Map<String, String> = emptyMap(),
        accessToken: String? = null,
    ): JsonObject {
        val elem = getJsonElement(path, params, accessToken)
        return elem as? JsonObject
            ?: throw DoubanApiException("invalid_response", message = "豆瓣返回了非对象 JSON 响应")
    }

    private suspend fun getJsonElement(
        path: String,
        params: Map<String, String> = emptyMap(),
        accessToken: String? = null,
    ): JsonElement {
        val token = when (val auth = resolveAuth(accessToken)) {
            is DoubanAuth.FrodoToken -> auth.token
            else -> ""
        }
        val ts = clockEpochSeconds().toString()
        val sig = DoubanFrodoSigner.sign(
            method = "GET",
            path = path,
            timestampSec = ts,
            secret = apiSecret,
            accessToken = token,
        )
        val baseUrl = (apiBaseUrl.trimEnd('/') + path).toHttpUrlOrNull()
            ?: throw DoubanApiException("invalid_url", message = "无效的豆瓣接口地址")
        val urlBuilder = baseUrl.newBuilder()
        params.forEach { (k, v) -> urlBuilder.addQueryParameter(k, v) }
        urlBuilder.addQueryParameter("apikey", apiKey)
        urlBuilder.addQueryParameter("os_rom", "android")
        urlBuilder.addQueryParameter("_ts", ts)
        urlBuilder.addQueryParameter("_sig", sig)

        val requestBuilder = Request.Builder()
            .url(urlBuilder.build())
            .header("User-Agent", frodoUserAgent)
            .header("Accept", "application/json")
        if (token.isNotEmpty()) {
            requestBuilder.header("Authorization", "Bearer $token")
        }

        return executeDoubanJson(requestBuilder.build(), tokenToRedact = token, sigToRedact = sig)
    }

    private suspend fun executeDoubanJson(
        request: Request,
        tokenToRedact: String,
        sigToRedact: String,
    ): JsonElement {
        ProtocolJson.executeCancellable(httpClient.newCall(request)) { resp ->
            val body = resp.body.string()
            val parsed = runCatching { json.parseToJsonElement(body) }.getOrNull()
            if (parsed == null) {
                throw DoubanApiException(
                    code = "http_${resp.code}",
                    httpStatus = resp.code,
                    message = "豆瓣接口返回了异常响应（HTTP ${resp.code}）",
                )
            }
            if (parsed is JsonObject) {
                val errCode = parsed.str("code")
                val errText = parsed.str("error")
                val errMsg = parsed.str("msg")
                val isApiError = !errText.isNullOrBlank() || (errCode != null && errCode !in setOf("0", "200"))
                if (!resp.isSuccessful || isApiError) {
                    val isNeedLogin = errCode == "103" || errMsg == "need_login" || resp.code == 401
                    val rawMsg = if (isNeedLogin) {
                        "豆瓣登录态已失效，请在「设置 → 连接器 → 豆瓣」重新登录"
                    } else {
                        parsed.str("localized_message")
                            ?: errMsg
                            ?: parsed.str("error_description")
                            ?: errText
                            ?: "豆瓣请求失败（HTTP ${resp.code}）"
                    }
                    val safeMsg = redactSecrets(rawMsg, tokenToRedact, sigToRedact)
                    throw DoubanApiException(
                        code = redactSecrets(errCode ?: errText ?: "http_${resp.code}", tokenToRedact, sigToRedact),
                        httpStatus = if (isNeedLogin) 401 else resp.code,
                        message = safeMsg.take(300),
                    )
                }
            } else if (!resp.isSuccessful) {
                throw DoubanApiException(
                    code = "http_${resp.code}",
                    httpStatus = resp.code,
                    message = "豆瓣接口请求失败（HTTP ${resp.code}）",
                )
            }
            return parsed
        }
    }

    private fun redactSecrets(input: String, token: String, sig: String): String {
        var out = input
        if (token.isNotBlank()) out = out.replace(token, "[redacted]")
        if (sig.isNotBlank()) out = out.replace(sig, "[redacted]")
        if (apiSecret.isNotBlank()) out = out.replace(apiSecret, "[redacted]")
        return out
    }

    private fun JsonObject.doubleValue(key: String): Double? =
        (this[key] as? JsonPrimitive)?.doubleOrNull

    private fun JsonObject.stringList(key: String): List<String> =
        asArrayOrNull(key).orEmpty().mapNotNull { elem ->
            (elem as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
        }

    private fun JsonObject.nameList(key: String): List<String> =
        asArrayOrNull(key).orEmpty().mapNotNull { elem ->
            when (elem) {
                is JsonObject -> elem.str("name")?.trim()?.takeIf { it.isNotEmpty() }
                is JsonPrimitive -> elem.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
                else -> null
            }
        }

    companion object {
        private val WEB_PROFILE_PATH = Regex("/people/([A-Za-z0-9_-]{1,80})/?")
        const val DEFAULT_WEB_USER_AGENT: String =
            "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) " +
                "Chrome/131.0.0.0 Mobile Safari/537.36"

        private val SEGMENT_REGEX = Regex("^[A-Za-z0-9_-]{1,100}$")

        fun normalizeSubjectType(raw: String): String = when (raw.trim().lowercase()) {
            "tv", "series", "show", "drama" -> "tv"
            "book", "books" -> "book"
            "music", "album" -> "music"
            "movie", "film" -> "movie"
            else -> throw DoubanApiException("invalid_type", message = "不支持的条目类型：$raw（可选：movie/tv/book/music）")
        }

        fun resolveCollectionId(raw: String): String = when (raw.trim().lowercase()) {
            "top250", "movie_top250" -> "movie_top250"
            "hot", "movie_hot", "movie_real_time_hotest" -> "movie_real_time_hotest"
            "tv_hot", "tv_real_time_hotest" -> "tv_real_time_hotest"
            "book_top250" -> "book_top250"
            "book_hot", "book_best_seller" -> "book_best_seller"
            else -> raw.trim()
        }

        private fun validateSegment(value: String) {
            if (!SEGMENT_REGEX.matches(value)) {
                throw DoubanApiException("invalid_id", message = "ID 或标识格式无效：$value")
            }
        }
    }
}
