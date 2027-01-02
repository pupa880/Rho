package app.rho.core.protocol.agent

import app.rho.core.model.ContentBlock
import app.rho.core.model.ToolCallStatus
import app.rho.core.model.ToolImageRef
import app.rho.core.protocol.llm.ToolCallExecutionResult
import app.rho.core.protocol.llm.ToolCallInvocation
import app.rho.core.protocol.llm.ToolImageAttachment
import app.rho.core.protocol.llm.ToolImageResolver
import app.rho.core.protocol.llm.ToolLoopExchange

/**
 * Snapshot reconstructed from an interrupted or errored assistant message so Rho can retry only
 * the failed round while keeping all previously completed thinking and tool-call rounds intact.
 */
data class ToolLoopResumeState(
    val preservedBlocks: List<ContentBlock>,
    val toolExchanges: List<ToolLoopExchange>,
) {
    val hasCompletedToolRounds: Boolean
        get() = toolExchanges.isNotEmpty()
}

/**
 * Walks [blocks] and extracts every complete assistant tool-calling round (contiguous [ContentBlock.ToolCallBlock]
 * entries where every call has finished with [ToolCallStatus.DONE] or [ToolCallStatus.ERROR]).
 * Any trailing partial round (incomplete text, partial thinking, or running/cancelled tool calls) is dropped
 * so retrying sends valid protocol history and appends the new round cleanly onto the same message.
 */
fun extractToolLoopResumeState(
    blocks: List<ContentBlock>,
    imageResolver: (ToolImageRef) -> ToolImageAttachment? = { null },
): ToolLoopResumeState {
    if (blocks.isEmpty()) {
        return ToolLoopResumeState(emptyList(), emptyList())
    }

    val exchanges = ArrayList<ToolLoopExchange>()
    var lastCompletedRoundEndIdx = -1

    val roundText = StringBuilder()
    val roundReasoning = StringBuilder()
    val roundTools = ArrayList<ContentBlock.ToolCallBlock>()
    var roundToolsEndIdx = -1

    fun flushToolRound(): Boolean {
        if (roundTools.isEmpty()) return true
        val allFinished = roundTools.all {
            it.status == ToolCallStatus.DONE || it.status == ToolCallStatus.ERROR
        }
        if (!allFinished) return false

        val calls = roundTools.map { blk ->
            ToolCallInvocation(
                id = blk.id,
                name = blk.name,
                arguments = blk.arguments,
            )
        }
        val results = roundTools.map { blk ->
            ToolCallExecutionResult(
                callId = blk.id,
                name = blk.name,
                output = blk.protocolOutput ?: blk.result.orEmpty(),
                images = if (blk.images.isEmpty()) emptyList() else blk.images.mapNotNull(imageResolver),
            )
        }
        exchanges.add(
            ToolLoopExchange(
                assistantText = roundText.toString(),
                reasoningContent = roundReasoning.toString().takeIf { it.isNotEmpty() },
                calls = calls,
                results = results,
            )
        )
        lastCompletedRoundEndIdx = roundToolsEndIdx
        roundText.setLength(0)
        roundReasoning.setLength(0)
        roundTools.clear()
        roundToolsEndIdx = -1
        return true
    }

    for (idx in blocks.indices) {
        when (val blk = blocks[idx]) {
            is ContentBlock.ToolCallBlock -> {
                roundTools.add(blk)
                roundToolsEndIdx = idx
            }

            is ContentBlock.ThinkingBlock -> {
                if (roundTools.isNotEmpty() && !flushToolRound()) break
                if (blk.text.isNotEmpty()) {
                    if (roundReasoning.isNotEmpty()) roundReasoning.append("\n")
                    roundReasoning.append(blk.text)
                }
            }

            is ContentBlock.TextBlock -> {
                if (roundTools.isNotEmpty() && !flushToolRound()) break
                if (blk.text.isNotEmpty()) {
                    roundText.append(blk.text)
                }
            }

            is ContentBlock.QuoteBlock -> {
                if (roundTools.isNotEmpty() && !flushToolRound()) break
            }
        }
    }

    if (roundTools.isNotEmpty()) {
        flushToolRound()
    }

    val preserved = if (lastCompletedRoundEndIdx >= 0) {
        blocks.subList(0, lastCompletedRoundEndIdx + 1).map { blk ->
            if (blk is ContentBlock.ThinkingBlock && blk.isStreaming) blk.copy(isStreaming = false) else blk
        }
    } else {
        emptyList()
    }
    return ToolLoopResumeState(
        preservedBlocks = preserved,
        toolExchanges = exchanges,
    )
}

/**
 * Protocol representation of a persisted assistant message: completed tool-calling exchanges
 * (with tool outputs and resolved images) followed by any remaining assistant text.
 */
data class AssistantProtocolHistory(
    val toolExchanges: List<ToolLoopExchange>,
    val trailingText: String,
)

/**
 * Decomposes a persisted assistant message's ordered [blocks] into valid protocol tool exchanges
 * plus any trailing assistant text. Incomplete/cancelled tool calls are dropped so requests never
 * contain unmatched `tool_calls`/`function_call` items.
 */
