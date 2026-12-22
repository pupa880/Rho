package app.rho.ui.components.activity

import app.rho.core.model.BuiltInToolId
import app.rho.core.model.ContentBlock
import app.rho.core.model.CoreJson
import app.rho.core.model.str
import app.rho.core.protocol.VirtualCliToolDefinition
import kotlinx.serialization.json.JsonElement

internal val ACTIVITY_WHITESPACE_RE = Regex("""\s+""")

internal fun formatPrettyJson(raw: String): String {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return ""
    val elem = CoreJson.parseElementOrNull(trimmed) ?: return trimmed
    return runCatching {
        CoreJson.Pretty.encodeToString(JsonElement.serializer(), elem)
    }.getOrDefault(trimmed)
}

internal fun formatToolCompactLabel(tool: ContentBlock.ToolCallBlock): String {
    val argsObj = CoreJson.parseObjectOrNull(tool.arguments.ifBlank { "{}" })
    if (tool.name.equals(VirtualCliToolDefinition.RUN_COMMAND_NAME, ignoreCase = true)) {
        val cmd = argsObj?.str("command")?.trim()
        return if (!cmd.isNullOrEmpty()) "运行命令 ${cmd.take(48)}" else "运行命令"
    }
    val toolId = BuiltInToolId.fromApiName(tool.name) ?: return "调用 ${tool.name}"
    return when (toolId) {
        BuiltInToolId.WEB_SEARCH -> {
            val query = argsObj?.str("query")?.trim()
            if (!query.isNullOrEmpty()) "搜索「$query」" else "网络搜索"
        }
        BuiltInToolId.WEB_FETCH -> {
            val url = argsObj?.str("url")?.trim()
            if (!url.isNullOrEmpty()) "抓取 ${url.removePrefix("https://").removePrefix("http://").take(40)}" else "网页抓取"
        }
    }
}

internal fun buildActiveSummaryText(
    isCurrentlyThinking: Boolean,
    activeThinkingMs: Long,
    runningToolCount: Int,
): String = when {
    isCurrentlyThinking -> if (activeThinkingMs > 0L) "思考中 · ${formatDuration(activeThinkingMs)}" else "思考中…"
    runningToolCount > 0 -> "正在调用工具…"
    else -> "处理中…"
}

internal fun buildSummaryText(
    hasThinking: Boolean,
    thinkingMs: Long,
    toolCount: Int,
    isCurrentlyThinking: Boolean = false,
    errorToolCount: Int = 0,
    cancelledToolCount: Int = 0,
    isInterrupted: Boolean = false,
): String {
    val parts = ArrayList<String>()
    if (hasThinking) {
        val label = if (isCurrentlyThinking) {
            if (thinkingMs > 0L) "思考中 · ${formatDuration(thinkingMs)}" else "思考中"
        } else {
            "思考了 ${formatDuration(thinkingMs)}"
        }
        parts.add(label)
    }
    if (toolCount > 0) {
        val toolPart = when {
            errorToolCount > 0 -> "调用了 $toolCount 个工具（$errorToolCount 个失败）"
            else -> "调用了 $toolCount 个工具"
        }
        parts.add(toolPart)
    }
    val base = parts.joinToString("，").ifEmpty { "处理完成" }
    return if ((isInterrupted || cancelledToolCount > 0) && errorToolCount == 0 && !isCurrentlyThinking) {
        "$base（已停止）"
    } else {
        base
    }
}

internal fun formatDuration(ms: Long): String {
    if (ms < 1000L) return "${(ms / 100L) / 10.0} 秒"
    val secs = ms / 1000.0
    return if (secs < 10.0) "${"%.1f".format(secs)} 秒" else "${secs.toInt()} 秒"
}
