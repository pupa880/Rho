package app.rho.core

import app.rho.core.data.JsonStore
import app.rho.core.data.RhoRepository
import app.rho.core.data.TextAttachmentValidator
import app.rho.core.data.TextFileCheckResult
import app.rho.core.data.ToolImageStorage
import app.rho.core.data.UserAttachmentStorage
import app.rho.core.model.Attachment
import app.rho.core.model.ChatMessage
import app.rho.core.model.ContentBlock
import app.rho.core.model.Conversation
import app.rho.core.model.LlmProtocolType
import app.rho.core.model.MessageRole
import app.rho.core.model.Modality
import app.rho.core.model.ModelCapabilities
import app.rho.core.model.ModelConfig
import app.rho.core.model.ProviderConfig
import app.rho.core.model.ToolCallStatus
import app.rho.core.protocol.llm.LlmChatRequest
import app.rho.core.protocol.llm.OpenAiChatAdapter
import app.rho.core.protocol.llm.OpenAiResponsesAdapter
import app.rho.core.protocol.llm.ToolImageAttachment
import app.rho.core.protocol.agent.decomposeAssistantMessageForProtocol
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class HistoryResendAndAttachmentsTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `decomposeAssistantMessageForProtocol keeps completed rounds and drops cancelled calls`() {
        val blocks = listOf(
            ContentBlock.ThinkingBlock(text = "先查资料"),
            ContentBlock.ToolCallBlock(
                id = "call_1",
                name = "web_search",
                arguments = """{"query":"rho"}""",
                result = "短预览",
                protocolOutput = "完整搜索结果 1",
                status = ToolCallStatus.DONE,
            ),
            ContentBlock.TextBlock(text = "查到了，再补充一次"),
            ContentBlock.ToolCallBlock(
                id = "call_2",
                name = "web_fetch",
                arguments = """{"url":"https://example.com"}""",
                protocolOutput = "完整网页内容",
                status = ToolCallStatus.DONE,
            ),
            ContentBlock.TextBlock(text = "最终结论"),
        )

        val decomposed = decomposeAssistantMessageForProtocol(blocks, includeImages = false)
        assertEquals(2, decomposed.toolExchanges.size)
        assertEquals("先查资料", decomposed.toolExchanges[0].reasoningContent)
        assertEquals("完整搜索结果 1", decomposed.toolExchanges[0].results.single().output)
        assertEquals("查到了，再补充一次", decomposed.toolExchanges[1].assistantText)
        assertEquals("完整网页内容", decomposed.toolExchanges[1].results.single().output)
        assertEquals("最终结论", decomposed.trailingText)

        // Cancelled trailing tool batch must be dropped while keeping text before it.
        val withCancelled = listOf(
            ContentBlock.TextBlock(text = "已完成部分"),
            ContentBlock.ToolCallBlock(
                id = "call_cancelled",
                name = "run_js",
                arguments = "{}",
                result = "已停止",
                status = ToolCallStatus.CANCELLED,
            ),
        )
        val decomposedCancelled = decomposeAssistantMessageForProtocol(withCancelled, includeImages = false)
        assertTrue(decomposedCancelled.toolExchanges.isEmpty())
        assertEquals("已完成部分", decomposedCancelled.trailingText)
    }

    @Test
    fun `openAiChatAdapter resends historical tool calls outputs tool images and text files`() = runTest {
        val dataDir = tempFolder.newFolder("chat_resend")
        val toolStorage = ToolImageStorage(File(dataDir, "tool_images"))
        val savedToolImg = toolStorage.save(
            conversationId = "c1",
            attachment = ToolImageAttachment(
                dataUrl = "data:image/png;base64,iVBORw0KGgo=",
                mimeType = "image/png",
                sourceLabel = "chart.png",
                detail = "high",
            ),
            width = 100,
            height = 100,
            byteSize = 8,
        )!!
        val userStorage = UserAttachmentStorage(File(dataDir, "attachments"))
        val textAtt = userStorage.saveBytes(
            scopeId = "c1",
            bytes = "hello from file".toByteArray(Charsets.UTF_8),
            modality = Modality.FILE,
            displayName = "notes.md",
            mimeType = "text/markdown",
        )!!

        val history = listOf(
            ChatMessage.user("请看文件和图", attachments = listOf(textAtt)),
            ChatMessage(
                role = MessageRole.ASSISTANT,
                blocks = listOf(
                    ContentBlock.ToolCallBlock(
                        id = "call_read_img",
                        name = "read_image",
                        arguments = """{"url":"https://example.com/chart.png"}""",
                        protocolOutput = "已读取图片",
                        images = listOf(savedToolImg),
                        status = ToolCallStatus.DONE,
                    ),
                    ContentBlock.TextBlock(text = "图里是上升趋势"),
                ),
            ),
            ChatMessage.user("基于上面内容再总结一下"),
        )

        val adapter = OpenAiChatAdapter(OkHttpClient())
        val visionBody = adapter.buildRequestBody(
            LlmChatRequest(
                provider = ProviderConfig(name = "P", protocol = LlmProtocolType.OPENAI_CHAT, baseUrl = "https://example.com"),
                model = ModelConfig(
                    id = "gpt-4o",
                    capabilities = ModelCapabilities(inputModalities = setOf(Modality.TEXT, Modality.IMAGE)),
                ),
                messages = history,
                attachmentTextResolver = { userStorage.readLocalText(it.uri) },
                toolImageResolver = toolStorage::loadAsAttachment,
            ),
            includeUsage = false,
        )
        assertTrue(visionBody.contains("hello from file"))
        assertTrue(visionBody.contains("notes.md"))
        assertTrue(visionBody.contains("call_read_img"))
        assertTrue(visionBody.contains("\"role\":\"tool\""))
        assertTrue(visionBody.contains("data:image/png;base64,iVBORw0KGgo="))
        assertTrue(visionBody.contains("图里是上升趋势"))

        // Non-vision model must still receive tool call/output and a placeholder note instead of image bytes.
        val nonVisionBody = adapter.buildRequestBody(
            LlmChatRequest(
                provider = ProviderConfig(name = "P", protocol = LlmProtocolType.OPENAI_CHAT, baseUrl = "https://example.com"),
                model = ModelConfig(
                    id = "text-only",
                    capabilities = ModelCapabilities(inputModalities = setOf(Modality.TEXT)),
                ),
                messages = history,
                attachmentTextResolver = { userStorage.readLocalText(it.uri) },
                toolImageResolver = toolStorage::loadAsAttachment,
            ),
            includeUsage = false,
        )
        assertTrue(nonVisionBody.contains("call_read_img"))
        assertFalse(nonVisionBody.contains("data:image/png;base64,"))
        assertTrue(nonVisionBody.contains("不支持图片输入"))
    }

    @Test
    fun `openAiResponsesAdapter stateless resend includes historical tool calls and missing image note`() = runTest {
        val missingUserImg = Attachment(
            modality = Modality.IMAGE,
            displayName = "gone.jpg",
            mimeType = "image/jpeg",
            uri = "content://expired/gone.jpg",
        )
        val history = listOf(
            ChatMessage.user("看这张图", attachments = listOf(missingUserImg)),
            ChatMessage(
                role = MessageRole.ASSISTANT,
                blocks = listOf(
                    ContentBlock.ToolCallBlock(
                        id = "fc_1",
                        name = "web_search",
                        arguments = """{"query":"test"}""",
                        protocolOutput = "search_result_body",
                        status = ToolCallStatus.DONE,
                    ),
                ),
            ),
            ChatMessage.user("继续"),
        )

        val adapter = OpenAiResponsesAdapter(OkHttpClient())
        val body = adapter.buildRequestBody(
            LlmChatRequest(
                provider = ProviderConfig(
                    name = "OpenAI",
                    protocol = LlmProtocolType.OPENAI_RESPONSES,
                    baseUrl = "https://api.openai.com/v1",
                    statefulResponses = false,
                ),
                model = ModelConfig(
                    id = "gpt-5",
                    capabilities = ModelCapabilities(inputModalities = setOf(Modality.TEXT, Modality.IMAGE)),
                ),
                messages = history,
                attachmentDataUrlResolver = { null },
            ),
            stateful = false,
        )
        assertTrue(body.contains("\"type\":\"function_call\""))
        assertTrue(body.contains("\"call_id\":\"fc_1\""))
        assertTrue(body.contains("\"type\":\"function_call_output\""))
        assertTrue(body.contains("search_result_body"))
        assertTrue(body.contains("gone.jpg"))
        assertTrue(body.contains("could not be read"))
    }

    @Test
    fun `textAttachmentValidator accepts utf8 text and rejects pdf binary and oversized files`() {
        val okMd = TextAttachmentValidator.validateTextFile(
            displayName = "README.md",
            mimeType = "text/markdown",
            bytes = "# Hello\n中文内容".toByteArray(Charsets.UTF_8),
        )
        assertTrue(okMd is TextFileCheckResult.ValidText)

        val pdf = TextAttachmentValidator.validateTextFile(
            displayName = "report.pdf",
            mimeType = "application/pdf",
            bytes = "%PDF-1.7\n...".toByteArray(Charsets.ISO_8859_1),
        )
        assertTrue(pdf is TextFileCheckResult.Unsupported)

        val disguisedPdf = TextAttachmentValidator.validateTextFile(
            displayName = "notes.txt",
            mimeType = "text/plain",
            bytes = "%PDF-1.4\nbinary".toByteArray(Charsets.ISO_8859_1),
        )
        assertTrue(disguisedPdf is TextFileCheckResult.Unsupported)

        val binaryWithNul = TextAttachmentValidator.validateTextFile(
            displayName = "data.log",
            mimeType = "text/plain",
            bytes = byteArrayOf(0x41, 0x00, 0x42, 0x43),
        )
        assertTrue(binaryWithNul is TextFileCheckResult.Unsupported)

        val tooLarge = TextAttachmentValidator.validateTextFile(
            displayName = "huge.txt",
            mimeType = "text/plain",
            bytes = ByteArray(TextAttachmentValidator.MAX_TEXT_FILE_BYTES + 1) { 'a'.code.toByte() },
        )
        assertTrue(tooLarge is TextFileCheckResult.Unsupported)
    }

    @Test
    fun `userAttachmentStorage promotes drafts and repository deletes files with conversation`() {
        val dataDir = tempFolder.newFolder("user_att_repo")
        val repo = RhoRepository(dataDir)
        val draftAtt = repo.conversationStore.saveUserAttachmentBytes(
            scopeId = null,
            bytes = "sample text".toByteArray(Charsets.UTF_8),
            modality = Modality.FILE,
            displayName = "sample.txt",
            mimeType = "text/plain",
        )!!
        assertTrue(File(draftAtt.uri).isFile)
        assertTrue(draftAtt.uri.contains("_draft"))

        val promoted = repo.conversationStore.promoteDraftAttachments("conv-99", listOf(draftAtt))
        val movedFile = File(promoted.single().uri)
        assertTrue(movedFile.isFile)
        assertFalse(File(draftAtt.uri).exists())
        assertEquals("sample text", repo.conversationStore.readStoredAttachmentText(promoted.single().uri))

        val conv = Conversation.fromLinear(
            id = "conv-99",
            messages = listOf(ChatMessage.user("hi", attachments = promoted)),
        )
        repo.conversationStore.upsertConversation(conv)
        repo.conversationStore.deleteConversation("conv-99")
        assertFalse(movedFile.exists())
    }

    @Test
    fun `repository finalizes stale streaming blocks on load and blocks errored responseId reuse`() {
        val dataDir = tempFolder.newFolder("stale_load")
        val store = JsonStore(dataDir)
        val staleConv = Conversation.fromLinear(
            id = "c_stale",
            messages = listOf(
                ChatMessage.user("hi"),
                ChatMessage(
                    role = MessageRole.ASSISTANT,
                    blocks = listOf(
                        ContentBlock.ThinkingBlock(text = "思考中断", isStreaming = true),
                        ContentBlock.ToolCallBlock(id = "t1", name = "web_search", status = ToolCallStatus.RUNNING),
                    ),
                    providerId = "p1",
                    modelId = "m1",
                    responseId = "resp_stale",
                    isInterrupted = false,
                ),
            ),
        )
        store.saveConversations(listOf(staleConv))

        val reloaded = RhoRepository(dataDir)
        val last = reloaded.conversations.value.single().activeMessages().last()
        assertTrue(last.isInterrupted)
        assertFalse((last.blocks[0] as ContentBlock.ThinkingBlock).isStreaming)
        assertEquals(ToolCallStatus.CANCELLED, (last.blocks[1] as ContentBlock.ToolCallBlock).status)
        assertNull(reloaded.conversations.value.single().lastResponseIdFor("p1", "m1"))

        val erroredConv = Conversation.fromLinear(
            messages = listOf(
                ChatMessage.user("hi"),
                ChatMessage(
                    role = MessageRole.ASSISTANT,
                    blocks = listOf(ContentBlock.TextBlock(text = "partial")),
                    providerId = "p1",
                    modelId = "m1",
                    responseId = "resp_err",
                    errorMessage = "rate limit",
                    isInterrupted = false,
                ),
            ),
        )
        assertNull(erroredConv.lastResponseIdFor("p1", "m1"))
    }
}
