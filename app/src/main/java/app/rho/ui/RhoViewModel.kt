package app.rho.ui

import android.app.Application
import android.net.Uri
import android.util.Base64
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.rho.core.data.ModelTestResult
import app.rho.core.data.RhoRepository
import app.rho.core.model.AppSettings
import app.rho.core.model.Attachment
import app.rho.core.model.ChatMessage
import app.rho.core.model.ContentBlock
import app.rho.core.model.Conversation
import app.rho.core.model.MessageRole
import app.rho.core.model.Modality
import app.rho.core.model.ModelCapabilities
import app.rho.core.model.ModelConfig
import app.rho.core.model.ProviderConfig
import app.rho.core.model.ReasoningEffort
import app.rho.core.model.ToolCallStatus
import app.rho.core.protocol.DiscoveredModel
import app.rho.core.protocol.LlmStreamEvent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

sealed interface RhoScreen {
    data object Onboarding : RhoScreen
    data object Chat : RhoScreen
    data object Settings : RhoScreen
    data object Providers : RhoScreen
    data class ProviderEditor(val editingProviderId: String?) : RhoScreen
    data class HtmlPreview(val html: String, val title: String = "HTML 预览") : RhoScreen
    data class CodeViewer(val code: String, val language: String = "") : RhoScreen
    data object About : RhoScreen
}

class RhoViewModel(application: Application) : AndroidViewModel(application) {
    private val appContext = application.applicationContext
    val repository = RhoRepository(File(appContext.filesDir, "rho"))

    val providers: StateFlow<List<ProviderConfig>> = repository.providers
    val conversations: StateFlow<List<Conversation>> = repository.conversations
    val settings: StateFlow<AppSettings> = repository.settings

    private val _screenStack = MutableStateFlow<List<RhoScreen>>(
        listOf(
            if (repository.providers.value.isEmpty() && !repository.settings.value.onboardingCompleted) {
                RhoScreen.Onboarding
            } else {
                RhoScreen.Chat
            }
        )
    )
    val screenStack: StateFlow<List<RhoScreen>> = _screenStack.asStateFlow()

