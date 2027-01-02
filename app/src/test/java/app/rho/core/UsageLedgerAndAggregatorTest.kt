package app.rho.core

import app.rho.core.data.ModelRegistry
import app.rho.core.data.RhoRepository
import app.rho.core.data.UsageAggregator
import app.rho.core.data.UsageLedgerSupport
import app.rho.core.model.BuiltInToolId
import app.rho.core.model.BuiltInWebProviderPresets
import app.rho.core.model.CapabilitySource
import app.rho.core.model.ChatMessage
import app.rho.core.model.ContentBlock
import app.rho.core.model.Conversation
import app.rho.core.model.LlmProtocolType
import app.rho.core.model.MessageRole
import app.rho.core.model.ModelConfig
import app.rho.core.model.ModelPricing
import app.rho.core.model.ProviderConfig
import app.rho.core.model.TokenUsage
import app.rho.core.model.ToolCallStatus
import app.rho.core.model.UsageCurrency
import app.rho.core.model.UsageEvent
import app.rho.core.model.UsageEventKind
import app.rho.core.model.UsageTimeRange
import app.rho.core.model.WebProviderKind
import app.rho.core.model.WebProviderPricing
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class UsageLedgerAndAggregatorTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun modelPricing_estimatesCachedMissAndOutputWithoutDoubleCountingReasoning() {
        val pricing = ModelPricing(
            inputPerMillion = 2.0,
            outputPerMillion = 8.0,
            cacheReadPerMillion = 0.5,
            currency = UsageCurrency.CNY,
            source = CapabilitySource.MANUAL,
        )
        val usage = TokenUsage(
            inputTokens = 1_000_000,
            cachedInputTokens = 400_000,
            outputTokens = 500_000,
            reasoningTokens = 200_000,
            totalTokens = 1_500_000,
        )
        // miss = 600k * 2 = 1.2; cacheRead = 400k * 0.5 = 0.2; output = 500k * 8 = 4.0; total = 5.4
        assertEquals(5.4, pricing.estimateCost(usage), 1e-6)
    }

    @Test
    fun modelRegistry_parsesModelsDevCostFields() {
        val raw = """
            {
              "deepseek": {
                "api": "https://api.deepseek.com",
                "models": {
                  "deepseek-chat": {
                    "id": "deepseek-chat",
                    "reasoning": false,
                    "tool_call": true,
                    "cost": {
                      "input": 0.27,
                      "output": 1.10,
                      "cache_read": 0.07
                    }
                  }
                }
              }
            }
        """.trimIndent()
        val registry = ModelRegistry()
        val parsed = registry.parseModelsDevData(raw)
        val pricing = parsed.pricingEntries["deepseek-chat"]
        assertNotNull(pricing)
        assertEquals(0.27, pricing!!.inputPerMillion, 1e-6)
        assertEquals(1.10, pricing.outputPerMillion, 1e-6)
        assertEquals(0.07, pricing.cacheReadPerMillion ?: -1.0, 1e-6)
        assertEquals(UsageCurrency.USD, pricing.currency)
    }

    @Test
    fun repository_recordsLiveLlmAndWebEventsAndRetainsDeletedConversations() {
        val repo = RhoRepository(dataDir = tempFolder.newFolder("rho_usage"))
        val provider = ProviderConfig(
            id = "p1",
            name = "DeepSeek",
            protocol = LlmProtocolType.OPENAI_CHAT,
            baseUrl = "https://api.deepseek.com",
            models = listOf(
                ModelConfig(
                    id = "deepseek-chat",
                    pricing = ModelPricing(
                        inputPerMillion = 2.0,
                        outputPerMillion = 8.0,
                        cacheReadPerMillion = 0.5,
                        currency = UsageCurrency.CNY,
                        source = CapabilitySource.MANUAL,
                    ),
                )
            ),
        )
        val web = BuiltInWebProviderPresets.byKind(WebProviderKind.DEEPSEEK)
            .toDefaultConfig()
            .copy(apiKey = "sk-test")

        repo.providerStore.upsertProvider(provider)
        repo.providerStore.upsertWebProvider(web, activate = true)
        repo.usageStore.recordLlmUsage(
            conversationId = "c1",
            conversationTitle = "测试会话",
            provider = provider,
            model = provider.models.first(),
            usage = TokenUsage(inputTokens = 100_000, outputTokens = 50_000, totalTokens = 150_000),
        )
        repo.usageStore.recordWebUsage(
            kind = UsageEventKind.WEB_SEARCH,
            provider = web,
            conversationId = "c1",
            conversationTitle = "测试会话",
            source = UsageEvent.SOURCE_RUN_JS,
        )

        val overview = UsageAggregator.aggregate(
            events = repo.usageEvents.value,
            conversations = emptyList(),
            range = UsageTimeRange.ALL,
        )
        assertEquals(1, overview.llmRequests)
        assertEquals(1, overview.webSearches)
        assertEquals(150_000L, overview.totalTokens)
        // LLM = 0.1*2 + 0.05*8 = 0.6; DeepSeek default web search = 5/1000 = 0.005
        assertEquals(0.605, overview.totals.cny, 1e-6)
        assertEquals(1, overview.byConversation.size)
        assertTrue(overview.byConversation.single().isDeleted)
        assertEquals("测试会话", overview.byConversation.single().title)
        assertEquals(1, overview.byWebProvider.single().jsBridgeCount)
    }

    @Test
    fun repository_backfillsExistingConversationHistoryOnce() {
        val dir = tempFolder.newFolder("rho_backfill")
        val initialRepo = RhoRepository(dataDir = dir)
        val assistantMsg = ChatMessage(
            role = MessageRole.ASSISTANT,
            blocks = listOf(
                ContentBlock.ToolCallBlock(
                    name = BuiltInToolId.WEB_SEARCH.apiName,
                    status = ToolCallStatus.DONE,
                ),
                ContentBlock.TextBlock(text = "done"),
            ),
            providerId = "p1",
            modelId = "gpt-4o",
            usage = TokenUsage(inputTokens = 1200, outputTokens = 300, totalTokens = 1500),
        )
        val conv = Conversation.fromLinear(
            id = "legacy_c1",
            title = "历史会话",
            messages = listOf(ChatMessage.user("hi"), assistantMsg),
        )
        initialRepo.usageStore.clearUsageLedger()
        initialRepo.conversationStore.upsertConversation(conv)
        // Simulate upgrade from a version before usageBackfilled existed.
        val store = app.rho.core.data.JsonStore(dir)
        store.saveSettings(store.loadSettings().copy(usageBackfilled = false))
        store.saveUsageLedger(emptyList())

        dir.resolve("models_dev_cache.json").writeText(
            """{"pricingEntries":{"gpt-4o":{"inputPerMillion":1.0,"outputPerMillion":2.0}}}"""
        )
        val upgradedRepo = RhoRepository(dataDir = dir, deferModelCache = true)
        assertTrue(upgradedRepo.modelRegistry.cacheReady.value)
        assertEquals(0.0018, upgradedRepo.usageEvents.value.first { it.modelId == "gpt-4o" }.costAmount!!, 1e-9)
        assertEquals(2, upgradedRepo.usageEvents.value.size)
        assertTrue(upgradedRepo.usageEvents.value.all { it.isBackfilled })
        assertFalse(upgradedRepo.usageEvents.value.isEmpty())
        assertTrue(upgradedRepo.settings.value.usageBackfilled)
    }

    @Test
    fun webImageSearchBillingIsTrackedSeparatelyFromTextSearch() {
        val ds = BuiltInWebProviderPresets.byKind(WebProviderKind.DEEPSEEK)
            .toDefaultConfig()
            .copy(apiKey = "ds-key")
        val now = System.currentTimeMillis()

        val searchEv = UsageLedgerSupport.buildWebEvent(
            kind = UsageEventKind.WEB_SEARCH,
            provider = ds,
            conversationId = "c1",
            conversationTitle = "搜图测试",
            source = UsageEvent.SOURCE_CHAT,
            timestamp = now,
        )
        val imgEv = UsageLedgerSupport.buildWebEvent(
            kind = UsageEventKind.WEB_IMAGE_SEARCH,
            provider = ds,
            conversationId = "c1",
            conversationTitle = "搜图测试",
            source = UsageEvent.SOURCE_CHAT,
            timestamp = now + 1,
        )
        val customPriced = ds.copy(
            pricing = WebProviderPricing(
                searchPerThousand = 5.0,
                imageSearchPerThousand = 10.0,
                fetchPerThousand = 5.0,
                currency = UsageCurrency.CNY,
                isManual = true,
            )
        )
        val customImgEv = UsageLedgerSupport.buildWebEvent(
            kind = UsageEventKind.WEB_IMAGE_SEARCH,
            provider = customPriced,
            conversationId = "c1",
            conversationTitle = "搜图测试",
            source = UsageEvent.SOURCE_RUN_JS,
            timestamp = now + 2,
        )

        assertEquals(0.005, searchEv.costAmount!!, 1e-9)
        assertEquals(0.005, imgEv.costAmount!!, 1e-9)
        assertEquals(0.010, customImgEv.costAmount!!, 1e-9)

        val overview = UsageAggregator.aggregate(
            events = listOf(searchEv, imgEv, customImgEv),
            conversations = emptyList(),
            range = UsageTimeRange.ALL,
            nowMs = now + 10,
        )
        assertEquals(1, overview.webSearches)
        assertEquals(2, overview.webImageSearches)
        assertEquals(0, overview.webFetches)
        assertEquals(3, overview.totalWebCalls)
        assertEquals(0.020, overview.totals.cny, 1e-9)
        val provSummary = overview.byWebProvider.single()
        assertEquals(1, provSummary.searchCount)
        assertEquals(2, provSummary.imageSearchCount)
        assertEquals(1, provSummary.jsBridgeCount)
        assertEquals(2, overview.byConversation.single().webImageSearches)
    }
}