fun decomposeAssistantMessageForProtocol(
    blocks: List<ContentBlock>,
    includeImages: Boolean,
    imageResolver: ToolImageResolver = { null },
): AssistantProtocolHistory {
    if (blocks.isEmpty()) {
        return AssistantProtocolHistory(emptyList(), "")
    }

    val exchanges = ArrayList<ToolLoopExchange>()
    val trailingParts = ArrayList<String>()

    val roundTextParts = ArrayList<String>()
    val roundReasoning = StringBuilder()
    val roundTools = ArrayList<ContentBlock.ToolCallBlock>()
    var droppingIncompleteTrailing = false

    fun formatQuote(raw: String): String? = raw
        .trim { it.isWhitespace() || it == '\u00A0' || it == '\u3000' }
        .takeIf { it.isNotEmpty() }
        ?.let { "\"$it\"" }

    fun flushRound(): Boolean {
        if (roundTools.isEmpty()) return true
        val allFinished = roundTools.all {
            it.status == ToolCallStatus.DONE || it.status == ToolCallStatus.ERROR
        }
        if (!allFinished) {
            if (roundTextParts.isNotEmpty()) {
                trailingParts.addAll(roundTextParts)
                roundTextParts.clear()
            }
            roundReasoning.setLength(0)
            roundTools.clear()
            return false
        }

        val calls = roundTools.map { blk ->
            ToolCallInvocation(
                id = blk.id,
                name = blk.name,
                arguments = blk.arguments,
            )
        }
        val results = roundTools.map { blk ->
            val baseOutput = blk.protocolOutput ?: blk.result.orEmpty()
            val (finalOutput, resolvedImages) = resolveToolOutputAndImages(
                baseOutput = baseOutput,
                refs = blk.images,
                includeImages = includeImages,
                imageResolver = imageResolver,
            )
            ToolCallExecutionResult(
                callId = blk.id,
                name = blk.name,
                output = finalOutput,
                images = resolvedImages,
            )
        }
        exchanges.add(
            ToolLoopExchange(
                assistantText = roundTextParts.joinToString("\n\n"),
                reasoningContent = roundReasoning.toString().takeIf { it.isNotEmpty() },
                calls = calls,
                results = results,
            )
        )
        roundTextParts.clear()
        roundReasoning.setLength(0)
        roundTools.clear()
        return true
    }

    for (blk in blocks) {
        when (blk) {
            is ContentBlock.ToolCallBlock -> {
                if (!droppingIncompleteTrailing) {
                    roundTools.add(blk)
                }
            }

            is ContentBlock.ThinkingBlock -> {
                if (roundTools.isNotEmpty() && !flushRound()) {
                    droppingIncompleteTrailing = true
                    continue
                }
                if (!droppingIncompleteTrailing && blk.text.isNotEmpty()) {
                    if (roundReasoning.isNotEmpty()) roundReasoning.append("\n")
                    roundReasoning.append(blk.text)
                }
            }

            is ContentBlock.TextBlock -> {
                if (roundTools.isNotEmpty() && !flushRound()) {
                    droppingIncompleteTrailing = true
                }
                if (blk.text.isNotEmpty()) {
                    if (droppingIncompleteTrailing) trailingParts.add(blk.text)
                    else roundTextParts.add(blk.text)
                }
            }

            is ContentBlock.QuoteBlock -> {
                if (roundTools.isNotEmpty() && !flushRound()) {
                    droppingIncompleteTrailing = true
                }
                formatQuote(blk.text)?.let { q ->
                    if (droppingIncompleteTrailing) trailingParts.add(q)
                    else roundTextParts.add(q)
                }
            }
        }
    }

    if (roundTools.isNotEmpty()) {
        flushRound()
    }
    if (roundTextParts.isNotEmpty()) {
        trailingParts.addAll(roundTextParts)
    }

    return AssistantProtocolHistory(
        toolExchanges = exchanges,
        trailingText = trailingParts.joinToString("\n\n"),
    )
}

private fun resolveToolOutputAndImages(
    baseOutput: String,
    refs: List<ToolImageRef>,
    includeImages: Boolean,
    imageResolver: ToolImageResolver,
): Pair<String, List<ToolImageAttachment>> {
    if (refs.isEmpty()) return baseOutput to emptyList()
    if (!includeImages) {
        val labels = refs.mapNotNull { it.sourceLabel.takeIf(String::isNotBlank) }.distinct().joinToString("、")
        val target = if (labels.isNotEmpty()) "（$labels）" else ""
        val note = "[工具返回的图片$target 因当前模型不支持图片输入，未发送图片内容]"
        val merged = if (baseOutput.isBlank()) note else "$baseOutput\n$note"
        return merged to emptyList()
    }
    val resolved = ArrayList<ToolImageAttachment>(refs.size)
    val missingLabels = ArrayList<String>()
    for (ref in refs) {
        val loaded = imageResolver(ref)
        if (loaded != null) {
            resolved.add(loaded)
        } else {
            missingLabels.add(ref.sourceLabel.ifBlank { "图片" })
        }
    }
    if (missingLabels.isEmpty()) return baseOutput to resolved
    val note = "[工具返回的图片（${missingLabels.distinct().joinToString("、")}）无法读取，未附带图片内容]"
    val merged = if (baseOutput.isBlank()) note else "$baseOutput\n$note"
    return merged to resolved
}
