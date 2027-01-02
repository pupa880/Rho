package app.rho.ui.components.activity

import android.os.SystemClock
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import app.rho.core.model.BuiltInToolId
import app.rho.core.model.ContentBlock
import app.rho.core.model.CoreJson
import app.rho.core.model.str
import app.rho.core.protocol.cli.VirtualCliToolDefinition
import kotlinx.coroutines.delay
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
        val cmd = argsObj?.str("command")?.trim()?.replace(ACTIVITY_WHITESPACE_RE, " ")
        return if (!cmd.isNullOrEmpty()) "运行命令 ${cmd.take(48)}" else "运行命令"
    }
    val toolId = BuiltInToolId.fromApiName(tool.name) ?: return "调用 ${tool.name}"
    return when (toolId) {
        BuiltInToolId.WORKSPACE -> "会话工作区"
        BuiltInToolId.WEB_SEARCH -> {
            val query = argsObj?.str("query")?.trim()
            if (!query.isNullOrEmpty()) "搜索「$query」" else "网络搜索"
        }
        BuiltInToolId.WEB_IMAGE_SEARCH -> {
            val query = argsObj?.str("query")?.trim()
            val imageUrl = argsObj?.str("image_url")?.trim()
            when {
                !imageUrl.isNullOrEmpty() && !query.isNullOrEmpty() -> "以图搜图「$query」"
                !imageUrl.isNullOrEmpty() -> "以图搜图"
                !query.isNullOrEmpty() -> "搜图「$query」"
                else -> "图片搜索"
            }
        }
        BuiltInToolId.WEB_FETCH -> {
            val url = argsObj?.str("url")?.trim()
            if (!url.isNullOrEmpty()) "抓取 ${url.removePrefix("https://").removePrefix("http://").take(40)}" else "网页抓取"
        }
        BuiltInToolId.CURL -> {
            val cmd = argsObj?.str("command")?.trim()
            if (!cmd.isNullOrEmpty()) {
                val clean = if (cmd.startsWith("curl ", ignoreCase = true)) cmd.substring(5).trim() else cmd
                "curl ${clean.take(44)}"
            } else {
                "网络请求 (curl)"
            }
        }
        BuiltInToolId.READ_IMAGE -> {
            val url = argsObj?.str("url")?.trim()
            val slices = argsObj?.str("slices")?.trim()?.takeIf { it.isNotEmpty() }
            when {
                tool.images.size > 1 && slices != null -> "读取了 ${tool.images.size} 张图片（切片 $slices）"
                tool.images.size > 1 -> "读取了 ${tool.images.size} 张图片"
                slices != null -> "读取图片切片 $slices"
                url.isNullOrEmpty() -> "读取图片"
                url.startsWith("data:", ignoreCase = true) -> "读取 Base64 图片"
                else -> "读取图片 ${url.removePrefix("https://").removePrefix("http://").take(36)}"
            }
        }
        BuiltInToolId.RUN_JS -> {
            val progress = tool.result?.lineSequence()?.firstOrNull()?.trim()
            if (tool.status == app.rho.core.model.ToolCallStatus.RUNNING && !progress.isNullOrEmpty()) {
                "执行脚本 · ${progress.take(36)}"
            } else {
                "执行脚本 (QuickJS)"
            }
        }
    }
}

internal fun buildActiveSummaryText(
    isCurrentlyThinking: Boolean,
    runningToolCount: Int,
    elapsedMs: Long,
): String {
    val label = when {
        isCurrentlyThinking -> "思考中"
        runningToolCount > 0 -> "调用工具中"
        else -> "等待回复"
    }
    return if (elapsedMs > 0L) "$label · ${formatDuration(elapsedMs)}" else "$label…"
}

internal fun buildSummaryText(
    hasThinking: Boolean,
    thinkingMs: Long,
    toolCount: Int,
    groupDurationMs: Long? = null,
    errorToolCount: Int = 0,
    cancelledToolCount: Int = 0,
    isInterrupted: Boolean = false,
): String {
    val base = if (toolCount > 0) {
        val toolLabel = if (errorToolCount > 0) "$toolCount 个工具（$errorToolCount 个失败）" else "$toolCount 个工具"
        if (groupDurationMs != null && groupDurationMs > 0L) {
            "工作了 ${formatDuration(groupDurationMs)} · $toolLabel"
        } else {
            "调用了 $toolLabel"
        }
    } else if (hasThinking) {
        "思考了 ${formatDuration(groupDurationMs?.takeIf { it > 0L } ?: thinkingMs)}"
    } else {
        "处理完成"
    }
    return if ((isInterrupted || cancelledToolCount > 0) && errorToolCount == 0) {
        "$base（已停止）"
    } else {
        base
    }
}

