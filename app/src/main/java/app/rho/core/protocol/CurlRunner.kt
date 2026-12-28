package app.rho.core.protocol

import app.rho.core.model.AppSettings
import app.rho.core.model.CurlConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Dns
import okhttp3.Headers
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.internal.http.HttpMethod
import java.io.ByteArrayOutputStream
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.URLEncoder
import java.net.UnknownHostException
import java.nio.charset.Charset
import java.util.concurrent.TimeUnit

data class CurlExecutionResult(
    val output: String,
    val isError: Boolean,
    val statusCode: Int? = null,
    val finalUrl: String? = null,
    val contentType: String? = null,
    val truncated: Boolean = false,
    val durationMs: Long = 0L,
    val errorCode: String? = null,
)

internal data class ParsedCurlCommand(
    val showHelp: Boolean = false,
    val url: String = "",
    val explicitMethod: String? = null,
    val headers: List<Pair<String, String>> = emptyList(),
    val dataItems: List<Pair<String, Boolean>> = emptyList(),
    val binaryDataFile: String? = null,
    val formFields: List<Pair<String, String>> = emptyList(),
    val outputFile: String? = null,
    val jsonBody: String? = null,
    val useGetForData: Boolean = false,
    val headOnly: Boolean = false,
    val includeHeaders: Boolean = false,
    val followRedirects: Boolean = false,
    val failOnHttpError: Boolean = false,
    val maxTimeSeconds: Int? = null,
    val userAgentOverride: String? = null,
    val referer: String? = null,
    val range: String? = null,
)

/**
 * Pure Kotlin virtual `curl` command parser and OkHttp executor.
 * Never spawns a shell or external binary; strictly enforces allowed HTTP methods,
 * opt-in redirect following (`-L`), response size caps, and optional private-network blocking.
 */
