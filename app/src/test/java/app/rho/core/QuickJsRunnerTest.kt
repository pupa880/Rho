package app.rho.core

import app.rho.core.model.BuiltInToolDefinitions
import app.rho.core.model.BuiltInToolId
import app.rho.core.model.ConnectorId
import app.rho.core.model.QuickJsConfig
import app.rho.core.model.ToolCategory
import app.rho.core.model.WebFetchResponse
import app.rho.core.model.WebSearchResponse
import app.rho.core.model.WebSearchResultItem
import app.rho.core.model.formatToolCategorySummary
import app.rho.core.protocol.CliErrorCode
import app.rho.core.protocol.CliResult
import app.rho.core.protocol.QuickJsBridgeContext
import app.rho.core.protocol.QuickJsRunner
import app.rho.core.protocol.CoolapkVerificationGate
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QuickJsRunnerTest {

    private val runner = QuickJsRunner()

    @Test
    fun `executes pure ES2020 JavaScript with console log and return`() = runBlocking {
        val result = runner.execute(
            code = """
                const nums = [1, 2, 3, 4, 5];
                const sum = nums.reduce((a, b) => a + b, 0);
                console.log("sum =", sum);
                return { count: nums.length, sum };
            """.trimIndent(),
        )
        assertFalse(result.output, result.isError)
        assertTrue(result.output.contains("sum = 15"))
        assertTrue(result.output.contains("\"sum\": 15"))
        assertEquals(0, result.externalCalls)
    }

    @Test
    fun `batch searches videos and matches subtitles via cliJson bridge`() = runBlocking {
        val bridge = QuickJsBridgeContext(
            enabledConnectors = setOf(ConnectorId.BILIBILI),
            cliExecutor = { cmd ->
                when {
                    cmd.startsWith("bili search") -> CliResult.ok(
                        """{"query":"Kotlin","page":1,"totalResults":3,"items":[
                            {"bvid":"BV1AAA","title":"视频A","author":"UP1","mid":1,"duration":"05:00","play":100,"danmaku":1,"pubdate":1700000000},
                            {"bvid":"BV1BBB","title":"视频B","author":"UP2","mid":2,"duration":"08:00","play":200,"danmaku":2,"pubdate":1700000000},
                            {"bvid":"BV1CCC","title":"视频C","author":"UP3","mid":3,"duration":"10:00","play":300,"danmaku":3,"pubdate":1700000000}
                        ]}"""
                    )
                    cmd.contains("BV1AAA") -> CliResult.ok(
                        """{"bvid":"BV1AAA","title":"视频A","part":1,"partTitle":"P1","lang":"zh-CN","langDoc":"中文","availableLangs":["zh-CN"],"lines":[
                            {"fromSec":12.5,"toSec":15.0,"content":"今天聊聊常规开发"}
                        ]}"""
                    )
                    cmd.contains("BV1BBB") -> CliResult.error(CliErrorCode.NOT_FOUND, "该视频暂无可用字幕")
                    cmd.contains("BV1CCC") -> CliResult.ok(
                        """{"bvid":"BV1CCC","title":"视频C","part":1,"partTitle":"P1","lang":"zh-CN","langDoc":"中文","availableLangs":["zh-CN"],"lines":[
                            {"fromSec":42.0,"toSec":46.0,"content":"这里深入讲解协程调度原理"},
                            {"fromSec":80.0,"toSec":84.0,"content":"总结一下"}
                        ]}"""
                    )
                    else -> CliResult.error(CliErrorCode.UNKNOWN_COMMAND, "unknown: $cmd")
                }
            },
        )

        val progressEvents = mutableListOf<String>()
        val result = runner.execute(
            code = """
                const search = await cliJson('bili search "Kotlin" --limit 3 --json');
                if (!search.ok) throw new Error(search.output);
                const matches = [];
                for (const v of search.data.items) {
                  const sub = await cliJson('bili video subtitle ' + v.bvid + ' --json');
                  if (!sub.ok) continue;
                  const hits = sub.data.lines.filter(l => l.content.includes("协程调度"));
                  if (hits.length > 0) {
                    matches.push({ bvid: v.bvid, title: v.title, hits });
                  }
                }
                return matches;
            """.trimIndent(),
            bridge = bridge,
            onProgress = { progressEvents.add(it) },
        )

        assertFalse(result.output, result.isError)
        assertEquals(4, result.externalCalls)
        assertTrue(result.output.contains("BV1CCC"))
        assertTrue(result.output.contains("协程调度原理"))
        assertFalse(result.output.contains("BV1AAA"))
        assertTrue(progressEvents.isNotEmpty())
    }

    @Test
    fun `bridges web_search and web_fetch when enabled and rejects when disabled`() = runBlocking {
        val enabledBridge = QuickJsBridgeContext(
            webSearchEnabled = true,
            webFetchEnabled = true,
            webSearchExecutor = { q, count ->
                Result.success(
                    WebSearchResponse(
                        query = q,
                        providerName = "Mock",
                        results = listOf(
                            WebSearchResultItem(
                                title = "QuickJS Docs",
                                url = "https://example.com/quickjs",
                                snippet = "count=${count ?: -1}",
                            )
                        ),
                    )
                )
            },
            webFetchExecutor = { url ->
                Result.success(
                    WebFetchResponse(
                        url = url,
                        title = "QuickJS Docs",
                        content = "QuickJS supports ES2020 and modules.",
                        providerName = "Mock",
                    )
                )
            },
        )

        val okRes = runner.execute(
            code = """
                const s = await web_search("quickjs", 5);
                const firstUrl = s.data.results[0].url;
                const page = await web_fetch(firstUrl);
                return { url: firstUrl, snippet: s.data.results[0].snippet, hasEs2020: page.data.content.includes("ES2020") };
            """.trimIndent(),
            bridge = enabledBridge,
        )
        assertFalse(okRes.output, okRes.isError)
        assertEquals(2, okRes.externalCalls)
        assertTrue(okRes.output.contains("\"hasEs2020\": true"))
        assertTrue(okRes.output.contains("\"snippet\": \"count=5\""))

        // When disabled, returns { ok: false } instead of crashing
        val disabledRes = runner.execute(
            code = """
                const c = await cli("bili -h");
                const s = await web_search("test");
                const f = await web_fetch("https://example.com");
                return { cOk: c.ok, sOk: s.ok, fOk: f.ok, cCode: c.errorCode };
            """.trimIndent(),
            bridge = QuickJsBridgeContext(),
        )
        assertFalse(disabledRes.output, disabledRes.isError)
        assertTrue(disabledRes.output.contains("\"cOk\": false"))
        assertTrue(disabledRes.output.contains("\"sOk\": false"))
        assertTrue(disabledRes.output.contains("\"fOk\": false"))
        assertTrue(disabledRes.output.contains("\"cCode\": \"PERMISSION_DENIED\""))
    }

    @Test
    fun `enforces maxExternalCalls quota and output truncation`() = runBlocking {
        val bridge = QuickJsBridgeContext(
            enabledConnectors = setOf(ConnectorId.BILIBILI),
            cliExecutor = { CliResult.ok("ok") },
        )
        val quotaRes = runner.execute(
            code = """
                const statuses = [];
                for (let i = 0; i < 5; i++) {
                  const r = await cli("bili -h");
                  statuses.push(r.ok ? "ok" : r.errorCode);
                }
                return statuses;
            """.trimIndent(),
            config = QuickJsConfig(maxExternalCalls = 2),
            bridge = bridge,
        )
        assertFalse(quotaRes.output, quotaRes.isError)
        assertEquals(2, quotaRes.externalCalls)
        assertTrue(quotaRes.output.contains("QUOTA_EXCEEDED"))

        val truncRes = runner.execute(
            code = """
                console.log("x".repeat(10000));
            """.trimIndent(),
            config = QuickJsConfig(maxOutputKb = 4),
        )
        assertFalse(truncRes.output, truncRes.isError)
        assertTrue(truncRes.output.contains("Output truncated"))
        assertTrue(truncRes.output.length < 4500)
    }

    @Test(timeout = 15000)
    fun `human verification does not exhaust script timeout`() = runBlocking {
        val gate = CoolapkVerificationGate()
        val execution = async {
            runner.execute(
                code = "return (await cli('coolapk feed 123')).output;",
                config = QuickJsConfig(defaultTimeoutSeconds = 5, maxTimeoutSeconds = 5),
                bridge = QuickJsBridgeContext(
                    enabledConnectors = setOf(ConnectorId.COOLAPK),
                    cliExecutor = {
                        if (gate.awaitVerification()) CliResult.ok("Resumed original query")
                        else CliResult.error(CliErrorCode.UPSTREAM_ERROR, "Verification cancelled")
                    },
                ),
            )
        }
        gate.requested.first { it }
        gate.begin()
        delay(5500)
        assertFalse(execution.isCompleted)
        gate.succeed()
        val result = execution.await()
        assertFalse(result.output, result.isError)
        assertTrue(result.output.contains("Resumed original query"))
    }

    @Test(timeout = 10000)
    fun `stopping script cancels its pending verification`() = runBlocking {
        val gate = CoolapkVerificationGate()
        val execution = async {
            runner.execute(
                code = "await cli('coolapk feed 123');",
                bridge = QuickJsBridgeContext(
                    enabledConnectors = setOf(ConnectorId.COOLAPK),
                    cliExecutor = { gate.awaitVerification(); CliResult.ok("done") },
                ),
            )
        }
        gate.requested.first { it }
        execution.cancelAndJoin()
        assertFalse(gate.requested.value)
    }

    @Test
    fun `handles timeout and runtime errors gracefully`() = runBlocking {
        val slowBridge = QuickJsBridgeContext(
            enabledConnectors = setOf(ConnectorId.BILIBILI),
            cliExecutor = {
                delay(6_000L)
                CliResult.ok("late")
            },
        )
        val timeoutRes = runner.execute(
            code = """
                console.log("before");
                await cli("bili -h");
            """.trimIndent(),
            config = QuickJsConfig(defaultTimeoutSeconds = 5, maxTimeoutSeconds = 10),
            requestedTimeoutSeconds = 5,
            bridge = slowBridge,
        )
        assertTrue(timeoutRes.isError)
        assertTrue(timeoutRes.output.contains("TIMEOUT"))
        assertTrue(timeoutRes.output.contains("before"))

        val errRes = runner.execute(
            code = """
                console.log("step 1");
                throw new Error("boom");
            """.trimIndent(),
        )
        assertTrue(errRes.isError)
        assertTrue(errRes.output.contains("step 1"))
        assertTrue(errRes.output.contains("boom"))
    }

    @Test
    fun `config normalization, tool definition, and system prompt describe bridged APIs`() {
        val norm = QuickJsConfig(
            defaultTimeoutSeconds = 999,
            maxTimeoutSeconds = 120,
            maxExternalCalls = 0,
            callIntervalMs = -10,
            memoryLimitMb = 4,
            maxOutputKb = 1,
        ).normalized()
        assertEquals(120, norm.defaultTimeoutSeconds)
        assertEquals(120, norm.maxTimeoutSeconds)
        assertEquals(1, norm.maxExternalCalls)
        assertEquals(0, norm.callIntervalMs)
        assertEquals(16, norm.memoryLimitMb)
        assertEquals(4, norm.maxOutputKb)

        // RUN_JS is available even when no web provider or connector is enabled,
        // and omits disabled bridged APIs from its tool description.
        val tools = BuiltInToolDefinitions.forEnabledTools(
            enabledTools = setOf(BuiltInToolId.RUN_JS),
            activeProvider = null,
            quickJsConfig = QuickJsConfig(defaultTimeoutSeconds = 60, maxTimeoutSeconds = 180),
        )
        assertEquals(1, tools.size)
        assertEquals("run_js", tools.first().name)
        assertFalse(tools.first().description.contains("bridged APIs"))
        assertTrue(tools.first().parametersJson.contains("timeout_seconds"))
        assertTrue(tools.first().parametersJson.contains("default 60s"))

        val toolsWithBili = BuiltInToolDefinitions.forEnabledTools(
            enabledTools = setOf(BuiltInToolId.RUN_JS),
            activeProvider = null,
            quickJsConfig = QuickJsConfig(defaultTimeoutSeconds = 60, maxTimeoutSeconds = 180),
            enabledConnectors = setOf(ConnectorId.BILIBILI),
        )
        assertTrue(toolsWithBili.first().description.contains("bridged APIs"))
        assertFalse(toolsWithBili.first().description.contains("await cli(command)"))
        assertFalse(toolsWithBili.first().description.contains("`bili`"))

        val prompt = QuickJsRunner.buildSystemPromptSection(
            config = QuickJsConfig(defaultTimeoutSeconds = 90, maxExternalCalls = 150),
            enabledConnectors = setOf(ConnectorId.BILIBILI),
            webSearchEnabled = true,
            webFetchEnabled = false,
        )
        assertTrue(prompt.contains("await cli(command)"))
        assertTrue(prompt.contains("await cliJson(command)"))
        assertTrue(prompt.contains("await web_search"))
        assertFalse(prompt.contains("await web_fetch"))
        assertTrue(prompt.contains("`bili`"))

        val pureComputePrompt = QuickJsRunner.buildSystemPromptSection(
            config = QuickJsConfig(defaultTimeoutSeconds = 60, maxExternalCalls = 100),
            enabledConnectors = emptySet(),
            webSearchEnabled = false,
            webFetchEnabled = false,
        )
        assertFalse(pureComputePrompt.contains("await cli"))
        assertFalse(pureComputePrompt.contains("await web_search"))
        assertFalse(pureComputePrompt.contains("await web_fetch"))
        assertFalse(pureComputePrompt.contains("external calls"))

        assertTrue(
            formatToolCategorySummary(
                ToolCategory.SCRIPTING,
                setOf(BuiltInToolId.RUN_JS),
                activeProvider = null,
                hasAnyConfiguredProvider = false,
            ).startsWith("已启用")
        )
    }
}
