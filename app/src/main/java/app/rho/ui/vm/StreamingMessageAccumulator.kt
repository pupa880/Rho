package app.rho.ui.vm

import app.rho.core.model.ContentBlock
import app.rho.core.model.ToolCallStatus
import app.rho.core.model.ToolImageRef

/**
 * Mutable, thread-safe streaming accumulator for an in-flight assistant message.
 *
 * Appends reasoning, text, and tool-call argument deltas in-place via [StringBuilder] in O(1)
 * amortized time instead of copying the block list and concatenating strings on every token,
 * materializing immutable [ContentBlock] snapshots only when flushing to UI or persisting.
 */
internal class StreamingMessageAccumulator(
    initialBlocks: List<ContentBlock> = emptyList(),
    initialGroupDurations: Map<String, Long> = emptyMap(),
    initialActiveGroupId: String? = null,
    initialTrailingActive: Boolean = false,
    startMs: Long = System.currentTimeMillis(),
) {
    private sealed interface Entry {
        fun toImmutable(finalized: Boolean, cancelled: Boolean): ContentBlock

        class Thinking(
            val id: String,
            val text: StringBuilder,
            var isStreaming: Boolean,
            var durationMs: Long,
            var startedAtMs: Long?,
        ) : Entry {
            override fun toImmutable(finalized: Boolean, cancelled: Boolean): ContentBlock =
                ContentBlock.ThinkingBlock(
                    id = id,
                    text = text.toString(),
                    isStreaming = if (finalized) false else isStreaming,
                    durationMs = durationMs,
                )
        }

        class Text(
            val id: String,
            val text: StringBuilder,
        ) : Entry {
            override fun toImmutable(finalized: Boolean, cancelled: Boolean): ContentBlock =
                ContentBlock.TextBlock(
                    id = id,
                    text = text.toString(),
                )
        }

        class ToolCall(
            val id: String,
            var name: String,
            val arguments: StringBuilder,
            var result: String?,
            var protocolOutput: String?,
            var images: List<ToolImageRef>,
            var status: ToolCallStatus,
            var durationMs: Long,
            var startedAtMs: Long,
        ) : Entry {
            override fun toImmutable(finalized: Boolean, cancelled: Boolean): ContentBlock {
                val effectiveStatus = if (finalized && status == ToolCallStatus.RUNNING) {
                    if (cancelled) ToolCallStatus.CANCELLED else ToolCallStatus.DONE
                } else {
                    status
                }
                return ContentBlock.ToolCallBlock(
                    id = id,
                    name = name,
                    arguments = arguments.toString(),
                    result = result,
                    protocolOutput = protocolOutput,
                    images = images,
                    status = effectiveStatus,
                    durationMs = durationMs,
                )
            }
        }

        class Static(val block: ContentBlock) : Entry {
            override fun toImmutable(finalized: Boolean, cancelled: Boolean): ContentBlock = block
        }
    }

    private val lock = Any()
    private val entries = mutableListOf<Entry>()
    private val toolEntriesById = HashMap<String, Entry.ToolCall>()
    private val groupDurations = LinkedHashMap(initialGroupDurations)
    private var activeGroupId: String? = if (initialTrailingActive) initialActiveGroupId else null
    private var activeGroupBaseMs: Long = activeGroupId?.let { groupDurations[it] ?: 0L } ?: 0L
    private var activeGroupStartMs: Long? = if (initialTrailingActive && activeGroupId != null) startMs else null

    init {
        for (block in initialBlocks) {
            when (block) {
                is ContentBlock.ThinkingBlock -> entries.add(
                    Entry.Thinking(
                        id = block.id,
                        text = StringBuilder(block.text),
                        isStreaming = block.isStreaming,
                        durationMs = block.durationMs,
                        startedAtMs = if (block.isStreaming) startMs else null,
                    )
                )
                is ContentBlock.TextBlock -> entries.add(
                    Entry.Text(id = block.id, text = StringBuilder(block.text))
                )
                is ContentBlock.ToolCallBlock -> {
                    val entry = Entry.ToolCall(
                        id = block.id,
                        name = block.name,
                        arguments = StringBuilder(block.arguments),
                        result = block.result,
                        protocolOutput = block.protocolOutput,
                        images = block.images,
                        status = block.status,
                        durationMs = block.durationMs,
                        startedAtMs = startMs,
                    )
                    entries.add(entry)
                    toolEntriesById[block.id] = entry
                }
                else -> entries.add(Entry.Static(block))
            }
        }
    }

    private fun ensureActiveGroupLocked(blockId: String, now: Long) {
        val id = activeGroupId ?: blockId.also {
            activeGroupId = it
            activeGroupBaseMs = groupDurations[it] ?: 0L
        }
        if (activeGroupStartMs == null) {
            activeGroupBaseMs = groupDurations[id] ?: 0L
            activeGroupStartMs = now
        }
    }

    private fun updateActiveGroupDurationLocked(now: Long) {
        val id = activeGroupId ?: return
        val started = activeGroupStartMs ?: return
        groupDurations[id] = activeGroupBaseMs + (now - started).coerceAtLeast(0L)
    }

    private fun pauseActiveGroupLocked(now: Long, closeGroup: Boolean = false) {
        updateActiveGroupDurationLocked(now)
        activeGroupBaseMs = activeGroupId?.let { groupDurations[it] ?: 0L } ?: 0L
        activeGroupStartMs = null
        if (closeGroup) {
            activeGroupId = null
            activeGroupBaseMs = 0L
        }
    }

    private fun closeTrailingThinkingLocked(now: Long) {
        val last = entries.lastOrNull() as? Entry.Thinking ?: return
        if (last.isStreaming) {
            last.isStreaming = false
            last.startedAtMs?.let { last.durationMs = (now - it).coerceAtLeast(0L) }
            last.startedAtMs = null
        }
    }

    fun appendReasoning(delta: String, now: Long) = synchronized(lock) {
        val last = entries.lastOrNull()
        if (last is Entry.Thinking && last.isStreaming) {
            last.text.append(delta)
            last.startedAtMs?.let { last.durationMs = (now - it).coerceAtLeast(0L) }
        } else {
            val newId = java.util.UUID.randomUUID().toString()
            ensureActiveGroupLocked(newId, now)
            entries.add(
                Entry.Thinking(
                    id = newId,
                    text = StringBuilder(delta),
                    isStreaming = true,
                    durationMs = 0L,
                    startedAtMs = now,
                )
            )
        }
    }

    /** Returns true if a new tool block was added or its name/status changed (warranting immediate UI flush). */
    fun applyToolCallDelta(
        callId: String,
        name: String?,
        argumentsDelta: String,
        displayStatus: ToolCallStatus,
        now: Long,
    ): Boolean = synchronized(lock) {
        closeTrailingThinkingLocked(now)
        val existing = toolEntriesById[callId]
        if (existing != null) {
            val importantChange = existing.status != displayStatus ||
                (name != null && existing.name != name)
            if (name != null) existing.name = name
            if (argumentsDelta.isNotEmpty()) existing.arguments.append(argumentsDelta)
            existing.status = displayStatus
            existing.durationMs = (now - existing.startedAtMs).coerceAtLeast(0L)
            importantChange
        } else {
            ensureActiveGroupLocked(callId, now)
            val entry = Entry.ToolCall(
                id = callId,
                name = name ?: "tool",
                arguments = StringBuilder(argumentsDelta),
                result = null,
                protocolOutput = null,
                images = emptyList(),
                status = displayStatus,
                durationMs = 0L,
                startedAtMs = now,
            )
            entries.add(entry)
            toolEntriesById[callId] = entry
            true
        }
    }

    fun appendText(delta: String, allowedToolNames: Set<String>, now: Long) = synchronized(lock) {
        closeTrailingThinkingLocked(now)
        for (entry in entries) {
            if (entry is Entry.ToolCall &&
                entry.status == ToolCallStatus.RUNNING &&
                entry.name !in allowedToolNames
            ) {
                entry.status = ToolCallStatus.DONE
                entry.durationMs = (now - entry.startedAtMs).coerceAtLeast(0L)
            }
        }
        val tail = entries.lastOrNull()
        if (tail is Entry.Text) {
            tail.text.append(delta)
            if (activeGroupId != null && tail.text.any { !it.isWhitespace() }) {
                pauseActiveGroupLocked(now, closeGroup = true)
            }
        } else {
            if (delta.any { !it.isWhitespace() }) {
                pauseActiveGroupLocked(now, closeGroup = true)
            }
            entries.add(Entry.Text(id = java.util.UUID.randomUUID().toString(), text = StringBuilder(delta)))
        }
    }

    fun closeTrailingThinking(now: Long) = synchronized(lock) {
        closeTrailingThinkingLocked(now)
    }

    fun markToolExecutionStarted(callId: String, now: Long): Long = synchronized(lock) {
        ensureActiveGroupLocked(callId, now)
        val entry = toolEntriesById[callId]
        if (entry != null) {
            entry.startedAtMs
        } else {
            now
        }
    }

    fun updateToolProgress(callId: String, progressText: String, callStartMs: Long, now: Long): Boolean =
        synchronized(lock) {
            val entry = toolEntriesById[callId] ?: return@synchronized false
            if (entry.status != ToolCallStatus.RUNNING) return@synchronized false
            entry.result = progressText
            entry.durationMs = (now - callStartMs).coerceAtLeast(1L)
            true
        }

    fun finishToolExecution(
        callId: String,
        displayResult: String,
        protocolOutput: String,
        images: List<ToolImageRef>,
        durationMs: Long,
        isError: Boolean,
    ): Boolean = synchronized(lock) {
        val entry = toolEntriesById[callId] ?: return@synchronized false
        entry.result = displayResult
        entry.protocolOutput = protocolOutput
        entry.images = images
        entry.durationMs = durationMs.coerceAtLeast(1L)
        entry.status = if (isError) ToolCallStatus.ERROR else ToolCallStatus.DONE
        true
    }

    fun snapshotBlocks(finalized: Boolean = false, cancelled: Boolean = false): List<ContentBlock> =
        synchronized(lock) {
            if (entries.isEmpty()) return@synchronized emptyList()
            ArrayList<ContentBlock>(entries.size).apply {
                for (entry in entries) {
                    add(entry.toImmutable(finalized = finalized, cancelled = cancelled))
                }
            }
        }

    fun snapshotGroupDurations(now: Long, pause: Boolean = false): Map<String, Long> =
        synchronized(lock) {
            if (pause) pauseActiveGroupLocked(now) else updateActiveGroupDurationLocked(now)
            if (groupDurations.isEmpty()) emptyMap() else LinkedHashMap(groupDurations)
        }
}
