package app.rho.core.model

import kotlinx.serialization.Serializable
import java.util.UUID

@Serializable
enum class LlmProtocolType {
    OPENAI_CHAT,
    OPENAI_RESPONSES,
}

@Serializable
enum class Modality {
    TEXT,
    IMAGE,
    AUDIO,
    FILE,
}

@Serializable
enum class CapabilitySource {
    /** Parsed from upstream /models extended fields (e.g. OpenRouter). */
    UPSTREAM,

    /** Filled from open-source model registry (e.g. models.dev snapshot/cache). */
    REGISTRY,

    /** Manually configured by the user; never overwritten on metadata refresh. */
    MANUAL,
}

@Serializable
enum class ReasoningEffort(val apiValue: String?) {
    AUTO(null),
    NONE("none"),
    LOW("low"),
    MEDIUM("medium"),
    HIGH("high"),
    MAX("xhigh"),
}

@Serializable
data class ModelCapabilities(
    val inputModalities: Set<Modality> = setOf(Modality.TEXT),
    val supportsReasoning: Boolean = false,
    /** Available effort values (e.g. ["low", "medium", "high"]). Empty if non-tunable. */
    val reasoningEfforts: List<String> = emptyList(),
    val contextWindow: Int? = null,
    val maxOutputTokens: Int? = null,
) {
    val supportsVision: Boolean
        get() = Modality.IMAGE in inputModalities

    val supportsEffortControl: Boolean
        get() = reasoningEfforts.isNotEmpty()
}

@Serializable
data class ModelConfig(
    val id: String,
    val displayName: String? = null,
    val capabilities: ModelCapabilities = ModelCapabilities(),
    val capabilitySource: CapabilitySource = CapabilitySource.MANUAL,
) {
    val effectiveName: String
        get() = displayName?.takeIf { it.isNotBlank() } ?: id
}

@Serializable
data class ProviderConfig(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val protocol: LlmProtocolType,
    val baseUrl: String,
    val apiKey: String = "",
    val customHeaders: Map<String, String> = emptyMap(),
    val useDefaultUserAgent: Boolean = true,
    val enabled: Boolean = true,
    /** Only applies to OPENAI_RESPONSES. Sends previous_response_id when true, auto-falling back if rejected. */
    val statefulResponses: Boolean = true,
    val models: List<ModelConfig> = emptyList(),
    val createdAt: Long = System.currentTimeMillis(),
)

/**
 * Lightweight preset for common official providers so users don't need to memorize base URLs.
 * Users still enter their own API key and pick/add models manually.
 */
data class ProviderPreset(
    val key: String,
    val name: String,
    val protocol: LlmProtocolType,
    val baseUrl: String,
    val hint: String = "",
) {
    fun toProviderConfig(apiKey: String = ""): ProviderConfig = ProviderConfig(
        name = name,
        protocol = protocol,
        baseUrl = baseUrl,
        apiKey = apiKey,
        statefulResponses = protocol == LlmProtocolType.OPENAI_RESPONSES,
    )
}

object BuiltInProviderPresets {
    val ALL: List<ProviderPreset> = listOf(
        ProviderPreset(
            key = "deepseek",
            name = "DeepSeek",
            protocol = LlmProtocolType.OPENAI_CHAT,
            baseUrl = "https://api.deepseek.com",
            hint = "OpenAI Chat 兼容接口",
        ),
        ProviderPreset(
            key = "openai",
            name = "OpenAI",
            protocol = LlmProtocolType.OPENAI_RESPONSES,
            baseUrl = "https://api.openai.com/v1",
            hint = "默认使用 Responses API（有状态）",
        ),
        ProviderPreset(
            key = "openrouter",
            name = "OpenRouter",
            protocol = LlmProtocolType.OPENAI_CHAT,
            baseUrl = "https://openrouter.ai/api/v1",
            hint = "自动返回模型视觉与上下文信息",
        ),
        ProviderPreset(
            key = "gemini",
            name = "Google Gemini",
            protocol = LlmProtocolType.OPENAI_CHAT,
            baseUrl = "https://generativelanguage.googleapis.com/v1beta/openai",
            hint = "Gemini OpenAI 兼容接口",
        ),
        ProviderPreset(
            key = "siliconflow",
            name = "SiliconFlow",
            protocol = LlmProtocolType.OPENAI_CHAT,
            baseUrl = "https://api.siliconflow.cn/v1",
        ),
        ProviderPreset(
            key = "moonshot",
            name = "Moonshot (Kimi)",
            protocol = LlmProtocolType.OPENAI_CHAT,
            baseUrl = "https://api.moonshot.cn/v1",
        ),
        ProviderPreset(
            key = "zhipu",
            name = "智谱 GLM",
            protocol = LlmProtocolType.OPENAI_CHAT,
            baseUrl = "https://open.bigmodel.cn/api/paas/v4",
        ),
        ProviderPreset(
            key = "qwen",
            name = "通义千问 (DashScope)",
            protocol = LlmProtocolType.OPENAI_CHAT,
            baseUrl = "https://dashscope.aliyuncs.com/compatible-mode/v1",
        ),
    )
}
