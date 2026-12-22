package app.rho.core.protocol

import app.rho.core.model.ContentBlock
import app.rho.core.model.ToolCallStatus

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
fun extractToolLoopResumeState(blocks: List<ContentBlock>): ToolLoopResumeState {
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
