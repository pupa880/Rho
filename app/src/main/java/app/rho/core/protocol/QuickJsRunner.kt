package app.rho.core.protocol

import app.rho.core.model.ConnectorId
import app.rho.core.model.CoreJson
import app.rho.core.model.QuickJsConfig
import app.rho.core.model.WebFetchResponse
import app.rho.core.model.WebImageSearchRegion
import app.rho.core.model.WebImageSearchResponse
import app.rho.core.model.WebSearchResponse
import app.rho.core.model.asObjectOrNull
import app.rho.core.model.double
import app.rho.core.model.int
import app.rho.core.model.str
import com.dokar.quickjs.QuickJs
import com.dokar.quickjs.QuickJsException
import com.dokar.quickjs.binding.asyncFunction
import com.dokar.quickjs.binding.function
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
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
    val webImageSearchExecutor: (suspend (query: String?, imageUrl: String?, region: WebImageSearchRegion?, count: Int?) -> Result<WebImageSearchResponse>)? = null,
    val webFetchExecutor: (suspend (url: String) -> Result<WebFetchResponse>)? = null,
    val workspaceFs: WorkspaceFs? = null,
    val enabledConnectors: Set<ConnectorId> = emptySet(),
    val curlEnabled: Boolean = false,
    val webSearchEnabled: Boolean = false,
    val webImageSearchEnabled: Boolean = false,
    val webFetchEnabled: Boolean = false,
)

@Serializable
private data class JsFsEntryDto(
    val path: String,
    val name: String,
    val isDirectory: Boolean,
    val sizeBytes: Long,
    val mimeType: String,
    val lastModifiedMs: Long,
)

