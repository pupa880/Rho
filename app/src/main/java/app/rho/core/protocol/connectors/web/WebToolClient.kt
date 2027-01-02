package app.rho.core.protocol.connectors.web

import app.rho.core.model.AppSettings
import app.rho.core.model.CoreJson
import app.rho.core.model.WebFetchResponse
import app.rho.core.model.WebImageSearchRegion
import app.rho.core.model.WebImageSearchResponse
import app.rho.core.model.WebProviderConfig
import app.rho.core.model.WebSearchResponse
import app.rho.core.protocol.llm.ProtocolJson
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okhttp3.Headers
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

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
            val (url, bodyJson, useXApiKey) = WebSearchParsers.buildSearchRequest(json, config, cleanedQuery, effectiveCount)
            val headers = buildHeaders(config, defaultUserAgent, useXApiKey)
            val request = Request.Builder()
                .url(url)
                .headers(headers)
                .post(bodyJson.toRequestBody(ProtocolJson.JSON_MEDIA_TYPE))
                .build()
            val raw = executePost(request)
            Result.success(WebSearchParsers.parseSearchResponse(json, config, cleanedQuery, raw))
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
            val (url, bodyJson, useXApiKey) = WebSearchParsers.buildImageSearchRequest(
                json = json,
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
            Result.success(WebSearchParsers.parseImageSearchResponse(json, config, mode, cleanedQuery, raw))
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
            val (url, bodyJson, useXApiKey) = WebSearchParsers.buildFetchRequest(json, config, cleanedUrl)
            val headers = buildHeaders(config, defaultUserAgent, useXApiKey)
            val request = Request.Builder()
                .url(url)
                .headers(headers)
                .post(bodyJson.toRequestBody(ProtocolJson.JSON_MEDIA_TYPE))
                .build()
            val raw = executePost(request)
            Result.success(WebSearchParsers.parseFetchResponse(json, config, cleanedUrl, raw))
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            Result.failure(e)
        }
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

    companion object {
        const val MAX_SEARCH_SNIPPET_CHARS = 800
        const val MAX_IMAGE_SEARCH_SNIPPET_CHARS = 300
        const val MAX_SEARCH_CONTENT_CHARS = 2_000
        const val MAX_FETCH_CONTENT_CHARS = 12_000
        const val IMAGE_SEARCH_TYPE_T2I = "text_to_image"
        const val IMAGE_SEARCH_TYPE_I2I = "image_to_image"

        internal fun joinBaseAndPath(baseUrl: String, path: String): String =
            WebSearchParsers.joinBaseAndPath(baseUrl, path)

        internal fun deepSeekEndpoint(baseUrl: String, path: String): String =
            WebSearchParsers.deepSeekEndpoint(baseUrl, path)

        fun formatSearchForModel(response: WebSearchResponse): String =
            WebSearchParsers.formatSearchForModel(response)

        fun formatImageSearchForModel(response: WebImageSearchResponse): String =
            WebSearchParsers.formatImageSearchForModel(response)

        fun formatFetchForModel(response: WebFetchResponse): String =
            WebSearchParsers.formatFetchForModel(response)
    }
}
