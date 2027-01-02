package app.rho.core.protocol.connectors.web

import app.rho.core.model.WebFetchResponse
import app.rho.core.model.WebImageSearchRegion
import app.rho.core.model.WebImageSearchResponse
import app.rho.core.model.WebImageSearchResultItem
import app.rho.core.model.WebProviderConfig
import app.rho.core.model.WebProviderKind
import app.rho.core.model.WebSearchResponse
import app.rho.core.model.WebSearchResultItem
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

internal data class PreparedWebRequest(
    val url: String,
    val bodyJson: String,
    val useXApiKey: Boolean = false,
)

internal object WebSearchParsers {

    fun buildSearchRequest(
        json: Json,
        config: WebProviderConfig,
        query: String,
        count: Int,
    ): PreparedWebRequest = when (config.kind) {
        WebProviderKind.DEEPSEEK -> PreparedWebRequest(
            url = deepSeekEndpoint(config.baseUrl, "tools/search"),
            bodyJson = encode(
                json,
                buildJsonObject {
                    put("query", query)
                    put("count", count)
                    put("need_content", config.includeContent)
                },
            ),
        )

        WebProviderKind.BOCHA -> PreparedWebRequest(
            url = joinBaseAndPath(config.baseUrl, "web-search"),
            bodyJson = encode(
                json,
                buildJsonObject {
                    put("query", query)
                    put("count", count)
                    put("summary", config.includeContent)
                    put("freshness", "noLimit")
                },
            ),
        )

        WebProviderKind.ZHIPU -> PreparedWebRequest(
            url = joinBaseAndPath(config.baseUrl, "web_search"),
            bodyJson = encode(
                json,
                buildJsonObject {
                    put("search_query", query)
                    put("search_engine", config.zhipuSearchEngine.ifBlank { "search_std" })
                    put("count", count)
                    put("search_recency_filter", "noLimit")
                },
            ),
        )

        WebProviderKind.TAVILY -> PreparedWebRequest(
            url = joinBaseAndPath(config.baseUrl, "search"),
            bodyJson = encode(
                json,
                buildJsonObject {
                    put("query", query)
                    put("max_results", count)
                    put("include_raw_content", config.includeContent)
                },
            ),
        )

        WebProviderKind.EXA -> PreparedWebRequest(
            url = joinBaseAndPath(config.baseUrl, "search"),
            bodyJson = encode(
                json,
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
                        },
                    )
                },
            ),
            useXApiKey = true,
        )

        WebProviderKind.FIRECRAWL -> PreparedWebRequest(
            url = joinBaseAndPath(config.baseUrl, "search"),
            bodyJson = encode(
                json,
                buildJsonObject {
                    put("query", query)
                    put("limit", count)
                    if (config.includeContent) {
                        put(
                            "scrapeOptions",
                            buildJsonObject {
                                put("formats", buildJsonArray { add(JsonPrimitive("markdown")) })
                            },
                        )
                    }
                },
            ),
        )
    }

    fun buildImageSearchRequest(
        json: Json,
        config: WebProviderConfig,
        mode: String,
        query: String,
        imageSource: String,
        region: WebImageSearchRegion?,
        count: Int,
    ): PreparedWebRequest = when (config.kind) {
        WebProviderKind.DEEPSEEK -> {
            val imageObj = if (mode == WebToolClient.IMAGE_SEARCH_TYPE_I2I) {
                buildDeepSeekSearchImage(imageSource, region)
            } else {
                null
            }
            PreparedWebRequest(
                url = deepSeekEndpoint(config.baseUrl, "tools/search"),
                bodyJson = encode(
                    json,
                    buildJsonObject {
                        put("type", mode)
                        if (query.isNotEmpty()) put("query", query)
                        if (imageObj != null) put("image", imageObj)
                        put("count", count)
                        put("need_content", false)
                    },
                ),
            )
        }
        else -> error("${config.name} does not support image search")
    }

    fun buildFetchRequest(
        json: Json,
        config: WebProviderConfig,
        targetUrl: String,
    ): PreparedWebRequest = when (config.kind) {
        WebProviderKind.DEEPSEEK -> PreparedWebRequest(
            url = deepSeekEndpoint(config.baseUrl, "tools/fetch"),
            bodyJson = encode(json, buildJsonObject { put("url", targetUrl) }),
        )

        WebProviderKind.BOCHA -> error("Bocha does not support web fetch")

        WebProviderKind.ZHIPU -> PreparedWebRequest(
            url = joinBaseAndPath(config.baseUrl, "reader"),
            bodyJson = encode(
                json,
                buildJsonObject {
                    put("url", targetUrl)
                    put("return_format", "markdown")
                },
            ),
        )

        WebProviderKind.TAVILY -> PreparedWebRequest(
            url = joinBaseAndPath(config.baseUrl, "extract"),
            bodyJson = encode(
                json,
                buildJsonObject {
                    put("urls", buildJsonArray { add(JsonPrimitive(targetUrl)) })
                    put("format", "markdown")
                },
            ),
        )

        WebProviderKind.EXA -> PreparedWebRequest(
            url = joinBaseAndPath(config.baseUrl, "contents"),
            bodyJson = encode(
                json,
                buildJsonObject {
                    put("urls", buildJsonArray { add(JsonPrimitive(targetUrl)) })
                    put("text", true)
                },
            ),
            useXApiKey = true,
        )

        WebProviderKind.FIRECRAWL -> PreparedWebRequest(
            url = joinBaseAndPath(config.baseUrl, "scrape"),
            bodyJson = encode(
                json,
                buildJsonObject {
                    put("url", targetUrl)
                    put("formats", buildJsonArray { add(JsonPrimitive("markdown")) })
                },
            ),
        )
    }

    fun parseImageSearchResponse(
        json: Json,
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

    fun parseSearchResponse(
        json: Json,
        config: WebProviderConfig,
        query: String,
        raw: String,
    ): WebSearchResponse {
        val root = json.parseToJsonElement(raw).jsonObject
        val items: List<WebSearchResultItem> = when (config.kind) {
            WebProviderKind.DEEPSEEK -> parseDeepSeekSearch(root)
            WebProviderKind.BOCHA -> parseBochaSearch(root)
            WebProviderKind.ZHIPU -> parseZhipuSearch(root)
            WebProviderKind.TAVILY -> parseTavilySearch(root)
            WebProviderKind.EXA -> parseExaSearch(root)
            WebProviderKind.FIRECRAWL -> parseFirecrawlSearch(root)
        }
        return WebSearchResponse(
            query = query,
            results = items,
            providerName = config.name,
        )
    }

    fun parseFetchResponse(
        json: Json,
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

    fun joinBaseAndPath(baseUrl: String, path: String): String {
        val cleanBase = baseUrl.trim().removeSuffix("#").trimEnd('/')
        val cleanPath = path.trimStart('/')
        return if (cleanBase.endsWith("/$cleanPath")) cleanBase else "$cleanBase/$cleanPath"
    }

    fun deepSeekEndpoint(baseUrl: String, path: String): String {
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
                    appendLine("摘要: ${item.snippet.trim().take(WebToolClient.MAX_SEARCH_SNIPPET_CHARS)}")
                }
                if (item.content.isNotBlank()) {
                    val clipped = item.content.trim().take(WebToolClient.MAX_SEARCH_CONTENT_CHARS)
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
                    appendLine("Snippet: ${item.snippet.trim().take(WebToolClient.MAX_IMAGE_SEARCH_SNIPPET_CHARS)}")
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
        if (text.length > WebToolClient.MAX_FETCH_CONTENT_CHARS) {
            append(text.take(WebToolClient.MAX_FETCH_CONTENT_CHARS))
            append("\n\n[Truncated to first ${WebToolClient.MAX_FETCH_CONTENT_CHARS} characters]")
        } else {
            append(text.ifEmpty { "(No readable content extracted)" })
        }
    }.trim()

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

    private fun parseDeepSeekSearch(root: JsonObject): List<WebSearchResultItem> =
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

    private fun parseBochaSearch(root: JsonObject): List<WebSearchResultItem> {
        val pages = root["data"]?.asObj()?.get("webPages")?.asObj()?.get("value") as? JsonArray
        return pages.orEmpty().mapNotNull { elem ->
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

    private fun parseZhipuSearch(root: JsonObject): List<WebSearchResultItem> =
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

    private fun parseTavilySearch(root: JsonObject): List<WebSearchResultItem> =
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

    private fun parseExaSearch(root: JsonObject): List<WebSearchResultItem> =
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

    private fun parseFirecrawlSearch(root: JsonObject): List<WebSearchResultItem> {
        val dataElem = root["data"]
        val arr: JsonArray? = when (dataElem) {
            is JsonArray -> dataElem
            is JsonObject -> dataElem["web"] as? JsonArray
            else -> root["web"] as? JsonArray
        }
        return arr.orEmpty().mapNotNull { elem ->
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

    private fun JsonElement.asObj(): JsonObject? = this as? JsonObject

    private fun JsonObject.str(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull

    private fun encode(json: Json, obj: JsonObject): String =
        json.encodeToString(JsonObject.serializer(), obj)
}
