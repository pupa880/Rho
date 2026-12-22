package app.rho.core.data

import app.rho.core.model.BuiltInToolId
import app.rho.core.model.CoreJson
import app.rho.core.model.WebProviderConfig
import app.rho.core.model.int
import app.rho.core.model.str
import app.rho.core.protocol.ToolCallExecutionResult
import app.rho.core.protocol.ToolCallInvocation
import app.rho.core.protocol.WebToolClient
import kotlinx.serialization.json.JsonObject

private val WHITESPACE_RE = Regex("""\s+""")

/**
 * Executes built-in tool invocations (`web_search`, `web_fetch`) and formats both
 * protocol outputs (for the LLM) and concise display summaries (for the UI).
 */
internal class BuiltInToolExecutor(
    private val webToolClient: WebToolClient,
) {
    suspend fun execute(
        invocation: ToolCallInvocation,
        activeWebProvider: WebProviderConfig?,
        defaultUserAgent: String,
    ): ExecutedToolResult {
        val active = activeWebProvider
            ?: return ExecutedToolResult(
                protocolResult = ToolCallExecutionResult(
                    callId = invocation.id,
                    name = invocation.name,
                    output = "错误：未配置或未启用任何搜索/网页工具提供商。",
                ),
                isError = true,
                displayResult = "未配置或未启用搜索提供商",
            )
        val toolId = BuiltInToolId.fromApiName(invocation.name)
            ?: return ExecutedToolResult(
                protocolResult = ToolCallExecutionResult(
                    callId = invocation.id,
                    name = invocation.name,
                    output = "错误：不支持的工具 ${invocation.name}",
                ),
                isError = true,
                displayResult = "不支持的工具：${invocation.name}",
            )
        val argsObj = CoreJson.parseObjectOrNull(invocation.arguments.ifBlank { "{}" })
            ?: JsonObject(emptyMap())

        return when (toolId) {
            BuiltInToolId.WEB_SEARCH -> executeSearch(invocation, active, argsObj, defaultUserAgent)
            BuiltInToolId.WEB_FETCH -> executeFetch(invocation, active, argsObj, defaultUserAgent)
        }
    }

    private suspend fun executeSearch(
        invocation: ToolCallInvocation,
        active: WebProviderConfig,
        argsObj: JsonObject,
        defaultUserAgent: String,
    ): ExecutedToolResult {
        val query = argsObj.str("query")?.trim().orEmpty()
        val count = argsObj.int("count")
        val res = webToolClient.search(
            config = active,
            query = query,
            count = count,
            defaultUserAgent = defaultUserAgent,
        )
        return res.fold(
            onSuccess = { resp ->
                val modelText = WebToolClient.formatSearchForModel(resp)
                val uiText = if (resp.results.isEmpty()) {
                    "未找到相关结果"
                } else {
                    resp.results.joinToString("\n") { item ->
                        "- ${item.title}\n  ${item.url}"
                    }
                }
                ExecutedToolResult(
                    protocolResult = ToolCallExecutionResult(invocation.id, invocation.name, modelText),
                    isError = false,
                    displayResult = uiText,
                )
            },
            onFailure = { err ->
                val msg = err.message ?: "搜索失败"
                ExecutedToolResult(
                    protocolResult = ToolCallExecutionResult(invocation.id, invocation.name, "搜索失败：$msg"),
                    isError = true,
                    displayResult = "搜索失败：$msg",
                )
            },
        )
    }

    private suspend fun executeFetch(
        invocation: ToolCallInvocation,
        active: WebProviderConfig,
        argsObj: JsonObject,
        defaultUserAgent: String,
    ): ExecutedToolResult {
        val url = argsObj.str("url")?.trim().orEmpty()
        val res = webToolClient.fetch(
            config = active,
            targetUrl = url,
            defaultUserAgent = defaultUserAgent,
        )
        return res.fold(
            onSuccess = { resp ->
                val modelText = WebToolClient.formatFetchForModel(resp)
                val titleLine = resp.title.takeIf { it.isNotBlank() }?.let { "$it\n" }.orEmpty()
                val preview = resp.content.trim().take(240).replace(WHITESPACE_RE, " ")
                ExecutedToolResult(
                    protocolResult = ToolCallExecutionResult(invocation.id, invocation.name, modelText),
                    isError = false,
                    displayResult = "$titleLine${resp.url}\n$preview".trim(),
                )
            },
            onFailure = { err ->
                val msg = err.message ?: "抓取失败"
                ExecutedToolResult(
                    protocolResult = ToolCallExecutionResult(invocation.id, invocation.name, "抓取失败：$msg"),
                    isError = true,
                    displayResult = "抓取失败：$msg",
                )
            },
        )
    }
}
