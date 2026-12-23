package app.rho.core.protocol

import app.rho.core.model.CoreJson
import app.rho.core.model.asArrayOrNull
import app.rho.core.model.asObjectOrNull
import app.rho.core.model.int
import app.rho.core.model.str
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
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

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
 * Lightweight Douban Frodo API client (pure OkHttp + kotlinx.serialization).
 * Public reads work anonymously; `search --type all` and `me` accept an optional Bearer token.
 */
class DoubanApiClient(
    private val httpClient: OkHttpClient,
    private val json: Json = CoreJson.Default,
    private val apiBaseUrl: String = "https://frodo.douban.com",
    private val apiKey: String = DoubanFrodoSigner.DEFAULT_API_KEY,
    private val apiSecret: String = DoubanFrodoSigner.DEFAULT_API_SECRET,
    private val frodoUserAgent: String = DoubanFrodoSigner.DEFAULT_USER_AGENT,
    private val clockEpochSeconds: () -> Long = { System.currentTimeMillis() / 1000L },
) {
    suspend fun search(
        query: String,
        category: String = "movie",
        start: Int = 0,
        count: Int = 20,
        accessToken: String? = null,
    ): Result<DoubanSearchResult> = withContext(Dispatchers.IO) {
        runCatching {
            val normalizedCat = when (category.lowercase()) {
                "book", "books" -> "book"
                "all" -> "all"
                else -> "movie"
            }
            val path = if (normalizedCat == "all") "/api/v2/search" else "/api/v2/search/$normalizedCat"
            val root = getJson(
                path = path,
                params = mapOf(
                    "q" to query,
                    "start" to start.coerceAtLeast(0).toString(),
                    "count" to count.coerceIn(1, 50).toString(),
                ),
                accessToken = accessToken,
            )
            val total = root.int("total") ?: 0
            val rawItems = root.asArrayOrNull("items").orEmpty()
            val items = rawItems.mapNotNull { elem ->
                val obj = elem as? JsonObject ?: return@mapNotNull null
                val target = obj.asObjectOrNull("target") ?: obj
                parseSubjectSummary(target, fallbackType = if (normalizedCat == "book") "book" else "movie")
            }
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
        runCatching {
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
        runCatching {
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
        runCatching {
            val safeType = normalizeSubjectType(type)
            validateSegment(subjectId)
            val root = getJson(
                path = "/api/v2/$safeType/$subjectId",
                accessToken = accessToken,
            )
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
        runCatching {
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
        runCatching {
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
        runCatching {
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
        runCatching {
            validateSegment(userId)
            val root = getJson(path = "/api/v2/user/$userId", accessToken = accessToken)
            parseUser(root)
        }
    }

    suspend fun fetchMe(accessToken: String): Result<DoubanUser> = withContext(Dispatchers.IO) {
        runCatching {
            require(accessToken.isNotBlank()) { "Access token is required" }
            val root = getJson(path = "/api/v2/~me", accessToken = accessToken)
            parseUser(root)
        }
    }

    suspend fun fetchUserInterests(
        userId: String,
        type: String = "movie",
        status: String? = null,
        start: Int = 0,
        count: Int = 20,
        accessToken: String? = null,
    ): Result<DoubanUserInterestList> = withContext(Dispatchers.IO) {
        runCatching {
            validateSegment(userId)
            val safeType = normalizeSubjectType(type)
            val normalizedStatus = status?.lowercase()?.takeIf { it in setOf("mark", "doing", "done") }
            val params = LinkedHashMap<String, String>()
            params["type"] = safeType
            if (normalizedStatus != null) params["status"] = normalizedStatus
            params["start"] = start.coerceAtLeast(0).toString()
            params["count"] = count.coerceIn(1, 50).toString()
            val root = getJson(
                path = "/api/v2/user/$userId/interests",
                params = params,
                accessToken = accessToken,
            )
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
        runCatching {
            validateSegment(userId)
            val safeType = normalizeSubjectType(type)
            val root = getJson(
                path = "/api/v2/user/$userId/reviews",
                params = mapOf(
                    "type" to safeType,
                    "start" to start.coerceAtLeast(0).toString(),
                    "count" to count.coerceIn(1, 50).toString(),
                ),
                accessToken = accessToken,
            )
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

    private fun getJson(
        path: String,
        params: Map<String, String> = emptyMap(),
        accessToken: String? = null,
    ): JsonObject {
        val elem = getJsonElement(path, params, accessToken)
        return elem as? JsonObject
            ?: throw DoubanApiException("invalid_response", message = "豆瓣返回了非对象 JSON 响应")
    }

    private fun getJsonElement(
        path: String,
        params: Map<String, String> = emptyMap(),
        accessToken: String? = null,
    ): JsonElement {
        val token = accessToken?.trim().orEmpty()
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

        httpClient.newCall(requestBuilder.build()).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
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
                val isApiError = !errText.isNullOrBlank() || (errCode != null && errCode !in setOf("0", "200"))
                if (!resp.isSuccessful || isApiError) {
                    val rawMsg = parsed.str("localized_message")
                        ?: parsed.str("msg")
                        ?: parsed.str("error_description")
                        ?: errText
                        ?: "豆瓣请求失败（HTTP ${resp.code}）"
                    val safeMsg = redactSecrets(rawMsg, token, sig)
                    throw DoubanApiException(
                        code = redactSecrets(errCode ?: errText ?: "http_${resp.code}", token, sig),
                        httpStatus = resp.code,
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
