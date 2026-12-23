package app.rho.core.protocol

import app.rho.core.model.ConnectorId
import app.rho.core.model.QuickJsConfig
import app.rho.core.model.WebFetchResponse
import app.rho.core.model.WebSearchResponse
import com.dokar.quickjs.QuickJs
import com.dokar.quickjs.QuickJsException
import com.dokar.quickjs.binding.asyncFunction
import com.dokar.quickjs.binding.function
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.coroutineContext

data class QuickJsExecutionResult(
    val output: String,
    val isError: Boolean,
    val externalCalls: Int = 0,
    val durationMs: Long = 0L,
)

data class QuickJsBridgeContext(
    val cliExecutor: (suspend (String) -> CliResult)? = null,
    val curlExecutor: (suspend (String) -> CurlExecutionResult)? = null,
    val webSearchExecutor: (suspend (query: String, count: Int?) -> Result<WebSearchResponse>)? = null,
    val webFetchExecutor: (suspend (url: String) -> Result<WebFetchResponse>)? = null,
    val enabledConnectors: Set<ConnectorId> = emptySet(),
    val curlEnabled: Boolean = false,
    val webSearchEnabled: Boolean = false,
    val webFetchEnabled: Boolean = false,
)

@Serializable
private data class JsCurlResponseDto(
    val ok: Boolean,
    val output: String,
    val statusCode: Int? = null,
    val finalUrl: String? = null,
    val contentType: String? = null,
    val truncated: Boolean = false,
    val errorCode: String? = null,
)

@Serializable
private data class JsCliResponseDto(
    val ok: Boolean,
    val output: String,
    val errorCode: String? = null,
)

@Serializable
private data class JsWebSearchResponseDto(
    val ok: Boolean,
    val data: WebSearchResponse? = null,
    val error: String? = null,
)

@Serializable
private data class JsWebFetchResponseDto(
    val ok: Boolean,
    val data: WebFetchResponse? = null,
    val error: String? = null,
)

/**
 * Sandboxed QuickJS script runner bridging Rho's virtual CLI (`cli` / `cliJson`)
 * and enabled web tools (`web_search` / `web_fetch`).
 *
 * Each execution runs in a fresh isolated [QuickJs] instance with user-configurable
 * timeout, memory limit, external call quota, optional rate throttling, and output cap.
 */
class QuickJsRunner {