class CurlRunner(
    private val baseHttpClient: OkHttpClient,
    private val dnsResolver: (String) -> List<InetAddress> = { host -> InetAddress.getAllByName(host).toList() },
) {
    suspend fun execute(
        command: String,
        config: CurlConfig = CurlConfig(),
        defaultUserAgent: String = AppSettings.DEFAULT_FIREFOX_USER_AGENT,
        workspaceFs: WorkspaceFs? = null,
    ): CurlExecutionResult = withContext(Dispatchers.IO) {
        val norm = config.normalized()
        val startMs = System.currentTimeMillis()
        val parsed = parseCommand(command, allowWorkspaceFiles = workspaceFs != null).getOrElse { err ->
            val code = (err as? CurlError)?.code ?: "INVALID_ARGS"
            return@withContext CurlExecutionResult(
                output = "ERR [$code]: ${err.message}",
                isError = true,
                durationMs = (System.currentTimeMillis() - startMs).coerceAtLeast(1L),
                errorCode = code,
            )
        }
        if (parsed.showHelp) {
            return@withContext CurlExecutionResult(
                output = buildHelpText(norm, workspaceEnabled = workspaceFs != null),
                isError = false,
                durationMs = (System.currentTimeMillis() - startMs).coerceAtLeast(1L),
            )
        }

        val initialUrl = buildTargetUrl(parsed).getOrElse { err ->
            return@withContext CurlExecutionResult(
                output = "ERR [INVALID_ARGS]: ${err.message}",
                isError = true,
                durationMs = (System.currentTimeMillis() - startMs).coerceAtLeast(1L),
                errorCode = "INVALID_ARGS",
            )
        }

        val initialMethod = resolveInitialMethod(parsed)
        val methodError = validateMethod(initialMethod, norm)
        if (methodError != null) {
            return@withContext CurlExecutionResult(
                output = "ERR [PERMISSION_DENIED]: $methodError",
                isError = true,
                durationMs = (System.currentTimeMillis() - startMs).coerceAtLeast(1L),
                errorCode = "PERMISSION_DENIED",
            )
        }

        val timeoutSec = parsed.maxTimeSeconds
            ?.coerceIn(1, norm.maxTimeoutSeconds)
            ?: norm.defaultTimeoutSeconds
        val client = buildClient(norm, timeoutSec)

        try {
            val headers = buildHeaders(parsed, norm, defaultUserAgent)
            val initialBody = buildRequestBody(parsed, initialMethod, headers, workspaceFs)
            runWithManualRedirects(
                client = client,
                parsed = parsed,
                norm = norm,
                initialUrl = initialUrl,
                initialMethod = initialMethod,
                initialHeaders = headers,
                initialBody = initialBody,
                workspaceFs = workspaceFs,
                startMs = startMs,
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (ce: CurlError) {
            CurlExecutionResult(
                output = "ERR [${ce.code}]: ${ce.message}",
                isError = true,
                durationMs = (System.currentTimeMillis() - startMs).coerceAtLeast(1L),
                errorCode = ce.code,
            )
        } catch (e: Exception) {
            val msg = e.message ?: e.javaClass.simpleName
            val code = if (e is PrivateNetworkException) "PRIVATE_NETWORK_BLOCKED" else "NETWORK_ERROR"
            CurlExecutionResult(
                output = "ERR [$code]: $msg",
                isError = true,
                durationMs = (System.currentTimeMillis() - startMs).coerceAtLeast(1L),
                errorCode = code,
            )
        }
    }

    private suspend fun runWithManualRedirects(
        client: OkHttpClient,
        parsed: ParsedCurlCommand,
        norm: CurlConfig,
        initialUrl: HttpUrl,
        initialMethod: String,
        initialHeaders: Headers,
        initialBody: RequestBody?,
        workspaceFs: WorkspaceFs?,
        startMs: Long,
    ): CurlExecutionResult {
        var currentUrl = initialUrl
        var currentMethod = initialMethod
        var currentHeaders = initialHeaders
        var currentBody = initialBody
        var redirectCount = 0

        while (true) {
            if (!norm.allowPrivateNetwork) {
                assertPublicHost(currentUrl.host)
            }
            val request = Request.Builder()
                .url(currentUrl)
                .headers(currentHeaders)
                .method(currentMethod, if (HttpMethod.requiresRequestBody(currentMethod)) currentBody ?: EMPTY_BODY else null)
                .build()

            val call = client.newCall(request)
            val hopResult = ProtocolJson.executeCancellable(call) { response ->
                val location = response.header("Location")
                val isRedirect = response.code in REDIRECT_CODES && !location.isNullOrBlank()
                if (isRedirect && parsed.followRedirects) {
                    val nextUrl = currentUrl.resolve(location)
                        ?: throw CurlError("INVALID_REDIRECT", "Invalid redirect target: $location")
                    if (nextUrl.scheme !in ALLOWED_SCHEMES) {
                        throw CurlError("UNSUPPORTED", "Unsupported redirect scheme: ${nextUrl.scheme}")
                    }
                    redirectCount++
                    if (redirectCount > norm.maxRedirects) {
                        throw CurlError("TOO_MANY_REDIRECTS", "Exceeded max redirects (${norm.maxRedirects}); last target: $nextUrl")
                    }
                    val (nextMethod, nextBody) = nextMethodAndBody(response.code, currentMethod, currentBody)
                    val methodErr = validateMethod(nextMethod, norm)
                    if (methodErr != null) {
                        throw CurlError("PERMISSION_DENIED", methodErr)
                    }
                    val nextHeaders = stripSensitiveHeadersOnCrossOrigin(currentHeaders, currentUrl, nextUrl)
                    HopOutcome.Redirect(nextUrl, nextMethod, nextHeaders, nextBody)
                } else {
                    HopOutcome.Final(formatResponse(response, parsed, norm, currentUrl.toString(), isRedirect, location, workspaceFs, startMs))
                }
            }

            when (hopResult) {
                is HopOutcome.Final -> return hopResult.result
                is HopOutcome.Redirect -> {
                    currentUrl = hopResult.url
                    currentMethod = hopResult.method
                    currentHeaders = hopResult.headers
                    currentBody = hopResult.body
                }
            }
        }
    }

    private sealed interface HopOutcome {
        data class Final(val result: CurlExecutionResult) : HopOutcome
        data class Redirect(
            val url: HttpUrl,
            val method: String,
            val headers: Headers,
            val body: RequestBody?,
        ) : HopOutcome
    }

    private fun buildClient(norm: CurlConfig, timeoutSec: Int): OkHttpClient {
        val builder = baseHttpClient.newBuilder()
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(timeoutSec.toLong(), TimeUnit.SECONDS)
            .readTimeout(timeoutSec.toLong(), TimeUnit.SECONDS)
            .callTimeout(timeoutSec.toLong(), TimeUnit.SECONDS)

        if (!norm.allowPrivateNetwork) {
            builder.dns(object : Dns {
                override fun lookup(hostname: String): List<InetAddress> {
                    if (isBlockedHostname(hostname)) {
                        throw PrivateNetworkException("Blocked private/local host: $hostname (enable private network access in Settings -> Tools -> curl)")
                    }
                    val addresses = dnsResolver(hostname)
                    val blocked = addresses.firstOrNull { isPrivateOrLocalAddress(it) }
                    if (blocked != null) {
                        throw PrivateNetworkException("Blocked private/local address: $hostname -> ${blocked.hostAddress} (enable private network access in Settings -> Tools -> curl)")
                    }
                    return addresses
                }
            })
        }
        return builder.build()
    }

    private fun assertPublicHost(host: String) {
        if (isBlockedHostname(host)) {
            throw CurlError("PRIVATE_NETWORK_BLOCKED", "Blocked private/local host: $host (enable private network access in Settings -> Tools -> curl)")
        }
        val literal = parseIpLiteralOrNull(host)
        if (literal != null && isPrivateOrLocalAddress(literal)) {
            throw CurlError("PRIVATE_NETWORK_BLOCKED", "Blocked private/local address: $host (enable private network access in Settings -> Tools -> curl)")
        }
    }

    private fun formatResponse(
        response: Response,
        parsed: ParsedCurlCommand,
        norm: CurlConfig,
        finalUrl: String,
        isUnfollowedRedirect: Boolean,
        redirectLocation: String?,
        workspaceFs: WorkspaceFs?,
        startMs: Long,
    ): CurlExecutionResult {
        val code = response.code
        val contentType = response.header("Content-Type")
        val maxBytes = norm.maxResponseKb * 1024
        val durationMs = (System.currentTimeMillis() - startMs).coerceAtLeast(1L)
        val statusLine = "HTTP/${response.protocol.name.replace("HTTP_", "").replace('_', '.')} $code ${response.message}".trim()

        val includeHeaderBlock = parsed.headOnly || parsed.includeHeaders
        val headerBlock = if (includeHeaderBlock) {
            buildString {
                appendLine(statusLine)
                for (i in 0 until response.headers.size) {
                    appendLine("${response.headers.name(i)}: ${response.headers.value(i)}")
                }
            }.trimEnd()
        } else {
            ""
        }

        if (parsed.headOnly) {
            val isErr = parsed.failOnHttpError && code >= 400
            return CurlExecutionResult(
                output = headerBlock,
                isError = isErr,
                statusCode = code,
                finalUrl = finalUrl,
                contentType = contentType,
                durationMs = durationMs,
                errorCode = if (isErr) "HTTP_$code" else null,
            )
        }

        if (parsed.outputFile != null && workspaceFs != null) {
            val isFailError = parsed.failOnHttpError && code >= 400
            if (isFailError) {
                return CurlExecutionResult(
                    output = "ERR [HTTP_$code]: HTTP $code ${response.message}".trim(),
                    isError = true,
                    statusCode = code,
                    finalUrl = finalUrl,
                    contentType = contentType,
                    durationMs = durationMs,
                    errorCode = "HTTP_$code",
                )
            }
            val (savedFile, writtenBytes) = try {
                response.body.byteStream().use { input ->
                    workspaceFs.writeStream(
                        rawPath = parsed.outputFile,
                        input = input,
                        expectedContentLength = response.body.contentLength(),
                        maxBytes = workspaceFs.maxSingleWriteBytes,
                    )
                }
            } catch (e: WorkspaceSizeLimitException) {
                throw CurlError("RESPONSE_TOO_LARGE", e.message ?: "Download exceeds limit.")
            } catch (e: SecurityException) {
                throw CurlError("PERMISSION_DENIED", e.message ?: "Workspace path denied.")
            } catch (e: Exception) {
                throw CurlError("WRITE_FAILED", e.message ?: "Failed to save response to `${parsed.outputFile}`.")
            }
            val rel = workspaceFs.toRelativePath(savedFile)
            val ctClean = contentType?.substringBefore(';')?.trim().orEmpty().ifBlank { WorkspaceFs.sniffMime(savedFile) }
            val summary = buildString {
                if (includeHeaderBlock) {
                    appendLine(headerBlock)
                    appendLine()
                }
                append("Saved HTTP $code response ($ctClean, ${WorkspaceFs.formatHumanSize(writtenBytes)}) to $rel")
                if (isUnfollowedRedirect) {
                    append("\nLocation: $redirectLocation (pass -L to follow redirects)")
                }
            }
            return CurlExecutionResult(
                output = summary,
                isError = false,
                statusCode = code,
                finalUrl = finalUrl,
                contentType = contentType,
                durationMs = durationMs,
            )
        }

        val (bodyText, truncated, isBinary) = readBodyCapped(response, maxBytes, contentType)
        val isFailError = parsed.failOnHttpError && code >= 400

        val output = buildString {
            if (includeHeaderBlock) {
                append(headerBlock)
                if (bodyText.isNotEmpty()) {
                    append("\n\n")
                }
            } else if (isUnfollowedRedirect) {
                appendLine("[HTTP $code] Location: $redirectLocation")
                appendLine("(Note: redirects are not followed by default; pass -L to follow)")
                if (bodyText.isNotBlank()) appendLine()
            } else if (code >= 400) {
                appendLine("[HTTP $code ${response.message}]".trim())
            }

            if (isBinary) {
                append("(Binary response skipped: ${contentType ?: "unknown"})")
            } else {
                append(bodyText)
            }

            if (truncated) {
                append("\n\n[Truncated to first ${norm.maxResponseKb} KB]")
            }
            val isHtml = contentType?.contains("text/html", ignoreCase = true) == true
            if (!isBinary && isHtml && (truncated || bodyText.length > HTML_HINT_THRESHOLD_CHARS)) {
                append("\n(Response is HTML; `/llms.txt` or `-H \"Accept: text/markdown\"` may return plain text or Markdown.)")
            }
        }.trimEnd()

        val finalOutput = if (output.isEmpty()) "[HTTP $code] (Empty response body)" else output
        return CurlExecutionResult(
            output = finalOutput,
            isError = isFailError,
            statusCode = code,
            finalUrl = finalUrl,
            contentType = contentType,
            truncated = truncated,
            durationMs = durationMs,
            errorCode = if (isFailError) "HTTP_$code" else null,
        )
    }

    private data class ReadBodyOutcome(
        val text: String,
        val truncated: Boolean,
        val isBinary: Boolean,
    )

    private fun readBodyCapped(response: Response, maxBytes: Int, contentType: String?): ReadBodyOutcome {
        val body = response.body
        if (isDeclaredBinary(contentType)) {
            return ReadBodyOutcome(text = "", truncated = false, isBinary = true)
        }
        val buffer = ByteArrayOutputStream(minOf(maxBytes, 8192))
        val chunk = ByteArray(4096)
        var truncated = false
        body.byteStream().use { input ->
            while (true) {
                val remaining = maxBytes - buffer.size()
                if (remaining <= 0) {
                    if (input.read() != -1) truncated = true
                    break
                }
                val read = input.read(chunk, 0, minOf(chunk.size, remaining))
                if (read == -1) break
                buffer.write(chunk, 0, read)
            }
        }
        val bytes = buffer.toByteArray()
        val probeLen = minOf(bytes.size, 512)
        for (i in 0 until probeLen) {
            if (bytes[i] == 0.toByte()) {
                return ReadBodyOutcome(text = "", truncated = truncated, isBinary = true)
            }
        }
        val charset = resolveCharset(contentType)
        return ReadBodyOutcome(text = String(bytes, charset), truncated = truncated, isBinary = false)
    }

    private fun resolveCharset(contentType: String?): Charset {
        val media = contentType?.toMediaTypeOrNull()
        return media?.charset(Charsets.UTF_8) ?: Charsets.UTF_8
    }

    private fun isDeclaredBinary(contentType: String?): Boolean {
        val ct = contentType?.lowercase()?.substringBefore(';')?.trim().orEmpty()
        if (ct.isEmpty()) return false
        return ct.startsWith("image/") ||
            ct.startsWith("audio/") ||
            ct.startsWith("video/") ||
            ct.startsWith("font/") ||
            ct == "application/octet-stream" ||
            ct == "application/pdf" ||
            ct == "application/zip" ||
            ct == "application/gzip" ||
            ct == "application/x-tar" ||
            ct == "application/wasm"
    }

    private fun buildTargetUrl(parsed: ParsedCurlCommand): Result<HttpUrl> {
        val raw = parsed.url.trim()
        if (raw.isEmpty()) {
            return Result.failure(CurlError("INVALID_ARGS", "Missing target URL. Usage: curl [options] <http/https URL>"))
        }
        val httpUrl = raw.toHttpUrlOrNull()
            ?: return Result.failure(CurlError("INVALID_ARGS", "Invalid URL (only http:// and https:// are supported): $raw"))
        if (httpUrl.scheme !in ALLOWED_SCHEMES) {
            return Result.failure(CurlError("UNSUPPORTED", "Unsupported URL scheme: ${httpUrl.scheme} (only http/https supported)"))
        }
        if (!parsed.useGetForData || parsed.dataItems.isEmpty()) {
            return Result.success(httpUrl)
        }
        val urlBuilder = httpUrl.newBuilder()
        for ((item, isEncoded) in parsed.dataItems) {
            val eq = item.indexOf('=')
            val key = if (eq >= 0) item.substring(0, eq) else item
            val value = if (eq >= 0) item.substring(eq + 1) else ""
            if (key.isEmpty()) continue
            if (isEncoded) {
                urlBuilder.addEncodedQueryParameter(key, value)
            } else {
                urlBuilder.addQueryParameter(key, value)
            }
        }
        return Result.success(urlBuilder.build())
    }

    private fun resolveInitialMethod(parsed: ParsedCurlCommand): String {
        parsed.explicitMethod?.let { return it.uppercase() }
        if (parsed.headOnly) return "HEAD"
        if (parsed.useGetForData) return "GET"
        if (parsed.jsonBody != null || parsed.dataItems.isNotEmpty() || parsed.binaryDataFile != null || parsed.formFields.isNotEmpty()) return "POST"
        return "GET"
    }

    private fun validateMethod(method: String, norm: CurlConfig): String? {
        if (method in READ_ONLY_METHODS) return null
        if (method in WRITE_METHODS) {
            return if (norm.allowWriteMethods) {
                null
            } else {
                "Only GET/HEAD requests are currently allowed (got $method). Enable write methods in Settings -> Tools -> curl."
            }
        }
        return "Unsupported HTTP method: $method"
    }

    private fun buildHeaders(
        parsed: ParsedCurlCommand,
        norm: CurlConfig,
        defaultUserAgent: String,
    ): Headers {
        val merged = linkedMapOf<String, Pair<String, String>>()
        fun putDefault(name: String, value: String) {
            if (value.isNotBlank()) merged[name.lowercase()] = name to value
        }
        if (norm.useDefaultUserAgent && defaultUserAgent.isNotBlank()) {
            putDefault("User-Agent", defaultUserAgent)
        }
        if (parsed.jsonBody != null) {
            putDefault("Content-Type", "application/json")
            putDefault("Accept", "application/json")
        } else if (parsed.dataItems.isNotEmpty() && !parsed.useGetForData) {
            putDefault("Content-Type", "application/x-www-form-urlencoded")
        }
        parsed.referer?.takeIf { it.isNotBlank() }?.let { merged["referer"] = "Referer" to it }
        parsed.userAgentOverride?.let { merged["user-agent"] = "User-Agent" to it }
        parsed.range?.takeIf { it.isNotBlank() }?.let { merged["range"] = "Range" to "bytes=$it" }
        for ((k, v) in parsed.headers) {
            if (v.isEmpty()) {
                merged.remove(k.lowercase())
            } else {
                merged[k.lowercase()] = k to v
            }
        }
        return Headers.Builder().apply {
            merged.values.forEach { (k, v) -> add(k, v) }
        }.build()
    }

    private fun buildRequestBody(
        parsed: ParsedCurlCommand,
        method: String,
        headers: Headers,
        workspaceFs: WorkspaceFs?,
    ): RequestBody? {
        if (!HttpMethod.requiresRequestBody(method)) return null
        if (parsed.formFields.isNotEmpty()) {
            val mp = MultipartBody.Builder().setType(MultipartBody.FORM)
            for ((name, rawVal) in parsed.formFields) {
                if (rawVal.startsWith("@")) {
                    val ws = workspaceFs
                        ?: throw CurlError("UNSUPPORTED", "-F @file requires session workspace.")
                    val filePath = rawVal.substring(1).substringBefore(';')
                    val bytes = try {
                        ws.readBytes(filePath, maxBytes = MAX_UPLOAD_FILE_BYTES)
                    } catch (e: SecurityException) {
                        throw CurlError("PERMISSION_DENIED", e.message ?: "Workspace path denied.")
                    } catch (e: Exception) {
                        throw CurlError("INVALID_ARGS", e.message ?: "Cannot read `$filePath`.")
                    }
                    val file = ws.resolve(filePath)
                    val explicitType = rawVal.substringAfter(";type=", "").takeIf { it.isNotBlank() }
                    val mime = explicitType ?: WorkspaceFs.sniffMime(file)
                    mp.addFormDataPart(name, file.name, bytes.toRequestBody(mime.toMediaTypeOrNull()))
                } else {
                    mp.addFormDataPart(name, rawVal)
                }
            }
            return mp.build()
        }
        if (parsed.binaryDataFile != null) {
            val ws = workspaceFs
                ?: throw CurlError("UNSUPPORTED", "--data-binary @file requires session workspace.")
            val bytes = try {
                ws.readBytes(parsed.binaryDataFile, maxBytes = MAX_UPLOAD_FILE_BYTES)
            } catch (e: SecurityException) {
                throw CurlError("PERMISSION_DENIED", e.message ?: "Workspace path denied.")
            } catch (e: Exception) {
                throw CurlError("INVALID_ARGS", e.message ?: "Cannot read `${parsed.binaryDataFile}`.")
            }
            val ct = (headers["Content-Type"] ?: WorkspaceFs.sniffMime(ws.resolve(parsed.binaryDataFile))).toMediaTypeOrNull()
            return bytes.toRequestBody(ct)
        }
        if (parsed.jsonBody != null) {
            val bodyStr = if (parsed.jsonBody.startsWith("@") && workspaceFs != null) {
                val path = parsed.jsonBody.substring(1)
                try {
                    workspaceFs.readText(path, maxBytes = MAX_UPLOAD_FILE_BYTES)
                } catch (e: SecurityException) {
                    throw CurlError("PERMISSION_DENIED", e.message ?: "Workspace path denied.")
                } catch (e: Exception) {
                    throw CurlError("INVALID_ARGS", e.message ?: "Cannot read `$path`.")
                }
            } else {
                parsed.jsonBody
            }
            val ct = (headers["Content-Type"] ?: "application/json; charset=utf-8").toMediaTypeOrNull()
            return bodyStr.toRequestBody(ct)
        }
        if (parsed.dataItems.isNotEmpty() && !parsed.useGetForData) {
            val resolved = parsed.dataItems.map { (raw, _) ->
                if (raw.startsWith("@") && workspaceFs != null) {
                    val path = raw.substring(1)
                    try {
                        workspaceFs.readText(path, maxBytes = MAX_UPLOAD_FILE_BYTES)
                    } catch (e: SecurityException) {
                        throw CurlError("PERMISSION_DENIED", e.message ?: "Workspace path denied.")
                    } catch (e: Exception) {
                        throw CurlError("INVALID_ARGS", e.message ?: "Cannot read `$path`.")
                    }
                } else {
                    raw
                }
            }
            val joined = resolved.joinToString("&")
            val ct = (headers["Content-Type"] ?: "application/x-www-form-urlencoded").toMediaTypeOrNull()
            return joined.toRequestBody(ct)
        }
        return EMPTY_BODY
    }

    private fun nextMethodAndBody(
        statusCode: Int,
        currentMethod: String,
        currentBody: RequestBody?,
    ): Pair<String, RequestBody?> = when (statusCode) {
        307, 308 -> currentMethod to currentBody
        303 -> if (currentMethod == "HEAD") "HEAD" to null else "GET" to null
        301, 302 -> if (currentMethod == "POST") "GET" to null else currentMethod to currentBody
        else -> currentMethod to currentBody
    }

    private fun stripSensitiveHeadersOnCrossOrigin(headers: Headers, from: HttpUrl, to: HttpUrl): Headers {
        val sameOrigin = from.scheme == to.scheme && from.host.equals(to.host, ignoreCase = true) && from.port == to.port
        if (sameOrigin) return headers
        return headers.newBuilder()
            .removeAll("Authorization")
            .removeAll("Cookie")
            .build()
    }

    private class CurlError(val code: String, override val message: String) : Exception(message)
    private class PrivateNetworkException(message: String) : UnknownHostException(message)

    companion object {
        private val ALLOWED_SCHEMES = setOf("http", "https")
        private val READ_ONLY_METHODS = setOf("GET", "HEAD")
        private val WRITE_METHODS = setOf("POST", "PUT", "PATCH", "DELETE", "OPTIONS")
        private val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)
        private val SHELL_OPERATORS = setOf("|", ">", ">>", "<", "&&", "||", ";")
        private val FILE_IO_FLAGS = setOf("-o", "--output", "-O", "--remote-name", "-T", "--upload-file", "-K", "--config", "-c", "--cookie-jar", "-F", "--form")
        private val ALWAYS_BLOCKED_FILE_FLAGS = setOf("-O", "--remote-name", "-T", "--upload-file", "-K", "--config", "-c", "--cookie-jar")
        private val EMPTY_BODY = ByteArray(0).toRequestBody(null)
        private const val HTML_HINT_THRESHOLD_CHARS = 8_000
        private const val MAX_UPLOAD_FILE_BYTES = 20L * 1024L * 1024L

        internal fun parseCommand(
            rawCommand: String,
            allowWorkspaceFiles: Boolean = false,
        ): Result<ParsedCurlCommand> {
            val trimmed = rawCommand.trim()
            if (trimmed.isEmpty()) {
                return Result.failure(CurlError("INVALID_ARGS", "Command cannot be empty. Usage: curl [options] <URL>"))
            }
            val tokens = CliArgvTokenizer.tokenize(trimmed).getOrElse { err ->
                return Result.failure(CurlError("INVALID_ARGS", err.message ?: "Failed to parse arguments"))
            }
            if (tokens.isEmpty()) {
                return Result.failure(CurlError("INVALID_ARGS", "Command cannot be empty. Usage: curl [options] <URL>"))
            }
            val shellOp = tokens.firstOrNull { it in SHELL_OPERATORS }
            if (shellOp != null) {
                return Result.failure(
                    CurlError("UNSUPPORTED", "Shell operator `$shellOp` is not supported (virtual curl does not run a shell).")
                )
            }

            val startIdx = if (tokens[0].equals("curl", ignoreCase = true)) 1 else 0
            val args = tokens.subList(startIdx, tokens.size)
            if (args.isEmpty()) {
                return Result.success(ParsedCurlCommand(showHelp = true))
            }

            var showHelp = false
            var url: String? = null
            var explicitMethod: String? = null
            val headers = mutableListOf<Pair<String, String>>()
            val dataItems = mutableListOf<Pair<String, Boolean>>()
            var binaryDataFile: String? = null
            val formFields = mutableListOf<Pair<String, String>>()
            var outputFile: String? = null
            var jsonBody: String? = null
            var useGetForData = false
            var headOnly = false
            var includeHeaders = false
            var followRedirects = false
            var failOnHttpError = false
            var maxTimeSeconds: Int? = null
            var userAgentOverride: String? = null
            var referer: String? = null
            var range: String? = null
            var stopOptions = false

            var i = 0
            fun nextValue(flag: String, inlineValue: String?): String {
                if (inlineValue != null) return inlineValue
                if (i + 1 >= args.size) {
                    throw CurlError("INVALID_ARGS", "Flag $flag is missing a value")
                }
                i++
                return args[i]
            }

            try {
                while (i < args.size) {
                    val tok = args[i]
                    if (stopOptions || !tok.startsWith("-") || tok == "-") {
                        if (url != null) {
                            throw CurlError("INVALID_ARGS", "Only one URL is supported per call (unexpected argument: $tok)")
                        }
                        url = tok
                        i++
                        continue
                    }
                    if (tok == "--") {
                        stopOptions = true
                        i++
                        continue
                    }
                    if ((!allowWorkspaceFiles && tok in FILE_IO_FLAGS) || (allowWorkspaceFiles && tok in ALWAYS_BLOCKED_FILE_FLAGS)) {
                        throw CurlError("UNSUPPORTED", "File I/O flag $tok is not supported in the sandbox")
                    }

                    val eqIdx = if (tok.startsWith("--")) tok.indexOf('=') else -1
                    val opt = if (eqIdx > 0) tok.substring(0, eqIdx) else tok
                    val eqVal = if (eqIdx > 0) tok.substring(eqIdx + 1) else null

                    when {
                        opt == "-h" || opt == "--help" -> showHelp = true
                        opt == "-s" || opt == "--silent" || opt == "-S" || opt == "--show-error" || opt == "--compressed" -> Unit
                        opt == "-i" || opt == "--include" -> includeHeaders = true
                        opt == "-I" || opt == "--head" -> headOnly = true
                        opt == "-L" || opt == "--location" -> followRedirects = true
                        opt == "-f" || opt == "--fail" -> failOnHttpError = true
                        opt == "-G" || opt == "--get" -> useGetForData = true
                        opt == "-X" || opt == "--request" -> explicitMethod = nextValue(opt, eqVal).trim()
                        opt.startsWith("-X") && opt.length > 2 -> explicitMethod = opt.substring(2).trim()
                        opt == "-o" || opt == "--output" -> {
                            outputFile = nextValue(opt, eqVal).trim()
                        }
                        opt.startsWith("-o") && opt.length > 2 -> {
                            if (!allowWorkspaceFiles) {
                                throw CurlError("UNSUPPORTED", "File output flag $opt is not supported")
                            }
                            outputFile = opt.substring(2).trim()
                        }
                        opt == "-F" || opt == "--form" -> {
                            val rawField = nextValue(opt, eqVal)
                            val eq = rawField.indexOf('=')
                            if (eq <= 0) {
                                throw CurlError("INVALID_ARGS", "Invalid -F/--form field (expected key=value or key=@path): $rawField")
                            }
                            formFields.add(rawField.substring(0, eq) to rawField.substring(eq + 1))
                        }
                        opt == "-H" || opt == "--header" -> {
                            val rawHeader = nextValue(opt, eqVal)
                            headers.add(parseHeaderPair(rawHeader))
                        }
                        opt == "-A" || opt == "--user-agent" -> userAgentOverride = nextValue(opt, eqVal)
                        opt == "-e" || opt == "--referer" -> referer = nextValue(opt, eqVal)
                        opt == "-r" || opt == "--range" -> {
                            val rawRange = nextValue(opt, eqVal).trim()
                            if (rawRange.isEmpty()) {
                                throw CurlError("INVALID_ARGS", "-r/--range requires a byte range value (e.g. 0-1023)")
                            }
                            range = rawRange
                        }
                        opt.startsWith("-r") && opt.length > 2 -> {
                            val rawRange = opt.substring(2).trim()
                            if (rawRange.isEmpty()) {
                                throw CurlError("INVALID_ARGS", "-r/--range requires a byte range value (e.g. 0-1023)")
                            }
                            range = rawRange
                        }
                        opt == "-m" || opt == "--max-time" -> {
                            val rawSec = nextValue(opt, eqVal)
                            val sec = rawSec.toDoubleOrNull()?.toInt()
                                ?: throw CurlError("INVALID_ARGS", "-m/--max-time expects seconds as a number, got: $rawSec")
                            maxTimeSeconds = sec.coerceAtLeast(1)
                        }
                        opt == "-d" || opt == "--data" || opt == "--data-raw" || opt == "--data-binary" -> {
                            val dataVal = nextValue(opt, eqVal)
                            if (opt != "--data-raw" && dataVal.startsWith("@")) {
                                if (!allowWorkspaceFiles) {
                                    throw CurlError("UNSUPPORTED", "$opt @file is not supported; pass the request body inline")
                                }
                                if (opt == "--data-binary") {
                                    binaryDataFile = dataVal.substring(1)
                                } else {
                                    dataItems.add(dataVal to false)
                                }
                            } else {
                                dataItems.add(dataVal to false)
                            }
                        }
                        opt == "--data-urlencode" -> {
                            val raw = nextValue(opt, eqVal)
                            val idx = raw.indexOf('=')
                            val encoded = if (idx >= 0) {
                                URLEncoder.encode(raw.substring(0, idx), Charsets.UTF_8.name()) + "=" +
                                    URLEncoder.encode(raw.substring(idx + 1), Charsets.UTF_8.name())
                            } else {
                                URLEncoder.encode(raw, Charsets.UTF_8.name())
                            }
                            dataItems.add(encoded to true)
                        }
                        opt == "--json" -> {
                            val raw = nextValue(opt, eqVal)
                            if (raw.startsWith("@") && !allowWorkspaceFiles) {
                                throw CurlError("UNSUPPORTED", "--json @file is not supported; pass JSON inline")
                            }
                            jsonBody = raw
                        }
                        // Handle combined short flags like `-sL`, `-fsSL`, `-sI`, `-iL`.
                        !opt.startsWith("--") && opt.length > 2 && opt.drop(1).all { it in COMBINABLE_SHORT_FLAGS } -> {
                            for (ch in opt.drop(1)) {
                                when (ch) {
                                    'i' -> includeHeaders = true
                                    'I' -> headOnly = true
                                    'L' -> followRedirects = true
                                    'f' -> failOnHttpError = true
                                    'G' -> useGetForData = true
                                    's', 'S' -> Unit
                                }
                            }
                        }
                        else -> {
                            throw CurlError("UNSUPPORTED", "Unsupported flag: $tok (run `curl --help` to see supported flags)")
                        }
                    }
                    i++
                }
            } catch (ce: CurlError) {
                return Result.failure(ce)
            }

            if (showHelp) {
                return Result.success(ParsedCurlCommand(showHelp = true))
            }
            if (url.isNullOrBlank()) {
                return Result.failure(CurlError("INVALID_ARGS", "Missing target URL. Usage: curl [options] <http/https URL>"))
            }
            val parsedUrl = url.toHttpUrlOrNull()
                ?: return Result.failure(CurlError("INVALID_ARGS", "Invalid URL (only http:// and https:// are supported): $url"))
            if (parsedUrl.scheme !in ALLOWED_SCHEMES) {
                return Result.failure(CurlError("UNSUPPORTED", "Unsupported URL scheme: ${parsedUrl.scheme} (only http/https supported)"))
            }
            return Result.success(
                ParsedCurlCommand(
                    url = url,
                    explicitMethod = explicitMethod,
                    headers = headers,
                    dataItems = dataItems,
                    binaryDataFile = binaryDataFile,
                    formFields = formFields,
                    outputFile = outputFile,
                    jsonBody = jsonBody,
                    useGetForData = useGetForData,
                    headOnly = headOnly,
                    includeHeaders = includeHeaders,
                    followRedirects = followRedirects,
                    failOnHttpError = failOnHttpError,
                    maxTimeSeconds = maxTimeSeconds,
                    userAgentOverride = userAgentOverride,
                    referer = referer,
                    range = range,
                )
            )
        }

        private val COMBINABLE_SHORT_FLAGS = setOf('s', 'S', 'i', 'I', 'L', 'f', 'G')

        private fun parseHeaderPair(raw: String): Pair<String, String> {
            val colon = raw.indexOf(':')
            if (colon <= 0) {
                throw CurlError("INVALID_ARGS", "Invalid header format (expected \"Name: Value\"): $raw")
            }
            val name = raw.substring(0, colon).trim()
            val value = raw.substring(colon + 1).trim()
            if (name.isEmpty()) {
                throw CurlError("INVALID_ARGS", "Header name cannot be empty: $raw")
            }
            return name to value
        }

        private fun isBlockedHostname(host: String): Boolean {
            val h = host.lowercase().trimEnd('.')
            return h == "localhost" || h.endsWith(".localhost") || h.endsWith(".local")
        }

        private fun parseIpLiteralOrNull(host: String): InetAddress? {
            val cleaned = host.removePrefix("[").removeSuffix("]")
            val isIpv4 = cleaned.all { it.isDigit() || it == '.' } && cleaned.count { it == '.' } == 3
            val isIpv6 = ':' in cleaned
            if (!isIpv4 && !isIpv6) return null
            return runCatching { InetAddress.getByName(cleaned) }.getOrNull()
        }

        internal fun isPrivateOrLocalAddress(addr: InetAddress): Boolean {
            if (addr.isLoopbackAddress ||
                addr.isAnyLocalAddress ||
                addr.isLinkLocalAddress ||
                addr.isSiteLocalAddress ||
                addr.isMulticastAddress
            ) {
                return true
            }
            val raw = addr.address
            if (addr is Inet4Address && raw.size == 4) {
                val b0 = raw[0].toInt() and 0xFF
                val b1 = raw[1].toInt() and 0xFF
                // RFC 6598 carrier-grade NAT 100.64.0.0/10
                if (b0 == 100 && b1 in 64..127) return true
                // 0.0.0.0/8
                if (b0 == 0) return true
            } else if (addr is Inet6Address && raw.size == 16) {
                val b0 = raw[0].toInt() and 0xFF
                // Unique local address fc00::/7
                if ((b0 and 0xFE) == 0xFC) return true
                // IPv4-mapped IPv6 ::ffff:a.b.c.d
                val isV4Mapped = (0..9).all { raw[it] == 0.toByte() } &&
                    raw[10] == 0xFF.toByte() && raw[11] == 0xFF.toByte()
                if (isV4Mapped) {
                    val v4 = InetAddress.getByAddress(raw.copyOfRange(12, 16))
                    return isPrivateOrLocalAddress(v4)
                }
            }
            return false
        }

        fun buildHelpText(
            config: CurlConfig = CurlConfig(),
            workspaceEnabled: Boolean = false,
        ): String {
            val norm = config.normalized()
            val methods = if (norm.allowWriteMethods) "GET, HEAD, POST, PUT, PATCH, DELETE, OPTIONS" else "GET, HEAD"
            val net = if (norm.allowPrivateNetwork) "private/local hosts allowed" else "private/local hosts blocked"
            return buildString {
                appendLine("Usage: curl [options] <http/https URL>")
                if (workspaceEnabled) {
                    appendLine("Supported flags: -X/--request, -H/--header, -r/--range, -d/--data/--data-raw/--data-binary [@path], --data-urlencode, --json [@path], -F/--form key=@path, -o/--output path, -G/--get, -I/--head, -i/--include, -L/--location, -f/--fail, -m/--max-time, -A/--user-agent, -e/--referer, -s/-S/--compressed, -h/--help")
                    appendLine("Unsupported: shell pipes and redirects (| > && ;), host paths outside workspace")
                } else {
                    appendLine("Supported flags: -X/--request, -H/--header, -r/--range, -d/--data/--data-raw, --data-urlencode, --json, -G/--get, -I/--head, -i/--include, -L/--location, -f/--fail, -m/--max-time, -A/--user-agent, -e/--referer, -s/-S/--compressed, -h/--help")
                    appendLine("Unsupported: file I/O (-o/-O/-T/-K/-c/-F/@file), shell pipes and redirects (| > && ;)")
                }
                append("Limits: methods [$methods]; $net; redirects require -L (max ${norm.maxRedirects}); timeout ${norm.defaultTimeoutSeconds}s/${norm.maxTimeoutSeconds}s; max response ${norm.maxResponseKb} KB")
            }
        }

        fun buildSystemPromptSection(
            config: CurlConfig = CurlConfig(),
        ): String = buildString {
            appendLine("## Direct HTTP (`curl`)")
            append("Virtual HTTP/HTTPS client supporting standard curl request flags for text, Markdown, `llms.txt`, and JSON endpoints.")
        }
    }
}
