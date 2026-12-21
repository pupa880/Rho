package app.rho.core.data

import app.rho.core.model.AppSettings
import app.rho.core.model.ChatMessage
import app.rho.core.model.Conversation
import app.rho.core.model.LlmProtocolType
import app.rho.core.model.MessageRole
import app.rho.core.model.ModelCapabilities
import app.rho.core.model.ModelConfig
import app.rho.core.model.ProviderConfig
import app.rho.core.model.TokenUsage
import app.rho.core.protocol.AttachmentDataUrlResolver
import app.rho.core.protocol.DiscoveredModel
import app.rho.core.protocol.LlmChatRequest
import app.rho.core.protocol.LlmHttpClientFactory
import app.rho.core.protocol.LlmStreamEvent
import app.rho.core.protocol.ModelsFetcher
import app.rho.core.protocol.OpenAiChatAdapter
import app.rho.core.protocol.OpenAiResponsesAdapter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import java.io.File

data class ModelTestResult(
    val modelId: String,
    val replyPreview: String,
    val durationMs: Long,
    val usage: TokenUsage? = null,
    val fellBackToStateless: Boolean = false,
)

/**
 * Central application repository decoupling data persistence, protocol adapters, and metadata lookup from UI.
 */
class RhoRepository(
    dataDir: File,
    private val httpClient: OkHttpClient = LlmHttpClientFactory.create(),
) {
    private val store = JsonStore(dataDir)
    val modelRegistry = ModelRegistry(
        cacheFile = File(dataDir, "models_dev_cache.json"),
        httpClient = httpClient,
    )
    private val modelsFetcher = ModelsFetcher(httpClient)
    private val chatAdapter = OpenAiChatAdapter(httpClient)
    private val responsesAdapter = OpenAiResponsesAdapter(httpClient)

    private val _providers = MutableStateFlow(store.loadProviders())
    val providers: StateFlow<List<ProviderConfig>> = _providers.asStateFlow()

    private val _conversations = MutableStateFlow(
        store.loadConversations()
            .filter { !it.isEmpty }
            .sortedByDescending { it.updatedAt }
    )
    val conversations: StateFlow<List<Conversation>> = _conversations.asStateFlow()

    private val _settings = MutableStateFlow(store.loadSettings())
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    fun upsertProvider(provider: ProviderConfig) {
        val current = _providers.value.toMutableList()
        val idx = current.indexOfFirst { it.id == provider.id }
        if (idx >= 0) current[idx] = provider else current.add(provider)
        _providers.value = current
        store.saveProviders(current)
    }

    fun deleteProvider(providerId: String) {
        val updated = _providers.value.filterNot { it.id == providerId }
        _providers.value = updated
        store.saveProviders(updated)
    }

    fun updateSettings(transform: (AppSettings) -> AppSettings) {
        val updated = transform(_settings.value)
        _settings.value = updated
        store.saveSettings(updated)
    }

    fun upsertConversation(conversation: Conversation, persist: Boolean = true) {
        // Never persist empty placeholder conversations into the history list.
        if (conversation.isEmpty) return
        val withTitle = if (!conversation.isTitleCustom && conversation.title == "新对话") {
            val firstUserText = conversation.activeMessages()
                .firstOrNull { it.role == MessageRole.USER }
                ?.plainText
                ?.trim()
                ?.replace("\n", " ")
            if (!firstUserText.isNullOrEmpty()) {
                conversation.copy(title = firstUserText.take(28))
            } else {
                conversation
            }
        } else {
            conversation
        }
        val current = _conversations.value.toMutableList()
        val idx = current.indexOfFirst { it.id == withTitle.id }
        if (idx >= 0) current[idx] = withTitle else current.add(withTitle)
        val sorted = current.sortedByDescending { it.updatedAt }
        _conversations.value = sorted
        if (persist) {
            store.saveConversations(sorted)
        }
    }

    fun deleteConversation(conversationId: String) {
        val updated = _conversations.value.filterNot { it.id == conversationId }
        _conversations.value = updated
        store.saveConversations(updated)
    }

    fun lookupCapabilities(
        modelId: String,
        providerBaseUrl: String? = null,
        providerName: String? = null,
    ): ModelCapabilities? = modelRegistry.lookup(modelId, providerBaseUrl, providerName)

    suspend fun fetchModels(provider: ProviderConfig): Result<List<DiscoveredModel>> =
        modelsFetcher.fetchModels(provider, _settings.value.defaultUserAgent)

    suspend fun testModel(
        provider: ProviderConfig,
        model: ModelConfig,
        timeoutMs: Long = 30_000L,
    ): Result<ModelTestResult> {
        val adapter = when (provider.protocol) {
            LlmProtocolType.OPENAI_CHAT -> chatAdapter
            LlmProtocolType.OPENAI_RESPONSES -> responsesAdapter
        }
        val request = LlmChatRequest(
            provider = provider,
            model = model,
            messages = listOf(ChatMessage.user("请只回复 OK")),
            defaultUserAgent = _settings.value.defaultUserAgent,
        )
        val startMs = System.currentTimeMillis()
        val textBuilder = StringBuilder()
        val reasoningBuilder = StringBuilder()
        var usage: TokenUsage? = null
        var fellBack = false
        var completed = false
        var errorMessage: String? = null

        return try {
            val finishedInTime = withContext(Dispatchers.IO) {
                withTimeoutOrNull(timeoutMs) {
                    adapter.streamChat(request).collect { event ->
                        when (event) {
                            is LlmStreamEvent.TextDelta -> {
                                if (textBuilder.length < 400) textBuilder.append(event.text)
                            }
                            is LlmStreamEvent.ReasoningDelta -> {
                                if (reasoningBuilder.length < 400) reasoningBuilder.append(event.text)
                            }
                            is LlmStreamEvent.UsageReported -> usage = event.usage
                            is LlmStreamEvent.FallbackToStateless -> fellBack = true
                            is LlmStreamEvent.Completed -> completed = true
                            is LlmStreamEvent.Error -> errorMessage = event.message
                            is LlmStreamEvent.ResponseStarted,
                            is LlmStreamEvent.ToolCallDelta,
                            -> Unit
                        }
                    }
                    true
                } ?: false
            }

            val elapsed = (System.currentTimeMillis() - startMs).coerceAtLeast(1L)
            errorMessage?.let { return Result.failure(IllegalStateException(it)) }

            val replyText = textBuilder.toString().trim()
            val reasoningText = reasoningBuilder.toString().trim()
            if (!finishedInTime && replyText.isEmpty() && reasoningText.isEmpty()) {
                return Result.failure(IllegalStateException("请求超时（${timeoutMs / 1000}s），未收到回复"))
            }
            if (!completed && replyText.isEmpty() && reasoningText.isEmpty()) {
                return Result.failure(IllegalStateException("未收到模型回复"))
            }

            val preview = when {
                replyText.isNotEmpty() -> {
                    val clipped = replyText.replace(Regex("""\s+"""), " ").take(120)
                    if (!finishedInTime) "$clipped…（已超时截断）" else clipped
                }
                reasoningText.isNotEmpty() -> {
                    "（仅收到思考内容）${reasoningText.replace(Regex("""\s+"""), " ").take(100)}"
                }
                else -> "（收到空回复）"
            }

            Result.success(
                ModelTestResult(
                    modelId = model.id,
                    replyPreview = preview,
                    durationMs = elapsed,
                    usage = usage,
                    fellBackToStateless = fellBack,
                )
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun refreshModelRegistry(): Result<Int> {
        val res = modelRegistry.refreshFromModelsDev(userAgent = _settings.value.defaultUserAgent)
        res.onSuccess {
            updateSettings { it.copy(registryUpdatedAt = System.currentTimeMillis()) }
        }
        return res
    }

    fun findModel(providerId: String?, modelId: String?): Pair<ProviderConfig, ModelConfig>? {
        if (providerId == null || modelId == null) return null
        val provider = _providers.value.firstOrNull { it.id == providerId && it.enabled } ?: return null
        val model = provider.models.firstOrNull { it.id == modelId } ?: return null
        return provider to model
    }

    fun streamReply(
        conversation: Conversation,
        provider: ProviderConfig,
        model: ModelConfig,
        messages: List<ChatMessage> = conversation.activeMessages(),
        attachmentDataUrlResolver: AttachmentDataUrlResolver = { null },
    ): Flow<LlmStreamEvent> {
        val adapter = when (provider.protocol) {
            LlmProtocolType.OPENAI_CHAT -> chatAdapter
            LlmProtocolType.OPENAI_RESPONSES -> responsesAdapter
        }
        val previousResponseId = if (provider.protocol == LlmProtocolType.OPENAI_RESPONSES) {
            Conversation.lastResponseIdIn(messages, provider.id, model.id)
        } else {
            null
        }
        val request = LlmChatRequest(
            provider = provider,
            model = model,
            messages = messages,
            systemPrompt = conversation.systemPrompt,
            reasoningEffort = conversation.reasoningEffort,
            previousResponseId = previousResponseId,
            defaultUserAgent = _settings.value.defaultUserAgent,
            attachmentDataUrlResolver = attachmentDataUrlResolver,
        )
        return adapter.streamChat(request)
    }
}