internal fun formatDuration(ms: Long): String {
    if (ms < 1000L) return "${(ms / 100L) / 10.0} 秒"
    val secs = ms / 1000.0
    if (secs < 10.0) return "${"%.1f".format(secs)} 秒"
    val totalSecs = secs.toInt()
    if (totalSecs < 60) return "$totalSecs 秒"
    val mins = totalSecs / 60
    val remSecs = totalSecs % 60
    return if (remSecs == 0) "$mins 分" else "$mins 分 $remSecs 秒"
}

internal fun formatCharCount(count: Int): String = when {
    count >= 10_000 -> "${"%.1f".format(count / 10_000.0)} 万字"
    else -> "$count 字"
}

/**
 * Keeps a monotonic start anchor per running activity block ID so live duration timers stay
 * continuous across expand/collapse or opening detail sheets without churning ViewModel state.
 */
internal object LiveDurationClock {
    private const val MAX_ENTRIES = 128
    private val startElapsedByKey = object : LinkedHashMap<String, Long>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Long>?): Boolean =
            size > MAX_ENTRIES
    }

    fun anchorElapsedMs(key: String, reportedDurationMs: Long): Long {
        val now = SystemClock.elapsedRealtime()
        val candidate = now - reportedDurationMs.coerceAtLeast(0L)
        val existing = startElapsedByKey[key]
        if (existing != null) {
            if (candidate < existing) {
                startElapsedByKey[key] = candidate
                return candidate
            }
            return existing
        }
        startElapsedByKey[key] = candidate
        return candidate
    }

    fun clear(key: String) {
        startElapsedByKey.remove(key)
    }
}

@Composable
internal fun rememberLiveDurationMs(
    key: String,
    reportedDurationMs: Long,
    isRunning: Boolean,
): Long {
    if (!isRunning) {
        LaunchedEffect(key) { LiveDurationClock.clear(key) }
        return reportedDurationMs
    }
    var displayMs by remember(key) {
        val anchor = LiveDurationClock.anchorElapsedMs(key, reportedDurationMs)
        mutableLongStateOf(quantizeDisplayedDurationMs((SystemClock.elapsedRealtime() - anchor).coerceAtLeast(reportedDurationMs)))
    }
    LaunchedEffect(key, isRunning) {
        val anchor = LiveDurationClock.anchorElapsedMs(key, reportedDurationMs)
        while (true) {
            val rawElapsed = (SystemClock.elapsedRealtime() - anchor).coerceAtLeast(reportedDurationMs)
            val quantized = quantizeDisplayedDurationMs(rawElapsed)
            if (quantized != displayMs) displayMs = quantized
            val delayMs = if (rawElapsed < 10_000L) {
                100L - (rawElapsed % 100L)
            } else {
                1000L - (rawElapsed % 1000L)
            }.coerceAtLeast(50L)
            delay(delayMs)
        }
    }
    return maxOf(displayMs, reportedDurationMs)
}

/**
 * Matches [formatDuration] precision: 100ms below 10s, 1s at or above 10s, so callers do not
 * recompose 10 times per second once only whole seconds are rendered.
 */
private fun quantizeDisplayedDurationMs(ms: Long): Long =
    if (ms < 10_000L) (ms / 100L) * 100L else (ms / 1000L) * 1000L

@Composable
internal fun LiveDurationText(
    key: String,
    reportedDurationMs: Long,
    isRunning: Boolean,
    style: TextStyle,
    color: Color,
    prefix: String = "",
) {
    val shownMs = rememberLiveDurationMs(
        key = key,
        reportedDurationMs = reportedDurationMs,
        isRunning = isRunning,
    )
    Text(
        text = if (prefix.isEmpty()) formatDuration(shownMs) else "$prefix${formatDuration(shownMs)}",
        style = style,
        color = color,
    )
}
