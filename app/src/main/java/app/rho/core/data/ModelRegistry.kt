package app.rho.core.data

import app.rho.core.model.CapabilitySource
import app.rho.core.model.CoreJson
import app.rho.core.model.Modality
import app.rho.core.model.ModelCapabilities
import app.rho.core.model.ModelPricing
import app.rho.core.model.UsageCurrency
import app.rho.core.model.asArrayOrNull
import app.rho.core.model.asObjectOrNull
import app.rho.core.model.asPrimitiveOrNull
import app.rho.core.model.bool
import app.rho.core.model.int
import app.rho.core.model.parseModalitiesFromStrings
import app.rho.core.model.str
import app.rho.core.model.writeTextAtomically
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.net.URI

@Serializable
private data class RegistryCacheFile(
    val schemaVersion: Int = 1,
    val updatedAt: Long = 0L,
    val entries: Map<String, ModelCapabilities> = emptyMap(),
    val providerEntries: Map<String, Map<String, ModelCapabilities>> = emptyMap(),
    val pricingEntries: Map<String, ModelPricing> = emptyMap(),
    val providerPricingEntries: Map<String, Map<String, ModelPricing>> = emptyMap(),
    val providerHosts: Map<String, String> = emptyMap(),
)

internal data class ParsedModelsDev(
    val entries: Map<String, ModelCapabilities>,
    val providerEntries: Map<String, Map<String, ModelCapabilities>>,
    val pricingEntries: Map<String, ModelPricing> = emptyMap(),
    val providerPricingEntries: Map<String, Map<String, ModelPricing>> = emptyMap(),
    val providerHosts: Map<String, String>,
)

/**
 * Resolves default [ModelCapabilities] from an open-source `models.dev` JSON snapshot/cache
 * with a small built-in fallback table for offline first launches.
 *
 * When [providerBaseUrl] or [providerName] is supplied, matches against that provider's own
 * entries first (since the same model ID can have different `reasoning_options` across hosts).
 */
