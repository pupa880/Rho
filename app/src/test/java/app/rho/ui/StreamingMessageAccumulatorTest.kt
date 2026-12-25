package app.rho.ui

import app.rho.core.model.ContentBlock
import app.rho.core.model.ToolCallStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamingMessageAccumulatorTest {

    @Test
    fun appendsReasoningToolsAndTextInPlaceAndFinalizesCleanly() {
        val acc = StreamingMessageAccumulator(startMs = 1000L)

        acc.appendReasoning("step 1 ", now = 1100L)
        acc.appendReasoning("step 2", now = 1350L)

        val liveAfterThinking = acc.snapshotBlocks()
        assertEquals(1, liveAfterThinking.size)
        val tb = liveAfterThinking[0] as ContentBlock.ThinkingBlock
        assertEquals("step 1 step 2", tb.text)
        assertTrue(tb.isStreaming)
        assertEquals(250L, tb.durationMs)

        val addedTool = acc.applyToolCallDelta(
            callId = "c1",
            name = "web_search",
            argumentsDelta = "{\"q\":",
            displayStatus = ToolCallStatus.RUNNING,
            now = 1500L,
        )
        assertTrue(addedTool)

        val argsOnly = acc.applyToolCallDelta(
            callId = "c1",
            name = "web_search",
            argumentsDelta = "\"rho\"}",
            displayStatus = ToolCallStatus.RUNNING,
            now = 1550L,
        )
        assertFalse(argsOnly)

        acc.finishToolExecution(
            callId = "c1",
            displayResult = "ok",
            protocolOutput = "raw ok",
            images = emptyList(),
            durationMs = 300L,
            isError = false,
        )

        acc.appendText("Hello ", allowedToolNames = setOf("web_search"), now = 2000L)
        acc.appendText("world", allowedToolNames = setOf("web_search"), now = 2050L)

        val finalBlocks = acc.snapshotBlocks(finalized = true, cancelled = false)
        assertEquals(3, finalBlocks.size)
        val finalThinking = finalBlocks[0] as ContentBlock.ThinkingBlock
        assertFalse(finalThinking.isStreaming)
        assertEquals(400L, finalThinking.durationMs)
        val finalTool = finalBlocks[1] as ContentBlock.ToolCallBlock
        assertEquals("{\"q\":\"rho\"}", finalTool.arguments)
        assertEquals(ToolCallStatus.DONE, finalTool.status)
        assertEquals("ok", finalTool.result)
        val finalText = finalBlocks[2] as ContentBlock.TextBlock
        assertEquals("Hello world", finalText.text)
    }

    @Test
    fun cancelledFinalizeMarksRunningToolsAsCancelled() {
        val acc = StreamingMessageAccumulator(startMs = 1000L)
        acc.applyToolCallDelta(
            callId = "c1",
            name = "run_js",
            argumentsDelta = "1+1",
            displayStatus = ToolCallStatus.RUNNING,
            now = 1100L,
        )
        val cancelled = acc.snapshotBlocks(finalized = true, cancelled = true)
        val tool = cancelled.single() as ContentBlock.ToolCallBlock
        assertEquals(ToolCallStatus.CANCELLED, tool.status)
    }
}
