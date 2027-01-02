package app.rho.core.data

import app.rho.core.model.AgentSettings
import app.rho.core.model.ChatMessage
import app.rho.core.model.CompactionCheckpointMeta
import app.rho.core.model.Conversation
import app.rho.core.model.CoreJson
import app.rho.core.model.MessageRole
import app.rho.core.model.ModelConfig
import app.rho.core.model.ProviderConfig
import app.rho.core.model.TokenUsage
import app.rho.core.model.str
import app.rho.core.protocol.llm.LlmChatRequest
import app.rho.core.protocol.llm.LlmProtocolAdapter
import app.rho.core.protocol.llm.LlmStreamEvent
import app.rho.core.protocol.agent.RhoAgentPrompt
import app.rho.core.protocol.llm.TransientStreamRetryPolicy
import kotlinx.coroutines.flow.collect
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive

enum class CompactionMode {
    /** Full memory consolidation: updates USER.md, MEMORY.md, daily log, and inserts context checkpoint. */
    FULL_MEMORY,
    /** Lightweight context-only folding: summarizes into a checkpoint without modifying USER.md / MEMORY.md. */
    CONTEXT_ONLY,
}

enum class AutoCompactionReason {
    TOKEN_LIMIT,
    IDLE_GAP,
}

data class CompactionOutcome(
    val checkpoint: CompactionCheckpointMeta,
    val userProfileUpdated: Boolean,
    val longTermMemoryUpdated: Boolean,
    val usage: TokenUsage? = null,
)