    private val _activeConversationId = MutableStateFlow<String?>(repository.conversations.value.firstOrNull()?.id)
    val activeConversation: StateFlow<Conversation?> = combine(
        repository.conversations,
        _activeConversationId,
    ) { list, id ->
        if (id == null) null else list.firstOrNull { it.id == id }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** Kept only in memory while on the blank draft screen so repeated "New chat" taps never add empty items. */
    private val _draftReasoningEffort = MutableStateFlow(ReasoningEffort.AUTO)
    val draftReasoningEffort: StateFlow<ReasoningEffort> = _draftReasoningEffort.asStateFlow()

    private val _registryRefreshing = MutableStateFlow(false)
    val registryRefreshing: StateFlow<Boolean> = _registryRefreshing.asStateFlow()

    private val _streamingMessageId = MutableStateFlow<String?>(null)
    val streamingMessageId: StateFlow<String?> = _streamingMessageId.asStateFlow()

    private val _statusBanner = MutableStateFlow<String?>(null)
    val statusBanner: StateFlow<String?> = _statusBanner.asStateFlow()

    private val _scrollToUserMessageId = MutableStateFlow<String?>(null)
    val scrollToUserMessageId: StateFlow<String?> = _scrollToUserMessageId.asStateFlow()

    /** Set when entering an existing conversation from cold start or the drawer so it snaps to the last user turn at top. */
    private val _pendingJumpToLastUserTurn = MutableStateFlow(_activeConversationId.value != null)
    val pendingJumpToLastUserTurn: StateFlow<Boolean> = _pendingJumpToLastUserTurn.asStateFlow()

    /** One-shot quoted text returned from [RhoScreen.CodeViewer] back to [RhoScreen.Chat]. */
    private val _pendingQuotedText = MutableStateFlow<String?>(null)
    val pendingQuotedText: StateFlow<String?> = _pendingQuotedText.asStateFlow()

    /** In-memory scroll positions preserved across screen navigation (e.g. HTML preview -> back). */
    private val savedScrollPositions = mutableMapOf<String, Pair<Int, Int>>()

    private var streamJob: Job? = null

    fun currentScreen(): RhoScreen = _screenStack.value.lastOrNull() ?: RhoScreen.Chat

    fun navigateTo(screen: RhoScreen) {
        _screenStack.value = _screenStack.value + screen
    }

    fun navigateBack(): Boolean {
        val stack = _screenStack.value
        if (stack.size <= 1) return false
        _screenStack.value = stack.dropLast(1)
        return true
    }

    fun finishOnboarding() {
        repository.updateSettings { it.copy(onboardingCompleted = true) }
        _screenStack.value = listOf(RhoScreen.Chat)
    }

    fun setThemeMode(mode: app.rho.core.model.ThemeMode) {
        repository.updateSettings { it.copy(themeMode = mode) }
    }

    fun setDefaultSaveDir(uri: String?, displayName: String?) {
        repository.updateSettings {
            it.copy(defaultSaveDirUri = uri, defaultSaveDirName = displayName)
        }
    }

    fun quoteTextFromViewer(text: String) {
        val cleaned = text.trim { it.isWhitespace() || it == '\u00A0' || it == '\u3000' }
        if (cleaned.isNotEmpty()) {
            _pendingQuotedText.value = cleaned
        }
        navigateBack()
    }

    fun acknowledgePendingQuotedText() {
        _pendingQuotedText.value = null
    }

    fun clearStatusBanner() {
        _statusBanner.value = null
    }

    fun acknowledgeUserScroll() {
        _scrollToUserMessageId.value = null
    }

    fun acknowledgeJumpToLastUserTurn() {
        _pendingJumpToLastUserTurn.value = false
    }

    fun saveScrollPosition(conversationId: String, firstVisibleItemIndex: Int, firstVisibleItemScrollOffset: Int) {
        savedScrollPositions[conversationId] = firstVisibleItemIndex to firstVisibleItemScrollOffset
    }

    fun getSavedScrollPosition(conversationId: String?): Pair<Int, Int>? =
        if (conversationId == null) null else savedScrollPositions[conversationId]

    fun selectedProviderAndModel(): Pair<ProviderConfig, ModelConfig>? {
        val conv = activeConversation.value
        repository.findModel(conv?.selectedProviderId, conv?.selectedModelId)?.let { return it }

        val s = settings.value
        repository.findModel(s.lastProviderId, s.lastModelId)?.let { return it }

        val fallbackProvider = providers.value.firstOrNull { it.enabled && it.models.isNotEmpty() } ?: return null
        return fallbackProvider to fallbackProvider.models.first()
    }

    fun selectModel(provider: ProviderConfig, model: ModelConfig) {
        repository.updateSettings {
            it.copy(lastProviderId = provider.id, lastModelId = model.id)
        }
        val conv = activeConversation.value
        if (conv != null) {
            repository.upsertConversation(
                conv.copy(
                    selectedProviderId = provider.id,
                    selectedModelId = model.id,
                    updatedAt = System.currentTimeMillis(),
                )
            )
        }
    }

    fun selectReasoningEffort(effort: ReasoningEffort) {
        val conv = activeConversation.value
        if (conv != null) {
            repository.upsertConversation(conv.copy(reasoningEffort = effort, updatedAt = System.currentTimeMillis()))
        } else {
            _draftReasoningEffort.value = effort
        }
    }

    fun startNewConversation() {
        stopStreaming()
        // Reuse the single blank draft screen instead of inserting empty conversations into history.
        _activeConversationId.value = null
        _draftReasoningEffort.value = ReasoningEffort.AUTO
        _pendingJumpToLastUserTurn.value = false
    }

    fun openConversation(conversationId: String) {
        stopStreaming()
        savedScrollPositions.remove(conversationId)
        _activeConversationId.value = conversationId
        _pendingJumpToLastUserTurn.value = true
    }

    fun renameConversation(conversationId: String, newTitle: String) {
        val target = conversations.value.firstOrNull { it.id == conversationId } ?: return
        val cleaned = newTitle.trim()
        if (cleaned.isEmpty()) return
        repository.upsertConversation(target.copy(title = cleaned, isTitleCustom = true, updatedAt = System.currentTimeMillis()))
    }

    fun deleteConversation(conversationId: String) {
        if (_activeConversationId.value == conversationId) {
            stopStreaming()
            _activeConversationId.value = null
        }
        repository.deleteConversation(conversationId)
        if (_activeConversationId.value == null) {
            _activeConversationId.value = repository.conversations.value.firstOrNull()?.id
        }
    }

    fun saveProvider(provider: ProviderConfig) {
        repository.upsertProvider(provider)
        if (settings.value.lastProviderId == null && provider.models.isNotEmpty()) {
            repository.updateSettings {
                it.copy(lastProviderId = provider.id, lastModelId = provider.models.first().id)
            }
        }
    }

    fun deleteProvider(providerId: String) {
        repository.deleteProvider(providerId)
    }

    fun lookupCapabilities(
        modelId: String,
        providerBaseUrl: String? = null,
        providerName: String? = null,
    ): ModelCapabilities? = repository.lookupCapabilities(modelId, providerBaseUrl, providerName)

    suspend fun fetchModels(provider: ProviderConfig): Result<List<DiscoveredModel>> =
        repository.fetchModels(provider)

    suspend fun testModel(provider: ProviderConfig, modelId: String): Result<ModelTestResult> {
        val cleanedId = modelId.trim()
        if (cleanedId.isEmpty()) {
            return Result.failure(IllegalArgumentException("请先指定要测试的模型 ID"))
        }
        val model = provider.models.firstOrNull { it.id == cleanedId }
            ?: ModelConfig(
                id = cleanedId,
                capabilities = lookupCapabilities(cleanedId, provider.baseUrl, provider.name) ?: ModelCapabilities(),
            )
        return repository.testModel(provider, model)
    }

    fun refreshModelRegistry() {
        if (_registryRefreshing.value) return
        viewModelScope.launch {
            _registryRefreshing.value = true
            try {
                val res = repository.refreshModelRegistry()
                _statusBanner.value = res.fold(
                    onSuccess = { "已更新模型能力库（$it 条记录）" },
                    onFailure = { "更新失败：${it.message}" },
                )
            } finally {
                _registryRefreshing.value = false
            }
        }
    }

    fun sendMessage(blocks: List<ContentBlock>, attachments: List<Attachment>) {
        if (blocks.isEmpty() && attachments.isEmpty()) return

        val pair = selectedProviderAndModel()
        if (pair == null) {
            _statusBanner.value = "请先配置提供商和模型"
            return
        }
        val (provider, model) = pair

        val existing = activeConversation.value
        val baseConv = (existing ?: Conversation(
            reasoningEffort = _draftReasoningEffort.value,
        )).copy(
            selectedProviderId = provider.id,
            selectedModelId = model.id,
        )
        val parentId = baseConv.activeMessages().lastOrNull()?.id
        val userMsg = ChatMessage(
            parentId = parentId,
            role = MessageRole.USER,
            blocks = blocks,
            attachments = attachments,
        )
        val updatedConv = baseConv
            .appendMessage(userMsg)
            .copy(updatedAt = System.currentTimeMillis())
        _activeConversationId.value = updatedConv.id
        _pendingJumpToLastUserTurn.value = false
        repository.upsertConversation(updatedConv)
        _scrollToUserMessageId.value = userMsg.id
        launchStreamForConversation(
            requestConv = updatedConv,
            requestMessages = updatedConv.pathTo(userMsg.id),
            replyParentId = userMsg.id,
            provider = provider,
            model = model,
        )
    }

    fun editAndResendMessage(
        messageId: String,
        blocks: List<ContentBlock>,
        attachments: List<Attachment>,
    ) {
        if (blocks.isEmpty() && attachments.isEmpty()) return
        val conv = activeConversation.value ?: return
        val target = conv.nodes[messageId] ?: return

        val pair = selectedProviderAndModel()
        if (pair == null) {
            _statusBanner.value = "请先配置提供商和模型"
            return
        }
        val (provider, model) = pair

        stopStreaming()
        val updatedUserMsg = ChatMessage(
            parentId = target.parentId,
            role = MessageRole.USER,
            blocks = blocks,
            attachments = attachments,
        )
        val updatedConv = conv
            .appendMessage(updatedUserMsg)
            .copy(
                selectedProviderId = provider.id,
                selectedModelId = model.id,
                updatedAt = System.currentTimeMillis(),
            )
        savedScrollPositions.remove(updatedConv.id)
        _pendingJumpToLastUserTurn.value = false
        repository.upsertConversation(updatedConv)
        _scrollToUserMessageId.value = updatedUserMsg.id
        launchStreamForConversation(
            requestConv = updatedConv,
            requestMessages = updatedConv.pathTo(updatedUserMsg.id),
            replyParentId = updatedUserMsg.id,
            provider = provider,
            model = model,
        )
    }

    fun regenerateAssistantMessage(assistantMessageId: String) {
        val conv = activeConversation.value ?: return
        val target = conv.nodes[assistantMessageId] ?: return
        val replyParentId = target.parentId

        val pair = selectedProviderAndModel()
        if (pair == null) {
            _statusBanner.value = "请先配置提供商和模型"
            return
        }
        val (provider, model) = pair

        stopStreaming()
        val requestMessages = conv.pathTo(replyParentId)
        val preparedConv = conv.copy(
            selectedProviderId = provider.id,
            selectedModelId = model.id,
            updatedAt = System.currentTimeMillis(),
        )
        savedScrollPositions.remove(preparedConv.id)
        _pendingJumpToLastUserTurn.value = false
        launchStreamForConversation(
            requestConv = preparedConv,
            requestMessages = requestMessages,
            replyParentId = replyParentId,
            provider = provider,
            model = model,
        )
    }

    fun switchBranch(targetMessageId: String) {
        if (_streamingMessageId.value != null) return
        val conv = activeConversation.value ?: return
        if (!conv.nodes.containsKey(targetMessageId)) return
        savedScrollPositions.remove(conv.id)
        _pendingJumpToLastUserTurn.value = false
        repository.upsertConversation(conv.switchBranch(targetMessageId))
    }

    fun stopStreaming() {
        streamJob?.cancel()
        streamJob = null
        val streamingId = _streamingMessageId.value ?: return
        _streamingMessageId.value = null
        val conv = activeConversation.value ?: return
        val updated = conv.updateMessage(streamingId) { msg ->
            msg.copy(
                blocks = msg.blocks.map { blk ->
                    if (blk is ContentBlock.ThinkingBlock && blk.isStreaming) blk.copy(isStreaming = false) else blk
                }
            )
        }
        repository.upsertConversation(updated)
    }

    private fun launchStreamForConversation(
        requestConv: Conversation,
        requestMessages: List<ChatMessage>,
        replyParentId: String?,
        provider: ProviderConfig,
        model: ModelConfig,
    ) {
        stopStreaming()
        val assistantMsgId = UUID.randomUUID().toString()
        val startMs = System.currentTimeMillis()
        var currentThinkingStartMs: Long? = null
        val toolStartMsMap = mutableMapOf<String, Long>()

        val placeholder = ChatMessage(
            id = assistantMsgId,
            parentId = replyParentId,
            role = MessageRole.ASSISTANT,
            blocks = emptyList(),
            providerId = provider.id,
            modelId = model.id,
            createdAt = startMs,
        )

        repository.upsertConversation(
            requestConv.appendMessage(placeholder).copy(updatedAt = startMs)
        )
        _streamingMessageId.value = assistantMsgId

        streamJob = viewModelScope.launch {
            var currentBlocks = emptyList<ContentBlock>()
            var responseId: String? = null
            var usage = placeholder.usage
            var errorMsg: String? = null

            var lastPersistAtMs = 0L

            fun flushMessage(done: Boolean = false) {
                val conv = repository.conversations.value.firstOrNull { it.id == requestConv.id } ?: return
                val now = System.currentTimeMillis()
                val finalizedBlocks = if (done) {
                    currentBlocks.map { blk ->
                        when (blk) {
                            is ContentBlock.ThinkingBlock -> if (blk.isStreaming) blk.copy(isStreaming = false) else blk
                            is ContentBlock.ToolCallBlock -> if (blk.status == ToolCallStatus.RUNNING) blk.copy(status = ToolCallStatus.DONE) else blk
                            is ContentBlock.TextBlock,
                            is ContentBlock.QuoteBlock,
                            -> blk
                        }
                    }
                } else {
                    currentBlocks
                }
                val updatedConv = conv.updateMessage(assistantMsgId) { msg ->
                    msg.copy(
                        blocks = finalizedBlocks,
                        responseId = responseId,
                        usage = usage,
                        durationMs = now - startMs,
                        errorMessage = errorMsg,
                    )
                }.copy(updatedAt = now)
                // Update in-memory StateFlow immediately for smooth token-by-token streaming;
                // throttle JSON disk writes to at most every 500ms (plus always on completion).
                val shouldPersist = done || (now - lastPersistAtMs >= 500L)
                if (shouldPersist) lastPersistAtMs = now
                repository.upsertConversation(updatedConv, persist = shouldPersist)
            }

            try {
                repository.streamReply(
                    conversation = requestConv,
                    provider = provider,
                    model = model,
                    messages = requestMessages,
                    attachmentDataUrlResolver = { att -> encodeAttachmentToDataUrl(att) },
                ).collect { event ->
                    val now = System.currentTimeMillis()
                    when (event) {
                        is LlmStreamEvent.ResponseStarted -> {
                            responseId = event.responseId
                        }

                        is LlmStreamEvent.FallbackToStateless -> {
                            _statusBanner.value = "有状态会话不可用，已自动回退无状态重发"
                        }

                        is LlmStreamEvent.ReasoningDelta -> {
                            val list = currentBlocks.toMutableList()
                            val last = list.lastOrNull()
                            if (last is ContentBlock.ThinkingBlock && last.isStreaming) {
                                val elapsed = currentThinkingStartMs?.let { now - it } ?: last.durationMs
                                list[list.lastIndex] = last.copy(text = last.text + event.text, durationMs = elapsed)
                            } else {
                                currentThinkingStartMs = now
                                list.add(ContentBlock.ThinkingBlock(text = event.text, isStreaming = true))
                            }
                            currentBlocks = list
                            flushMessage()
                        }

                        is LlmStreamEvent.ToolCallDelta -> {
                            val list = currentBlocks.toMutableList()
                            // Close any open streaming thinking block when switching to tool call.
                            val lastIdx = list.lastIndex
                            if (lastIdx >= 0 && list[lastIdx] is ContentBlock.ThinkingBlock) {
                                val tb = list[lastIdx] as ContentBlock.ThinkingBlock
                                if (tb.isStreaming) {
                                    list[lastIdx] = tb.copy(
                                        isStreaming = false,
                                        durationMs = currentThinkingStartMs?.let { now - it } ?: tb.durationMs,
                                    )
                                    currentThinkingStartMs = null
                                }
                            }
                            val existingIdx = list.indexOfFirst { it is ContentBlock.ToolCallBlock && it.id == event.id }
                            if (existingIdx >= 0) {
                                val existing = list[existingIdx] as ContentBlock.ToolCallBlock
                                val startedAt = toolStartMsMap.getOrPut(event.id) { now }
                                list[existingIdx] = existing.copy(
                                    name = event.name ?: existing.name,
                                    arguments = existing.arguments + event.argumentsDelta,
                                    status = event.status,
                                    durationMs = now - startedAt,
                                )
                            } else {
                                toolStartMsMap[event.id] = now
                                list.add(
                                    ContentBlock.ToolCallBlock(
                                        id = event.id,
                                        name = event.name ?: "tool",
                                        arguments = event.argumentsDelta,
                                        status = event.status,
                                    )
                                )
                            }
                            currentBlocks = list
                            flushMessage()
                        }

                        is LlmStreamEvent.TextDelta -> {
                            val list = currentBlocks.toMutableList()
                            val lastIdx = list.lastIndex
                            if (lastIdx >= 0 && list[lastIdx] is ContentBlock.ThinkingBlock) {
                                val tb = list[lastIdx] as ContentBlock.ThinkingBlock
                                if (tb.isStreaming) {
                                    list[lastIdx] = tb.copy(
                                        isStreaming = false,
                                        durationMs = currentThinkingStartMs?.let { now - it } ?: tb.durationMs,
                                    )
                                    currentThinkingStartMs = null
                                }
                            }
                            // Mark preceding running tool calls done when text resumes.
                            for (idx in list.indices) {
                                val blk = list[idx]
                                if (blk is ContentBlock.ToolCallBlock && blk.status == ToolCallStatus.RUNNING) {
                                    val started = toolStartMsMap[blk.id] ?: now
                                    list[idx] = blk.copy(status = ToolCallStatus.DONE, durationMs = now - started)
                                }
                            }
                            val tail = list.lastOrNull()
                            if (tail is ContentBlock.TextBlock) {
                                list[list.lastIndex] = tail.copy(text = tail.text + event.text)
                            } else {
                                list.add(ContentBlock.TextBlock(text = event.text))
                            }
                            currentBlocks = list
                            flushMessage()
                        }

                        is LlmStreamEvent.UsageReported -> {
                            usage = event.usage
                            flushMessage()
                        }

                        is LlmStreamEvent.Completed -> {
                            if (event.responseId != null) responseId = event.responseId
                            flushMessage(done = true)
                        }

                        is LlmStreamEvent.Error -> {
                            errorMsg = event.message
                            flushMessage(done = true)
                        }
                    }
                }
            } finally {
                if (_streamingMessageId.value == assistantMsgId) {
                    _streamingMessageId.value = null
                }
                flushMessage(done = true)
            }
        }
    }

    private fun encodeAttachmentToDataUrl(attachment: Attachment): String? {
        if (attachment.modality != Modality.IMAGE) return null
        return runCatching {
            val uri = Uri.parse(attachment.uri)
            val bytes = appContext.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: return null
            val b64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
            "data:${attachment.mimeType};base64,$b64"
        }.getOrNull()
    }

    suspend fun copyTextAttachmentPreview(uri: Uri): Attachment? = withContext(Dispatchers.IO) {
        runCatching {
            val cr = appContext.contentResolver
            val mime = cr.getType(uri) ?: "application/octet-stream"
            val name = queryDisplayName(uri) ?: uri.lastPathSegment ?: "附件"
            val modality = if (mime.startsWith("image/")) Modality.IMAGE else Modality.FILE
            Attachment(
                modality = modality,
                displayName = name,
                mimeType = mime,
                uri = uri.toString(),
            )
        }.getOrNull()
    }

    private fun queryDisplayName(uri: Uri): String? = runCatching {
        appContext.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
    }.getOrNull()
}
