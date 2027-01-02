package app.rho.core

import app.rho.core.data.ModelRegistry
import app.rho.core.model.CapabilitySource
import app.rho.core.model.ModelCapabilities
import app.rho.core.model.ReasoningEffort
import app.rho.core.protocol.llm.ModelsFetcher
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class ModelsAndRegistryTest {

    @Test
    fun modelsFetcher_andModelRegistry_parseUpstreamAndModelsDevMetadata() {
        val fetcher = ModelsFetcher(OkHttpClient())
        val raw = """
            {
              "data": [
                {
                  "id": "openai/gpt-4o:free",
                  "name": "GPT-4o Free",
                  "context_length": 128000,
                  "architecture": {"input_modalities": ["text", "image"]},
                  "top_provider": {"max_completion_tokens": 16384}
                },
                {
                  "id": "deepseek-ai/DeepSeek-R1"
                }
              ]
            }
        """.trimIndent()

        val registry = ModelRegistry()
        val parsed = fetcher.parseModelsResponse(raw).map { it.toModelConfig(registry::lookup) }
        val r1 = parsed.first { it.id == "deepseek-ai/DeepSeek-R1" }
        val gpt4o = parsed.first { it.id == "openai/gpt-4o:free" }

        assertEquals(CapabilitySource.UPSTREAM, gpt4o.capabilitySource)
        assertTrue(gpt4o.capabilities.supportsVision)
        assertEquals(128_000, gpt4o.capabilities.contextWindow)
        assertEquals(16_384, gpt4o.capabilities.maxOutputTokens)

        assertEquals(CapabilitySource.REGISTRY, r1.capabilitySource)
        assertTrue(r1.capabilities.supportsReasoning)
        assertFalse(r1.capabilities.supportsVision)

        val devJson = """
            {
              "cortecs": {
                "api": "https://api.cortecs.ai/v1",
                "models": {
                  "deepseek-v4.1-flash": {
                    "id": "deepseek-v4.1-flash",
                    "reasoning": true,
                    "reasoning_options": [
                      {"type": "effort", "values": ["low", "medium", "high"]}
                    ],
                    "modalities": {"input": ["text"]},
                    "limit": {"context": 128000, "output": 32000}
                  }
                }
              },
              "deepseek": {
                "api": "https://api.deepseek.com",
                "models": {
                  "deepseek-v4.1-flash": {
                    "id": "deepseek-v4.1-flash",
                    "reasoning": true,
                    "reasoning_options": [
                      {"type": "toggle"},
                      {"type": "effort", "values": ["default", "low", "high", "max"]}
                    ],
                    "modalities": {"input": ["text", "image"]},
                    "limit": {"context": 1000000, "output": 384000}
                  }
                }
              },
              "custom": {
                "models": {
                  "acme/vision-thinker": {
                    "id": "acme/vision-thinker",
                    "reasoning": true,
                    "reasoning_options": [
                      {"type": "effort", "values": ["minimal", "low", "high", "xhigh", "max"]}
                    ],
                    "modalities": {"input": ["text", "image"]},
                    "limit": {"context": 256000, "output": 32000}
                  }
                }
              }
            }
        """.trimIndent()
        val parsedDev = registry.parseModelsDevData(devJson)
        val caps = parsedDev.entries["vision-thinker"]
        assertNotNull(caps)
        assertTrue(caps!!.supportsVision)
        assertTrue(caps.supportsReasoning)
        assertFalse(caps.supportsReasoningToggle)
        assertEquals(listOf("minimal", "low", "high", "xhigh", "max"), caps.reasoningEfforts)
        assertEquals(256_000, caps.contextWindow)
        assertEquals(32_000, caps.maxOutputTokens)

        val dsHostCaps = parsedDev.providerEntries["deepseek"]?.get("deepseek-v4.1-flash")
        val cortecsCaps = parsedDev.providerEntries["cortecs"]?.get("deepseek-v4.1-flash")
        assertNotNull(dsHostCaps)
        assertNotNull(cortecsCaps)
        assertTrue(dsHostCaps!!.supportsReasoningToggle)
        assertEquals(listOf("low", "high", "max"), dsHostCaps.reasoningEfforts)
        assertEquals(
            listOf(
                ReasoningEffort.AUTO,
                ReasoningEffort.NONE,
                ReasoningEffort.LOW,
                ReasoningEffort.HIGH,
                ReasoningEffort.MAX,
            ),
            dsHostCaps.effectiveEffortOptions(),
        )
        assertEquals(ReasoningEffort.AUTO, dsHostCaps.effectiveDisplayEffort(ReasoningEffort.MEDIUM))
        assertFalse(cortecsCaps!!.supportsReasoningToggle)
        assertEquals(listOf("low", "medium", "high"), cortecsCaps.reasoningEfforts)
        assertEquals("deepseek", parsedDev.providerHosts["api.deepseek.com"])
        assertEquals("cortecs", parsedDev.providerHosts["api.cortecs.ai"])
        assertEquals(dsHostCaps, parsedDev.entries["deepseek-v4.1-flash"])
    }

    @Test
    fun modelsFetcher_emptySupportedParameters_doesNotBlockRegistryFallback() {
        val fetcher = ModelsFetcher(OkHttpClient())
        val raw = """
            {
              "data": [
                {
                  "id": "gpt-4o",
                  "supported_parameters": []
                }
              ]
            }
        """.trimIndent()
        val registry = ModelRegistry()
        val cfg = fetcher.parseModelsResponse(raw).single().toModelConfig(registry::lookup)
        assertEquals(CapabilitySource.REGISTRY, cfg.capabilitySource)
        assertTrue(cfg.capabilities.effectiveSupportsTools)
        assertTrue(cfg.capabilities.supportsVision)
    }

    @Test
    fun modelsFetcher_partialSupportedParameters_stillMergesMissingModalitiesFromRegistry() {
        val fetcher = ModelsFetcher(OkHttpClient())
        val raw = """
            {
              "data": [
                {
                  "id": "gpt-4o",
                  "supported_parameters": ["temperature"]
                }
              ]
            }
        """.trimIndent()
        val registry = ModelRegistry()
        val cfg = fetcher.parseModelsResponse(raw).single().toModelConfig(registry::lookup)
        assertEquals(CapabilitySource.UPSTREAM, cfg.capabilitySource)
        assertFalse(cfg.capabilities.effectiveSupportsTools)
        assertTrue(cfg.capabilities.supportsVision)
    }

    @Test
    fun modelRegistry_refreshAndLookup_prefersMatchingProviderHostAndPersistsCache() = runTest {
        val devJson = """
            {
              "cortecs": {
                "api": "https://api.cortecs.ai/v1",
                "models": {
                  "deepseek-v4.1-flash": {
                    "id": "deepseek-v4.1-flash",
                    "reasoning": true,
                    "reasoning_options": [
                      {"type": "effort", "values": ["low", "medium", "high"]}
                    ],
                    "limit": {"context": 128000, "output": 32000}
                  }
                }
              },
              "deepseek": {
                "api": "https://api.deepseek.com",
                "models": {
                  "deepseek-v4.1-flash": {
                    "id": "deepseek-v4.1-flash",
                    "reasoning": true,
                    "reasoning_options": [
                      {"type": "toggle"},
                      {"type": "effort", "values": ["low", "high", "max"]}
                    ],
                    "limit": {"context": 1000000, "output": 384000}
                  }
                }
              }
            }
        """.trimIndent()
        val tempFile = Files.createTempFile("rho-registry-", ".json").toFile()
        try {
            withLocalServer(handler = { exchange ->
                val bytes = devJson.toByteArray()
                exchange.responseHeaders.add("Content-Type", "application/json")
                exchange.sendResponseHeaders(200, bytes.size.toLong())
                exchange.responseBody.use { it.write(bytes) }
            }) { baseUrl ->
                val reg = ModelRegistry(cacheFile = tempFile, httpClient = OkHttpClient())
                val res = reg.refreshFromModelsDev("$baseUrl/api.json")
                assertTrue(res.isSuccess)

                val reloaded = ModelRegistry(cacheFile = tempFile)
                val official = reloaded.lookup("deepseek-v4.1-flash", "https://api.deepseek.com", "DeepSeek")
                assertEquals(listOf("low", "high", "max"), official?.reasoningEfforts)
                assertTrue(official?.supportsReasoningToggle == true)

                val cortecs = reloaded.lookup("deepseek-v4.1-flash", "https://api.cortecs.ai/v1", "Cortecs")
                assertEquals(listOf("low", "medium", "high"), cortecs?.reasoningEfforts)
                assertFalse(cortecs?.supportsReasoningToggle == true)

                val fallback = reloaded.lookup("deepseek-v4.1-flash", "https://unknown-relay.example/v1", "Relay")
                assertEquals(listOf("low", "high", "max"), fallback?.reasoningEfforts)
            }
        } finally {
            tempFile.delete()
        }
    }

    @Test
    fun modelsFetcher_parsesOpenRouterReasoningMetadata() {
        val fetcher = ModelsFetcher(OkHttpClient())
        val raw = """
            {
              "data": [
                {
                  "id": "anthropic/claude-test",
                  "supported_parameters": ["temperature", "reasoning", "tools"],
                  "reasoning": {
                    "default_effort": "medium",
                    "mandatory": false,
                    "supported_efforts": ["high", "medium", "low", "xhigh", "default"]
                  },
                  "context_length": 200000
                },
                {
                  "id": "openai/forced-thinker",
                  "reasoning": {
                    "mandatory": true,
                    "supported_efforts": ["low", "high", "max"]
                  }
                }
              ]
            }
        """.trimIndent()
        val parsed = fetcher.parseModelsResponse(raw)
        val claude = parsed.first { it.id == "anthropic/claude-test" }.toModelConfig {
            ModelCapabilities(supportsReasoning = true, reasoningEfforts = listOf("low"), supportsReasoningToggle = false)
        }
        assertTrue(claude.capabilities.supportsReasoning)
        assertTrue(claude.capabilities.supportsReasoningToggle)
        assertEquals(listOf("high", "medium", "low", "xhigh"), claude.capabilities.reasoningEfforts)
        assertEquals(
            listOf(
                ReasoningEffort.AUTO,
                ReasoningEffort.NONE,
                ReasoningEffort.LOW,
                ReasoningEffort.MEDIUM,
                ReasoningEffort.HIGH,
                ReasoningEffort.XHIGH,
            ),
            claude.capabilities.effectiveEffortOptions(),
        )

        val forced = parsed.first { it.id == "openai/forced-thinker" }.toModelConfig {
            ModelCapabilities(supportsReasoning = true, reasoningEfforts = listOf("low", "high"), supportsReasoningToggle = true)
        }
        assertFalse(forced.capabilities.supportsReasoningToggle)
        assertEquals(
            listOf(
                ReasoningEffort.AUTO,
                ReasoningEffort.LOW,
                ReasoningEffort.HIGH,
                ReasoningEffort.MAX,
            ),
            forced.capabilities.effectiveEffortOptions(),
        )
    }

    @Test
    fun modelRegistry_stripsFourDigitSnapshotSuffix() {
        val registry = ModelRegistry()
        val caps = registry.lookup("deepseek-v4.1-flash-1214", "https://api.deepseek.com", "DeepSeek")
        assertNotNull(caps)
        assertEquals(1_000_000, caps!!.contextWindow)
        assertTrue(caps.supportsReasoning)
        assertTrue(caps.supportsReasoningToggle)
        assertEquals(listOf("low", "high", "max"), caps.reasoningEfforts)
    }
}
