package app.rho.core.protocol.tools

import app.rho.core.model.CoreJson
import app.rho.core.model.QuickJsConfig
import app.rho.core.model.int
import app.rho.core.model.str
import com.dokar.quickjs.QuickJs
import com.dokar.quickjs.QuickJsException
import com.dokar.quickjs.binding.asyncFunction
import com.dokar.quickjs.binding.function
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.Base64
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.coroutineContext
import app.rho.core.protocol.cli.CliResult
import app.rho.core.protocol.cli.HeadlessBackgroundExecution
import app.rho.core.protocol.cli.ScriptExecutionTimeout
import app.rho.core.protocol.cli.VerificationWaitBudget
import app.rho.core.protocol.workspace.WorkspaceFs

/**
 * Coroutine context marker set while a QuickJS script is executing bridged CLI calls.
 * Prevents nested QuickJS runtimes (e.g. calling `agent task probe` from inside a script),
 * which would otherwise share `quickjs-kt`'s internal evaluation session context and drop async jobs.
 */
internal object ActiveQuickJsExecution : AbstractCoroutineContextElement(Key) {
    object Key : CoroutineContext.Key<ActiveQuickJsExecution>
}

data class QuickJsExecutionResult(
    val output: String,
    val isError: Boolean,
    val externalCalls: Int = 0,
    val durationMs: Long = 0L,
)

data class QuickJsBridgeContext(
    val cliExecutor: (suspend (String) -> CliResult)? = null,
    val workspaceFs: WorkspaceFs? = null,
    val cliEnabled: Boolean = cliExecutor != null,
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
private data class JsCliResponseDto(
    val ok: Boolean,
    val output: String,
    val errorCode: String? = null,
)

/**
 * Sandboxed QuickJS script runner bridging Rho's unified virtual CLI (`cli`)
 * and session workspace filesystem (`fs_*`).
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
        if (coroutineContext[ActiveQuickJsExecution.Key] != null) {
            return@withContext QuickJsExecutionResult(
                output = NESTED_EXECUTION_ERROR,
                isError = true,
            )
        }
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
        val headlessMarker = coroutineContext[HeadlessBackgroundExecution]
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
                if (executor == null || !bridge.cliEnabled) {
                    return@asyncFunction BRIDGE_JSON.encodeToString(
                        JsCliResponseDto(
                            ok = false,
                            output = "ERR [PERMISSION_DENIED]: No virtual CLI capabilities are enabled in this conversation.",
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
                val execCtx = if (headlessMarker != null) {
                    cliExecutionJob + verificationBudget + ActiveQuickJsExecution + headlessMarker
                } else {
                    cliExecutionJob + verificationBudget + ActiveQuickJsExecution
                }
                val result = withContext(execCtx) { executor(command) }
                BRIDGE_JSON.encodeToString(
                    JsCliResponseDto(
                        ok = !result.isError,
                        output = result.output,
                        errorCode = result.errorCode?.code,
                    )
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
                                    content = Base64.getEncoder().encodeToString(bytes),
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
                                Base64.getDecoder().decode(content.filterNot { it.isWhitespace() })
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
        internal const val NESTED_EXECUTION_ERROR: String =
            "ERR [UNSUPPORTED]: Nested QuickJS execution is not supported. Invoke this command directly at the top level instead of from inside a QuickJS script."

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
