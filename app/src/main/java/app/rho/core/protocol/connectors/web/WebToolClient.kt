package app.rho.core.protocol.connectors.web

import app.rho.core.model.AppSettings
import app.rho.core.model.CoreJson
import app.rho.core.model.WebFetchResponse
import app.rho.core.model.WebImageSearchRegion
import app.rho.core.model.WebImageSearchResponse
import app.rho.core.model.WebImageSearchResultItem
import app.rho.core.model.WebProviderConfig
import app.rho.core.model.WebProviderKind
import app.rho.core.model.WebSearchResponse
import app.rho.core.model.WebSearchResultItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.Headers
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit
import app.rho.core.protocol.llm.ProtocolJson

/**
 * Stateless client executing `web_search` and `web_fetch` calls against the 6 built-in web providers.
 * Pure Kotlin + OkHttp, free of Android framework dependencies.
 */
class WebToolClient(
    baseHttpClient: OkHttpClient,
    private val json: Json = CoreJson.Default,
) {
    private val httpClient: OkHttpClient = baseHttpClient.newBuilder()
        .readTimeout(25, TimeUnit.SECONDS)
        .callTimeout(30, TimeUnit.SECONDS)
        .build()

    suspend fun search(
        config: WebProviderConfig,
        query: String,
        count: Int? = null,
        defaultUserAgent: String = AppSettings.DEFAULT_FIREFOX_USER_AGENT,
    ): Result<WebSearchResponse> = withContext(Dispatchers.IO) {
        val cleanedQuery = query.trim()
        if (cleanedQuery.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException("Search query cannot be empty"))
        }
        if (config.apiKey.isBlank()) {
            return@withContext Result.failure(IllegalStateException("API key is not configured for ${config.name}"))
        }
        val effectiveCount = (count ?: config.searchCount).coerceIn(1, 20)
        try {
            val (url, bodyJson, useXApiKey) = buildSearchRequest(config, cleanedQuery, effectiveCount)
            val headers = buildHeaders(config, defaultUserAgent, useXApiKey)
            val request = Request.Builder()
                .url(url)
                .headers(headers)
                .post(bodyJson.toRequestBody(ProtocolJson.JSON_MEDIA_TYPE))
                .build()
            val raw = executePost(request)
            Result.success(parseSearchResponse(config, cleanedQuery, raw))
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun imageSearch(
        config: WebProviderConfig,
        query: String? = null,
        imageUrl: String? = null,
        region: WebImageSearchRegion? = null,
        count: Int? = null,
        defaultUserAgent: String = AppSettings.DEFAULT_FIREFOX_USER_AGENT,
    ): Result<WebImageSearchResponse> = withContext(Dispatchers.IO) {
        if (!config.supportsImageSearch) {
            return@withContext Result.failure(IllegalStateException("${config.name} does not support image search"))
        }
        if (config.apiKey.isBlank()) {
            return@withContext Result.failure(IllegalStateException("API key is not configured for ${config.name}"))
        }
        val cleanedQuery = query?.trim().orEmpty()
        val cleanedImage = imageUrl?.trim().orEmpty()
        val mode = if (cleanedImage.isNotEmpty()) IMAGE_SEARCH_TYPE_I2I else IMAGE_SEARCH_TYPE_T2I
        if (mode == IMAGE_SEARCH_TYPE_T2I && cleanedQuery.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException("Provide `query` for text-to-image search or `image_url` for image-to-image search"))
        }
        val effectiveCount = (count ?: config.searchCount).coerceIn(1, 20)
        try {
            val (url, bodyJson, useXApiKey) = buildImageSearchRequest(
                config = config,
                mode = mode,
                query = cleanedQuery,
                imageSource = cleanedImage,
                region = region,
                count = effectiveCount,
            )
            val headers = buildHeaders(config, defaultUserAgent, useXApiKey)
            val request = Request.Builder()
                .url(url)
                .headers(headers)
                .post(bodyJson.toRequestBody(ProtocolJson.JSON_MEDIA_TYPE))
                .build()
            val raw = executePost(request)
            Result.success(parseImageSearchResponse(config, mode, cleanedQuery, raw))
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun fetch(
        config: WebProviderConfig,
        targetUrl: String,
        defaultUserAgent: String = AppSettings.DEFAULT_FIREFOX_USER_AGENT,
    ): Result<WebFetchResponse> = withContext(Dispatchers.IO) {
        val cleanedUrl = targetUrl.trim()
        if (!cleanedUrl.startsWith("http://", ignoreCase = true) &&
            !cleanedUrl.startsWith("https://", ignoreCase = true)
        ) {
            return@withContext Result.failure(IllegalArgumentException("Only http:// and https:// URLs are supported"))
        }
        if (!config.supportsFetch) {
            return@withContext Result.failure(IllegalStateException("${config.name} does not support web fetch"))
        }
        if (config.apiKey.isBlank()) {
            return@withContext Result.failure(IllegalStateException("API key is not configured for ${config.name}"))
        }
        try {
            val (url, bodyJson, useXApiKey) = buildFetchRequest(config, cleanedUrl)
            val headers = buildHeaders(config, defaultUserAgent, useXApiKey)
            val request = Request.Builder()
                .url(url)
                .headers(headers)
                .post(bodyJson.toRequestBody(ProtocolJson.JSON_MEDIA_TYPE))
                .build()
            val raw = executePost(request)
            Result.success(parseFetchResponse(config, cleanedUrl, raw))
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private data class PreparedRequest(
        val url: String,
        val bodyJson: String,
        val useXApiKey: Boolean = false,
    )

    private fun buildSearchRequest(
        config: WebProviderConfig,
        query: String,
        count: Int,
    ): PreparedRequest = when (config.kind) {
        WebProviderKind.DEEPSEEK -> PreparedRequest(
            url = deepSeekEndpoint(config.baseUrl, "tools/search"),
            bodyJson = encode(
                buildJsonObject {
                    put("query", query)
                    put("count", count)
                    put("need_content", config.includeContent)
                }
            ),
        )

        WebProviderKind.BOCHA -> PreparedRequest(
            url = joinBaseAndPath(config.baseUrl, "web-search"),
            bodyJson = encode(
                buildJsonObject {
                    put("query", query)
                    put("count", count)
                    put("summary", config.includeContent)
                    put("freshness", "noLimit")
                }
            ),
        )

        WebProviderKind.ZHIPU -> PreparedRequest(
            url = joinBaseAndPath(config.baseUrl, "web_search"),
            bodyJson = encode(
                buildJsonObject {
                    put("search_query", query)
                    put("search_engine", config.zhipuSearchEngine.ifBlank { "search_std" })
                    put("count", count)
                    put("search_recency_filter", "noLimit")
                }
            ),
        )

        WebProviderKind.TAVILY -> PreparedRequest(
            url = joinBaseAndPath(config.baseUrl, "search"),
            bodyJson = encode(
                buildJsonObject {
                    put("query", query)
                    put("max_results", count)
                    put("include_raw_content", config.includeContent)
                }
            ),
        )

        WebProviderKind.EXA -> PreparedRequest(
            url = joinBaseAndPath(config.baseUrl, "search"),
            bodyJson = encode(
                buildJsonObject {
                    put("query", query)
                    put("numResults", count)
                    put(
                        "contents",
                        buildJsonObject {
                            if (config.includeContent) {
                                put("text", true)
                            } else {
                                put("highlights", true)
                            }
                        }
                    )
                }
            ),
            useXApiKey = true,
        )

        WebProviderKind.FIRECRAWL -> PreparedRequest(
            url = joinBaseAndPath(config.baseUrl, "search"),
            bodyJson = encode(
                buildJsonObject {
                    put("query", query)
                    put("limit", count)
                    if (config.includeContent) {
                        put(
                            "scrapeOptions",
                            buildJsonObject {
                                put("formats", buildJsonArray { add(JsonPrimitive("markdown")) })
                            }
                        )
                    }
                }
            ),
        )
    }

    private fun buildImageSearchRequest(
        config: WebProviderConfig,
        mode: String,
        query: String,
        imageSource: String,
        region: WebImageSearchRegion?,
        count: Int,
    ): PreparedRequest = when (config.kind) {
        WebProviderKind.DEEPSEEK -> {
            val imageObj = if (mode == IMAGE_SEARCH_TYPE_I2I) {
                buildDeepSeekSearchImage(imageSource, region)
            } else {
                null
            }
            PreparedRequest(
                url = deepSeekEndpoint(config.baseUrl, "tools/search"),
                bodyJson = encode(
                    buildJsonObject {
                        put("type", mode)
                        if (query.isNotEmpty()) put("query", query)
                        if (imageObj != null) put("image", imageObj)
                        put("count", count)
                        put("need_content", false)
                    }
                ),
            )
        }
        else -> error("${config.name} does not support image search")
    }

    private fun buildDeepSeekSearchImage(
        rawSource: String,
        region: WebImageSearchRegion?,
    ): JsonObject {
        val isDataUri = rawSource.startsWith("data:", ignoreCase = true)
        val isHttp = rawSource.startsWith("http://", ignoreCase = true) ||
            rawSource.startsWith("https://", ignoreCase = true)
        if (!isDataUri && !isHttp) {
            throw IllegalArgumentException("`image_url` must be an http(s):// URL or a data:image/...;base64,... URI")
        }
        if (isHttp && rawSource.length > 8192) {
            throw IllegalArgumentException("`image_url` exceeds the 8192-character limit")
        }
        val pureBase64 = if (isDataUri) {
            val comma = rawSource.indexOf(',')
            val header = if (comma > 0) rawSource.substring(0, comma) else ""
            if (comma <= 0 || !header.contains(";base64", ignoreCase = true) || !header.startsWith("data:image/", ignoreCase = true)) {
                throw IllegalArgumentException("data URI must be a base64-encoded image (data:image/...;base64,...)")
            }
            rawSource.substring(comma + 1).filterNot { it.isWhitespace() }.also {
                if (it.isEmpty()) throw IllegalArgumentException("Base64 image payload cannot be empty")
            }
        } else {
            null
        }
        val regionObj = region?.let { r ->
            require(r.xMin in 0.0..1.0 && r.xMax in 0.0..1.0 && r.xMax > r.xMin) {
                "region.x_min and region.x_max must satisfy 0 <= x_min < x_max <= 1"
            }
            require(r.yMin in 0.0..1.0 && r.yMax in 0.0..1.0 && r.yMax > r.yMin) {
                "region.y_min and region.y_max must satisfy 0 <= y_min < y_max <= 1"
            }
            buildJsonObject {
                put("x_min", r.xMin)
                put("y_min", r.yMin)
                put("x_max", r.xMax)
                put("y_max", r.yMax)
            }
        }
        return buildJsonObject {
            if (pureBase64 != null) {
                put("base64", pureBase64)
            } else {
                put("url", rawSource)
            }
            if (regionObj != null) {
                put("region", regionObj)
            }
        }
    }

    private fun parseImageSearchResponse(
        config: WebProviderConfig,
        mode: String,
        query: String,
        raw: String,
    ): WebImageSearchResponse {
        val root = json.parseToJsonElement(raw).jsonObject
        val respMode = root.str("type")?.takeIf { it.isNotBlank() } ?: mode
        val items = (root["results"] as? JsonArray).orEmpty().mapNotNull { elem ->
            val o = elem as? JsonObject ?: return@mapNotNull null
            val pageUrl = o.str("url") ?: return@mapNotNull null
            val title = o.str("title").orEmpty().ifBlank { pageUrl }
            val imgObj = o["image"]?.asObj()
            val imageUrl = imgObj?.str("url").orEmpty()
            val thumbUrl = imgObj?.str("thumbnail_url").orEmpty()
            val originUrl = imgObj?.str("originurl").orEmpty()
            val imageAlt = imgObj?.str("image_alt").orEmpty()
            val snippet = o.str("snippet")?.takeIf { it.isNotBlank() }
                ?: o.str("summary").orEmpty()
            WebImageSearchResultItem(
                title = title,
                pageUrl = pageUrl,
                imageUrl = imageUrl,
                thumbnailUrl = thumbUrl,
                originUrl = originUrl,
                imageAlt = imageAlt,
                snippet = snippet,
                publishedAt = o.str("date"),
                siteName = o.str("site_name"),
            )
        }
        return WebImageSearchResponse(
            mode = respMode,
            query = query,
            results = items,
            providerName = config.name,
        )
    }

    private fun buildFetchRequest(
        config: WebProviderConfig,
        targetUrl: String,
    ): PreparedRequest = when (config.kind) {
        WebProviderKind.DEEPSEEK -> PreparedRequest(
            url = deepSeekEndpoint(config.baseUrl, "tools/fetch"),
            bodyJson = encode(buildJsonObject { put("url", targetUrl) }),
        )

        WebProviderKind.BOCHA -> error("Bocha does not support web fetch")

        WebProviderKind.ZHIPU -> PreparedRequest(
            url = joinBaseAndPath(config.baseUrl, "reader"),
            bodyJson = encode(
                buildJsonObject {
                    put("url", targetUrl)
                    put("return_format", "markdown")
                }
            ),
        )

        WebProviderKind.TAVILY -> PreparedRequest(
            url = joinBaseAndPath(config.baseUrl, "extract"),
            bodyJson = encode(
                buildJsonObject {
                    put("urls", buildJsonArray { add(JsonPrimitive(targetUrl)) })
                    put("format", "markdown")
                }
            ),
        )

        WebProviderKind.EXA -> PreparedRequest(
            url = joinBaseAndPath(config.baseUrl, "contents"),
            bodyJson = encode(
                buildJsonObject {
                    put("urls", buildJsonArray { add(JsonPrimitive(targetUrl)) })
                    put("text", true)
                }
            ),
            useXApiKey = true,
        )

        WebProviderKind.FIRECRAWL -> PreparedRequest(
            url = joinBaseAndPath(config.baseUrl, "scrape"),
            bodyJson = encode(
                buildJsonObject {
                    put("url", targetUrl)
                    put("formats", buildJsonArray { add(JsonPrimitive("markdown")) })
                }
            ),
        )
    }

    private fun parseSearchResponse(
        config: WebProviderConfig,
        query: String,
        raw: String,
    ): WebSearchResponse {
        val root = json.parseToJsonElement(raw).jsonObject
        val items: List<WebSearchResultItem> = when (config.kind) {
            WebProviderKind.DEEPSEEK -> {
                (root["results"] as? JsonArray).orEmpty().mapNotNull { elem ->
                    val o = elem as? JsonObject ?: return@mapNotNull null
                    val url = o.str("url") ?: return@mapNotNull null
                    val title = o.str("title").orEmpty().ifBlank { url }
                    val snippet = o.str("summary")?.takeIf { it.isNotBlank() }
                        ?: o.str("snippet").orEmpty()
                    WebSearchResultItem(
                        title = title,
                        url = url,
                        snippet = snippet,
                        content = o.str("content").orEmpty(),
                    )
                }
            }

            WebProviderKind.BOCHA -> {
                val pages = root["data"]?.asObj()?.get("webPages")?.asObj()?.get("value") as? JsonArray
                pages.orEmpty().mapNotNull { elem ->
                    val o = elem as? JsonObject ?: return@mapNotNull null
                    val url = o.str("url") ?: return@mapNotNull null
                    val title = o.str("name").orEmpty().ifBlank { url }
                    val snippet = o.str("summary")?.takeIf { it.isNotBlank() }
                        ?: o.str("snippet").orEmpty()
                    WebSearchResultItem(
                        title = title,
                        url = url,
                        snippet = snippet,
                        publishedAt = o.str("datePublished"),
                        siteName = o.str("siteName"),
                    )
                }
            }

            WebProviderKind.ZHIPU -> {
                (root["search_result"] as? JsonArray).orEmpty().mapNotNull { elem ->
                    val o = elem as? JsonObject ?: return@mapNotNull null
                    val url = o.str("link") ?: o.str("url") ?: return@mapNotNull null
                    val title = o.str("title").orEmpty().ifBlank { url }
                    WebSearchResultItem(
                        title = title,
                        url = url,
                        snippet = o.str("content").orEmpty(),
                        publishedAt = o.str("publish_time"),
                        siteName = o.str("media"),
                    )
                }
            }

            WebProviderKind.TAVILY -> {
                (root["results"] as? JsonArray).orEmpty().mapNotNull { elem ->
                    val o = elem as? JsonObject ?: return@mapNotNull null
                    val url = o.str("url") ?: return@mapNotNull null
                    val title = o.str("title").orEmpty().ifBlank { url }
                    WebSearchResultItem(
                        title = title,
                        url = url,
                        snippet = o.str("content").orEmpty(),
                        content = o.str("raw_content").orEmpty(),
                        publishedAt = o.str("published_date"),
                    )
                }
            }

            WebProviderKind.EXA -> {
                (root["results"] as? JsonArray).orEmpty().mapNotNull { elem ->
                    val o = elem as? JsonObject ?: return@mapNotNull null
                    val url = o.str("url") ?: return@mapNotNull null
                    val title = o.str("title").orEmpty().ifBlank { url }
                    val highlights = (o["highlights"] as? JsonArray)
                        ?.mapNotNull { it.jsonPrimitive.contentOrNull?.takeIf(String::isNotBlank) }
                        ?.joinToString("\n")
                        .orEmpty()
                    val text = o.str("text").orEmpty()
                    WebSearchResultItem(
                        title = title,
                        url = url,
                        snippet = highlights.ifBlank { text.take(600) },
                        content = text,
                        publishedAt = o.str("publishedDate"),
                    )
                }
            }

            WebProviderKind.FIRECRAWL -> {
                val dataElem = root["data"]
                val arr: JsonArray? = when (dataElem) {
                    is JsonArray -> dataElem
                    is JsonObject -> dataElem["web"] as? JsonArray
                    else -> root["web"] as? JsonArray
                }
                arr.orEmpty().mapNotNull { elem ->
                    val o = elem as? JsonObject ?: return@mapNotNull null
                    val url = o.str("url") ?: return@mapNotNull null
                    val title = o.str("title").orEmpty().ifBlank { url }
                    val md = o.str("markdown").orEmpty()
                    val desc = o.str("description").orEmpty()
                    WebSearchResultItem(
                        title = title,
                        url = url,
                        snippet = desc.ifBlank { md.take(600) },
                        content = md,
                    )
                }
            }
        }
        return WebSearchResponse(
            query = query,
            results = items,
            providerName = config.name,
        )
    }

    private fun parseFetchResponse(
        config: WebProviderConfig,
        requestedUrl: String,
        raw: String,
    ): WebFetchResponse {
        val root = json.parseToJsonElement(raw).jsonObject
        val (title, content, actualUrl) = when (config.kind) {
            WebProviderKind.DEEPSEEK -> Triple(
                root.str("title").orEmpty(),
                root.str("content").orEmpty(),
                requestedUrl,
            )

            WebProviderKind.BOCHA -> error("Bocha does not support web fetch")

            WebProviderKind.ZHIPU -> {
                val rr = root["reader_result"]?.asObj() ?: root
                Triple(
                    rr.str("title").orEmpty(),
                    rr.str("content").orEmpty(),
                    rr.str("url")?.takeIf { it.isNotBlank() } ?: requestedUrl,
                )
            }

            WebProviderKind.TAVILY -> {
                val first = (root["results"] as? JsonArray)?.firstOrNull()?.asObj()
                if (first == null) {
                    val failErr = (root["failed_results"] as? JsonArray)
                        ?.firstOrNull()?.asObj()?.str("error")
                    error(failErr ?: "Tavily failed to extract content from this page")
                }
                Triple(
                    first.str("title").orEmpty(),
                    first.str("raw_content").orEmpty(),
                    first.str("url")?.takeIf { it.isNotBlank() } ?: requestedUrl,
                )
            }

            WebProviderKind.EXA -> {
                val first = (root["results"] as? JsonArray)?.firstOrNull()?.asObj()
                    ?: error("Exa failed to read content from this page")
                Triple(
                    first.str("title").orEmpty(),
                    first.str("text").orEmpty(),
                    first.str("url")?.takeIf { it.isNotBlank() } ?: requestedUrl,
                )
            }

            WebProviderKind.FIRECRAWL -> {
                val data = root["data"]?.asObj() ?: root
                val meta = data["metadata"]?.asObj()
                val title = meta?.str("title").orEmpty().ifBlank { data.str("title").orEmpty() }
                val md = data.str("markdown").orEmpty().ifBlank { data.str("content").orEmpty() }
                val url = meta?.str("sourceURL")?.takeIf { it.isNotBlank() } ?: requestedUrl
                Triple(title, md, url)
            }
        }
        return WebFetchResponse(
            url = actualUrl,
            title = title,
            content = content,
            providerName = config.name,
        )
    }

    private suspend fun executePost(request: Request): String {
        val call = httpClient.newCall(request)
        return ProtocolJson.executeCancellable(call) { response ->
            val body = response.body.string()
            if (!response.isSuccessful) {
                val msg = ProtocolJson.extractErrorMessage(body, response.code, json)
                error(msg)
            }
            body
        }
    }

    private fun buildHeaders(
        config: WebProviderConfig,
        defaultUserAgent: String,
        useXApiKey: Boolean,
    ): Headers {
        val merged = linkedMapOf<String, Pair<String, String>>()
        fun putDefault(name: String, value: String) {
            if (value.isNotBlank()) merged[name.lowercase()] = name to value
        }
        if (config.useDefaultUserAgent && defaultUserAgent.isNotBlank()) {
            putDefault("User-Agent", defaultUserAgent)
        }
        putDefault("Accept", "application/json")
        putDefault("Content-Type", "application/json")
        val key = config.apiKey.trim()
        if (key.isNotEmpty()) {
            if (useXApiKey) {
                putDefault("x-api-key", key)
            } else {
                putDefault("Authorization", "Bearer $key")
            }
        }
        config.customHeaders.forEach { (rawKey, rawValue) ->
            val k = rawKey.trim()
            if (k.isNotEmpty()) merged[k.lowercase()] = k to rawValue.trim()
        }
        return Headers.Builder().apply {
            merged.values.forEach { (k, v) -> add(k, v) }
        }.build()
    }

    private fun JsonElement.asObj(): JsonObject? = this as? JsonObject
    private fun JsonObject.str(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull

    private fun encode(obj: JsonObject): String =
        json.encodeToString(JsonObject.serializer(), obj)

    companion object {
        const val MAX_SEARCH_SNIPPET_CHARS = 800
        const val MAX_IMAGE_SEARCH_SNIPPET_CHARS = 300
        const val MAX_SEARCH_CONTENT_CHARS = 2_000
        const val MAX_FETCH_CONTENT_CHARS = 12_000
        const val IMAGE_SEARCH_TYPE_T2I = "text_to_image"
        const val IMAGE_SEARCH_TYPE_I2I = "image_to_image"

        internal fun joinBaseAndPath(baseUrl: String, path: String): String {
            val cleanBase = baseUrl.trim().removeSuffix("#").trimEnd('/')
            val cleanPath = path.trimStart('/')
            return if (cleanBase.endsWith("/$cleanPath")) cleanBase else "$cleanBase/$cleanPath"
        }

        internal fun deepSeekEndpoint(baseUrl: String, path: String): String {
            val cleanBase = baseUrl.trim().removeSuffix("#").trimEnd('/')
            val cleanPath = path.trimStart('/')
            return when {
                cleanBase.endsWith("/$cleanPath") -> cleanBase
                cleanBase.endsWith("/v1") -> "$cleanBase/$cleanPath"
                else -> "$cleanBase/v1/$cleanPath"
            }
        }

        fun formatSearchForModel(response: WebSearchResponse): String {
            if (response.results.isEmpty()) {
                return "未找到与「${response.query}」相关的网页结果。"
            }
            return buildString {
                appendLine("搜索词：${response.query}（来源：${response.providerName}，共 ${response.results.size} 条）")
                appendLine()
                response.results.forEachIndexed { idx, item ->
                    appendLine("[${idx + 1}] ${item.title}")
                    appendLine("URL: ${item.url}")
                    val meta = listOfNotNull(
                        item.siteName?.takeIf { it.isNotBlank() },
                        item.publishedAt?.takeIf { it.isNotBlank() },
                    )
                    if (meta.isNotEmpty()) appendLine("Meta: ${meta.joinToString(" | ")}")
                    if (item.snippet.isNotBlank()) {
                        appendLine("摘要: ${item.snippet.trim().take(MAX_SEARCH_SNIPPET_CHARS)}")
                    }
                    if (item.content.isNotBlank()) {
                        val clipped = item.content.trim().take(MAX_SEARCH_CONTENT_CHARS)
                        appendLine("正文节选: $clipped")
                    }
                    appendLine()
                }
            }.trim()
        }

        fun formatImageSearchForModel(response: WebImageSearchResponse): String {
            if (response.results.isEmpty()) {
                val queryHint = response.query.takeIf { it.isNotBlank() }?.let { " for \"$it\"" }.orEmpty()
                return "No matching images found$queryHint (${response.mode}, provider: ${response.providerName})."
            }
            return buildString {
                val queryPart = response.query.takeIf { it.isNotBlank() }?.let { ", query: \"$it\"" }.orEmpty()
                appendLine("Image search (${response.mode}$queryPart, provider: ${response.providerName}, ${response.results.size} results)")
                appendLine()
                response.results.forEachIndexed { idx, item ->
                    appendLine("[${idx + 1}] ${item.title}")
                    appendLine("Page: ${item.pageUrl}")
                    val primaryImage = item.imageUrl.ifBlank { item.thumbnailUrl.ifBlank { item.originUrl } }
                    if (primaryImage.isNotBlank()) appendLine("Image: $primaryImage")
                    if (item.thumbnailUrl.isNotBlank() && item.thumbnailUrl != primaryImage) {
                        appendLine("Thumbnail: ${item.thumbnailUrl}")
                    }
                    if (item.imageAlt.isNotBlank()) appendLine("Alt: ${item.imageAlt.trim().take(120)}")
                    val meta = listOfNotNull(
                        item.siteName?.takeIf { it.isNotBlank() },
                        item.publishedAt?.takeIf { it.isNotBlank() },
                    )
                    if (meta.isNotEmpty()) appendLine("Meta: ${meta.joinToString(" | ")}")
                    if (item.snippet.isNotBlank()) {
                        appendLine("Snippet: ${item.snippet.trim().take(MAX_IMAGE_SEARCH_SNIPPET_CHARS)}")
                    }
                    appendLine()
                }
            }.trim()
        }

        fun formatFetchForModel(response: WebFetchResponse): String = buildString {
            if (response.title.isNotBlank()) appendLine("标题：${response.title}")
            appendLine("URL：${response.url}")
            appendLine("来源：${response.providerName}")
            appendLine()
            val text = response.content.trim()
            if (text.length > MAX_FETCH_CONTENT_CHARS) {
                append(text.take(MAX_FETCH_CONTENT_CHARS))
                append("\n\n[Truncated to first $MAX_FETCH_CONTENT_CHARS characters]")
            } else {
                append(text.ifEmpty { "(No readable content extracted)" })
            }
        }.trim()
    }
}
