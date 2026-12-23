package app.rho.core

import app.rho.core.data.InMemoryConnectorCredentialStore
import app.rho.core.data.RhoRepository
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
import app.rho.core.protocol.extractToolLoopResumeState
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
        sourceRepo.upsertProvider(p1)
        sourceRepo.upsertWebProvider(w1, activate = true)
        sourceRepo.toggleConnectorPermission(ConnectorId.BILIBILI, "popular")
        sourceRepo.upsertConversation(conv1)
        sourceRepo.updateSettings {
            it.copy(
                defaultEnabledTools = setOf(BuiltInToolId.RUN_JS),
                quickJsConfig = QuickJsConfig(defaultTimeoutSeconds = 120, maxExternalCalls = 200),
            )
        }

        val json = sourceRepo.exportBackupJson()
        // Secret cookie must never leak into backup JSON
        assertFalse(json.contains("secret_cookie"))

        val targetRepo = RhoRepository(tempFolder.newFolder("dst"))
        val localOnlyConv = Conversation.fromLinear(
            id = "c_local",
            title = "本机已有会话",
            messages = listOf(ChatMessage.user("本地内容")),
        )
        targetRepo.upsertConversation(localOnlyConv)

        val parsed = targetRepo.parseBackupJson(json).getOrThrow()
        val mergeSummary = targetRepo.importBackup(parsed, BackupImportMode.MERGE)
        assertEquals(1, mergeSummary.providerCount)
        assertEquals(1, mergeSummary.conversationCount)
        assertEquals(2, targetRepo.conversations.value.size)
        assertEquals("sk-test-1", targetRepo.providers.value.single().apiKey)
        assertEquals("tavily", targetRepo.activeWebProvider()?.id)
        assertEquals(120, targetRepo.settings.value.quickJsConfig.defaultTimeoutSeconds)
        assertEquals(200, targetRepo.settings.value.quickJsConfig.maxExternalCalls)
        // Target device has no cookie, so connector must be marked not logged in
        assertFalse(targetRepo.connectorConfigs.value[ConnectorId.BILIBILI]?.isLoggedIn == true)

        // REPLACE mode drops local-only conversation
        targetRepo.importBackup(parsed, BackupImportMode.REPLACE)
        assertEquals(1, targetRepo.conversations.value.size)
        assertEquals("c1", targetRepo.conversations.value.single().id)
    }

    @Test
    fun `composeEffectiveSystemPrompt appends fixed sections after user prompt`() {
        val repo = RhoRepository(tempFolder.newFolder("prompt"))
        repo.updateSettings {
            it.copy(
                systemPrompt = "你是一个简洁的助手。",
                widgetVisualizationEnabled = true,
            )
        }

        val sections = repo.buildInjectedSystemPromptSections(
            enabledTools = setOf(BuiltInToolId.CURL, BuiltInToolId.RUN_JS),
            enabledConnectors = setOf(ConnectorId.BILIBILI),
            includeToolsPrompts = true,
        )
        assertEquals(listOf("curl", "connectors", "quickjs", "widget"), sections.map { it.id })
        assertTrue(sections.all { it.enabled && it.content.isNotEmpty() && it.sourceHint.isNotBlank() })
        assertTrue(sections[1].title.contains("B站"))

        val combined = repo.composeEffectiveSystemPrompt(
            conversationSystemPrompt = "",
            enabledTools = setOf(BuiltInToolId.CURL, BuiltInToolId.RUN_JS),
            enabledConnectors = setOf(ConnectorId.BILIBILI),
            includeToolsPrompts = true,
        )
        val userIdx = combined.indexOf("你是一个简洁的助手。")
        val curlIdx = combined.indexOf(sections[0].content)
        val connIdx = combined.indexOf(sections[1].content)
        val jsIdx = combined.indexOf(sections[2].content)
        val widgetIdx = combined.indexOf(sections[3].content)
        assertEquals(0, userIdx)
        assertTrue(userIdx < curlIdx && curlIdx < connIdx && connIdx < jsIdx && jsIdx < widgetIdx)

        // When model doesn't support tools, connector & QuickJS sections are omitted while widget stays.
        val noTools = repo.composeEffectiveSystemPrompt(
            conversationSystemPrompt = "会话覆盖提示词",
            enabledTools = setOf(BuiltInToolId.RUN_JS),
            enabledConnectors = setOf(ConnectorId.BILIBILI),
            includeToolsPrompts = false,
        )
        assertTrue(noTools.startsWith("会话覆盖提示词"))
        assertFalse(noTools.contains("你是一个简洁的助手。"))
        assertFalse(noTools.contains(sections[0].content))
        assertFalse(noTools.contains(sections[1].content))
        assertFalse(noTools.contains(sections[2].content))
        assertTrue(noTools.contains(sections[3].content))

        // Turning off widget visualization removes the widget section.
        repo.updateSettings { it.copy(widgetVisualizationEnabled = false) }
        val widgetOff = repo.composeEffectiveSystemPrompt(
            conversationSystemPrompt = "",
            enabledTools = emptySet(),
            enabledConnectors = emptySet(),
            includeToolsPrompts = true,
        )
        assertEquals("你是一个简洁的助手。", widgetOff)
    }
}