class ModelRegistry(
    private val cacheFile: File? = null,
    private val httpClient: OkHttpClient? = null,
    private val json: Json = CoreJson.Default,
    deferCache: Boolean = false,
) {
    private val cacheLock = Any()

    @Volatile
    private var cache = if (deferCache) RegistryCacheFile() else loadCache()
    private val loaded = MutableStateFlow(!deferCache)
    val cacheReady = loaded.asStateFlow()

    /** Only called by initialization / pricing workers. Lookups never wait for disk. */
    internal fun ensureCacheLoaded() {
        if (loaded.value) return
        synchronized(cacheLock) {
            if (loaded.value) return
            cache = loadCache()
            loaded.value = true
        }
    }

    fun needsAutoRefresh(
        nowMs: Long = System.currentTimeMillis(),
        maxAgeMs: Long = AUTO_REFRESH_INTERVAL_MS,
    ): Boolean {
        val current = cache
        if (current.entries.isEmpty()) return true
        if (current.schemaVersion < CURRENT_SCHEMA_VERSION) return true
        return current.updatedAt <= 0L || nowMs - current.updatedAt >= maxAgeMs
    }

    fun lookup(
        modelId: String,
        providerBaseUrl: String? = null,
        providerName: String? = null,
    ): ModelCapabilities? {
        val candidates = normalizeCandidates(modelId)
        val providerKey = resolveProviderKey(providerBaseUrl, providerName)
        if (providerKey != null) {
            val scoped = cache.providerEntries[providerKey]
            if (scoped != null) {
                for (candidate in candidates) {
                    scoped[candidate]?.let { return fillMissingToolSupport(it, candidate) }
                }
            }
        }
        for (candidate in candidates) {
            cache.entries[candidate]?.let { return fillMissingToolSupport(it, candidate) }
            BUILT_IN_SNAPSHOT[candidate]?.let { return it }
        }
        return null
    }

    private fun fillMissingToolSupport(
        caps: ModelCapabilities,
        candidate: String,
    ): ModelCapabilities {
        if (caps.supportsTools != null) return caps
        val fallbackTools = BUILT_IN_SNAPSHOT[candidate]?.supportsTools ?: return caps
        return caps.copy(supportsTools = fallbackTools)
    }

    fun lookupPricing(
        modelId: String,
        providerBaseUrl: String? = null,
        providerName: String? = null,
    ): ModelPricing? {
        val candidates = normalizeCandidates(modelId)
        val providerKey = resolveProviderKey(providerBaseUrl, providerName)
        if (providerKey != null) {
            val scoped = cache.providerPricingEntries[providerKey]
            if (scoped != null) {
                for (candidate in candidates) {
                    scoped[candidate]?.let { return it }
                }
            }
        }
        for (candidate in candidates) {
            cache.pricingEntries[candidate]?.let { return it }
        }
        return null
    }

    suspend fun refreshFromModelsDev(
        url: String = MODELS_DEV_API_URL,
        userAgent: String? = null,
    ): Result<Int> = withContext(Dispatchers.IO) {
        val client = httpClient ?: return@withContext Result.failure(IllegalStateException("HttpClient 未初始化"))
        try {
            val reqBuilder = Request.Builder().url(url).get()
            if (!userAgent.isNullOrBlank()) {
                reqBuilder.header("User-Agent", userAgent)
            }
            val call = client.newCall(reqBuilder.build())
            val handle = currentCoroutineContext().job.invokeOnCompletion { cause ->
                if (cause != null) {
                    try {
                        call.cancel()
                    } catch (_: Throwable) {
                    }
                }
            }
            try {
                call.execute().use { resp ->
                    if (!resp.isSuccessful) {
                        error("拉取 models.dev 失败（HTTP ${resp.code}）")
                    }
                    val raw = resp.body.string()
                    val parsed = parseModelsDevData(raw)
                    if (parsed.entries.isEmpty()) error("models.dev 返回内容为空或格式无法解析")
                    val updated = RegistryCacheFile(
                        schemaVersion = CURRENT_SCHEMA_VERSION,
                        updatedAt = System.currentTimeMillis(),
                        entries = parsed.entries,
                        providerEntries = parsed.providerEntries,
                        pricingEntries = parsed.pricingEntries,
                        providerPricingEntries = parsed.providerPricingEntries,
                        providerHosts = parsed.providerHosts,
                    )
                    synchronized(cacheLock) {
                        cache = updated
                        loaded.value = true
                        saveCache(updated)
                    }
                    Result.success(parsed.entries.size)
                }
            } finally {
                handle.dispose()
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    internal fun parseModelsDevJson(raw: String): Map<String, ModelCapabilities> =
        parseModelsDevData(raw).entries

    internal fun parseModelsDevData(raw: String): ParsedModelsDev {
        val root = CoreJson.parseObjectOrNull(raw, json)
            ?: return ParsedModelsDev(emptyMap(), emptyMap(), emptyMap(), emptyMap(), emptyMap())
        val globalEntries = LinkedHashMap<String, ModelCapabilities>()
        val providerEntries = LinkedHashMap<String, Map<String, ModelCapabilities>>()
        val globalPricing = LinkedHashMap<String, ModelPricing>()
        val providerPricing = LinkedHashMap<String, Map<String, ModelPricing>>()
        val providerHosts = LinkedHashMap<String, String>()

        // Populate canonical first-party providers first so global fallback prefers official specs.
        val sortedProviders = root.entries.sortedBy { (key, _) ->
            val k = key.lowercase().trim()
            val idx = CANONICAL_PROVIDER_PRIORITY.indexOf(k)
            if (idx >= 0) idx else CANONICAL_PROVIDER_PRIORITY.size
        }

        for ((rawProviderKey, providerValue) in sortedProviders) {
            val providerObj = providerValue.asObjectOrNull() ?: continue
            val providerKey = rawProviderKey.lowercase().trim()
            if (providerKey.isEmpty()) continue

            providerObj.str("api")?.let { apiUrl ->
                extractHost(apiUrl)?.let { host ->
                    providerHosts.putIfAbsent(host, providerKey)
                }
            }

            val modelsObj = providerObj["models"].asObjectOrNull() ?: continue
            val scoped = LinkedHashMap<String, ModelCapabilities>()
            val scopedPricing = LinkedHashMap<String, ModelPricing>()
            for ((modelKey, modelValue) in modelsObj) {
                val modelObj = modelValue.asObjectOrNull() ?: continue
                val caps = parseSingleModel(modelObj) ?: continue
                val pricing = parseModelPricing(modelObj)

                val normalized = modelKey.lowercase().trim()
                scoped.putIfAbsent(normalized, caps)
                globalEntries.putIfAbsent(normalized, caps)
                if (pricing != null) {
                    scopedPricing.putIfAbsent(normalized, pricing)
                    globalPricing.putIfAbsent(normalized, pricing)
                }

                val shortId = normalized.substringAfterLast('/')
                if (shortId.isNotBlank()) {
                    scoped.putIfAbsent(shortId, caps)
                    globalEntries.putIfAbsent(shortId, caps)
                    if (pricing != null) {
                        scopedPricing.putIfAbsent(shortId, pricing)
                        globalPricing.putIfAbsent(shortId, pricing)
                    }
                }

                modelObj.str("id")?.lowercase()?.trim()?.let { explicitId ->
                    scoped.putIfAbsent(explicitId, caps)
                    globalEntries.putIfAbsent(explicitId, caps)
                    if (pricing != null) {
                        scopedPricing.putIfAbsent(explicitId, pricing)
                        globalPricing.putIfAbsent(explicitId, pricing)
                    }
                    val explicitShort = explicitId.substringAfterLast('/')
                    if (explicitShort.isNotBlank()) {
                        scoped.putIfAbsent(explicitShort, caps)
                        globalEntries.putIfAbsent(explicitShort, caps)
                        if (pricing != null) {
                            scopedPricing.putIfAbsent(explicitShort, pricing)
                            globalPricing.putIfAbsent(explicitShort, pricing)
                        }
                    }
                }
            }
            if (scoped.isNotEmpty()) {
                providerEntries[providerKey] = scoped
            }
            if (scopedPricing.isNotEmpty()) {
                providerPricing[providerKey] = scopedPricing
            }
        }
        return ParsedModelsDev(
            entries = globalEntries,
            providerEntries = providerEntries,
            pricingEntries = globalPricing,
            providerPricingEntries = providerPricing,
            providerHosts = providerHosts,
        )
    }

    internal fun resolveProviderKey(baseUrl: String?, providerName: String?): String? {
        val host = extractHost(baseUrl)
        if (host != null) {
            cache.providerHosts[host]?.let { return it }
            BUILT_IN_HOST_ALIASES[host]?.let { alias ->
                if (alias in cache.providerEntries) return alias
            }
        }
        val name = providerName?.trim()?.lowercase().orEmpty()
        if (name.isNotEmpty()) {
            if (name in cache.providerEntries) return name
            for ((hint, targetKey) in BUILT_IN_NAME_ALIASES) {
                if (name.contains(hint) && targetKey in cache.providerEntries) return targetKey
            }
        }
        // When cache isn't loaded yet, still expose the built-in host alias as a hint.
        if (host != null) {
            BUILT_IN_HOST_ALIASES[host]?.let { return it }
        }
        return null
    }

    private fun extractHost(rawUrl: String?): String? {
        val cleaned = rawUrl?.trim()?.removeSuffix("#")?.takeIf { it.isNotEmpty() } ?: return null
        val withScheme = if ("://" in cleaned) cleaned else "https://$cleaned"
        return runCatching {
            URI(withScheme).host?.lowercase()?.removePrefix("www.")?.takeIf { it.isNotBlank() }
        }.getOrNull()
    }

    private fun parseModelPricing(obj: JsonObject): ModelPricing? {
        val costObj = obj["cost"].asObjectOrNull() ?: return null
        val input = costObj["input"].asPrimitiveOrNull()?.doubleOrNull ?: return null
        val output = costObj["output"].asPrimitiveOrNull()?.doubleOrNull ?: return null
        val cacheRead = costObj["cache_read"].asPrimitiveOrNull()?.doubleOrNull
        val cacheWrite = costObj["cache_write"].asPrimitiveOrNull()?.doubleOrNull
        val pricing = ModelPricing(
            inputPerMillion = input.coerceAtLeast(0.0),
            outputPerMillion = output.coerceAtLeast(0.0),
            cacheReadPerMillion = cacheRead?.coerceAtLeast(0.0),
            cacheWritePerMillion = cacheWrite?.coerceAtLeast(0.0),
            currency = UsageCurrency.USD,
            source = CapabilitySource.REGISTRY,
        )
        return pricing.takeIf { it.hasAnyRate }
    }

    private fun parseSingleModel(obj: JsonObject): ModelCapabilities? {
        val modalitiesObj = obj["modalities"].asObjectOrNull()
        val inputArray = modalitiesObj?.get("input").asArrayOrNull()
        val modalities = when {
            inputArray != null -> parseModalitiesFromStrings(inputArray, includePdfAlias = true)
            obj.bool("attachment") == true -> setOf(Modality.TEXT, Modality.IMAGE)
            else -> setOf(Modality.TEXT)
        }

        val reasoning = obj.bool("reasoning") ?: false
        val toolCall = obj.bool("tool_call")
        val limitObj = obj["limit"].asObjectOrNull()
        val contextWindow = limitObj?.int("context")
        val maxOutput = limitObj?.int("output")

        val efforts = LinkedHashSet<String>()
        var supportsToggle = false
        obj["reasoning_options"].asArrayOrNull()?.forEach { elem ->
            val optObj = elem.asObjectOrNull() ?: return@forEach
            when (optObj.str("type")?.lowercase()) {
                "toggle" -> supportsToggle = true
                "effort" -> {
                    optObj["values"].asArrayOrNull()?.forEach { v ->
                        val normalized = v.asPrimitiveOrNull()?.contentOrNull?.trim()?.lowercase()
                        if (!normalized.isNullOrEmpty() && normalized != "default") {
                            efforts.add(normalized)
                        }
                    }
                }
            }
        }

        return ModelCapabilities(
            inputModalities = modalities,
            supportsReasoning = reasoning || supportsToggle || efforts.isNotEmpty(),
            reasoningEfforts = efforts.toList(),
            supportsReasoningToggle = supportsToggle,
            contextWindow = contextWindow,
            maxOutputTokens = maxOutput,
            supportsTools = toolCall,
        )
    }

    internal fun normalizeCandidates(rawId: String): List<String> {
        val cleaned = rawId.trim().lowercase()
        if (cleaned.isEmpty()) return emptyList()
        val set = LinkedHashSet<String>()
        set.add(cleaned)

        val withoutTag = cleaned.substringBefore(':')
        set.add(withoutTag)

        val withoutPrefix = withoutTag.substringAfterLast('/')
        set.add(withoutPrefix)

        // Strip trailing date suffixes like -20250514, -2025-04-14, or -1214
        val withoutDate = withoutPrefix.replace(DATE_SUFFIX_RE, "")
        set.add(withoutDate)

        // Strip trailing -latest alias
        set.add(withoutDate.removeSuffix("-latest"))

        return set.filter { it.isNotBlank() }
    }

    private fun loadCache(): RegistryCacheFile {
        val file = cacheFile ?: return RegistryCacheFile()
        if (!file.exists()) return RegistryCacheFile()
        return runCatching {
            json.decodeFromString(RegistryCacheFile.serializer(), file.readText())
        }.getOrDefault(RegistryCacheFile())
    }

    private fun saveCache(payload: RegistryCacheFile) {
        val file = cacheFile ?: return
        val content = json.encodeToString(RegistryCacheFile.serializer(), payload)
        writeTextAtomically(file, content)
    }

    companion object {
        const val MODELS_DEV_API_URL = "https://models.dev/api.json"
        private const val CURRENT_SCHEMA_VERSION = 2
        private const val AUTO_REFRESH_INTERVAL_MS = 7L * 24L * 60L * 60L * 1000L

        private val DATE_SUFFIX_RE = Regex("""-(\d{8}|\d{4}-\d{2}-\d{2}|\d{4})$""")

        private val TEXT_ONLY = setOf(Modality.TEXT)
        private val TEXT_IMAGE = setOf(Modality.TEXT, Modality.IMAGE)
        private val STANDARD_EFFORTS = listOf("low", "medium", "high")
        private val DEEPSEEK_EFFORTS = listOf("low", "high", "max")

        private val CANONICAL_PROVIDER_PRIORITY = listOf(
            "openai",
            "anthropic",
            "deepseek",
            "google",
            "openrouter",
            "moonshotai",
            "zhipuai",
            "alibaba",
            "siliconflow",
        )

        private val BUILT_IN_HOST_ALIASES: Map<String, String> = mapOf(
            "api.deepseek.com" to "deepseek",
            "api.openai.com" to "openai",
            "api.anthropic.com" to "anthropic",
            "generativelanguage.googleapis.com" to "google",
            "openrouter.ai" to "openrouter",
            "api.moonshot.cn" to "moonshotai",
            "api.siliconflow.cn" to "siliconflow",
            "open.bigmodel.cn" to "zhipuai",
            "dashscope.aliyuncs.com" to "alibaba",
        )

        private val BUILT_IN_NAME_ALIASES: List<Pair<String, String>> = listOf(
            "deepseek" to "deepseek",
            "openai" to "openai",
            "anthropic" to "anthropic",
            "claude" to "anthropic",
            "gemini" to "google",
            "google" to "google",
            "openrouter" to "openrouter",
            "moonshot" to "moonshotai",
            "kimi" to "moonshotai",
            "siliconflow" to "siliconflow",
            "zhipu" to "zhipuai",
            "智谱" to "zhipuai",
            "qwen" to "alibaba",
            "dashscope" to "alibaba",
            "千问" to "alibaba",
        )

        /** Compact offline defaults for common models until models.dev cache is refreshed. */
        private val BUILT_IN_SNAPSHOT: Map<String, ModelCapabilities> = mapOf(
            // OpenAI
            "gpt-4o" to ModelCapabilities(TEXT_IMAGE, false, emptyList(), false, 128_000, 16_384, true),
            "gpt-4o-mini" to ModelCapabilities(TEXT_IMAGE, false, emptyList(), false, 128_000, 16_384, true),
            "gpt-4.1" to ModelCapabilities(TEXT_IMAGE, false, emptyList(), false, 1_047_576, 32_768, true),
            "gpt-4.1-mini" to ModelCapabilities(TEXT_IMAGE, false, emptyList(), false, 1_047_576, 32_768, true),
            "gpt-5" to ModelCapabilities(TEXT_IMAGE, true, STANDARD_EFFORTS, false, 400_000, 128_000, true),
            "gpt-5-mini" to ModelCapabilities(TEXT_IMAGE, true, STANDARD_EFFORTS, false, 400_000, 128_000, true),
            "o3" to ModelCapabilities(TEXT_IMAGE, true, STANDARD_EFFORTS, false, 200_000, 100_000, true),
            "o3-mini" to ModelCapabilities(TEXT_ONLY, true, STANDARD_EFFORTS, false, 200_000, 100_000, true),
            "o4-mini" to ModelCapabilities(TEXT_IMAGE, true, STANDARD_EFFORTS, false, 200_000, 100_000, true),
            // DeepSeek (official models.dev: toggle + [low, high, max])
            "deepseek-flash" to ModelCapabilities(TEXT_IMAGE, true, DEEPSEEK_EFFORTS, true, 1_000_000, 384_000, true),
            "deepseek-v4.1-flash" to ModelCapabilities(TEXT_IMAGE, true, DEEPSEEK_EFFORTS, true, 1_000_000, 384_000, true),
            "deepseek-v4-flash" to ModelCapabilities(TEXT_IMAGE, true, DEEPSEEK_EFFORTS, true, 1_000_000, 384_000, true),
            "deepseek-v4-pro" to ModelCapabilities(TEXT_IMAGE, true, DEEPSEEK_EFFORTS, true, 1_000_000, 384_000, true),
            "deepseek-v4-flash-vision-exp" to ModelCapabilities(TEXT_IMAGE, true, DEEPSEEK_EFFORTS, true, 1_000_000, 384_000, true),
            "deepseek-chat" to ModelCapabilities(TEXT_ONLY, false, emptyList(), false, 128_000, 8_192, true),
            "deepseek-reasoner" to ModelCapabilities(TEXT_ONLY, true, emptyList(), false, 128_000, 64_000, false),
            "deepseek-r1" to ModelCapabilities(TEXT_ONLY, true, emptyList(), false, 128_000, 32_768, false),
            "deepseek-v3" to ModelCapabilities(TEXT_ONLY, false, emptyList(), false, 128_000, 8_192, true),
            // Anthropic
            "claude-sonnet-4" to ModelCapabilities(TEXT_IMAGE, true, emptyList(), false, 200_000, 64_000, true),
            "claude-sonnet-4-5" to ModelCapabilities(TEXT_IMAGE, true, emptyList(), false, 200_000, 64_000, true),
            "claude-opus-4" to ModelCapabilities(TEXT_IMAGE, true, emptyList(), false, 200_000, 32_000, true),
            "claude-3-7-sonnet" to ModelCapabilities(TEXT_IMAGE, true, emptyList(), false, 200_000, 64_000, true),
            "claude-3-5-sonnet" to ModelCapabilities(TEXT_IMAGE, false, emptyList(), false, 200_000, 8_192, true),
            // Google Gemini
            "gemini-2.5-pro" to ModelCapabilities(TEXT_IMAGE, true, STANDARD_EFFORTS, false, 1_048_576, 65_536, true),
            "gemini-2.5-flash" to ModelCapabilities(TEXT_IMAGE, true, STANDARD_EFFORTS, false, 1_048_576, 65_536, true),
            "gemini-2.0-flash" to ModelCapabilities(TEXT_IMAGE, false, emptyList(), false, 1_048_576, 8_192, true),
            // Chinese official providers
            "kimi-k2" to ModelCapabilities(TEXT_ONLY, false, emptyList(), false, 131_072, 16_384, true),
            "glm-4.5" to ModelCapabilities(TEXT_ONLY, true, emptyList(), false, 131_072, 98_304, true),
            "glm-4v" to ModelCapabilities(TEXT_IMAGE, false, emptyList(), false, 8_192, 4_096, false),
            "qwen3-235b-a22b" to ModelCapabilities(TEXT_ONLY, true, emptyList(), false, 131_072, 16_384, true),
        )
    }
}