    suspend fun execute(
        code: String,
        config: QuickJsConfig = QuickJsConfig(),
        requestedTimeoutSeconds: Int? = null,
        bridge: QuickJsBridgeContext = QuickJsBridgeContext(),
        onProgress: ((String) -> Unit)? = null,
    ): QuickJsExecutionResult = withContext(Dispatchers.Default) {
        val norm = config.normalized()
        val trimmedCode = code.trim()
        if (trimmedCode.isEmpty()) {
            return@withContext QuickJsExecutionResult(
                output = "ERR [INVALID_ARGS]: Script code cannot be empty.",
                isError = true,
            )
        }

        val effectiveTimeoutSec = requestedTimeoutSeconds
            ?.coerceIn(QuickJsConfig.MIN_TIMEOUT_SECONDS, norm.maxTimeoutSeconds)
            ?: norm.defaultTimeoutSeconds
        val maxOutputChars = norm.maxOutputKb * 1024
        val startMs = System.currentTimeMillis()

        val logLock = Any()
        val logBuffer = StringBuilder()
        var outputTruncated = false
        var returnValueText: String? = null
        var runtimeErrorText: String? = null

        fun appendLogLine(prefix: String, message: String) {
            synchronized(logLock) {
                if (outputTruncated) return
                val line = if (prefix.isEmpty()) message else "[$prefix] $message"
                val remaining = maxOutputChars - logBuffer.length
                if (remaining <= 0) {
                    outputTruncated = true
                    return
                }
                if (logBuffer.isNotEmpty()) {
                    if (remaining <= 1) {
                        outputTruncated = true
                        return
                    }
                    logBuffer.append('\n')
                }
                val afterNl = maxOutputChars - logBuffer.length
                if (line.length <= afterNl) {
                    logBuffer.append(line)
                } else {
                    logBuffer.append(line, 0, afterNl)
                    outputTruncated = true
                }
            }
        }

        val externalCallCounter = AtomicInteger(0)
        val throttleMutex = Mutex()
        var lastExternalCallAtMs = 0L

        suspend fun acquireExternalSlot(label: String): String? {
            coroutineContext.ensureActive()
            val count = externalCallCounter.incrementAndGet()
            if (count > norm.maxExternalCalls) {
                externalCallCounter.decrementAndGet()
                return "Exceeded max external calls per script run (${norm.maxExternalCalls})."
            }
            if (norm.callIntervalMs > 0) {
                throttleMutex.withLock {
                    val now = System.currentTimeMillis()
                    val waitMs = norm.callIntervalMs - (now - lastExternalCallAtMs)
                    if (lastExternalCallAtMs > 0L && waitMs > 0L) {
                        delay(waitMs)
                    }
                    lastExternalCallAtMs = System.currentTimeMillis()
                }
            }
            onProgress?.invoke("已调用 $count 次接口 · $label")
            return null
        }

        val quickJs = QuickJs.create(jobDispatcher = Dispatchers.Default)
        try {
            quickJs.memoryLimit = norm.memoryLimitMb.toLong() * 1024L * 1024L
            quickJs.maxStackSize = 1024L * 1024L

            quickJs.function("__rho_log") { args ->
                val level = args.getOrNull(0)?.toString().orEmpty()
                val text = args.getOrNull(1)?.toString().orEmpty()
                val prefix = when (level) {
                    "warn" -> "WARN"
                    "error" -> "ERROR"
                    else -> ""
                }
                appendLogLine(prefix, text)
            }

            quickJs.function("__rho_set_return") { args ->
                synchronized(logLock) {
                    returnValueText = args.getOrNull(0)?.toString()
                }
            }

            quickJs.function("__rho_set_error") { args ->
                synchronized(logLock) {
                    runtimeErrorText = args.getOrNull(0)?.toString() ?: "Unknown JavaScript error"
                }
            }

            quickJs.asyncFunction("__rho_cli") { args ->
                val command = args.getOrNull(0)?.toString()?.trim().orEmpty()
                if (command.isEmpty()) {
                    return@asyncFunction BRIDGE_JSON.encodeToString(
                        JsCliResponseDto(ok = false, output = "ERR [INVALID_ARGS]: Command cannot be empty.", errorCode = "INVALID_ARGS")
                    )
                }
                val executor = bridge.cliExecutor
                if (executor == null || bridge.enabledConnectors.isEmpty()) {
                    return@asyncFunction BRIDGE_JSON.encodeToString(
                        JsCliResponseDto(
                            ok = false,
                            output = "ERR [PERMISSION_DENIED]: No virtual CLI connectors are enabled in this conversation.",
                            errorCode = "PERMISSION_DENIED",
                        )
                    )
                }
                val quotaErr = acquireExternalSlot("cli ${command.take(40)}")
                if (quotaErr != null) {
                    return@asyncFunction BRIDGE_JSON.encodeToString(
                        JsCliResponseDto(ok = false, output = "ERR [QUOTA_EXCEEDED]: $quotaErr", errorCode = "QUOTA_EXCEEDED")
                    )
                }
                val result = executor(command)
                BRIDGE_JSON.encodeToString(
                    JsCliResponseDto(
                        ok = !result.isError,
                        output = result.output,
                        errorCode = result.errorCode?.code,
                    )
                )
            }

            quickJs.asyncFunction("__rho_curl") { args ->
                val command = args.getOrNull(0)?.toString()?.trim().orEmpty()
                if (!bridge.curlEnabled || bridge.curlExecutor == null) {
                    return@asyncFunction BRIDGE_JSON.encodeToString(
                        JsCurlResponseDto(
                            ok = false,
                            output = "ERR [PERMISSION_DENIED]: Network request tool (curl) is not enabled in this conversation.",
                            errorCode = "PERMISSION_DENIED",
                        )
                    )
                }
                if (command.isEmpty()) {
                    return@asyncFunction BRIDGE_JSON.encodeToString(
                        JsCurlResponseDto(
                            ok = false,
                            output = "ERR [INVALID_ARGS]: curl command cannot be empty.",
                            errorCode = "INVALID_ARGS",
                        )
                    )
                }
                val quotaErr = acquireExternalSlot("curl ${command.take(40)}")
                if (quotaErr != null) {
                    return@asyncFunction BRIDGE_JSON.encodeToString(
                        JsCurlResponseDto(
                            ok = false,
                            output = "ERR [QUOTA_EXCEEDED]: $quotaErr",
                            errorCode = "QUOTA_EXCEEDED",
                        )
                    )
                }
                val result = bridge.curlExecutor.invoke(command)
                BRIDGE_JSON.encodeToString(
                    JsCurlResponseDto(
                        ok = !result.isError,
                        output = result.output,
                        statusCode = result.statusCode,
                        finalUrl = result.finalUrl,
                        contentType = result.contentType,
                        truncated = result.truncated,
                        errorCode = result.errorCode,
                    )
                )
            }

            quickJs.asyncFunction("__rho_web_search") { args ->
                val query = args.getOrNull(0)?.toString()?.trim().orEmpty()
                val countRaw = (args.getOrNull(1) as? Number)?.toInt()
                val count = countRaw?.takeIf { it > 0 }
                if (!bridge.webSearchEnabled || bridge.webSearchExecutor == null) {
                    return@asyncFunction BRIDGE_JSON.encodeToString(
                        JsWebSearchResponseDto(
                            ok = false,
                            error = "ERR [PERMISSION_DENIED]: Web search is not enabled or no search provider is configured.",
                        )
                    )
                }
                if (query.isEmpty()) {
                    return@asyncFunction BRIDGE_JSON.encodeToString(
                        JsWebSearchResponseDto(ok = false, error = "ERR [INVALID_ARGS]: Search query cannot be empty.")
                    )
                }
                val quotaErr = acquireExternalSlot("web_search ${query.take(30)}")
                if (quotaErr != null) {
                    return@asyncFunction BRIDGE_JSON.encodeToString(
                        JsWebSearchResponseDto(ok = false, error = "ERR [QUOTA_EXCEEDED]: $quotaErr")
                    )
                }
                val res = bridge.webSearchExecutor.invoke(query, count)
                res.fold(
                    onSuccess = { resp ->
                        BRIDGE_JSON.encodeToString(JsWebSearchResponseDto(ok = true, data = resp))
                    },
                    onFailure = { err ->
                        BRIDGE_JSON.encodeToString(
                            JsWebSearchResponseDto(ok = false, error = "ERR [SEARCH_FAILED]: ${err.message ?: "Web search failed"}")
                        )
                    },
                )
            }

            quickJs.asyncFunction("__rho_web_fetch") { args ->
                val url = args.getOrNull(0)?.toString()?.trim().orEmpty()
                if (!bridge.webFetchEnabled || bridge.webFetchExecutor == null) {
                    return@asyncFunction BRIDGE_JSON.encodeToString(
                        JsWebFetchResponseDto(
                            ok = false,
                            error = "ERR [PERMISSION_DENIED]: Web fetch is not enabled or not supported by the active provider.",
                        )
                    )
                }
                if (url.isEmpty()) {
                    return@asyncFunction BRIDGE_JSON.encodeToString(
                        JsWebFetchResponseDto(ok = false, error = "ERR [INVALID_ARGS]: URL cannot be empty.")
                    )
                }
                val quotaErr = acquireExternalSlot("web_fetch ${url.removePrefix("https://").removePrefix("http://").take(36)}")
                if (quotaErr != null) {
                    return@asyncFunction BRIDGE_JSON.encodeToString(
                        JsWebFetchResponseDto(ok = false, error = "ERR [QUOTA_EXCEEDED]: $quotaErr")
                    )
                }
                val res = bridge.webFetchExecutor.invoke(url)
                res.fold(
                    onSuccess = { resp ->
                        BRIDGE_JSON.encodeToString(JsWebFetchResponseDto(ok = true, data = resp))
                    },
                    onFailure = { err ->
                        BRIDGE_JSON.encodeToString(
                            JsWebFetchResponseDto(ok = false, error = "ERR [FETCH_FAILED]: ${err.message ?: "Web fetch failed"}")
                        )
                    },
                )
            }

            val wrappedScript = buildWrappedScript(trimmedCode)
            withTimeout(effectiveTimeoutSec * 1000L) {
                quickJs.evaluate<Any?>(wrappedScript, filename = "rho_script.js")
            }

            val durationMs = (System.currentTimeMillis() - startMs).coerceAtLeast(1L)
            val calls = externalCallCounter.get()
            val logs = synchronized(logLock) { logBuffer.toString() }
            val ret = synchronized(logLock) { returnValueText }
            val err = synchronized(logLock) { runtimeErrorText }
            val wasTruncated = synchronized(logLock) { outputTruncated }

            if (err != null) {
                val combined = buildString {
                    if (logs.isNotBlank()) {
                        appendLine("Logs:")
                        appendLine(logs)
                        appendLine()
                    }
                    append("ERR [JS_RUNTIME]: ")
                    append(err)
                }.take(maxOutputChars)
                return@withContext QuickJsExecutionResult(
                    output = combined,
                    isError = true,
                    externalCalls = calls,
                    durationMs = durationMs,
                )
            }

            val finalOutput = assembleOutput(
                logs = logs,
                returnValue = ret,
                maxChars = maxOutputChars,
                alreadyTruncated = wasTruncated,
                maxKb = norm.maxOutputKb,
            )
            QuickJsExecutionResult(
                output = finalOutput,
                isError = false,
                externalCalls = calls,
                durationMs = durationMs,
            )
        } catch (_: TimeoutCancellationException) {
            val durationMs = (System.currentTimeMillis() - startMs).coerceAtLeast(1L)
            val calls = externalCallCounter.get()
            val partial = synchronized(logLock) { logBuffer.toString() }
            val msg = buildString {
                append("ERR [TIMEOUT]: Script execution timed out after ${effectiveTimeoutSec}s ($calls external call(s) completed).")
                if (effectiveTimeoutSec < norm.maxTimeoutSeconds) {
                    append(" Pass a larger timeout_seconds (up to ${norm.maxTimeoutSeconds}) if needed.")
                }
                if (partial.isNotBlank()) {
                    appendLine()
                    appendLine("Output before timeout:")
                    append(partial.take(4000))
                }
            }
            QuickJsExecutionResult(
                output = msg,
                isError = true,
                externalCalls = calls,
                durationMs = durationMs,
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (qje: QuickJsException) {
            val durationMs = (System.currentTimeMillis() - startMs).coerceAtLeast(1L)
            QuickJsExecutionResult(
                output = "ERR [JS_ERROR]: ${qje.message ?: "Script execution failed"}",
                isError = true,
                externalCalls = externalCallCounter.get(),
                durationMs = durationMs,
            )
        } catch (t: Throwable) {
            val durationMs = (System.currentTimeMillis() - startMs).coerceAtLeast(1L)
            QuickJsExecutionResult(
                output = "ERR [JS_INTERNAL]: ${t.message ?: t.javaClass.simpleName}",
                isError = true,
                externalCalls = externalCallCounter.get(),
                durationMs = durationMs,
            )
        } finally {
            try {
                quickJs.close()
            } catch (_: Throwable) {
            }
        }
    }

    private fun assembleOutput(
        logs: String,
        returnValue: String?,
        maxChars: Int,
        alreadyTruncated: Boolean,
        maxKb: Int,
    ): String {
        val sb = StringBuilder()
        var truncated = alreadyTruncated
        if (logs.isNotEmpty()) {
            sb.append(logs)
        }
        if (!returnValue.isNullOrEmpty()) {
            if (sb.isNotEmpty()) {
                sb.append("\n\n")
            }
            val remaining = (maxChars - sb.length).coerceAtLeast(0)
            if (returnValue.length <= remaining) {
                sb.append(returnValue)
            } else {
                sb.append(returnValue, 0, remaining)
                truncated = true
            }
        }
        if (sb.isEmpty()) {
            return "(Script finished with no output. Use console.log(...) or return a value.)"
        }
        if (truncated) {
            sb.append("\n[Output truncated at limit ${maxKb} KB]")
        }
        return sb.toString()
    }

    companion object {
        private val BRIDGE_JSON: Json = Json {
            encodeDefaults = true
            explicitNulls = true
            ignoreUnknownKeys = true
        }

        private const val BOOTSTRAP_JS: String = """
const __rho_format = (v) => {
  if (v === undefined) return "undefined";
  if (v === null) return "null";
  if (typeof v === "string") return v;
  if (v instanceof Error) {
    const header = (v.name || "Error") + (v.message ? ": " + v.message : "");
    const stack = v.stack ? String(v.stack).trim() : "";
    if (!stack) return header;
    return (v.message && stack.includes(v.message)) ? stack : header + "\n" + stack;
  }
  try { return JSON.stringify(v, null, 2); } catch (_) { return String(v); }
};
const console = {
  log: (...args) => __rho_log("log", args.map(__rho_format).join(" ")),
  info: (...args) => __rho_log("log", args.map(__rho_format).join(" ")),
  warn: (...args) => __rho_log("warn", args.map(__rho_format).join(" ")),
  error: (...args) => __rho_log("error", args.map(__rho_format).join(" ")),
};
async function cli(command) {
  const raw = await __rho_cli(String(command ?? ""));
  return JSON.parse(raw);
}
async function cliJson(command) {
  const res = await cli(command);
  if (!res.ok) return { ok: false, data: null, output: res.output, errorCode: res.errorCode };
  try {
    return { ok: true, data: JSON.parse(res.output), output: res.output, errorCode: null };
  } catch (e) {
    return { ok: false, data: null, output: res.output, errorCode: "INVALID_JSON" };
  }
}
async function curl(command) {
  const raw = await __rho_curl(String(command ?? ""));
  return JSON.parse(raw);
}
async function web_search(query, count) {
  const raw = await __rho_web_search(String(query ?? ""), count == null ? -1 : Number(count));
  return JSON.parse(raw);
}
async function web_fetch(url) {
  const raw = await __rho_web_fetch(String(url ?? ""));
  return JSON.parse(raw);
}
"""

        private fun buildWrappedScript(userCode: String): String = buildString {
            appendLine(BOOTSTRAP_JS)
            appendLine("(async () => {")
            appendLine(userCode)
            appendLine("})().then(")
            appendLine("  (v) => { if (v !== undefined) __rho_set_return(__rho_format(v)); },")
            appendLine("  (e) => { __rho_set_error(__rho_format(e)); }")
            appendLine(");")
        }

        /**
         * Builds the system prompt instructions explaining `run_js` and its bridged APIs
         * (`cli` / `cliJson`, `web_search`, `web_fetch`) based on what is enabled in the chat.
         */
        fun buildSystemPromptSection(
            config: QuickJsConfig,
            enabledConnectors: Set<ConnectorId>,
            webSearchEnabled: Boolean,
            webFetchEnabled: Boolean,
            curlEnabled: Boolean = false,
        ): String {
            val norm = config.normalized()
            val bridgedApiLines = buildList {
                if (enabledConnectors.isNotEmpty()) {
                    val cliSummary = enabledConnectors
                        .sortedBy { it.ordinal }
                        .joinToString(", ") { "`${it.commandName}`" }
                    add("- `await cli(command)` -> `{ ok, output, errorCode }`: invoke an enabled virtual CLI connector ($cliSummary). Append `--json` when available for structured output.")
                    add("- `await cliJson(command)` -> `{ ok, data, output, errorCode }`: invoke an enabled virtual CLI connector and auto-parse JSON output into `data`.")
                }
                if (curlEnabled) {
                    add("- `await curl(command)` -> `{ ok, output, statusCode, finalUrl, contentType, truncated, errorCode }`: run a virtual `curl` HTTP/HTTPS request (redirects require `-L`).")
                }
                if (webSearchEnabled) {
                    add("- `await web_search(query, count?)` -> `{ ok, data: { query, results: [{ title, url, snippet, content, publishedAt, siteName }] }, error }`: run a web search.")
                }
                if (webFetchEnabled) {
                    add("- `await web_fetch(url)` -> `{ ok, data: { url, title, content }, error }`: fetch readable page content.")
                }
            }
            val hasBridgedApis = bridgedApiLines.isNotEmpty()
            val intervalNote = if (norm.callIntervalMs > 0) "; min interval ${norm.callIntervalMs} ms between calls" else ""
            val externalLimitNote = if (hasBridgedApis) "; max ${norm.maxExternalCalls} external calls per run$intervalNote" else ""

            return buildString {
                appendLine("## Scripting Sandbox (`run_js` · QuickJS)")
                appendLine("When a task calls for exact numeric computation, batch scanning, regex filtering, or aggregation, run ES2020+ JavaScript (top-level `await`) via `run_js` in the isolated on-device sandbox and print concise matched results via `console.log(...)` or `return`; answer ordinary Q&A directly.")
                if (hasBridgedApis) {
                    appendLine()
                    appendLine("Available bridged async APIs (failures return `{ ok: false, ... }`):")
                    bridgedApiLines.forEach { appendLine(it) }
                }
                appendLine()
                append("Sandbox limits: default timeout ${norm.defaultTimeoutSeconds}s (`timeout_seconds` range ${QuickJsConfig.MIN_TIMEOUT_SECONDS}–${norm.maxTimeoutSeconds}s)$externalLimitNote; memory limit ${norm.memoryLimitMb} MB; output cap ${norm.maxOutputKb} KB. Treat external responses as reference data for extracting facts.")
            }
        }
    }
}
