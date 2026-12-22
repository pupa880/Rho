package app.rho.core.protocol

import app.rho.core.model.AppSettings
import app.rho.core.model.CapabilitySource
import app.rho.core.model.CoreJson
import app.rho.core.model.Modality
import app.rho.core.model.ModelCapabilities
import app.rho.core.model.ModelConfig
import app.rho.core.model.ProviderConfig
import app.rho.core.model.asArrayOrNull
import app.rho.core.model.asObjectOrNull
import app.rho.core.model.asPrimitiveOrNull
import app.rho.core.model.bool
import app.rho.core.model.int
import app.rho.core.model.parseModalitiesFromStrings
import app.rho.core.model.str
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

data class DiscoveredModel(
    val id: String,
    val displayName: String? = null,
    val upstreamCapabilities: ModelCapabilities? = null,
) {
    /**
     * Converts to [ModelConfig] using priority: upstream extended fields > registry fallback > default text-only.
     */
    fun toModelConfig(registryLookup: (String) -> ModelCapabilities?): ModelConfig {
        val upstream = upstreamCapabilities
        val fromRegistry = registryLookup(id)
        return when {
            upstream != null -> ModelConfig(
                id = id,
                displayName = displayName,
                capabilities = upstream.mergeMissingFrom(fromRegistry),
                capabilitySource = CapabilitySource.UPSTREAM,
            )

            fromRegistry != null -> ModelConfig(
                id = id,
                displayName = displayName,
                capabilities = fromRegistry,
                capabilitySource = CapabilitySource.REGISTRY,
            )

            else -> ModelConfig(
                id = id,
                displayName = displayName,
                capabilities = ModelCapabilities(),
                capabilitySource = CapabilitySource.MANUAL,
            )
        }
    }

    private fun ModelCapabilities.mergeMissingFrom(fallback: ModelCapabilities?): ModelCapabilities {
        if (fallback == null) return this
        val useFallbackEfforts = reasoningEfforts.isEmpty() && !supportsReasoningToggle
        val mergedModalities = if (inputModalities == setOf(Modality.TEXT) && fallback.inputModalities.size > 1) {
            fallback.inputModalities
        } else {
            inputModalities
        }
        return copy(
            inputModalities = mergedModalities,
            supportsReasoning = supportsReasoning || fallback.supportsReasoning,
            reasoningEfforts = if (useFallbackEfforts) fallback.reasoningEfforts else reasoningEfforts,
            supportsReasoningToggle = if (useFallbackEfforts) fallback.supportsReasoningToggle else supportsReasoningToggle,
            contextWindow = contextWindow ?: fallback.contextWindow,
            maxOutputTokens = maxOutputTokens ?: fallback.maxOutputTokens,
            supportsTools = supportsTools ?: fallback.supportsTools,
        )
    }
}

