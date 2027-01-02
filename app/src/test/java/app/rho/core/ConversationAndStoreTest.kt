package app.rho.core

import app.rho.core.data.JsonStore
import app.rho.core.data.RhoRepository
import app.rho.core.model.Attachment
import app.rho.core.model.ChatMessage
import app.rho.core.model.ContentBlock
import app.rho.core.model.Conversation
import app.rho.core.model.LlmProtocolType
import app.rho.core.model.MessageRole
import app.rho.core.model.Modality
import app.rho.core.model.ModelConfig
import app.rho.core.model.ProviderConfig
import app.rho.core.model.ToolCallStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class ConversationAndStoreTest {

    @Test
    fun jsonStore_andConversationResponseIdInvalidation() {
        val dir = Files.createTempDirectory("rho-store-test").toFile()
        try {
            val store = JsonStore(dir)
            val provider = ProviderConfig(
                name = "OpenAI",
                protocol = LlmProtocolType.OPENAI_RESPONSES,
                baseUrl = "https://api.openai.com/v1",
                apiKey = "",
                models = listOf(ModelConfig(id = "gpt-5")),
            )
            store.saveProviders(listOf(provider))
            assertEquals(provider.name, store.loadProviders().single().name)

            val conv = Conversation.fromLinear(
                messages = listOf(
                    ChatMessage.user("hi"),
                    ChatMessage(
                        role = MessageRole.ASSISTANT,
                        blocks = listOf(ContentBlock.TextBlock(text = "hello")),
                        providerId = provider.id,
                        modelId = "gpt-5",
                        responseId = "resp_123",
                    ),
                )
            )
            store.saveConversations(listOf(conv))
            val loaded = store.loadConversations().single()
            assertEquals("resp_123", loaded.lastResponseIdFor(provider.id, "gpt-5"))
            assertNull(loaded.lastResponseIdFor(provider.id, "other-model"))
            assertNull(loaded.lastResponseIdFor("other-provider", "gpt-5"))

            val interruptedConv = Conversation.fromLinear(
                messages = listOf(
                    ChatMessage.user("hi"),
                    ChatMessage(
                        role = MessageRole.ASSISTANT,
                        blocks = listOf(
                            ContentBlock.ToolCallBlock(id = "t1", name = "web_search", status = ToolCallStatus.CANCELLED, result = "已停止"),
                        ),
                        providerId = provider.id,
                        modelId = "gpt-5",
                        responseId = "resp_incomplete",
                        isInterrupted = true,
                    ),
                )
            )
            store.saveConversations(listOf(interruptedConv))
            val loadedInterrupted = store.loadConversations().single()
            assertNull(loadedInterrupted.lastResponseIdFor(provider.id, "gpt-5"))
            val lastMsg = loadedInterrupted.activeMessages().last()
            assertTrue(lastMsg.isInterrupted)
            assertEquals(ToolCallStatus.CANCELLED, (lastMsg.blocks.single() as ContentBlock.ToolCallBlock).status)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun conversationTree_branchesSwitchAndRememberSubBranch() {
        val dir = Files.createTempDirectory("rho-tree-test").toFile()
        try {
            val store = JsonStore(dir)
            val u1 = ChatMessage.user("问题1", parentId = null)
            val a1v1 = ChatMessage(
                parentId = u1.id,
                role = MessageRole.ASSISTANT,
                blocks = listOf(ContentBlock.TextBlock(text = "回答1-v1")),
                providerId = "p1",
                modelId = "m1",
                responseId = "resp_a1_v1",
            )
            val u2 = ChatMessage.user("追问1", parentId = a1v1.id)
            val a2 = ChatMessage(
                parentId = u2.id,
                role = MessageRole.ASSISTANT,
                blocks = listOf(ContentBlock.TextBlock(text = "追答1")),
                providerId = "p1",
                modelId = "m1",
                responseId = "resp_a2",
            )

            var conv = Conversation()
                .appendMessage(u1)
                .appendMessage(a1v1)
                .appendMessage(u2)
                .appendMessage(a2)

            assertTrue(conv.branchInfoMap().isEmpty())
            assertEquals(listOf(u1.id, a1v1.id, u2.id, a2.id), conv.activeMessages().map { it.id })

            val a1v2 = ChatMessage(
                parentId = u1.id,
                role = MessageRole.ASSISTANT,
                blocks = listOf(ContentBlock.TextBlock(text = "回答1-v2")),
                providerId = "p1",
                modelId = "m1",
                responseId = "resp_a1_v2",
            )
            conv = conv.appendMessage(a1v2)
            assertEquals(listOf(u1.id, a1v2.id), conv.activeMessages().map { it.id })
            assertEquals("resp_a1_v2", conv.lastResponseIdFor("p1", "m1"))
            val a1v2Info = conv.branchInfoFor(a1v2.id)
            assertNotNull(a1v2Info)
            assertEquals(1, a1v2Info!!.index)
            assertEquals(2, a1v2Info.count)
            assertEquals(a1v1.id, a1v2Info.prevId)
            assertNull(a1v2Info.nextId)

            val u1v2 = ChatMessage.user("问题1-改", parentId = null)
            conv = conv.appendMessage(u1v2)
            assertEquals(listOf(u1v2.id), conv.activeMessages().map { it.id })
            assertNull(conv.lastResponseIdFor("p1", "m1"))
            assertEquals(1, conv.branchInfoFor(u1v2.id)!!.index)
            assertEquals(2, conv.branchInfoFor(u1v2.id)!!.count)

            conv = conv.switchBranch(u1.id)
            assertEquals(listOf(u1.id, a1v2.id), conv.activeMessages().map { it.id })

            conv = conv.switchBranch(a1v1.id)
            assertEquals(listOf(u1.id, a1v1.id, u2.id, a2.id), conv.activeMessages().map { it.id })
            assertEquals("resp_a2", conv.lastResponseIdFor("p1", "m1"))

            store.saveConversations(listOf(conv))
            val loaded = store.loadConversations().single()
            assertEquals(conv.activeMessages().map { it.id }, loaded.activeMessages().map { it.id })
            assertEquals(2, loaded.branchInfoFor(u1.id)!!.count)
            assertEquals(2, loaded.branchInfoFor(a1v1.id)!!.count)
            assertEquals(listOf(u1.id, a1v2.id), loaded.switchBranch(a1v2.id).activeMessages().map { it.id })
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun repository_asyncPersistenceCoalescesAndFlushesLatestState() = kotlinx.coroutines.test.runTest {
        val dir = Files.createTempDirectory("rho-async-persist-test").toFile()
        try {
            val repo = RhoRepository(
                dataDir = dir,
                persistDispatcher = kotlinx.coroutines.Dispatchers.IO,
            )
            val base = Conversation().appendMessage(ChatMessage.user("第一条消息"))
            repeat(5) { step ->
                repo.conversationStore.upsertConversation(
                    base.copy(
                        title = "标题-$step",
                        isTitleCustom = true,
                        updatedAt = 1000L + step,
                    )
                )
            }
            repo.providerStore.updateSettings { it.copy(onboardingCompleted = true) }
            repo.flushPersistence()

            val store = JsonStore(dir)
            val loadedConvs = store.loadConversations()
            assertEquals(1, loadedConvs.size)
            assertEquals("标题-4", loadedConvs.single().title)
            assertTrue(store.loadSettings().onboardingCompleted)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun jsonStore_usesCompactJsonAndReadsLegacyPrettyJson() {
        val dir = Files.createTempDirectory("rho-compact-store-test").toFile()
        try {
            val store = JsonStore(dir)
            val conv = Conversation.fromLinear(
                messages = listOf(ChatMessage.user("hello compact")),
                title = "紧凑存储",
                isTitleCustom = true,
            )
            store.saveConversations(listOf(conv))
            val convFile = File(dir, "conversations.json")
            val rawCompact = convFile.readText()
            assertFalse("conversations.json should be compact single-line JSON", rawCompact.contains('\n'))
            val loaded = store.loadConversations().single()
            assertEquals(conv.id, loaded.id)
            assertEquals("紧凑存储", loaded.title)
            assertEquals("hello compact", loaded.activeMessages().single().plainText)

            // Verify legacy pretty-printed files remain readable.
            val legacyPretty = JsonStore.PrettyJson.encodeToString(
                kotlinx.serialization.builtins.ListSerializer(Conversation.serializer()),
                listOf(conv),
            )
            convFile.writeText(legacyPretty)
            val loadedLegacy = store.loadConversations().single()
            assertEquals(conv.id, loadedLegacy.id)
            assertEquals("hello compact", loadedLegacy.activeMessages().single().plainText)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun repository_attachmentOnlyTitleAndDirtyFlush() = kotlinx.coroutines.test.runTest {
        val dir = Files.createTempDirectory("rho-dirty-flush-test").toFile()
        try {
            val repo = RhoRepository(
                dataDir = dir,
                persistDispatcher = kotlinx.coroutines.Dispatchers.IO,
            )
            val att = Attachment(
                modality = Modality.FILE,
                displayName = "季度分析报告_2026_终稿_非常长的文件名测试超过二十八个字符.pdf",
                mimeType = "application/pdf",
                uri = "/tmp/report.pdf",
            )
            val conv = Conversation().appendMessage(ChatMessage.user(text = "", attachments = listOf(att)))
            repo.conversationStore.upsertConversation(conv, persist = false)
            assertEquals(att.displayName.take(28), repo.conversations.value.single().title)
            assertFalse(File(dir, "conversations.json").exists())

            repo.conversationStore.flushConversationsIfDirty()
            repo.flushPersistence()
            val loaded = JsonStore(dir).loadConversations()
            assertEquals(1, loaded.size)
            assertEquals(att.displayName.take(28), loaded.single().title)
        } finally {
            dir.deleteRecursively()
        }
    }
}
