package app.rho.core.data
import app.rho.core.model.InjectedSystemPromptSection

import app.rho.core.model.AgentSettings
import app.rho.core.model.AgentTask
import app.rho.core.model.AppSettings
import app.rho.core.model.BuiltInToolId
import app.rho.core.model.ConnectorId
import app.rho.core.model.WebProviderConfig
import app.rho.core.protocol.agent.RhoAgentPrompt
import app.rho.core.protocol.agent.buildRhoInfoSystemPromptSection
import app.rho.core.protocol.cli.ConnectorExecutionContext
import app.rho.core.protocol.cli.VirtualCliRouter
import app.rho.core.protocol.widget.buildWidgetSystemPromptSection

/**
 * Assembles host-injected system prompt sections (Rho info, agent memory, virtual CLI, widget)
 * and computes prompt fingerprints for stateful session continuity.
 */
internal class SystemPromptComposer(
    private val cliRouter: VirtualCliRouter,
    private val connectorContextFor: (ConnectorId) -> ConnectorExecutionContext,
    private val activeWebProvider: () -> WebProviderConfig?,
    private val settingsProvider: () -> AppSettings,
    private val agentMemoryStore: AgentMemoryStore,
    private val agentTasksProvider: () -> List<AgentTask>,
    private val agentSettingsProvider: () -> AgentSettings,
) {
    fun buildConnectorSystemPrompt(
        enabledConnectors: Set<ConnectorId>,
        workspaceEnabled: Boolean = false,
        httpEnabled: Boolean = false,
        webSubcommands: List<String> = emptyList(),
        agentCliEnabled: Boolean = false,
    ): String =
        cliRouter.buildSystemPromptSection(
            enabledConnectors = enabledConnectors,
            workspaceEnabled = workspaceEnabled,
            httpEnabled = httpEnabled,
            httpConfig = settingsProvider().curlConfig,
            webSubcommands = webSubcommands,
            agentCliEnabled = agentCliEnabled,
            contextFor = connectorContextFor,
        )

    /**
     * Returns the fixed read-only host-injected system prompt sections in injection order,
     * shared by both request assembly and the Settings read-only preview.
     */
    fun buildInjectedSystemPromptSections(
        enabledTools: Set<BuiltInToolId>,
        enabledConnectors: Set<ConnectorId>,
        includeToolsPrompts: Boolean = true,
        isRhoAgent: Boolean = false,
    ): List<InjectedSystemPromptSection> {
        val activeWeb = activeWebProvider()
        val workspaceEnabled = includeToolsPrompts && BuiltInToolId.WORKSPACE in enabledTools
        val httpEnabled = includeToolsPrompts && BuiltInToolId.CURL in enabledTools
        val webSubcommands = if (includeToolsPrompts && activeWeb != null && activeWeb.isConfigured) {
            buildList {
                if (BuiltInToolId.WEB_SEARCH in enabledTools && activeWeb.supportsSearch) add("search")
                if (BuiltInToolId.WEB_FETCH in enabledTools && activeWeb.supportsFetch) add("fetch")
                if (BuiltInToolId.WEB_IMAGE_SEARCH in enabledTools && activeWeb.supportsImageSearch) add("image")
            }
        } else {
            emptyList()
        }
        val connectorsEnabled = includeToolsPrompts && enabledConnectors.isNotEmpty()
        val agentCliEnabled = includeToolsPrompts && isRhoAgent
        val anyCliEnabled = workspaceEnabled || httpEnabled || webSubcommands.isNotEmpty() || connectorsEnabled || agentCliEnabled
        val cliContent = if (anyCliEnabled) {
            buildConnectorSystemPrompt(
                enabledConnectors = enabledConnectors,
                workspaceEnabled = workspaceEnabled,
                httpEnabled = httpEnabled,
                webSubcommands = webSubcommands,
                agentCliEnabled = agentCliEnabled,
            ).trim()
        } else {
            ""
        }

        val rhoInfoContent = buildRhoInfoSystemPromptSection().trim()
        val widgetEnabled = settingsProvider().widgetVisualizationEnabled
        val widgetContent = buildWidgetSystemPromptSection().trim()

        val cliCapabilities = buildList {
            if (workspaceEnabled) add("工作区")
            if (agentCliEnabled) add("定时任务")
            if (webSubcommands.isNotEmpty()) add("联网")
            if (httpEnabled) add("xh")
            if (connectorsEnabled) {
                add(enabledConnectors.sortedBy { it.ordinal }.joinToString("、") { it.label })
            }
        }
        val cliTitle = if (cliCapabilities.isNotEmpty()) {
            "虚拟 CLI（${cliCapabilities.joinToString(" · ")}）"
        } else {
            "虚拟 CLI（run_command）"
        }
        val cliHint = if (anyCliEnabled) {
            "如需调整，请在工具开关中启停「会话工作区」「联网」「网络请求 (xh)」或对应连接器"
        } else {
            "未启用虚拟 CLI 能力；在工具开关中启用后自动注入"
        }
        return buildList {
            add(
                InjectedSystemPromptSection(
                    id = "rho_info",
                    title = "Rho 信息注入",
                    sourceHint = "默认开启且不可关闭，向模型说明 Rho 运行环境与渲染能力",
                    enabled = true,
                    content = rhoInfoContent,
                    locked = true,
                )
            )
            if (isRhoAgent) {
                val memSnapshot = agentMemoryStore.readSnapshot()
                val agentSettings = agentSettingsProvider()
                val agentSection = RhoAgentPrompt.buildAgentSystemPromptSection(
                    userProfile = memSnapshot.userProfile,
                    longTermMemory = memSnapshot.longTermMemory,
                    tasks = agentTasksProvider(),
                    secrets = agentSettings.secrets,
                    customBasePrompt = agentSettings.customBasePrompt,
                )
                add(
                    InjectedSystemPromptSection(
                        id = "rho_agent_memory",
                        title = "rho agent 基础模板、记忆与任务",
                        sourceHint = "仅在 rho agent 会话注入，包含基础模板（可在运行设置编辑）、USER.md、MEMORY.md 与活跃任务",
                        enabled = true,
                        content = agentSection,
                        locked = true,
                    )
                )
            }
            add(
                InjectedSystemPromptSection(
                    id = "connectors",
                    title = cliTitle,
                    sourceHint = cliHint,
                    enabled = anyCliEnabled && cliContent.isNotEmpty(),
                    content = cliContent,
                )
            )
            add(
                InjectedSystemPromptSection(
                    id = "widget",
                    title = "交互可视化（rho-widget）",
                    sourceHint = "如需移除，请关闭「设置 → 交互可视化」",
                    enabled = widgetEnabled && widgetContent.isNotEmpty(),
                    content = widgetContent,
                )
            )
        }
    }

    /** Composes the final system prompt with fixed host sections appended after the user prompt. */
    fun composeEffectiveSystemPrompt(
        conversationSystemPrompt: String,
        enabledTools: Set<BuiltInToolId>,
        enabledConnectors: Set<ConnectorId>,
        includeToolsPrompts: Boolean = true,
        isRhoAgent: Boolean = false,
    ): String {
        val userPrompt = conversationSystemPrompt.trim()
            .ifEmpty { settingsProvider().systemPrompt.trim() }
        val injected = buildInjectedSystemPromptSections(
            enabledTools = enabledTools,
            enabledConnectors = enabledConnectors,
            includeToolsPrompts = includeToolsPrompts,
            isRhoAgent = isRhoAgent,
        )
            .filter { it.enabled && it.content.isNotEmpty() }
            .map { it.content }
        return (listOf(userPrompt) + injected)
            .filter { it.isNotEmpty() }
            .joinToString("\n\n")
    }

    fun computePromptFingerprint(effectiveSystemPrompt: String): String = shortHash(effectiveSystemPrompt)
}