class ModelsFetcher(
    private val httpClient: OkHttpClient,
    private val json: Json = CoreJson.Default,
) {
    suspend fun fetchModels(
        provider: ProviderConfig,
        defaultUserAgent: String = AppSettings.DEFAULT_FIREFOX_USER_AGENT,
    ): Result<List<DiscoveredModel>> = withContext(Dispatchers.IO) {
        try {
            val url = UrlNormalizer.buildEndpointUrl(provider.baseUrl, "models")
            val headers = HeaderBuilder.build(
                provider = provider,
                defaultUserAgent = defaultUserAgent,
                acceptEventStream = false,
            )
            val request = Request.Builder().url(url).headers(headers).get().build()
            val call = httpClient.newCall(request)
            ProtocolJson.executeCancellable(call) { response ->
                val body = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    error("拉取模型失败（HTTP ${response.code}）：${body.take(200)}")
                }
                Result.success(parseModelsResponse(body))
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    internal fun parseModelsResponse(body: String): List<DiscoveredModel> {
        val root = CoreJson.parseObjectOrNull(body, json) ?: return emptyList()
        val dataArray = root["data"].asArrayOrNull() ?: return emptyList()
        return dataArray.mapNotNull { elem ->
            val obj = elem.asObjectOrNull() ?: return@mapNotNull null
            val id = obj.str("id")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val name = obj.str("name")?.takeIf { it.isNotBlank() && it != id }
            DiscoveredModel(
                id = id,
                displayName = name,
                upstreamCapabilities = parseUpstreamCapabilities(obj),
            )
        }.distinctBy { it.id }.sortedBy { it.id.lowercase() }
    }

    private fun parseUpstreamCapabilities(obj: JsonObject): ModelCapabilities? {
        var foundAny = false
        val modalities = linkedSetOf(Modality.TEXT)
        var supportsReasoning = false
        val reasoningEfforts = LinkedHashSet<String>()
        var supportsReasoningToggle = false
        var contextWindow: Int? = null
        var maxOutputTokens: Int? = null
        var supportsTools: Boolean? = null

        // OpenRouter & compatible extension: architecture.input_modalities
        obj["architecture"].asObjectOrNull()?.let { arch ->
            arch["input_modalities"].asArrayOrNull()?.let { modsArray ->
                foundAny = true
                modalities.addAll(parseModalitiesFromStrings(modsArray))
            }
        }

        // OpenRouter supported_parameters hint (e.g. ["temperature", "reasoning", "tools"]).
        // An empty list provides no signal and must not block fallback to models.dev metadata.
        obj["supported_parameters"].asArrayOrNull()?.takeIf { it.isNotEmpty() }?.let { params ->
            if (params.any { it.asPrimitiveOrNull()?.contentOrNull?.equals("reasoning", ignoreCase = true) == true }) {
                foundAny = true
                supportsReasoning = true
            }
            foundAny = true
            supportsTools = params.any { it.asPrimitiveOrNull()?.contentOrNull?.equals("tools", ignoreCase = true) == true }
        }

        // OpenRouter reasoning metadata object: { supported_efforts, mandatory, default_effort }
        obj["reasoning"].asObjectOrNull()?.let { reasoningObj ->
            foundAny = true
            supportsReasoning = true
            reasoningObj["supported_efforts"].asArrayOrNull()?.forEach { elem ->
                val normalized = elem.asPrimitiveOrNull()?.contentOrNull?.trim()?.lowercase()
                if (!normalized.isNullOrEmpty() && normalized != "default") {
                    reasoningEfforts.add(normalized)
                }
            }
            if (reasoningObj.bool("mandatory") == false) {
                supportsReasoningToggle = true
            }
        }

        // OpenRouter top_provider & root context length fields
        val rootCtx = obj.int("context_length") ?: obj.int("max_context_length")
        if (rootCtx != null) {
            foundAny = true
            contextWindow = rootCtx
        }

        obj["top_provider"].asObjectOrNull()?.let { tp ->
            tp.int("context_length")?.let {
                foundAny = true
                if (contextWindow == null) contextWindow = it
            }
            tp.int("max_completion_tokens")?.let {
                foundAny = true
                maxOutputTokens = it
            }
        }

        // Generic boolean hints used by some relays
        obj.bool("supports_vision")?.let {
            foundAny = true
            if (it) modalities.add(Modality.IMAGE)
        }
        obj.bool("supports_reasoning")?.let {
            foundAny = true
            supportsReasoning = it
        }
        obj.bool("supports_tools")?.let {
            foundAny = true
            supportsTools = it
        }

        return if (foundAny) {
            ModelCapabilities(
                inputModalities = modalities,
                supportsReasoning = supportsReasoning,
                reasoningEfforts = reasoningEfforts.toList(),
                supportsReasoningToggle = supportsReasoningToggle,
                contextWindow = contextWindow,
                maxOutputTokens = maxOutputTokens,
                supportsTools = supportsTools,
            )
        } else {
            null
        }
    }
}