@Serializable
private data class JsFsResponseDto(
    val ok: Boolean,
    val content: String? = null,
    val totalChars: Int? = null,
    val nextOffset: Int? = null,
    val hasMore: Boolean? = null,
    val bytesWritten: Int? = null,
    val path: String? = null,
    val entries: List<JsFsEntryDto>? = null,
    val stat: JsFsEntryDto? = null,
    val error: String? = null,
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
private data class JsWebImageSearchResponseDto(
    val ok: Boolean,
    val data: WebImageSearchResponse? = null,
    val error: String? = null,
)

@Serializable
private data class JsWebFetchResponseDto(
    val ok: Boolean,
    val data: WebFetchResponse? = null,
    val error: String? = null,
)

/**
 * Sandboxed QuickJS script runner bridging Rho's virtual CLI (`cli`)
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

        val verificationBudget = VerificationWaitBudget()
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
        val cliExecutionJob = SupervisorJob(coroutineContext[Job])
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
                if (executor == null || (bridge.workspaceFs == null && bridge.enabledConnectors.isEmpty())) {
                    return@asyncFunction BRIDGE_JSON.encodeToString(
                        JsCliResponseDto(
                            ok = false,
                            output = "ERR [PERMISSION_DENIED]: Neither session workspace nor virtual CLI connectors are enabled in this conversation.",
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
                val result = withContext(cliExecutionJob + verificationBudget) { executor(command) }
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

            quickJs.asyncFunction("__rho_web_image_search") { args ->
                val rawQuery = args.getOrNull(0)?.toString()?.trim().orEmpty()
                val rawOptsJson = args.getOrNull(1)?.toString()?.trim().orEmpty()
                if (!bridge.webImageSearchEnabled || bridge.webImageSearchExecutor == null) {
                    return@asyncFunction BRIDGE_JSON.encodeToString(
                        JsWebImageSearchResponseDto(
                            ok = false,
                            error = "ERR [PERMISSION_DENIED]: Image search is not enabled or not supported by the active provider.",
                        )
                    )
                }
                val opts = CoreJson.parseObjectOrNull(rawOptsJson)
                val query = rawQuery.ifBlank { opts?.str("query")?.trim().orEmpty() }
                val imageUrl = opts?.str("image_url")?.trim()
                val count = opts?.int("count")?.takeIf { it > 0 }
                val region = opts?.get("region")?.asObjectOrNull()?.let { r ->
                    WebImageSearchRegion(
                        xMin = r.double("x_min") ?: 0.0,
                        yMin = r.double("y_min") ?: 0.0,
                        xMax = r.double("x_max") ?: 1.0,
                        yMax = r.double("y_max") ?: 1.0,
                    )
                }
                if (query.isEmpty() && imageUrl.isNullOrBlank()) {
                    return@asyncFunction BRIDGE_JSON.encodeToString(
                        JsWebImageSearchResponseDto(ok = false, error = "ERR [INVALID_ARGS]: Provide query or options.image_url.")
                    )
                }
                val label = query.ifBlank { imageUrl.orEmpty() }.take(30)
                val quotaErr = acquireExternalSlot("web_image_search $label")
                if (quotaErr != null) {
                    return@asyncFunction BRIDGE_JSON.encodeToString(
                        JsWebImageSearchResponseDto(ok = false, error = "ERR [QUOTA_EXCEEDED]: $quotaErr")
                    )
                }
                val res = bridge.webImageSearchExecutor.invoke(
                    query.takeIf { it.isNotEmpty() },
                    imageUrl?.takeIf { it.isNotEmpty() },
                    region,
                    count,
                )
                res.fold(
                    onSuccess = { resp ->
                        BRIDGE_JSON.encodeToString(JsWebImageSearchResponseDto(ok = true, data = resp))
                    },
                    onFailure = { err ->
                        BRIDGE_JSON.encodeToString(
                            JsWebImageSearchResponseDto(ok = false, error = "ERR [IMAGE_SEARCH_FAILED]: ${err.message ?: "Image search failed"}")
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

            quickJs.asyncFunction("__rho_fs") { args ->
                val op = args.getOrNull(0)?.toString()?.trim().orEmpty()
                val path = args.getOrNull(1)?.toString()?.trim().orEmpty()
                val arg2 = args.getOrNull(2)?.toString()
                val arg3 = args.getOrNull(3)?.toString()
                val ws = bridge.workspaceFs
                    ?: return@asyncFunction BRIDGE_JSON.encodeToString(
                        JsFsResponseDto(ok = false, error = "ERR [PERMISSION_DENIED]: Session workspace is not enabled.")
                    )
                val dto = try {
                    when (op) {
                        "read" -> {
                            val opts = CoreJson.parseObjectOrNull(arg2.orEmpty())
                            val encoding = opts?.str("encoding")?.lowercase() ?: "utf8"
                            if (encoding == "base64") {
                                val bytes = ws.readBytes(path)
                                JsFsResponseDto(
                                    ok = true,
                                    content = java.util.Base64.getEncoder().encodeToString(bytes),
                                    path = ws.toRelativePath(ws.resolve(path)),
                                )
                            } else {
                                val full = ws.readText(path)
                                val offset = (opts?.int("offset") ?: 0).coerceAtLeast(0)
                                val limit = opts?.int("limit")?.coerceIn(1, 200_000)
                                val end = if (limit != null) minOf(offset + limit, full.length) else full.length
                                val slice = if (offset >= full.length) "" else full.substring(offset, end)
                                JsFsResponseDto(
                                    ok = true,
                                    content = slice,
                                    totalChars = full.length,
                                    nextOffset = if (end < full.length) end else null,
                                    hasMore = end < full.length,
                                    path = ws.toRelativePath(ws.resolve(path)),
                                )
                            }
                        }
                        "write" -> {
                            val content = arg2.orEmpty()
                            val opts = CoreJson.parseObjectOrNull(arg3.orEmpty())
                            val encoding = opts?.str("encoding")?.lowercase() ?: "utf8"
                            val append = opts?.get("append")?.toString() == "true"
                            val bytes = if (encoding == "base64") {
                                java.util.Base64.getDecoder().decode(content.filterNot { it.isWhitespace() })
                            } else {
                                content.toByteArray(Charsets.UTF_8)
                            }
                            val written = ws.writeBytes(path, bytes, append = append)
                            JsFsResponseDto(ok = true, bytesWritten = bytes.size, path = ws.toRelativePath(written))
                        }
                        "list" -> {
                            val entries = ws.listEntries(path).map { e ->
                                JsFsEntryDto(e.relativePath, e.name, e.isDirectory, e.sizeBytes, e.mimeType, e.lastModifiedMs)
                            }
                            JsFsResponseDto(ok = true, entries = entries)
                        }
                        "stat" -> {
                            val s = ws.stat(path)
                            JsFsResponseDto(
                                ok = true,
                                stat = JsFsEntryDto(s.relativePath, s.name, s.isDirectory, s.sizeBytes, s.mimeType, s.lastModifiedMs),
                            )
                        }
                        "mkdir" -> {
                            val dir = ws.mkdir(path, parents = true)
                            JsFsResponseDto(ok = true, path = ws.toRelativePath(dir))
                        }
                        "rm" -> {
                            val opts = CoreJson.parseObjectOrNull(arg2.orEmpty())
                            val recursive = opts?.get("recursive")?.toString() == "true"
                            val force = opts?.get("force")?.toString() == "true"
                            ws.delete(path, recursive = recursive, force = force)
                            JsFsResponseDto(ok = true, path = path)
                        }
                        else -> JsFsResponseDto(ok = false, error = "ERR [INVALID_ARGS]: Unknown fs op `$op`.")
                    }
                } catch (e: Exception) {
                    JsFsResponseDto(ok = false, error = "ERR [FS_ERROR]: ${e.message ?: e.javaClass.simpleName}")
                }
                BRIDGE_JSON.encodeToString(dto)
            }

            val wrappedScript = buildWrappedScript(trimmedCode)
            verificationBudget.run(effectiveTimeoutSec * 1000L) {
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
        } catch (_: ScriptExecutionTimeout) {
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
            cliExecutionJob.cancel()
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
async function curl(command) {
  const raw = await __rho_curl(String(command ?? ""));
  return JSON.parse(raw);
}
async function web_search(query, count) {
  const raw = await __rho_web_search(String(query ?? ""), count == null ? -1 : Number(count));
  return JSON.parse(raw);
}
async function web_image_search(query, options) {
  let q = "";
  let opts = options;
  if (query && typeof query === "object") {
    opts = query;
  } else {
    q = String(query ?? "");
  }
  const optsJson = (opts && typeof opts === "object") ? JSON.stringify(opts) : "";
  const raw = await __rho_web_image_search(q, optsJson);
  return JSON.parse(raw);
}
async function web_fetch(url) {
  const raw = await __rho_web_fetch(String(url ?? ""));
  return JSON.parse(raw);
}
async function fs_read(path, options) {
  const optsJson = (options && typeof options === "object") ? JSON.stringify(options) : "";
  return JSON.parse(await __rho_fs("read", String(path ?? ""), optsJson, ""));
}
async function fs_write(path, content, options) {
  const optsJson = (options && typeof options === "object") ? JSON.stringify(options) : "";
  return JSON.parse(await __rho_fs("write", String(path ?? ""), String(content ?? ""), optsJson));
}
async function fs_list(dir) {
  return JSON.parse(await __rho_fs("list", String(dir ?? ""), "", ""));
}
async function fs_stat(path) {
  return JSON.parse(await __rho_fs("stat", String(path ?? ""), "", ""));
}
async function fs_mkdir(path) {
  return JSON.parse(await __rho_fs("mkdir", String(path ?? ""), "", ""));
}
async function fs_rm(path, options) {
  const optsJson = (options && typeof options === "object") ? JSON.stringify(options) : "";
  return JSON.parse(await __rho_fs("rm", String(path ?? ""), optsJson, ""));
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
    }
}
