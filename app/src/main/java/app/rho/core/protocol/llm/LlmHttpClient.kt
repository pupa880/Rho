package app.rho.core.protocol.llm

import app.rho.core.model.AppSettings
import app.rho.core.model.ProviderConfig
import okhttp3.Headers
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

object UrlNormalizer {
    private val VERSION_SEGMENT_RE = Regex("""/v\d+(?:beta\d*|alpha\d*|rc\d*)?(?:/|$)""", RegexOption.IGNORE_CASE)

    /**
     * Normalizes a provider base URL and appends [endpointPath] (e.g. "chat/completions", "responses", "models").
     *
     * Rules:
     * - If [baseUrl] ends with `#`, strip `#` and treat the URL as exact (only append path if not already complete).
     * - Otherwise strip trailing slashes; preserve any `?query` suffix; if the URL path has no version segment
     *   like `/v1`, `/v1beta`, `/v4`, automatically append `/v1`.
     */
    fun buildEndpointUrl(baseUrl: String, endpointPath: String): String {
        val raw = baseUrl.trim()
        require(raw.isNotEmpty()) { "Base URL 不能为空" }

        val cleanEndpoint = endpointPath.trimStart('/')
        if (raw.endsWith("#")) {
            val exact = raw.dropLast(1).trimEnd('/')
            return if (exact.endsWith("/$cleanEndpoint")) exact else "$exact/$cleanEndpoint"
        }

        val queryIdx = raw.indexOf('?')
        val baseWithoutQuery = if (queryIdx >= 0) raw.substring(0, queryIdx) else raw
        val querySuffix = if (queryIdx >= 0) raw.substring(queryIdx) else ""

        val normalized = baseWithoutQuery.trimEnd('/')
        val pathStart = normalized.indexOf('/', startIndex = normalized.indexOf("://").let { if (it >= 0) it + 3 else 0 })
        val path = if (pathStart >= 0) normalized.substring(pathStart) else ""

        val hasVersionSegment = VERSION_SEGMENT_RE.containsMatchIn(path)
        val hasKnownEndpoint = path.endsWith("/$cleanEndpoint")
        if (hasKnownEndpoint) return "$normalized$querySuffix"

        val rootWithVersion = when {
            path.isEmpty() || path == "/" -> "$normalized/v1"
            hasVersionSegment -> normalized
            else -> "$normalized/v1"
        }
        return "$rootWithVersion/$cleanEndpoint$querySuffix"
    }
}

object HeaderBuilder {
    /**
     * Builds final HTTP headers for a provider request.
     * Precedence (highest wins): provider.customHeaders > default Authorization/Content-Type/Accept/Firefox UA.
     */
    fun build(
        provider: ProviderConfig,
        defaultUserAgent: String = AppSettings.DEFAULT_FIREFOX_USER_AGENT,
        acceptEventStream: Boolean = false,
    ): Headers {
        // Case-insensitive map keyed by lowercase header name to preserve user casing.
        val merged = linkedMapOf<String, Pair<String, String>>()

        fun putDefault(name: String, value: String) {
            if (value.isNotBlank()) {
                merged[name.lowercase()] = name to value
            }
        }

        if (provider.useDefaultUserAgent && defaultUserAgent.isNotBlank()) {
            putDefault("User-Agent", defaultUserAgent)
        }
        if (provider.apiKey.isNotBlank()) {
            putDefault("Authorization", "Bearer ${provider.apiKey.trim()}")
        }
        putDefault("Accept", if (acceptEventStream) "text/event-stream" else "application/json")
        if (acceptEventStream) {
            putDefault("Content-Type", "application/json")
        }

        // User-supplied headers override defaults cleanly (case-insensitive match).
        provider.customHeaders.forEach { (rawKey, rawValue) ->
            val key = rawKey.trim()
            if (key.isNotEmpty()) {
                merged[key.lowercase()] = key to rawValue.trim()
            }
        }

        return Headers.Builder().apply {
            merged.values.forEach { (k, v) -> add(k, v) }
        }.build()
    }
}

object LlmHttpClientFactory {
    fun create(): OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        // SSE streaming responses may pause while reasoning models think.
        .readTimeout(0, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    /**
     * Derives a non-streaming client with bounded read/call timeouts so metadata fetches and tool calls never hang forever.
     */
    fun createStandard(base: OkHttpClient = create()): OkHttpClient = base.newBuilder()
        .readTimeout(30, TimeUnit.SECONDS)
        .callTimeout(45, TimeUnit.SECONDS)
        .build()
}