/**
 * Compacts unarchived turns of `rho agent` either into tiered long-term memory (`FULL_MEMORY`)
 * or into a lightweight context-only handoff checkpoint (`CONTEXT_ONLY`).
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
        mode: CompactionMode = CompactionMode.FULL_MEMORY,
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
        val currentUser = if (mode == CompactionMode.FULL_MEMORY) memoryStore.readUserProfile() else ""
        val currentMemory = if (mode == CompactionMode.FULL_MEMORY) memoryStore.readLongTermMemory() else ""

        val request = LlmChatRequest(
            provider = provider,
            model = model,
            messages = listOf(
                ChatMessage.user(
                    if (mode == CompactionMode.CONTEXT_ONLY) {
                        RhoAgentPrompt.buildContextFoldUserPrompt(transcript)
                    } else {
                        RhoAgentPrompt.buildCompactionUserPrompt(
                            currentUserProfile = currentUser,
                            currentLongTermMemory = currentMemory,
                            transcript = transcript,
                        )
                    }
                )
            ),
            systemPrompt = if (mode == CompactionMode.CONTEXT_ONLY) {
                RhoAgentPrompt.buildContextFoldSystemPrompt()
            } else {
                RhoAgentPrompt.buildCompactionSystemPrompt()
            },
            previousResponseId = null,
            defaultUserAgent = defaultUserAgentProvider(),
        )

        val textBuf = StringBuilder()
        var usage: TokenUsage? = null
        var streamError: String? = null
        TransientStreamRetryPolicy.streamWithRetry {
            adapterFor(provider.protocol).streamChat(request)
        }.collect { event ->
            when (event) {
                is LlmStreamEvent.TextDelta -> textBuf.append(event.text)
                is LlmStreamEvent.UsageReported -> usage = event.usage
                is LlmStreamEvent.Error -> streamError = event.message
                else -> Unit
            }
        }
        if (streamError != null && textBuf.isBlank()) {
            val actionLabel = if (mode == CompactionMode.CONTEXT_ONLY) "折叠上下文失败" else "整理记忆失败"
            error("$actionLabel：$streamError")
        }

        val rawOutput = textBuf.toString().trim()
        require(rawOutput.isNotEmpty()) { "模型未返回整理结果" }

        val parsed = parseCompactionPayload(rawOutput)
        val now = nowProvider()

        var userUpdated = false
        var memoryUpdated = false
        var dailyPath: String? = null

        if (mode == CompactionMode.FULL_MEMORY) {
            parsed.userProfileMd?.trim()?.let { nextUser ->
                if (nextUser.isNotEmpty() && nextUser != currentUser.trim()) {
                    memoryStore.writeUserProfile(nextUser)
                    userUpdated = true
                }
            }

            parsed.memoryMd?.trim()?.let { nextMem ->
                if (nextMem.isNotEmpty() && nextMem != currentMemory.trim()) {
                    memoryStore.writeLongTermMemory(nextMem)
                    memoryUpdated = true
                }
            }

            val dailyText = parsed.dailyNote?.trim().orEmpty().ifEmpty { parsed.summary }
            dailyPath = memoryStore.appendDailyLog(dailyText, timestampMs = now)
        }

        val turnCount = segment.count { it.role == MessageRole.USER }.coerceAtLeast(1)
        CompactionOutcome(
            checkpoint = CompactionCheckpointMeta(
                summary = parsed.summary.trim(),
                compactedTurnCount = turnCount,
                dailyLogPath = dailyPath,
                createdAt = now,
                contextOnly = mode == CompactionMode.CONTEXT_ONLY,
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
        val formatted = ArrayList<String>(messages.size)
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
            formatted.add("[$roleLabel]\n$body\n\n")
        }
        // Preserve the most recent turns when the uncompacted segment exceeds the budget.
        val keptReversed = ArrayList<String>(formatted.size)
        var usedChars = 0
        var truncated = false
        for (i in formatted.indices.reversed()) {
            val chunk = formatted[i]
            if (usedChars + chunk.length > MAX_TRANSCRIPT_CHARS) {
                truncated = true
                break
            }
            keptReversed.add(chunk)
            usedChars += chunk.length
        }
        keptReversed.reverse()
        val sb = StringBuilder(usedChars + 64)
        if (truncated) {
            sb.append("... (earlier turns truncated for length)\n\n")
        }
        for (chunk in keptReversed) {
            sb.append(chunk)
        }
        return sb.toString().trim()
    }

    companion object {
        const val SUGGESTION_CONTEXT_RATIO: Double = 0.75
        const val AUTO_COMPACT_CONTEXT_RATIO: Double = 0.90
        const val MIN_UNCOMPACTED_TURNS_FOR_SUGGESTION: Int = 2
        const val FALLBACK_AUTO_COMPACT_CHARS: Int = 180_000
        private const val MAX_SINGLE_MESSAGE_CHARS: Int = 2_400
        private const val MAX_TRANSCRIPT_CHARS: Int = 48_000
        private const val MAX_FALLBACK_SUMMARY_CHARS: Int = 2_000

        fun effectiveSuggestTokenThreshold(
            contextWindow: Int?,
            settings: AgentSettings = AgentSettings(),
        ): Int {
            val cap = settings.normalized().compactionSuggestTokens
            return if (contextWindow != null && contextWindow > 0) {
                minOf((contextWindow * SUGGESTION_CONTEXT_RATIO).toInt(), cap)
            } else {
                cap
            }
        }

        fun effectiveAutoTokenThreshold(
            contextWindow: Int?,
            settings: AgentSettings = AgentSettings(),
        ): Int {
            val cap = settings.normalized().compactionAutoTokens
            return if (contextWindow != null && contextWindow > 0) {
                minOf((contextWindow * AUTO_COMPACT_CONTEXT_RATIO).toInt(), cap)
            } else {
                cap
            }
        }

        fun latestContextInputTokens(conversation: Conversation?): Int? {
            if (conversation == null || !conversation.isRhoAgent) return null
            val active = conversation.activeMessages()
            val checkpointIdx = active.indexOfLast { it.compactionMeta != null }
            val uncompacted = if (checkpointIdx >= 0) active.subList(checkpointIdx + 1, active.size) else active
            return uncompacted
                .lastOrNull { it.role == MessageRole.ASSISTANT && it.usage != null }
                ?.usage
                ?.latestRequest
                ?.inputTokens
        }

        /**
         * Returns true when uncompacted conversation exceeds the effective token cap
         * (`min(contextWindow * 75%, settings.compactionSuggestTokens)`) or turn threshold.
         */
        fun shouldSuggestCompaction(
            conversation: Conversation?,
            contextWindow: Int?,
            settings: AgentSettings = AgentSettings(),
        ): Boolean {
            if (conversation == null || !conversation.isRhoAgent) return false
            val norm = settings.normalized()
            val active = conversation.activeMessages()
            val checkpointIdx = active.indexOfLast { it.compactionMeta != null }
            val uncompacted = if (checkpointIdx >= 0) active.subList(checkpointIdx + 1, active.size) else active
            val turnCount = uncompacted.count { it.role == MessageRole.USER }
            if (turnCount < MIN_UNCOMPACTED_TURNS_FOR_SUGGESTION) return false
            if (turnCount >= norm.compactionSuggestTurns) return true
            val latestInputTokens = uncompacted
                .lastOrNull { it.role == MessageRole.ASSISTANT && it.usage != null }
                ?.usage
                ?.latestRequest
                ?.inputTokens
                ?: return false
            return latestInputTokens >= effectiveSuggestTokenThreshold(contextWindow, norm)
        }

        /**
         * Determines whether sending a new message should first auto-fold the uncompacted context
         * (either because tokens hit the auto-fold ceiling, or because the conversation sat idle
         * longer than [AgentSettings.idleFoldHours] with enough accumulated turns).
         */
        fun resolveAutoCompactBeforeSend(
            conversation: Conversation?,
            contextWindow: Int?,
            settings: AgentSettings = AgentSettings(),
            nowMs: Long = System.currentTimeMillis(),
        ): AutoCompactionReason? {
            if (conversation == null || !conversation.isRhoAgent) return null
            val norm = settings.normalized()
            val active = conversation.activeMessages()
            val checkpointIdx = active.indexOfLast { it.compactionMeta != null }
            val uncompacted = if (checkpointIdx >= 0) active.subList(checkpointIdx + 1, active.size) else active
            val turnCount = uncompacted.count { it.role == MessageRole.USER }
            if (turnCount < MIN_UNCOMPACTED_TURNS_FOR_SUGGESTION) return null

            val latestInputTokens = uncompacted
                .lastOrNull { it.role == MessageRole.ASSISTANT && it.usage != null }
                ?.usage
                ?.latestRequest
                ?.inputTokens
            if (latestInputTokens != null) {
                if (latestInputTokens >= effectiveAutoTokenThreshold(contextWindow, norm)) {
                    return AutoCompactionReason.TOKEN_LIMIT
                }
            } else {
                val totalChars = uncompacted.sumOf { msg ->
                    if (msg.role == MessageRole.ASSISTANT) msg.finalReplyText.length else msg.plainText.length
                }
                if (totalChars >= FALLBACK_AUTO_COMPACT_CHARS) {
                    return AutoCompactionReason.TOKEN_LIMIT
                }
            }

            if (norm.idleFoldEnabled && turnCount >= norm.idleFoldMinTurns) {
                val lastInteractionAt = uncompacted
                    .lastOrNull { it.role == MessageRole.USER || it.role == MessageRole.ASSISTANT }
                    ?.createdAt
                if (lastInteractionAt != null && nowMs - lastInteractionAt >= norm.idleFoldHours * 3_600_000L) {
                    return AutoCompactionReason.IDLE_GAP
                }
            }
            return null
        }

        fun shouldAutoCompactBeforeSend(
            conversation: Conversation?,
            contextWindow: Int?,
            settings: AgentSettings = AgentSettings(),
            nowMs: Long = System.currentTimeMillis(),
        ): Boolean = resolveAutoCompactBeforeSend(conversation, contextWindow, settings, nowMs) != null

        fun uncompactedMessageCount(conversation: Conversation?): Int {
            if (conversation == null || !conversation.isRhoAgent) return 0
            val active = conversation.activeMessages()
            val checkpointIdx = active.indexOfLast { it.compactionMeta != null }
            val tail = if (checkpointIdx >= 0) active.subList(checkpointIdx + 1, active.size) else active
            return tail.count { it.role == MessageRole.USER || it.role == MessageRole.ASSISTANT }
        }
    }
}
