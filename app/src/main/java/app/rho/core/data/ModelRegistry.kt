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

@Serializable
private data class RegistryCacheFile(
    val updatedAt: Long = 0L,
    val entries: Map<String, ModelCapabilities> = emptyMap(),
)

/**
 * Resolves default [ModelCapabilities] from an open-source `models.dev` JSON snapshot/cache
 * with a small built-in fallback table for offline first launches.
 */
class ModelRegistry(
    private val cacheFile: File? = null,
    private val httpClient: OkHttpClient? = null,
    private val json: Json = OpenAiChatAdapter.DefaultJson,
) {
    @Volatile
    private var cachedEntries: Map<String, ModelCapabilities> = loadCache()

    fun lookup(modelId: String): ModelCapabilities? {
        val candidates = normalizeCandidates(modelId)
        for (candidate in candidates) {
            cachedEntries[candidate]?.let { return it }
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
                val parsed = parseModelsDevJson(raw)
                if (parsed.isEmpty()) error("models.dev 返回内容为空或格式无法解析")
                cachedEntries = parsed
                saveCache(parsed)
                parsed.size
            }
        }
    }

    internal fun parseModelsDevJson(raw: String): Map<String, ModelCapabilities> {
        val root = json.parseToJsonElement(raw).jsonObject
        val result = LinkedHashMap<String, ModelCapabilities>()

        for ((_, providerValue) in root) {
            val providerObj = providerValue as? JsonObject ?: continue
            val modelsObj = providerObj["models"] as? JsonObject ?: continue
            for ((modelKey, modelValue) in modelsObj) {
                val modelObj = modelValue as? JsonObject ?: continue
                val caps = parseSingleModel(modelObj) ?: continue
                val normalized = modelKey.lowercase().trim()
                result.putIfAbsent(normalized, caps)
                val shortId = normalized.substringAfterLast('/')
                if (shortId.isNotBlank()) {
                    result.putIfAbsent(shortId, caps)
                }
                modelObj["id"]?.jsonPrimitive?.contentOrNull?.lowercase()?.trim()?.let { explicitId ->
                    result.putIfAbsent(explicitId, caps)
                    val explicitShort = explicitId.substringAfterLast('/')
                    if (explicitShort.isNotBlank()) result.putIfAbsent(explicitShort, caps)
                }
            }
        }
        return result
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

        val efforts = ArrayList<String>()
        val reasoningOptions = obj["reasoning_options"] as? JsonObject
        val effortArray = reasoningOptions?.get("effort") as? JsonArray
        effortArray?.forEach { elem ->
            elem.jsonPrimitive.contentOrNull?.let { efforts.add(it) }
        }

        return ModelCapabilities(
            inputModalities = modalities,
            supportsReasoning = reasoning,
            reasoningEfforts = efforts,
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

    private fun loadCache(): Map<String, ModelCapabilities> {
        val file = cacheFile ?: return emptyMap()
        if (!file.exists()) return emptyMap()
        return runCatching {
            json.decodeFromString(RegistryCacheFile.serializer(), file.readText()).entries
        }.getOrDefault(emptyMap())
    }

    private fun saveCache(entries: Map<String, ModelCapabilities>) {
        val file = cacheFile ?: return
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, "${file.name}.tmp")
        val payload = RegistryCacheFile(updatedAt = System.currentTimeMillis(), entries = entries)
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

        /** Compact offline defaults for common models until models.dev cache is refreshed. */
        private val BUILT_IN_SNAPSHOT: Map<String, ModelCapabilities> = mapOf(
            // OpenAI
            "gpt-4o" to ModelCapabilities(TEXT_IMAGE, false, emptyList(), 128_000, 16_384),
            "gpt-4o-mini" to ModelCapabilities(TEXT_IMAGE, false, emptyList(), 128_000, 16_384),
            "gpt-4.1" to ModelCapabilities(TEXT_IMAGE, false, emptyList(), 1_047_576, 32_768),
            "gpt-4.1-mini" to ModelCapabilities(TEXT_IMAGE, false, emptyList(), 1_047_576, 32_768),
            "gpt-5" to ModelCapabilities(TEXT_IMAGE, true, STANDARD_EFFORTS, 400_000, 128_000),
            "gpt-5-mini" to ModelCapabilities(TEXT_IMAGE, true, STANDARD_EFFORTS, 400_000, 128_000),
            "o3" to ModelCapabilities(TEXT_IMAGE, true, STANDARD_EFFORTS, 200_000, 100_000),
            "o3-mini" to ModelCapabilities(TEXT_ONLY, true, STANDARD_EFFORTS, 200_000, 100_000),
            "o4-mini" to ModelCapabilities(TEXT_IMAGE, true, STANDARD_EFFORTS, 200_000, 100_000),
            // DeepSeek
            "deepseek-flash" to ModelCapabilities(TEXT_IMAGE, true, listOf("none", "low", "high", "max"), 1_000_000, 384_000),
            "deepseek-v4.1-flash" to ModelCapabilities(TEXT_IMAGE, true, listOf("none", "low", "high", "max"), 1_000_000, 384_000),
            "deepseek-v4-flash" to ModelCapabilities(TEXT_IMAGE, true, listOf("none", "low", "high", "max"), 1_000_000, 384_000),
            "deepseek-v4-flash-vision-exp" to ModelCapabilities(TEXT_IMAGE, true, listOf("none", "low", "high", "max"), 1_000_000, 384_000),
            "deepseek-chat" to ModelCapabilities(TEXT_ONLY, false, emptyList(), 128_000, 8_192),
            "deepseek-reasoner" to ModelCapabilities(TEXT_ONLY, true, emptyList(), 128_000, 64_000),
            "deepseek-r1" to ModelCapabilities(TEXT_ONLY, true, emptyList(), 128_000, 32_768),
            "deepseek-v3" to ModelCapabilities(TEXT_ONLY, false, emptyList(), 128_000, 8_192),
            // Anthropic
            "claude-sonnet-4" to ModelCapabilities(TEXT_IMAGE, true, emptyList(), 200_000, 64_000),
            "claude-sonnet-4-5" to ModelCapabilities(TEXT_IMAGE, true, emptyList(), 200_000, 64_000),
            "claude-opus-4" to ModelCapabilities(TEXT_IMAGE, true, emptyList(), 200_000, 32_000),
            "claude-3-7-sonnet" to ModelCapabilities(TEXT_IMAGE, true, emptyList(), 200_000, 64_000),
            "claude-3-5-sonnet" to ModelCapabilities(TEXT_IMAGE, false, emptyList(), 200_000, 8_192),
            // Google Gemini
            "gemini-2.5-pro" to ModelCapabilities(TEXT_IMAGE, true, STANDARD_EFFORTS, 1_048_576, 65_536),
            "gemini-2.5-flash" to ModelCapabilities(TEXT_IMAGE, true, STANDARD_EFFORTS, 1_048_576, 65_536),
            "gemini-2.0-flash" to ModelCapabilities(TEXT_IMAGE, false, emptyList(), 1_048_576, 8_192),
            // Chinese official providers
            "kimi-k2" to ModelCapabilities(TEXT_ONLY, false, emptyList(), 131_072, 16_384),
            "glm-4.5" to ModelCapabilities(TEXT_ONLY, true, emptyList(), 131_072, 98_304),
            "glm-4v" to ModelCapabilities(TEXT_IMAGE, false, emptyList(), 8_192, 4_096),
            "qwen3-235b-a22b" to ModelCapabilities(TEXT_ONLY, true, emptyList(), 131_072, 16_384),
        )
    }
}
