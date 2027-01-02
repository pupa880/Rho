package app.rho.core.model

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

data class ModelTestResult(
    val modelId: String,
    val replyPreview: String,
    val durationMs: Long,
    val usage: TokenUsage? = null,
    val fellBackToStateless: Boolean = false,
)

data class InjectedSystemPromptSection(
    val id: String,
    val title: String,
    val sourceHint: String,
    val enabled: Boolean,
    val content: String,
    val locked: Boolean = false,
)
