package app.rho.core

import app.rho.core.data.AgentCompactionService
import app.rho.core.data.AgentMemoryStore
import app.rho.core.data.AgentTaskExecutor
import app.rho.core.data.RhoRepository
import app.rho.core.model.AgentBackgroundScope
import app.rho.core.model.AgentScheduleCalculator
import app.rho.core.model.AgentSecretMeta
import app.rho.core.model.AgentSettings
import app.rho.core.model.AgentTask
import app.rho.core.model.AgentTaskKind
import app.rho.core.model.AgentTaskRunStatus
import app.rho.core.model.AgentTaskSchedule
import app.rho.core.model.BackupImportMode
import app.rho.core.model.BuiltInToolId
import app.rho.core.model.ChatMessage
import app.rho.core.model.CompactionCheckpointMeta
import app.rho.core.model.ContentBlock
import app.rho.core.model.Conversation
import app.rho.core.model.CurlConfig
import app.rho.core.model.LlmProtocolType
import app.rho.core.model.MessageRole
import app.rho.core.model.ModelCapabilities
import app.rho.core.model.ModelConfig
import app.rho.core.model.ProactiveMessageMeta
import app.rho.core.model.ProviderConfig
import app.rho.core.model.TokenUsage
import app.rho.core.protocol.connectors.device.DeviceInteractionGate
import app.rho.core.protocol.cli.HeadlessBackgroundExecution
import app.rho.core.protocol.llm.ToolCallInvocation
import app.rho.shell.core.HttpPolicy
import app.rho.shell.core.OkHttpTransport
import app.rho.shell.core.ShellHttpRequest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicInteger

class RhoAgentExecutionTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val shanghai = ZoneId.of("Asia/Shanghai")

    private fun epochAt(year: Int, month: Int, day: Int, hour: Int, minute: Int): Long =
        LocalDateTime.of(year, month, day, hour, minute).atZone(shanghai).toInstant().toEpochMilli()

    @Test
    fun `offlineMissedScheduleExpired skips stale daily task and autoCompact triggers at 90 percent`() = runTest {
        val repo = RhoRepository(tempFolder.newFolder("offline-repo"))
        repo.agentStore.ensureRhoAgentConversation()
        val staleTime = System.currentTimeMillis() - 6L * 60L * 60L * 1000L // 6 hours ago (> 4h grace)
        val task = repo.agentStore.upsertAgentTask(
            AgentTask(
                id = "daily_news",
                name = "每日科技早报",
                kind = AgentTaskKind.SCHEDULED_PROMPT,
                schedule = AgentTaskSchedule.Daily(8, 0),
                prompt = "汇总新闻",
                nextRunAtMs = staleTime,
            )
        )
        val outcome = repo.agentTaskExecutor.executeTask(task.id, manualTrigger = false)
        assertEquals(AgentTaskRunStatus.SKIPPED_OFFLINE_EXPIRED, outcome.status)
        val updated = repo.agentTasks.value.first { it.id == task.id }
        assertTrue((updated.nextRunAtMs ?: 0L) > System.currentTimeMillis())

        // 90% auto-compaction guard
        val u1 = ChatMessage.user("q1")
        val a1 = ChatMessage(parentId = u1.id, role = MessageRole.ASSISTANT, blocks = listOf(ContentBlock.TextBlock(text = "a1")), usage = TokenUsage(inputTokens = 60_000))
        val u2 = ChatMessage.user("q2", parentId = a1.id)
        val a2 = ChatMessage(parentId = u2.id, role = MessageRole.ASSISTANT, blocks = listOf(ContentBlock.TextBlock(text = "a2")), usage = TokenUsage(inputTokens = 92_000))
        val fullConv = Conversation(id = Conversation.RHO_AGENT_ID, title = Conversation.RHO_AGENT_TITLE)
            .appendMessage(u1).appendMessage(a1).appendMessage(u2).appendMessage(a2)
        assertTrue(AgentCompactionService.shouldAutoCompactBeforeSend(fullConv, contextWindow = 100_000))
        assertFalse(AgentCompactionService.shouldAutoCompactBeforeSend(fullConv, contextWindow = 128_000))
    }

    @Test
    fun `agent task probe works at top level with async cli and rejects nested invocation from run_js`() = runTest {
        val repo = RhoRepository(tempFolder.newFolder("nested-probe-repo"))
        val agentConv = repo.agentStore.ensureRhoAgentConversation()
        repo.conversationStore.upsertConversation(
            agentConv.copy(
                enabledTools = agentConv.enabledTools + setOf(BuiltInToolId.WORKSPACE, BuiltInToolId.RUN_JS),
                enabledConnectors = setOf(app.rho.core.model.ConnectorId.BILIBILI),
            ),
            persist = true,
        )

        val ws = repo.conversationStore.workspaceFsFor(Conversation.RHO_AGENT_ID)
        ws.writeText("tmp/data.json", """{"count":3}""")
        ws.writeText(
            "tmp/async_probe.js",
            """
            const file = await fs_read('tmp/data.json');
            const help = await cli('bili -h');
            return {
              triggered: true,
              payload: { fileOk: file.ok, biliOk: help.ok, hasBili: help.output.includes('bili') },
              state: { checked: true }
            };
            """.trimIndent(),
        )

        // 1. Top-level run_command -> agent task probe succeeds with async fs_read + connector cli
        val topLevelRes = repo.executeBuiltInTool(
            invocation = ToolCallInvocation(
                id = "top_probe",
                name = "run_command",
                arguments = """{"command":"agent task probe --probe-file tmp/async_probe.js --json"}""",
            ),
            enabledTools = setOf(BuiltInToolId.WORKSPACE, BuiltInToolId.RUN_JS),
            enabledConnectors = setOf(app.rho.core.model.ConnectorId.BILIBILI),
            conversationId = Conversation.RHO_AGENT_ID,
        )
        assertFalse(topLevelRes.protocolResult.output, topLevelRes.isError)
        assertTrue(topLevelRes.protocolResult.output, topLevelRes.protocolResult.output.contains("\"ok\":true"))
        assertTrue(topLevelRes.protocolResult.output, topLevelRes.protocolResult.output.contains("\"triggered\":true"))
        assertTrue(topLevelRes.protocolResult.output, topLevelRes.protocolResult.output.contains("hasBili"))

        // 2. Nested run_js -> cli('agent task probe ...') is explicitly rejected with UNSUPPORTED
        val nestedProbeArgs = app.rho.core.model.CoreJson.Default.encodeToString(
            kotlinx.serialization.json.JsonObject.serializer(),
            kotlinx.serialization.json.buildJsonObject {
                put(
                    "code",
                    kotlinx.serialization.json.JsonPrimitive(
                        "const r = await cli('agent task probe --probe-file tmp/async_probe.js --json'); return r;"
                    ),
                )
            },
        )
        val nestedProbeRes = repo.executeBuiltInTool(
            invocation = ToolCallInvocation(
                id = "nested_probe",
                name = "run_js",
                arguments = nestedProbeArgs,
            ),
            enabledTools = setOf(BuiltInToolId.WORKSPACE, BuiltInToolId.RUN_JS),
            enabledConnectors = setOf(app.rho.core.model.ConnectorId.BILIBILI),
            conversationId = Conversation.RHO_AGENT_ID,
        )
        assertFalse(nestedProbeRes.protocolResult.output, nestedProbeRes.isError)
        assertTrue(nestedProbeRes.protocolResult.output, nestedProbeRes.protocolResult.output.contains("\"ok\": false"))
        assertTrue(nestedProbeRes.protocolResult.output, nestedProbeRes.protocolResult.output.contains("\"errorCode\": \"UNSUPPORTED\""))
        assertTrue(nestedProbeRes.protocolResult.output, nestedProbeRes.protocolResult.output.contains("Nested QuickJS execution is not supported"))

        // 3. Nested run_js -> cli('agent task test <watcher_id>') is also rejected with UNSUPPORTED
        val watcher = repo.agentStore.upsertAgentTask(
            AgentTask(
                id = "w_nested",
                name = "嵌套测试任务",
                kind = AgentTaskKind.WATCHER,
                schedule = AgentTaskSchedule.Interval(30),
                probeScript = "return { triggered: false };",
                prompt = "test",
            )
        )
        val nestedTestArgs = app.rho.core.model.CoreJson.Default.encodeToString(
            kotlinx.serialization.json.JsonObject.serializer(),
            kotlinx.serialization.json.buildJsonObject {
                put(
                    "code",
                    kotlinx.serialization.json.JsonPrimitive(
                        "const r = await cli('agent task test ${watcher.id} --json'); return r;"
                    ),
                )
            },
        )
        val nestedTestRes = repo.executeBuiltInTool(
            invocation = ToolCallInvocation(
                id = "nested_test",
                name = "run_js",
                arguments = nestedTestArgs,
            ),
            enabledTools = setOf(BuiltInToolId.WORKSPACE, BuiltInToolId.RUN_JS),
            enabledConnectors = setOf(app.rho.core.model.ConnectorId.BILIBILI),
            conversationId = Conversation.RHO_AGENT_ID,
        )
        assertFalse(nestedTestRes.protocolResult.output, nestedTestRes.isError)
        assertTrue(nestedTestRes.protocolResult.output, nestedTestRes.protocolResult.output.contains("\"ok\": false"))
        assertTrue(nestedTestRes.protocolResult.output, nestedTestRes.protocolResult.output.contains("\"errorCode\": \"UNSUPPORTED\""))
        assertTrue(nestedTestRes.protocolResult.output, nestedTestRes.protocolResult.output.contains("Nested QuickJS execution is not supported"))
    }

    @Test
    fun `scheduledTaskWithProbeScript runs probe advances state and passes payload`() = runTest {
        var capturedRequestBody = ""
        val sseBody = "data: {\"choices\":[{\"delta\":{\"content\":\"今天讲第 8 课\"}}]}\n\n" +
            "data: [DONE]\n\n"
        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val buf = okio.Buffer()
                chain.request().body?.writeTo(buf)
                capturedRequestBody = buf.readUtf8()
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(sseBody.toResponseBody("text/event-stream".toMediaType()))
                    .build()
            }
            .build()

        val repo = RhoRepository(tempFolder.newFolder("sched-probe-repo"), httpClient = mockHttp)
        val provider = ProviderConfig(
            id = "p1",
            name = "Mock",
            protocol = LlmProtocolType.OPENAI_CHAT,
            baseUrl = "https://mock.local/v1",
            apiKey = "sk-mock",
            models = listOf(ModelConfig(id = "mock-1", capabilities = ModelCapabilities(supportsTools = false))),
        )
        repo.providerStore.upsertProvider(provider)
        repo.providerStore.updateSettings { it.copy(lastProviderId = provider.id, lastModelId = "mock-1") }
        repo.agentStore.ensureRhoAgentConversation()

        val task = repo.agentStore.upsertAgentTask(
            AgentTask(
                id = "sched_with_probe",
                name = "每日一课",
                kind = AgentTaskKind.SCHEDULED_PROMPT,
                schedule = AgentTaskSchedule.Daily(6, 30),
                probeScript = """
                    const idx = STATE && typeof STATE.idx === 'number' ? STATE.idx : 0;
                    return { triggered: true, payload: { lessonNo: idx + 1 }, state: { idx: idx + 1 } };
                """.trimIndent(),
                stateJson = """{"idx":7}""",
                prompt = "按 payload 讲课",
            )
        )

        val outcome = repo.agentTaskExecutor.executeTask(task.id, manualTrigger = true)
        assertEquals(AgentTaskRunStatus.TRIGGERED, outcome.status)
        assertTrue("body=$capturedRequestBody", capturedRequestBody.contains("lessonNo") && capturedRequestBody.contains(":8"))
        val updated = repo.agentTasks.value.first { it.id == task.id }
        assertTrue(updated.stateJson.orEmpty().contains("8"))

        // Concurrent non-manual call after nextRunAtMs was advanced must NOT double-run.
        val dupOutcome = repo.agentTaskExecutor.executeTask(task.id, manualTrigger = false)
        assertEquals(AgentTaskRunStatus.NO_ACTION, dupOutcome.status)
    }

    @Test
    fun `executeTask reports explicit error when hitting maxTaskToolRounds`() = runTest {
        val toolCallSse = "data: {\"choices\":[{\"delta\":{\"content\":\"我先查一下\",\"tool_calls\":[{\"index\":0,\"id\":\"call_1\",\"type\":\"function\",\"function\":{\"name\":\"run_command\",\"arguments\":\"{\\\"command\\\":\\\"ls\\\"}\"}}]}}]}\n\n" +
            "data: [DONE]\n\n"
        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(toolCallSse.toResponseBody("text/event-stream".toMediaType()))
                    .build()
            }
            .build()

        val repo = RhoRepository(tempFolder.newFolder("limit-repo"), httpClient = mockHttp)
        val provider = ProviderConfig(
            id = "p1",
            name = "Mock",
            protocol = LlmProtocolType.OPENAI_CHAT,
            baseUrl = "https://mock.local/v1",
            apiKey = "sk-mock",
            models = listOf(ModelConfig(id = "mock-1", capabilities = ModelCapabilities(supportsTools = true))),
        )
        repo.providerStore.upsertProvider(provider)
        repo.providerStore.updateSettings { it.copy(lastProviderId = provider.id, lastModelId = "mock-1") }
        repo.agentStore.updateAgentSettings { it.copy(maxTaskToolRounds = 4) }
        repo.agentStore.ensureRhoAgentConversation()

        val task = repo.agentStore.upsertAgentTask(
            AgentTask(
                id = "t_loop",
                name = "死循环测试",
                kind = AgentTaskKind.SCHEDULED_PROMPT,
                schedule = AgentTaskSchedule.Daily(8, 0),
                prompt = "测试工具上限",
            )
        )

        val outcome = repo.agentTaskExecutor.executeTask(task.id, manualTrigger = true)
        assertEquals(AgentTaskRunStatus.ERROR, outcome.status)
        assertNotNull(outcome.proactiveMessage)
        assertTrue(outcome.proactiveMessage?.errorMessage.orEmpty().contains("4 轮"))
        assertTrue(outcome.notification?.isError == true)
    }

    @Test
    fun `compaction supports absolute caps idle fold and contextOnly mode`() = runTest {
        val now = epochAt(2027, 1, 2, 16, 0)
        val sevenHoursAgo = now - 7L * 3_600_000L

        var conv = Conversation(id = Conversation.RHO_AGENT_ID, title = Conversation.RHO_AGENT_TITLE)
        var prevId: String? = null
        for (i in 1..6) {
            val u = ChatMessage(
                parentId = prevId,
                role = MessageRole.USER,
                blocks = listOf(ContentBlock.TextBlock(text = "question $i")),
                createdAt = sevenHoursAgo + i * 1_000L,
            )
            val a = ChatMessage(
                parentId = u.id,
                role = MessageRole.ASSISTANT,
                blocks = listOf(ContentBlock.TextBlock(text = "answer $i")),
                usage = TokenUsage(inputTokens = 120_000, outputTokens = 500),
                createdAt = sevenHoursAgo + i * 1_000L + 500L,
            )
            conv = conv.appendMessage(u).appendMessage(a)
            prevId = a.id
        }

        val settings = AgentSettings(
            compactionSuggestTokens = 100_000,
            compactionAutoTokens = 180_000,
            idleFoldEnabled = true,
            idleFoldHours = 6,
            idleFoldMinTurns = 6,
        )
        // Even with 1M context window, 120k input triggers suggestion because of 100k absolute cap
        assertTrue(AgentCompactionService.shouldSuggestCompaction(conv, contextWindow = 1_048_000, settings = settings))
        // Idle 7h with 6 turns triggers IDLE_GAP auto-fold
        assertEquals(
            app.rho.core.data.AutoCompactionReason.IDLE_GAP,
            AgentCompactionService.resolveAutoCompactBeforeSend(conv, contextWindow = 1_048_000, settings = settings, nowMs = now),
        )
        // Disabling idleFold prevents IDLE_GAP trigger
        assertNull(
            AgentCompactionService.resolveAutoCompactBeforeSend(
                conv,
                contextWindow = 1_048_000,
                settings = settings.copy(idleFoldEnabled = false),
                nowMs = now,
            )
        )

        // CONTEXT_ONLY compaction must not touch USER.md or MEMORY.md
        val sseBody = "data: {\"choices\":[{\"delta\":{\"content\":\"{\\\"summary\\\":\\\"- Folded summary\\\"}\"}}]}\n\n" +
            "data: [DONE]\n\n"
        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(sseBody.toResponseBody("text/event-stream".toMediaType()))
                    .build()
            }
            .build()
        val repo = RhoRepository(tempFolder.newFolder("fold-repo"), httpClient = mockHttp)
        repo.agentMemoryStore.writeUserProfile("Original User")
        repo.agentMemoryStore.writeLongTermMemory("Original Memory")
        val provider = ProviderConfig(
            id = "p1",
            name = "Mock",
            protocol = LlmProtocolType.OPENAI_CHAT,
            baseUrl = "https://mock.local/v1",
            apiKey = "sk-mock",
            models = listOf(ModelConfig(id = "mock-1")),
        )
        val res = repo.agentCompactionService.compact(
            conversation = conv,
            provider = provider,
            model = provider.models.first(),
            mode = app.rho.core.data.CompactionMode.CONTEXT_ONLY,
        ).getOrThrow()
        assertTrue(res.checkpoint.contextOnly)
        assertFalse(res.userProfileUpdated)
        assertFalse(res.longTermMemoryUpdated)
        assertNull(res.checkpoint.dailyLogPath)
        assertEquals("Original User", repo.agentMemoryStore.readUserProfile().trim())
        assertEquals("Original Memory", repo.agentMemoryStore.readLongTermMemory().trim())
    }

    @Test
    fun `agentPrompt omits hard char caps and honors customBasePrompt`() {
        val defaultSection = app.rho.core.protocol.agent.RhoAgentPrompt.buildAgentSystemPromptSection(
            userProfile = "u",
            longTermMemory = "m",
            tasks = emptyList(),
        )
        assertFalse(defaultSection.contains("4000 chars"))
        assertFalse(defaultSection.contains("6000 chars"))

        val customSection = app.rho.core.protocol.agent.RhoAgentPrompt.buildAgentSystemPromptSection(
            userProfile = "u",
            longTermMemory = "m",
            tasks = emptyList(),
            customBasePrompt = "Custom agent base template line.",
        )
        assertTrue(customSection.contains("Custom agent base template line."))
    }

    @Test
    fun `transientStreamRetry retries zero-output transient errors and never retries client or partial errors`() = runTest {
        val attempts = AtomicInteger(0)
        val collected = mutableListOf<app.rho.core.protocol.llm.LlmStreamEvent>()
        app.rho.core.protocol.llm.TransientStreamRetryPolicy.streamWithRetry(
            maxRetries = 2,
            backoffDelaysMs = listOf(0L, 0L),
        ) {
            kotlinx.coroutines.flow.flow {
                val n = attempts.incrementAndGet()
                if (n <= 2) {
                    emit(app.rho.core.protocol.llm.LlmStreamEvent.Error("HTTP 502 Bad Gateway", statusCode = 502))
                } else {
                    emit(app.rho.core.protocol.llm.LlmStreamEvent.TextDelta("recovered"))
                    emit(app.rho.core.protocol.llm.LlmStreamEvent.Completed())
                }
            }
        }.collect { collected.add(it) }
        assertEquals(3, attempts.get())
        assertTrue(collected.any { it is app.rho.core.protocol.llm.LlmStreamEvent.TextDelta && it.text == "recovered" })

        // 400 error must NOT retry
        val badReqAttempts = AtomicInteger(0)
        app.rho.core.protocol.llm.TransientStreamRetryPolicy.streamWithRetry(
            maxRetries = 2,
            backoffDelaysMs = listOf(0L, 0L),
        ) {
            kotlinx.coroutines.flow.flow {
                badReqAttempts.incrementAndGet()
                emit(app.rho.core.protocol.llm.LlmStreamEvent.Error("Invalid request", statusCode = 400))
            }
        }.collect {}
        assertEquals(1, badReqAttempts.get())

        // Error after partial text emitted must NOT retry
        val partialAttempts = AtomicInteger(0)
        app.rho.core.protocol.llm.TransientStreamRetryPolicy.streamWithRetry(
            maxRetries = 2,
            backoffDelaysMs = listOf(0L, 0L),
        ) {
            kotlinx.coroutines.flow.flow {
                partialAttempts.incrementAndGet()
                emit(app.rho.core.protocol.llm.LlmStreamEvent.TextDelta("partial"))
                emit(app.rho.core.protocol.llm.LlmStreamEvent.Error("Connection reset"))
            }
        }.collect {}
        assertEquals(1, partialAttempts.get())
    }
}
