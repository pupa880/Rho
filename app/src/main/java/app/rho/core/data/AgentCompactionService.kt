package app.rho.core.data

import app.rho.core.model.ChatMessage
import app.rho.core.model.CompactionCheckpointMeta
import app.rho.core.model.Conversation
import app.rho.core.model.CoreJson
import app.rho.core.model.MessageRole
import app.rho.core.model.ModelConfig
import app.rho.core.model.ProviderConfig
import app.rho.core.model.TokenUsage
import app.rho.core.model.str
import app.rho.core.protocol.LlmChatRequest
import app.rho.core.protocol.LlmProtocolAdapter
import app.rho.core.protocol.LlmStreamEvent
import app.rho.core.protocol.RhoAgentPrompt
import kotlinx.coroutines.flow.collect
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive

data class CompactionOutcome(
    val checkpoint: CompactionCheckpointMeta,
    val userProfileUpdated: Boolean,
    val longTermMemoryUpdated: Boolean,
    val usage: TokenUsage? = null,
)

/**
 * Compacts unarchived turns of `rho agent` into `USER.md`, `MEMORY.md`, and today's daily log,
 * returning a [CompactionCheckpointMeta] that divides archived UI history from the active LLM context.
 */
class AgentCompactionService(
    private val memoryStore: AgentMemoryStore,
    private val adapterFor: (app.rho.core.model.LlmProtocolType) -> LlmProtocolAdapter,
    private val defaultUserAgentProvider: () -> String,
    private val nowProvider: () -> Long = { System.currentTimeMillis() },
) {
    suspend fun compact(
        conversation: Conversation,
        provider: ProviderConfig,
        model: ModelConfig,
    ): Result<CompactionOutcome> = runCatching {
        val activePath = conversation.activeMessages()
        val lastCheckpointIdx = activePath.indexOfLast { it.compactionMeta != null }
        val segment = if (lastCheckpointIdx >= 0) {
            activePath.subList(lastCheckpointIdx + 1, activePath.size)
        } else {
            activePath
        }.filter { it.role == MessageRole.USER || it.role == MessageRole.ASSISTANT }

        require(segment.isNotEmpty()) { "当前上下文没有需要整理的新对话内容" }

        val transcript = formatTranscript(segment)
        val currentUser = memoryStore.readUserProfile()
        val currentMemory = memoryStore.readLongTermMemory()

        val request = LlmChatRequest(
            provider = provider,
            model = model,
            messages = listOf(
                ChatMessage.user(
                    RhoAgentPrompt.buildCompactionUserPrompt(
                        currentUserProfile = currentUser,
                        currentLongTermMemory = currentMemory,
                        transcript = transcript,
                    )
                )
            ),
            systemPrompt = RhoAgentPrompt.buildCompactionSystemPrompt(),
            previousResponseId = null,
            defaultUserAgent = defaultUserAgentProvider(),
        )

        val textBuf = StringBuilder()
        var usage: TokenUsage? = null
        var streamError: String? = null
        adapterFor(provider.protocol).streamChat(request).collect { event ->
            when (event) {
                is LlmStreamEvent.TextDelta -> textBuf.append(event.text)
                is LlmStreamEvent.UsageReported -> usage = event.usage
                is LlmStreamEvent.Error -> streamError = event.message
                else -> Unit
            }
        }
        if (streamError != null && textBuf.isBlank()) {
            error("整理记忆失败：$streamError")
        }

        val rawOutput = textBuf.toString().trim()
        require(rawOutput.isNotEmpty()) { "模型未返回整理结果" }

        val parsed = parseCompactionPayload(rawOutput)
        val now = nowProvider()

        var userUpdated = false
        parsed.userProfileMd?.trim()?.let { nextUser ->
            if (nextUser.isNotEmpty() && nextUser != currentUser.trim()) {
                memoryStore.writeUserProfile(nextUser)
                userUpdated = true
            }
        }

        var memoryUpdated = false
        parsed.memoryMd?.trim()?.let { nextMem ->
            if (nextMem.isNotEmpty() && nextMem != currentMemory.trim()) {
                memoryStore.writeLongTermMemory(nextMem)
                memoryUpdated = true
            }
        }

        val dailyText = parsed.dailyNote?.trim().orEmpty().ifEmpty { parsed.summary }
        val dailyPath = memoryStore.appendDailyLog(dailyText, timestampMs = now)

        val turnCount = segment.count { it.role == MessageRole.USER }.coerceAtLeast(1)
        CompactionOutcome(
            checkpoint = CompactionCheckpointMeta(
                summary = parsed.summary.trim(),
                compactedTurnCount = turnCount,
                dailyLogPath = dailyPath,
                createdAt = now,
            ),
            userProfileUpdated = userUpdated,
            longTermMemoryUpdated = memoryUpdated,
            usage = usage,
        )
    }

    private data class ParsedCompaction(
        val summary: String,
        val dailyNote: String?,
        val userProfileMd: String?,
        val memoryMd: String?,
    )

    private fun parseCompactionPayload(raw: String): ParsedCompaction {
        val candidate = extractJsonObjectText(raw)
        val obj = candidate?.let { CoreJson.parseObjectOrNull(it) }
        if (obj != null) {
            val summary = obj.str("summary")?.trim().orEmpty()
            val dailyNote = obj.str("daily_note")?.trim()?.takeIf { it.isNotEmpty() }
            val userMd = (obj["user_profile_md"] as? JsonPrimitive)
                ?.takeIf { it !is JsonNull && it.isString }
                ?.content
            val memoryMd = (obj["memory_md"] as? JsonPrimitive)
                ?.takeIf { it !is JsonNull && it.isString }
                ?.content
            if (summary.isNotEmpty()) {
                return ParsedCompaction(
                    summary = summary,
                    dailyNote = dailyNote,
                    userProfileMd = userMd,
                    memoryMd = memoryMd,
                )
            }
        }
        return ParsedCompaction(
            summary = raw.take(MAX_FALLBACK_SUMMARY_CHARS),
            dailyNote = raw.take(MAX_FALLBACK_SUMMARY_CHARS),
            userProfileMd = null,
            memoryMd = null,
        )
    }

    private fun extractJsonObjectText(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.startsWith("{") && trimmed.endsWith("}")) return trimmed
        val fenceStart = trimmed.indexOf("```")
        if (fenceStart >= 0) {
            val afterLine = trimmed.indexOf('\n', fenceStart)
            val fenceEnd = trimmed.lastIndexOf("```")
            if (afterLine > 0 && fenceEnd > afterLine) {
                val inner = trimmed.substring(afterLine + 1, fenceEnd).trim()
                if (inner.startsWith("{") && inner.endsWith("}")) return inner
            }
        }
        val firstBrace = trimmed.indexOf('{')
        val lastBrace = trimmed.lastIndexOf('}')
        if (firstBrace >= 0 && lastBrace > firstBrace) {
            return trimmed.substring(firstBrace, lastBrace + 1)
        }
        return null
    }

    private fun formatTranscript(messages: List<ChatMessage>): String {
        val sb = StringBuilder()
        for (msg in messages) {
            val roleLabel = when (msg.role) {
                MessageRole.USER -> "User"
                MessageRole.ASSISTANT -> msg.proactiveMeta?.let { "Assistant (${it.label})" } ?: "Assistant"
                MessageRole.SYSTEM -> continue
            }
            val body = (if (msg.role == MessageRole.ASSISTANT) msg.finalReplyText else msg.plainText)
                .trim()
                .take(MAX_SINGLE_MESSAGE_CHARS)
            if (body.isEmpty()) continue
            val line = "[$roleLabel]\n$body\n\n"
            if (sb.length + line.length > MAX_TRANSCRIPT_CHARS) {
                sb.append("... (earlier/excess turns truncated for length)\n")
                break
            }
            sb.append(line)
        }
        return sb.toString().trim()
    }

    companion object {
        const val SUGGESTION_CONTEXT_RATIO: Double = 0.75
        const val AUTO_COMPACT_CONTEXT_RATIO: Double = 0.90
        const val MIN_UNCOMPACTED_TURNS_FOR_SUGGESTION: Int = 2
        const val FALLBACK_AUTO_COMPACT_CHARS: Int = 180_000
        private const val MAX_SINGLE_MESSAGE_CHARS: Int = 2_400
        private const val MAX_TRANSCRIPT_CHARS: Int = 36_000
        private const val MAX_FALLBACK_SUMMARY_CHARS: Int = 2_000

        /**
         * Returns true when uncompacted conversation tokens exceed 75% of [contextWindow],
         * signaling the UI to offer a one-tap "Compact memory & start fresh context" banner.
         */
        fun shouldSuggestCompaction(
            conversation: Conversation?,
            contextWindow: Int?,
        ): Boolean {
            if (conversation == null || !conversation.isRhoAgent) return false
            if (contextWindow == null || contextWindow <= 0) return false
            val active = conversation.activeMessages()
            val checkpointIdx = active.indexOfLast { it.compactionMeta != null }
            val uncompacted = if (checkpointIdx >= 0) active.subList(checkpointIdx + 1, active.size) else active
            val turnCount = uncompacted.count { it.role == MessageRole.USER }
            if (turnCount < MIN_UNCOMPACTED_TURNS_FOR_SUGGESTION) return false
            val latestInputTokens = uncompacted
                .lastOrNull { it.role == MessageRole.ASSISTANT && it.usage != null }
                ?.usage
                ?.latestRequest
                ?.inputTokens
                ?: return false
            return latestInputTokens >= (contextWindow * SUGGESTION_CONTEXT_RATIO).toInt()
        }

        /**
         * Hard guard when `rho agent` context is nearly full (>= 90% of model context window,
         * or very large uncompacted transcript when context window is unknown): triggers automatic
         * pre-send compaction so the user never gets stuck with a context-overflow dead-end.
         */
        fun shouldAutoCompactBeforeSend(
            conversation: Conversation?,
            contextWindow: Int?,
        ): Boolean {
            if (conversation == null || !conversation.isRhoAgent) return false
            val active = conversation.activeMessages()
            val checkpointIdx = active.indexOfLast { it.compactionMeta != null }
            val uncompacted = if (checkpointIdx >= 0) active.subList(checkpointIdx + 1, active.size) else active
            val turnCount = uncompacted.count { it.role == MessageRole.USER }
            if (turnCount < MIN_UNCOMPACTED_TURNS_FOR_SUGGESTION) return false
            if (contextWindow != null && contextWindow > 0) {
                val latestInputTokens = uncompacted
                    .lastOrNull { it.role == MessageRole.ASSISTANT && it.usage != null }
                    ?.usage
                    ?.latestRequest
                    ?.inputTokens
                if (latestInputTokens != null) {
                    return latestInputTokens >= (contextWindow * AUTO_COMPACT_CONTEXT_RATIO).toInt()
                }
            }
            val totalChars = uncompacted.sumOf { msg ->
                if (msg.role == MessageRole.ASSISTANT) msg.finalReplyText.length else msg.plainText.length
            }
            return totalChars >= FALLBACK_AUTO_COMPACT_CHARS
        }

        fun uncompactedMessageCount(conversation: Conversation?): Int {
            if (conversation == null || !conversation.isRhoAgent) return 0
            val active = conversation.activeMessages()
            val checkpointIdx = active.indexOfLast { it.compactionMeta != null }
            val tail = if (checkpointIdx >= 0) active.subList(checkpointIdx + 1, active.size) else active
            return tail.count { it.role == MessageRole.USER || it.role == MessageRole.ASSISTANT }
        }
    }
}
