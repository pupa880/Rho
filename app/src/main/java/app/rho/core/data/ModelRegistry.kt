package app.rho.core.data

import app.rho.core.model.Modality
import app.rho.core.model.ModelCapabilities
import app.rho.core.protocol.OpenAiChatAdapter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.net.URI

@Serializable
private data class RegistryCacheFile(
    val updatedAt: Long = 0L,
    val entries: Map<String, ModelCapabilities> = emptyMap(),
    val providerEntries: Map<String, Map<String, ModelCapabilities>> = emptyMap(),
    val providerHosts: Map<String, String> = emptyMap(),
)

internal data class ParsedModelsDev(
    val entries: Map<String, ModelCapabilities>,
    val providerEntries: Map<String, Map<String, ModelCapabilities>>,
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
    private val json: Json = OpenAiChatAdapter.DefaultJson,
) {
    @Volatile
    private var cache: RegistryCacheFile = loadCache()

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
                    scoped[candidate]?.let { return it }
                }
            }
        }
        for (candidate in candidates) {
            cache.entries[candidate]?.let { return it }
            BUILT_IN_SNAPSHOT[candidate]?.let { return it }
        }
        return null
    }

    suspend fun refreshFromModelsDev(
        url: String = MODELS_DEV_API_URL,
        userAgent: String? = null,
    ): Result<Int> = withContext(Dispatchers.IO) {
        val client = httpClient ?: return@withContext Result.failure(IllegalStateException("HttpClient 未初始化"))
        runCatching {
            val reqBuilder = Request.Builder().url(url).get()
            if (!userAgent.isNullOrBlank()) {
                reqBuilder.header("User-Agent", userAgent)
            }
            client.newCall(reqBuilder.build()).execute().use { resp ->
                if (!resp.isSuccessful) {
                    error("拉取 models.dev 失败（HTTP ${resp.code}）")
                }
                val raw = resp.body?.string().orEmpty()
                val parsed = parseModelsDevData(raw)
                if (parsed.entries.isEmpty()) error("models.dev 返回内容为空或格式无法解析")
                val updated = RegistryCacheFile(
                    updatedAt = System.currentTimeMillis(),
                    entries = parsed.entries,
                    providerEntries = parsed.providerEntries,
                    providerHosts = parsed.providerHosts,
                )
                cache = updated
                saveCache(updated)
                parsed.entries.size
            }
        }
    }

    internal fun parseModelsDevJson(raw: String): Map<String, ModelCapabilities> =
        parseModelsDevData(raw).entries

    internal fun parseModelsDevData(raw: String): ParsedModelsDev {
        val root = json.parseToJsonElement(raw).jsonObject
        val globalEntries = LinkedHashMap<String, ModelCapabilities>()
        val providerEntries = LinkedHashMap<String, Map<String, ModelCapabilities>>()
        val providerHosts = LinkedHashMap<String, String>()

        // Populate canonical first-party providers first so global fallback prefers official specs.
        val sortedProviders = root.entries.sortedBy { (key, _) ->
            val k = key.lowercase().trim()
            val idx = CANONICAL_PROVIDER_PRIORITY.indexOf(k)
            if (idx >= 0) idx else CANONICAL_PROVIDER_PRIORITY.size
        }

        for ((rawProviderKey, providerValue) in sortedProviders) {
            val providerObj = providerValue as? JsonObject ?: continue
            val providerKey = rawProviderKey.lowercase().trim()
            if (providerKey.isEmpty()) continue

            providerObj["api"]?.jsonPrimitive?.contentOrNull?.let { apiUrl ->
                extractHost(apiUrl)?.let { host ->
                    providerHosts.putIfAbsent(host, providerKey)
                }
            }

            val modelsObj = providerObj["models"] as? JsonObject ?: continue
            val scoped = LinkedHashMap<String, ModelCapabilities>()
            for ((modelKey, modelValue) in modelsObj) {
                val modelObj = modelValue as? JsonObject ?: continue
                val caps = parseSingleModel(modelObj) ?: continue

                val normalized = modelKey.lowercase().trim()
                scoped.putIfAbsent(normalized, caps)
                globalEntries.putIfAbsent(normalized, caps)

                val shortId = normalized.substringAfterLast('/')
                if (shortId.isNotBlank()) {
                    scoped.putIfAbsent(shortId, caps)
                    globalEntries.putIfAbsent(shortId, caps)
                }

                modelObj["id"]?.jsonPrimitive?.contentOrNull?.lowercase()?.trim()?.let { explicitId ->
                    scoped.putIfAbsent(explicitId, caps)
                    globalEntries.putIfAbsent(explicitId, caps)
                    val explicitShort = explicitId.substringAfterLast('/')
                    if (explicitShort.isNotBlank()) {
                        scoped.putIfAbsent(explicitShort, caps)
                        globalEntries.putIfAbsent(explicitShort, caps)
                    }
                }
            }
            if (scoped.isNotEmpty()) {
                providerEntries[providerKey] = scoped
            }
        }
        return ParsedModelsDev(
            entries = globalEntries,
            providerEntries = providerEntries,
            providerHosts = providerHosts,
        )
    }

    internal fun resolveProviderKey(baseUrl: String?, providerName: String?): String? {
        val host = extractHost(baseUrl)
        if (host != null) {
            cache.providerHosts[host]?.let { return it }
            BUILT_IN_HOST_ALIASES[host]?.let { alias ->
                if (alias in cache.providerEntries) return alias
                // Even if cache has provider under another key or isn't loaded yet, return alias only if present.
                return alias
            }
        }
        val name = providerName?.trim()?.lowercase().orEmpty()
        if (name.isNotEmpty()) {
            if (name in cache.providerEntries) return name
            for ((hint, targetKey) in BUILT_IN_NAME_ALIASES) {
                if (name.contains(hint)) return targetKey
            }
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

    private fun parseSingleModel(obj: JsonObject): ModelCapabilities? {
        val modalities = linkedSetOf(Modality.TEXT)
        val modalitiesObj = obj["modalities"] as? JsonObject
        val inputArray = modalitiesObj?.get("input") as? JsonArray
        if (inputArray != null) {
            inputArray.forEach { elem ->
                when (elem.jsonPrimitive.contentOrNull?.lowercase()) {
                    "image" -> modalities.add(Modality.IMAGE)
                    "audio" -> modalities.add(Modality.AUDIO)
                    "pdf", "file" -> modalities.add(Modality.FILE)
                }
            }
        } else if (obj["attachment"]?.jsonPrimitive?.booleanOrNull == true) {
            modalities.add(Modality.IMAGE)
        }

        val reasoning = obj["reasoning"]?.jsonPrimitive?.booleanOrNull ?: false
        val limitObj = obj["limit"] as? JsonObject
        val contextWindow = limitObj?.get("context")?.jsonPrimitive?.intOrNull
        val maxOutput = limitObj?.get("output")?.jsonPrimitive?.intOrNull

        val efforts = LinkedHashSet<String>()
        var supportsToggle = false
        val reasoningOptions = obj["reasoning_options"] as? JsonArray
        reasoningOptions?.forEach { elem ->
            val optObj = elem as? JsonObject ?: return@forEach
            when (optObj["type"]?.jsonPrimitive?.contentOrNull?.lowercase()) {
                "toggle" -> supportsToggle = true
                "effort" -> {
                    val values = optObj["values"] as? JsonArray
                    values?.forEach { v ->
                        val normalized = v.jsonPrimitive.contentOrNull?.trim()?.lowercase()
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
        val withoutDate = withoutPrefix.replace(Regex("""-(\d{8}|\d{4}-\d{2}-\d{2}|\d{4})$"""), "")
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
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, "${file.name}.tmp")
        tmp.writeText(json.encodeToString(RegistryCacheFile.serializer(), payload))
        if (!tmp.renameTo(file)) {
            file.writeText(tmp.readText())
            tmp.delete()
        }
    }

    companion object {
        const val MODELS_DEV_API_URL = "https://models.dev/api.json"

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
            "gpt-4o" to ModelCapabilities(TEXT_IMAGE, false, emptyList(), false, 128_000, 16_384),
            "gpt-4o-mini" to ModelCapabilities(TEXT_IMAGE, false, emptyList(), false, 128_000, 16_384),
            "gpt-4.1" to ModelCapabilities(TEXT_IMAGE, false, emptyList(), false, 1_047_576, 32_768),
            "gpt-4.1-mini" to ModelCapabilities(TEXT_IMAGE, false, emptyList(), false, 1_047_576, 32_768),
            "gpt-5" to ModelCapabilities(TEXT_IMAGE, true, STANDARD_EFFORTS, false, 400_000, 128_000),
            "gpt-5-mini" to ModelCapabilities(TEXT_IMAGE, true, STANDARD_EFFORTS, false, 400_000, 128_000),
            "o3" to ModelCapabilities(TEXT_IMAGE, true, STANDARD_EFFORTS, false, 200_000, 100_000),
            "o3-mini" to ModelCapabilities(TEXT_ONLY, true, STANDARD_EFFORTS, false, 200_000, 100_000),
            "o4-mini" to ModelCapabilities(TEXT_IMAGE, true, STANDARD_EFFORTS, false, 200_000, 100_000),
            // DeepSeek (official models.dev: toggle + [low, high, max])
            "deepseek-flash" to ModelCapabilities(TEXT_IMAGE, true, DEEPSEEK_EFFORTS, true, 1_000_000, 384_000),
            "deepseek-v4.1-flash" to ModelCapabilities(TEXT_IMAGE, true, DEEPSEEK_EFFORTS, true, 1_000_000, 384_000),
            "deepseek-v4-flash" to ModelCapabilities(TEXT_IMAGE, true, DEEPSEEK_EFFORTS, true, 1_000_000, 384_000),
            "deepseek-v4-pro" to ModelCapabilities(TEXT_IMAGE, true, DEEPSEEK_EFFORTS, true, 1_000_000, 384_000),
            "deepseek-v4-flash-vision-exp" to ModelCapabilities(TEXT_IMAGE, true, DEEPSEEK_EFFORTS, true, 1_000_000, 384_000),
            "deepseek-chat" to ModelCapabilities(TEXT_ONLY, false, emptyList(), false, 128_000, 8_192),
            "deepseek-reasoner" to ModelCapabilities(TEXT_ONLY, true, emptyList(), false, 128_000, 64_000),
            "deepseek-r1" to ModelCapabilities(TEXT_ONLY, true, emptyList(), false, 128_000, 32_768),
            "deepseek-v3" to ModelCapabilities(TEXT_ONLY, false, emptyList(), false, 128_000, 8_192),
            // Anthropic
            "claude-sonnet-4" to ModelCapabilities(TEXT_IMAGE, true, emptyList(), false, 200_000, 64_000),
            "claude-sonnet-4-5" to ModelCapabilities(TEXT_IMAGE, true, emptyList(), false, 200_000, 64_000),
            "claude-opus-4" to ModelCapabilities(TEXT_IMAGE, true, emptyList(), false, 200_000, 32_000),
            "claude-3-7-sonnet" to ModelCapabilities(TEXT_IMAGE, true, emptyList(), false, 200_000, 64_000),
            "claude-3-5-sonnet" to ModelCapabilities(TEXT_IMAGE, false, emptyList(), false, 200_000, 8_192),
            // Google Gemini
            "gemini-2.5-pro" to ModelCapabilities(TEXT_IMAGE, true, STANDARD_EFFORTS, false, 1_048_576, 65_536),
            "gemini-2.5-flash" to ModelCapabilities(TEXT_IMAGE, true, STANDARD_EFFORTS, false, 1_048_576, 65_536),
            "gemini-2.0-flash" to ModelCapabilities(TEXT_IMAGE, false, emptyList(), false, 1_048_576, 8_192),
            // Chinese official providers
            "kimi-k2" to ModelCapabilities(TEXT_ONLY, false, emptyList(), false, 131_072, 16_384),
            "glm-4.5" to ModelCapabilities(TEXT_ONLY, true, emptyList(), false, 131_072, 98_304),
            "glm-4v" to ModelCapabilities(TEXT_IMAGE, false, emptyList(), false, 8_192, 4_096),
            "qwen3-235b-a22b" to ModelCapabilities(TEXT_ONLY, true, emptyList(), false, 131_072, 16_384),
        )
    }
}
