package app.rho.core

import app.rho.core.data.InMemoryConnectorCredentialStore
import app.rho.core.data.RhoRepository
import app.rho.core.data.ToolImageStorage
import app.rho.core.model.BackupImportMode
import app.rho.core.model.BuiltInToolId
import app.rho.core.model.ChatMessage
import app.rho.core.model.ConnectorId
import app.rho.core.model.ContentBlock
import app.rho.core.model.Conversation
import app.rho.core.model.LlmProtocolType
import app.rho.core.model.ModelConfig
import app.rho.core.model.ProviderConfig
import app.rho.core.model.QuickJsConfig
import app.rho.core.model.ToolCallStatus
import app.rho.core.model.WebProviderConfig
import app.rho.core.model.WebProviderKind
import app.rho.core.protocol.llm.ToolImageAttachment
import app.rho.core.protocol.agent.extractToolLoopResumeState
import kotlinx.coroutines.test.runTest
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ResumeAndBackupTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `extractToolLoopResumeState preserves completed tool rounds and drops trailing failed round`() {
        val blocks = listOf(
            ContentBlock.ThinkingBlock(text = "先搜视频"),
            ContentBlock.ToolCallBlock(
                id = "call_1",
                name = "run_command",
                arguments = """{"command":"bili search Kotlin"}""",
                result = "truncated preview",
                protocolOutput = "full protocol output 1",
                status = ToolCallStatus.DONE,
            ),
            ContentBlock.ThinkingBlock(text = "再批量搜字幕"),
            ContentBlock.ToolCallBlock(
                id = "call_2",
                name = "run_js",
                arguments = """{"code":"return 42"}""",
                result = "42",
                protocolOutput = "42",
                status = ToolCallStatus.DONE,
            ),
            ContentBlock.ThinkingBlock(text = "准备总结时断网了", isStreaming = true),
            ContentBlock.TextBlock(text = "半截回复"),
        )

        val state = extractToolLoopResumeState(blocks)
        assertTrue(state.hasCompletedToolRounds)
        assertEquals(4, state.preservedBlocks.size)
        assertEquals(2, state.toolExchanges.size)
        assertEquals("先搜视频", state.toolExchanges[0].reasoningContent)
        assertEquals("full protocol output 1", state.toolExchanges[0].results.single().output)
        assertEquals("再批量搜字幕", state.toolExchanges[1].reasoningContent)
        assertEquals("call_2", state.toolExchanges[1].calls.single().id)
    }

    @Test
    fun `extractToolLoopResumeState rolls back incomplete tool batch and handles round 1 failure`() {
        val partialBatch = listOf(
            ContentBlock.ToolCallBlock(
                id = "call_1",
                name = "web_search",
                arguments = """{"query":"a"}""",
                protocolOutput = "ok_1",
                status = ToolCallStatus.DONE,
            ),
            ContentBlock.ThinkingBlock(text = "round 2"),
            ContentBlock.ToolCallBlock(
                id = "call_2",
                name = "web_fetch",
                arguments = """{"url":"https://a"}""",
                protocolOutput = "ok_2",
                status = ToolCallStatus.DONE,
            ),
            ContentBlock.ToolCallBlock(
                id = "call_3",
                name = "web_fetch",
                arguments = """{"url":"https://b"}""",
                result = "已停止",
                status = ToolCallStatus.CANCELLED,
            ),
        )

        val state = extractToolLoopResumeState(partialBatch)
        assertEquals(1, state.preservedBlocks.size)
        assertEquals(1, state.toolExchanges.size)
        assertEquals("call_1", state.toolExchanges.single().calls.single().id)

        val round1Only = extractToolLoopResumeState(
            listOf(
                ContentBlock.ThinkingBlock(text = "刚思考就出错"),
                ContentBlock.TextBlock(text = "半截"),
            )
        )
        assertFalse(round1Only.hasCompletedToolRounds)
        assertTrue(round1Only.preservedBlocks.isEmpty())
    }

    @Test
    fun `repository exports and imports backup in both merge and replace modes`() {
        val sourceCreds = InMemoryConnectorCredentialStore().apply {
            saveSecret(ConnectorId.BILIBILI, "SESSDATA=secret_cookie")
        }
        val sourceRepo = RhoRepository(tempFolder.newFolder("src"), credentialStore = sourceCreds)
        val p1 = ProviderConfig(
            id = "p1",
            name = "DeepSeek",
            protocol = LlmProtocolType.OPENAI_CHAT,
            baseUrl = "https://api.deepseek.com/v1",
            apiKey = "sk-test-1",
            models = listOf(ModelConfig(id = "deepseek-chat")),
        )
        val w1 = WebProviderConfig(
            id = "tavily",
            kind = WebProviderKind.TAVILY,
            name = "Tavily",
            baseUrl = "https://api.tavily.com",
            apiKey = "tvly-key",
        )
        val conv1 = Conversation.fromLinear(
            id = "c1",
            title = "导出会话",
            messages = listOf(ChatMessage.user("你好")),
        )
        sourceRepo.providerStore.upsertProvider(p1)
        sourceRepo.providerStore.upsertWebProvider(w1, activate = true)
        sourceRepo.connectorStore.toggleConnectorPermission(ConnectorId.BILIBILI, "popular")
        sourceRepo.conversationStore.upsertConversation(conv1)
        sourceRepo.providerStore.updateSettings {
            it.copy(
                defaultEnabledTools = setOf(BuiltInToolId.RUN_JS),
                quickJsConfig = QuickJsConfig(defaultTimeoutSeconds = 120, maxExternalCalls = 200),
            )
        }

        val json = sourceRepo.backupStore.exportBackupJson()
        // Secret cookie must never leak into backup JSON
        assertFalse(json.contains("secret_cookie"))

        val targetRepo = RhoRepository(tempFolder.newFolder("dst"))
        val localOnlyConv = Conversation.fromLinear(
            id = "c_local",
            title = "本机已有会话",
            messages = listOf(ChatMessage.user("本地内容")),
        )
        targetRepo.conversationStore.upsertConversation(localOnlyConv)

        val parsed = targetRepo.backupStore.parseBackupJson(json).getOrThrow()
        val mergeSummary = targetRepo.backupStore.importBackup(parsed, BackupImportMode.MERGE)
        assertEquals(1, mergeSummary.providerCount)
        assertEquals(1, mergeSummary.conversationCount)
        assertEquals(2, targetRepo.conversations.value.size)
        assertEquals("sk-test-1", targetRepo.providers.value.single().apiKey)
        assertEquals("tavily", targetRepo.providerStore.activeWebProvider()?.id)
        assertEquals(120, targetRepo.settings.value.quickJsConfig.defaultTimeoutSeconds)
        assertEquals(200, targetRepo.settings.value.quickJsConfig.maxExternalCalls)
        // Target device has no cookie, so connector must be marked not logged in
        assertFalse(targetRepo.connectorConfigs.value[ConnectorId.BILIBILI]?.isLoggedIn == true)

        // REPLACE mode drops local-only conversation
        targetRepo.backupStore.importBackup(parsed, BackupImportMode.REPLACE)
        assertEquals(1, targetRepo.conversations.value.size)
        assertEquals("c1", targetRepo.conversations.value.single().id)
    }

    @Test
    fun `composeEffectiveSystemPrompt appends fixed sections after user prompt`() {
        val repo = RhoRepository(tempFolder.newFolder("prompt"))
        repo.providerStore.updateSettings {
            it.copy(
                systemPrompt = "你是一个简洁的助手。",
                widgetVisualizationEnabled = true,
            )
        }

        val sections = repo.promptComposer.buildInjectedSystemPromptSections(
            enabledTools = setOf(BuiltInToolId.CURL, BuiltInToolId.RUN_JS),
            enabledConnectors = setOf(ConnectorId.BILIBILI),
            includeToolsPrompts = true,
        )
        assertEquals(listOf("rho_info", "connectors", "widget"), sections.map { it.id })
        assertTrue(sections.all { it.enabled && it.content.isNotEmpty() && it.sourceHint.isNotBlank() })
        assertTrue(sections[0].locked)
        assertFalse(sections[1].locked)
        assertTrue(sections[1].title.contains("xh"))
        assertTrue(sections[1].title.contains("B站"))

        val combined = repo.promptComposer.composeEffectiveSystemPrompt(
            conversationSystemPrompt = "",
            enabledTools = setOf(BuiltInToolId.CURL, BuiltInToolId.RUN_JS),
            enabledConnectors = setOf(ConnectorId.BILIBILI),
            includeToolsPrompts = true,
        )
        val userIdx = combined.indexOf("你是一个简洁的助手。")
        val rhoInfoIdx = combined.indexOf(sections[0].content)
        val cliIdx = combined.indexOf(sections[1].content)
        val widgetIdx = combined.indexOf(sections[2].content)
        assertEquals(0, userIdx)
        assertTrue(
            userIdx < rhoInfoIdx &&
                rhoInfoIdx < cliIdx &&
                cliIdx < widgetIdx,
        )
        assertFalse(combined.contains("run_js"))

        // When model doesn't support tools, CLI section is omitted while rho_info & widget stay.
        val noTools = repo.promptComposer.composeEffectiveSystemPrompt(
            conversationSystemPrompt = "会话覆盖提示词",
            enabledTools = setOf(BuiltInToolId.RUN_JS),
            enabledConnectors = setOf(ConnectorId.BILIBILI),
            includeToolsPrompts = false,
        )
        assertTrue(noTools.startsWith("会话覆盖提示词"))
        assertFalse(noTools.contains("你是一个简洁的助手。"))
        assertTrue(noTools.contains(sections[0].content))
        assertFalse(noTools.contains(sections[1].content))
        assertTrue(noTools.contains(sections[2].content))

        // Turning off widget visualization removes the widget section while keeping rho_info always on,
        // and disabled CLI exposes an empty read-only preview section.
        repo.providerStore.updateSettings { it.copy(widgetVisualizationEnabled = false) }
        val disabledSections = repo.promptComposer.buildInjectedSystemPromptSections(
            enabledTools = emptySet(),
            enabledConnectors = emptySet(),
            includeToolsPrompts = true,
        )
        val disabledConnectorsSection = disabledSections.first { it.id == "connectors" }
        assertFalse(disabledConnectorsSection.enabled)
        assertEquals("", disabledConnectorsSection.content)
        assertEquals("虚拟 CLI（run_command）", disabledConnectorsSection.title)

        val widgetOff = repo.promptComposer.composeEffectiveSystemPrompt(
            conversationSystemPrompt = "",
            enabledTools = emptySet(),
            enabledConnectors = emptySet(),
            includeToolsPrompts = true,
        )
        assertTrue(widgetOff.startsWith("你是一个简洁的助手。"))
        assertTrue(widgetOff.contains(sections[0].content))
        assertFalse(widgetOff.contains(sections[2].content))
    }

    @Test
    fun `tool image persistence restores vision context on retry and cleans up on delete`() = runTest {
        val dataDir = tempFolder.newFolder("tool_imgs_repo")
        val storage = ToolImageStorage(File(dataDir, "tool_images"))
        val original = ToolImageAttachment(
            dataUrl = "data:image/png;base64,iVBORw0KGgo=",
            mimeType = "image/png",
            sourceLabel = "diagram.png",
            detail = "high",
        )
        val ref = storage.save(
            conversationId = "conv-42",
            attachment = original,
            width = 800,
            height = 600,
            byteSize = 8,
        )!!
        assertTrue(File(ref.path).isFile)

        val blocks = listOf(
            ContentBlock.ToolCallBlock(
                id = "call_img",
                name = "read_image",
                arguments = """{"url":"https://example.com/diagram.png"}""",
                result = "已读取图片",
                protocolOutput = "已读取图片（diagram.png）。图片内容已附在下一条消息中，请直接查看。",
                images = listOf(ref),
                status = ToolCallStatus.DONE,
            ),
            ContentBlock.ThinkingBlock(text = "分析途中出错", isStreaming = true),
        )

        // Persist through repository JSON round-trip to verify ToolImageRef serialization.
        val repo = RhoRepository(dataDir)
        val conv = Conversation.fromLinear(
            id = "conv-42",
            messages = listOf(
                ChatMessage.user("看看这张图"),
                ChatMessage(role = app.rho.core.model.MessageRole.ASSISTANT, blocks = blocks),
            ),
        )
        repo.conversationStore.upsertConversation(conv)

        val reloadedRepo = RhoRepository(dataDir)
        val reloadedBlocks = reloadedRepo.conversations.value.single().activeMessages().last().blocks
        val resumeWithoutImages = extractToolLoopResumeState(reloadedBlocks)
        assertTrue(resumeWithoutImages.toolExchanges.single().results.single().images.isEmpty())

        val resumeWithImages = extractToolLoopResumeState(
            blocks = reloadedBlocks,
            imageResolver = reloadedRepo.conversationStore::loadToolImageAttachment,
        )
        val restored = resumeWithImages.toolExchanges.single().results.single().images.single()
        assertEquals(original.dataUrl, restored.dataUrl)
        assertEquals("image/png", restored.mimeType)
        assertEquals("diagram.png", restored.sourceLabel)
        assertEquals("high", restored.detail)

        reloadedRepo.conversationStore.deleteConversation("conv-42")
        assertFalse(File(ref.path).exists())
    }

    @Test
    fun `repository exports and imports full zip backup with user attachments and tool images`() = runTest {
        val srcDir = tempFolder.newFolder("zip_src")
        val srcRepo = RhoRepository(srcDir)
        val userImg = srcRepo.conversationStore.saveUserAttachmentBytes(
            scopeId = "c_media",
            bytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A),
            modality = app.rho.core.model.Modality.IMAGE,
            displayName = "shot.png",
            mimeType = "image/png",
        )!!
        val userText = srcRepo.conversationStore.saveUserAttachmentBytes(
            scopeId = "c_media",
            bytes = "备份里的文本附件内容".toByteArray(Charsets.UTF_8),
            modality = app.rho.core.model.Modality.FILE,
            displayName = "note.txt",
            mimeType = "text/plain",
        )!!
        val toolStorage = ToolImageStorage(File(srcDir, "tool_images"))
        val toolImg = toolStorage.save(
            conversationId = "c_media",
            attachment = ToolImageAttachment(
                dataUrl = "data:image/png;base64,iVBORw0KGgo=",
                mimeType = "image/png",
                sourceLabel = "tool_plot.png",
                detail = "high",
            ),
            width = 64,
            height = 64,
            byteSize = 8,
        )!!
        val conv = Conversation.fromLinear(
            id = "c_media",
            title = "带附件会话",
            messages = listOf(
                ChatMessage.user("看这些附件", attachments = listOf(userImg, userText)),
                ChatMessage(
                    role = app.rho.core.model.MessageRole.ASSISTANT,
                    blocks = listOf(
                        ContentBlock.ToolCallBlock(
                            id = "call_1",
                            name = "read_image",
                            arguments = """{"url":"https://example.com/tool_plot.png"}""",
                            protocolOutput = "ok",
                            images = listOf(toolImg),
                            status = ToolCallStatus.DONE,
                        ),
                        ContentBlock.TextBlock(text = "已分析"),
                    ),
                ),
            ),
        )
        srcRepo.conversationStore.upsertConversation(conv)

        val zipFile = File(tempFolder.root, "full_backup.zip")
        val stats = zipFile.outputStream().use { srcRepo.backupStore.exportBackupArchive(it) }
        assertEquals(1, stats.conversationCount)
        assertEquals(3, stats.mediaFileCount)
        assertEquals(0, stats.skippedExternalCount)

        // Import into a brand-new repository directory (simulates a new device or reinstall).
        val dstDir = tempFolder.newFolder("zip_dst")
        val dstRepo = RhoRepository(dstDir)
        val orphanAtt = dstRepo.conversationStore.saveUserAttachmentBytes(
            scopeId = "c_old_orphan",
            bytes = "old".toByteArray(Charsets.UTF_8),
            modality = app.rho.core.model.Modality.FILE,
            displayName = "old.txt",
            mimeType = "text/plain",
        )!!
        assertTrue(File(orphanAtt.uri).isFile)

        val stageDir = tempFolder.newFolder("zip_stage")
        val staged = zipFile.inputStream().use { dstRepo.backupStore.stageImportBackup(it, stageDir) }.getOrThrow()
        assertTrue(staged.isArchive)
        assertEquals(3, staged.mediaFileCount)

        val summary = dstRepo.backupStore.applyStagedBackup(staged, BackupImportMode.REPLACE)
        assertEquals(1, summary.conversationCount)
        assertEquals(3, summary.mediaFileCount)
        assertFalse(stageDir.exists())
        // Orphan dir removed on REPLACE
        assertFalse(File(orphanAtt.uri).exists())

        val importedMsgs = dstRepo.conversations.value.single().activeMessages()
        val importedAtts = importedMsgs.first().attachments
        assertEquals(2, importedAtts.size)
        assertTrue(importedAtts.all { File(it.uri).isFile && it.uri.startsWith(dstDir.absolutePath) })
        assertEquals("备份里的文本附件内容", dstRepo.conversationStore.readStoredAttachmentText(importedAtts[1].uri))

        val importedToolImg = (importedMsgs.last().blocks.first() as ContentBlock.ToolCallBlock).images.single()
        assertTrue(File(importedToolImg.path).isFile && importedToolImg.path.startsWith(dstDir.absolutePath))
        val restoredAttachment = dstRepo.conversationStore.loadToolImageAttachment(importedToolImg)!!
        assertEquals("data:image/png;base64,iVBORw0KGgo=", restoredAttachment.dataUrl)

        // Legacy plain JSON backup still parses cleanly via stageImportBackup.
        val legacyJson = srcRepo.backupStore.exportBackupJson().toByteArray(Charsets.UTF_8)
        val stagedLegacy = dstRepo.backupStore.stageImportBackup(legacyJson.inputStream(), tempFolder.newFolder("legacy_stage")).getOrThrow()
        assertFalse(stagedLegacy.isArchive)
        assertEquals(0, stagedLegacy.mediaFileCount)
        assertEquals(1, stagedLegacy.data.conversations.size)
    }

    @Test
    fun `backup archive import safely ignores zip slip entries`() {
        val dstDir = tempFolder.newFolder("zip_slip_dst")
        val dstRepo = RhoRepository(dstDir)
        val maliciousZip = File(tempFolder.root, "slip.zip")
        java.util.zip.ZipOutputStream(maliciousZip.outputStream()).use { zos ->
            val json = dstRepo.backupStore.exportBackupJson().toByteArray(Charsets.UTF_8)
            zos.putNextEntry(java.util.zip.ZipEntry("backup.json"))
            zos.write(json)
            zos.closeEntry()
            zos.putNextEntry(java.util.zip.ZipEntry("../evil.txt"))
            zos.write("boom".toByteArray())
            zos.closeEntry()
            zos.putNextEntry(java.util.zip.ZipEntry("attachments/../../outside.txt"))
            zos.write("boom2".toByteArray())
            zos.closeEntry()
        }
        val stageDir = tempFolder.newFolder("zip_slip_stage")
        val staged = maliciousZip.inputStream().use { dstRepo.backupStore.stageImportBackup(it, stageDir) }.getOrThrow()
        assertEquals(0, staged.mediaFileCount)
        assertFalse(File(stageDir.parentFile, "evil.txt").exists())
        dstRepo.backupStore.discardStagedBackup(staged)
        assertFalse(stageDir.exists())
    }
}
