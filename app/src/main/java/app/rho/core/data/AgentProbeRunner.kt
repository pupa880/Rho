package app.rho.core.data

import app.rho.core.model.BuiltInToolId
import app.rho.core.model.Conversation
import app.rho.core.model.CoreJson
import app.rho.core.model.UsageEvent
import app.rho.core.model.bool
import app.rho.core.protocol.agent.ProbeDryRunResult
import app.rho.core.protocol.cli.CliExecutionEnv
import app.rho.core.protocol.cli.HeadlessBackgroundExecution
import app.rho.core.protocol.connectors.web.WebCliRuntime
import app.rho.core.protocol.tools.QuickJsBridgeContext
import app.rho.core.protocol.tools.QuickJsRunner
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive

/**
 * Stage 1 (Watcher) runner for `rho agent`: executes QuickJS probe scripts with zero LLM tokens
 * against the Virtual CLI & session workspace and parses the structured probe outcome.
 */
internal class AgentProbeRunner(
    private val repository: RhoRepository,
    private val quickJsRunner: QuickJsRunner,
    private val nowProvider: () -> Long,
) {
    suspend fun dryRunProbe(
        script: String,
        stateJson: String?,
    ): ProbeDryRunResult = withContext(HeadlessBackgroundExecution.ReadOnly) {
        val conv = repository.agentStore.ensureRhoAgentConversation()
        val enabledTools = conv.enabledTools + BuiltInToolId.WORKSPACE
        val enabledConnectors = conv.enabledConnectors
        val workspaceFs = repository.conversationStore.workspaceFsFor(Conversation.RHO_AGENT_ID)
        val activeWeb = repository.providerStore.activeWebProvider()
        val httpEnabled = BuiltInToolId.CURL in enabledTools
        val webRuntime = WebCliRuntime(
            webToolClient = repository.providerStore.webToolClient,
            activeProvider = activeWeb,
            defaultUserAgent = repository.settings.value.defaultUserAgent,
            searchEnabled = BuiltInToolId.WEB_SEARCH in enabledTools,
            fetchEnabled = BuiltInToolId.WEB_FETCH in enabledTools,
            imageSearchEnabled = BuiltInToolId.WEB_IMAGE_SEARCH in enabledTools,
            workspaceFs = workspaceFs,
            usageSource = UsageEvent.SOURCE_AGENT_TASK,
            onWebUsageRecorded = { kind, wp, source ->
                repository.usageStore.recordWebUsage(
                    kind = kind,
                    provider = wp,
                    conversationId = Conversation.RHO_AGENT_ID,
                    conversationTitle = Conversation.RHO_AGENT_TITLE,
                    source = source,
                )
            },
        )
        val bridge = QuickJsBridgeContext(
            cliExecutor = { cmd ->
                repository.cliRouter.execute(
                    rawCommand = cmd,
                    env = CliExecutionEnv(
                        enabledConnectors = enabledConnectors,
                        contextFor = repository.connectorStore::connectorContextFor,
                        workspaceFs = workspaceFs,
                        httpEnabled = httpEnabled,
                        httpConfig = repository.settings.value.curlConfig,
                        defaultUserAgent = repository.settings.value.defaultUserAgent,
                        webRuntime = webRuntime,
                        secretResolver = repository.agentStore::resolveAgentSecret,
                    ),
                )
            },
            workspaceFs = workspaceFs,
            cliEnabled = true,
        )

        val safeStateLiteral = stateJson?.trim()
            ?.takeIf { it.isNotEmpty() && CoreJson.parseElementOrNull(it) != null }
            ?: "null"
        val nowMs = nowProvider()
        val wrapped = buildString {
            appendLine("const STATE = $safeStateLiteral;")
            appendLine("const NOW_MS = $nowMs;")
            appendLine(script)
        }

        val probeTimeoutSec = repository.agentSettings.value.normalized().probeTimeoutSeconds
        val res = quickJsRunner.execute(
            code = wrapped,
            config = repository.settings.value.quickJsConfig.normalized(),
            requestedTimeoutSeconds = probeTimeoutSec,
            bridge = bridge,
        )
        if (res.isError) {
            return@withContext ProbeDryRunResult(
                ok = false,
                durationMs = res.durationMs,
                externalCalls = res.externalCalls,
                error = res.output.take(1000),
                rawOutput = res.output,
            )
        }
        parseProbeOutput(res.output, res.durationMs, res.externalCalls)
    }

    companion object {
        internal fun parseProbeOutput(
            rawOutput: String,
            durationMs: Long,
            externalCalls: Int,
        ): ProbeDryRunResult {
            val trimmed = rawOutput.trim()
            val jsonCandidate = extractTrailingJsonObject(trimmed)
            val obj = jsonCandidate?.let { CoreJson.parseObjectOrNull(it) }
                ?: return ProbeDryRunResult(
                    ok = false,
                    durationMs = durationMs,
                    externalCalls = externalCalls,
                    error = "Probe script must return a JSON object `{ triggered: boolean, payload?, state? }`. Got: ${trimmed.take(240)}",
                    rawOutput = rawOutput,
                )
            val triggered = obj.bool("triggered")
                ?: return ProbeDryRunResult(
                    ok = false,
                    durationMs = durationMs,
                    externalCalls = externalCalls,
                    error = "Probe result is missing boolean `triggered` field.",
                    rawOutput = rawOutput,
                )
            val payload = when (val p = obj["payload"]) {
                null, is JsonNull -> null
                is JsonPrimitive -> p.content
                else -> p.toString()
            }
            val nextStateJson = when (val s = obj["state"]) {
                null, is JsonNull -> null
                else -> s.toString()
            }
            return ProbeDryRunResult(
                ok = true,
                triggered = triggered,
                payload = payload,
                nextStateJson = nextStateJson,
                durationMs = durationMs,
                externalCalls = externalCalls,
                rawOutput = rawOutput,
            )
        }

        private fun extractTrailingJsonObject(raw: String): String? {
            if (raw.startsWith("{") && raw.endsWith("}")) return raw
            // When console.log precedes return value, QuickJsRunner separates them by "\n\n".
            val lastSection = raw.substringAfterLast("\n\n").trim()
            if (lastSection.startsWith("{") && lastSection.endsWith("}")) return lastSection
            val firstBrace = raw.indexOf('{')
            val lastBrace = raw.lastIndexOf('}')
            if (firstBrace >= 0 && lastBrace > firstBrace) {
                return raw.substring(firstBrace, lastBrace + 1)
            }
            return null
        }
    }
}
