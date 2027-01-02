package app.rho.ui

import app.rho.core.data.ModelRegistry
import app.rho.core.data.PersistentConnectorCache
import app.rho.core.model.ChatMessage
import app.rho.core.model.ConnectorId
import app.rho.core.model.Conversation
import app.rho.core.model.MessageRole
import app.rho.core.protocol.cli.CachedCliEntry
import app.rho.ui.screens.chat.StreamingPrefix
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class BackgroundPreparationTest {
    @get:Rule val temp = TemporaryFolder()

    @Test
    fun deferredRegistryIsNonBlockingAndPublishesOnce() {
        val file = temp.newFile()
        file.writeText("""{"entries":{"test-only-model":{"contextWindow":8192}}}""")
        val registry = ModelRegistry(cacheFile = file, deferCache = true)
        assertFalse(registry.cacheReady.value)
        assertNull(registry.lookup("test-only-model"))
        registry.ensureCacheLoaded()
        assertTrue(registry.cacheReady.value)
        assertEquals(8192, registry.lookup("test-only-model")?.contextWindow)
        file.writeText("{}")
        registry.ensureCacheLoaded()
        assertEquals(8192, registry.lookup("test-only-model")?.contextWindow)
    }

    @Test
    fun cacheReadFailureIsRetryableWithoutDeletingEntries() = runTest {
        val dir = temp.newFolder()
        val cache = PersistentConnectorCache(dir)
        cache.put("a", ConnectorId.BILIBILI, CachedCliEntry("a", "a", 1, 10000), 1)
        val index = dir.resolve("index.json")
        val saved = dir.resolve("saved")
        assertTrue(index.renameTo(saved))
        assertTrue(index.mkdir())
        val reopened = PersistentConnectorCache(dir)
        assertTrue(runCatching { reopened.refreshStats(2) }.isFailure)
        assertTrue(index.delete())
        assertTrue(saved.renameTo(index))
        assertEquals(1, reopened.refreshStats(3).entryCount)
        assertEquals("a", reopened.get("a", 3)?.output)
    }

    private val user = ChatMessage(role = MessageRole.USER)
    private val answer = ChatMessage(role = MessageRole.ASSISTANT, parentId = user.id)
    private val chat = Conversation().appendMessage(user).appendMessage(answer)
    private val prefix = StreamingPrefix(chat, answer, emptyMap(), emptyList())

    @Test
    fun streamMayReuseHistoryThroughTheFinalFooter() {
        val next = chat.updateMessage(answer.id) { it.copy(durationMs = 200) }
        assertSame(next.nodes[answer.id], prefix.matchingTail(next, answer.id))
        assertSame(next.nodes[answer.id], prefix.matchingTail(next, null))
    }

    @Test
    fun otherChatsEditsAndBranchChangesInvalidateStreamingPrefix() {
        assertNull(prefix.matchingTail(chat.copy(id = "other"), answer.id))
        assertNull(prefix.matchingTail(chat.updateMessage(user.id) { it.copy(durationMs = 50) }, answer.id))
        assertNull(prefix.matchingTail(chat.appendMessage(answer.copy(id = "sibling")), answer.id))
        assertNull(prefix.matchingTail(chat.copy(selectedChildByParent = emptyMap()), answer.id))
        assertNull(prefix.matchingTail(chat, "other"))
    }
}
