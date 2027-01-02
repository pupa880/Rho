package app.rho.shell.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
import okhttp3.Call
import okhttp3.Dns
import okhttp3.Headers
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
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit

data class ShellMultipartPart(
    val fieldName: String,
    val fileName: String? = null,
    val contentType: String? = null,
    val content: ByteArray,
)

data class ShellHttpRequest(
    val method: String,
    val url: String,
    val headers: List<Pair<String, String>> = emptyList(),
    val body: ByteArray? = null,
    val contentType: String? = null,
    val multipartParts: List<ShellMultipartPart> = emptyList(),
    val followRedirects: Boolean = false,
    val timeoutSeconds: Int = 20,
    val maxResponseBytes: Int = 2 * 1024 * 1024,
    /** When true (e.g. `xh -o <file>`), response body is written directly to workspace and capped by [HttpPolicy.maxFileDownloadBytes]. */
    val saveToFile: Boolean = false,
    /** Optional destination file for streaming downloads directly to disk without buffering in memory. */
    val saveTargetFile: java.io.File? = null,
)

data class ShellHttpResponse(
    val statusCode: Int,
    val statusMessage: String,
    val protocol: String,
    val finalUrl: String,
    val headers: List<Pair<String, String>>,
    val body: ByteArray,
    val truncated: Boolean,
    val savedBytes: Long? = null,
) {
    fun header(name: String): String? =
        headers.firstOrNull { it.first.equals(name, ignoreCase = true) }?.second
}

data class HttpPolicy(
    val allowedMethods: Set<String> = setOf("GET", "HEAD", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"),
    val blockPrivateNetworks: Boolean = false,
    val defaultTimeoutSeconds: Int = 20,
    val maxTimeoutSeconds: Int = 60,
    val maxResponseBytes: Int = 2 * 1024 * 1024,
    /** Separate byte ceiling when downloading binary/media directly into workspace via `-o` / `-d`. */
    val maxFileDownloadBytes: Long = 50L * 1024L * 1024L,
    val maxRedirects: Int = 10,
    val defaultUserAgent: String = "xh/0.24 rho-cli",
    /** Optional host-scoped resolver for `${secret:NAME}` placeholders; returns null if missing or host forbidden. */
    val secretResolver: ((secretName: String, targetHost: String) -> String?)? = null,
)

interface HttpTransport {
    suspend fun execute(request: ShellHttpRequest, policy: HttpPolicy): ShellHttpResponse
}

/**
 * Default pure-JVM OkHttp implementation of [HttpTransport].
 */
class OkHttpTransport(
    private val baseClient: OkHttpClient = OkHttpClient(),
) : HttpTransport {
    override suspend fun execute(request: ShellHttpRequest, policy: HttpPolicy): ShellHttpResponse =
        withContext(Dispatchers.IO) {
            val resolvedSecrets = LinkedHashSet<String>()
            fun resolveSecretPlaceholders(text: String, host: String): String {
                if (!text.contains("\${secret:")) return text
                return SECRET_PLACEHOLDER_RE.replace(text) { match ->
                    val name = match.groupValues[1]
                    val secret = policy.secretResolver?.invoke(name, host)
                        ?: throw SecurityException(
                            "Secret '$name' is not configured or not permitted for host '$host'."
                        )
                    if (secret.isNotEmpty()) resolvedSecrets.add(secret)
                    secret
                }
            }

            fun redactSecrets(raw: String): String {
                var out = raw
                for (secret in resolvedSecrets) {
                    if (secret.length >= 4) out = out.replace(secret, "***")
                }
                return out
            }

            val rawUrlObj = request.url.replace(SECRET_PLACEHOLDER_RE, "PLACEHOLDER").toHttpUrlOrNull()
                ?: throw IllegalArgumentException("Invalid HTTP URL: '${request.url}'")
            val resolvedUrlStr = resolveSecretPlaceholders(request.url, rawUrlObj.host)
            val httpUrl = resolvedUrlStr.toHttpUrlOrNull()
                ?: throw IllegalArgumentException("Invalid HTTP URL after secret resolution")
            if (httpUrl.scheme != "http" && httpUrl.scheme != "https") {
                throw IllegalArgumentException("Unsupported scheme '${httpUrl.scheme}'; only http/https allowed")
            }
            val method = request.method.uppercase()
            if (method !in policy.allowedMethods) {
                throw SecurityException("HTTP method '$method' is not allowed by policy")
            }

            val timeoutSec = request.timeoutSeconds.coerceIn(1, policy.maxTimeoutSeconds).toLong()
            val builder = baseClient.newBuilder()
                .connectTimeout(timeoutSec, TimeUnit.SECONDS)
                .readTimeout(timeoutSec, TimeUnit.SECONDS)
                .writeTimeout(timeoutSec, TimeUnit.SECONDS)
                .followRedirects(false)
                .followSslRedirects(false)

            if (policy.blockPrivateNetworks) {
                PublicOnlyDns.lookup(httpUrl.host)
                builder.dns(PublicOnlyDns)
            }

            val headersBuilder = Headers.Builder()
            var hasUa = false
            for ((k, v) in request.headers) {
                if (k.equals("User-Agent", ignoreCase = true)) hasUa = true
                headersBuilder.add(k, resolveSecretPlaceholders(v, httpUrl.host))
            }
            if (!hasUa && policy.defaultUserAgent.isNotBlank()) {
                headersBuilder.add("User-Agent", policy.defaultUserAgent)
            }

            val resolvedBodyBytes = request.body?.let { bytes ->
                if (bytes.size <= 512 * 1024) {
                    val asText = String(bytes, Charsets.UTF_8)
                    if (asText.contains("\${secret:")) {
                        resolveSecretPlaceholders(asText, httpUrl.host).toByteArray(Charsets.UTF_8)
                    } else {
                        bytes
                    }
                } else {
                    bytes
                }
            }

            val reqBody: RequestBody? = when {
                !HttpMethod.permitsRequestBody(method) -> null
                request.multipartParts.isNotEmpty() -> MultipartBody.Builder().setType(MultipartBody.FORM).apply {
                    for (part in request.multipartParts) {
                        if (part.fileName != null) {
                            addFormDataPart(
                                part.fieldName,
                                part.fileName,
                                part.content.toRequestBody((part.contentType ?: "application/octet-stream").toMediaTypeOrNull()),
                            )
                        } else {
                            val textPart = resolveSecretPlaceholders(String(part.content, Charsets.UTF_8), httpUrl.host)
                            addFormDataPart(part.fieldName, textPart)
                        }
                    }
                }.build()
                resolvedBodyBytes != null -> resolvedBodyBytes.toRequestBody(request.contentType?.toMediaTypeOrNull())
                HttpMethod.requiresRequestBody(method) -> ByteArray(0).toRequestBody(request.contentType?.toMediaTypeOrNull())
                else -> null
            }

            val client = builder.build()
            var currentUrl = httpUrl
            var currentMethod = method
            var currentBody = reqBody
            var currentHeaders = headersBuilder.build()
            var redirects = 0
            val policyLimit = if (request.saveToFile || request.saveTargetFile != null) {
                policy.maxFileDownloadBytes
            } else {
                policy.maxResponseBytes.toLong()
            }
            val reqLimit = if (request.saveToFile || request.saveTargetFile != null) {
                policyLimit
            } else {
                request.maxResponseBytes.toLong()
            }
            val cap = minOf(reqLimit, policyLimit)

            try {
                while (true) {
                val okReq = Request.Builder()
                    .url(currentUrl)
                    .headers(currentHeaders)
                    .method(currentMethod, currentBody)
                    .build()

                executeCancellable(client.newCall(okReq)) { resp ->
                    val location = resp.header("Location")
                    val isRedirect = resp.code in setOf(301, 302, 303, 307, 308) && !location.isNullOrBlank()
                    if (isRedirect && request.followRedirects) {
                        if (redirects >= policy.maxRedirects.coerceAtLeast(0)) {
                            throw IllegalStateException("Too many redirects (max ${policy.maxRedirects})")
                        }
                        val nextUrl = currentUrl.resolve(location)
                            ?: throw IllegalArgumentException("Invalid redirect Location: '$location'")
                        if (nextUrl.scheme != "http" && nextUrl.scheme != "https") {
                            throw IllegalArgumentException("Redirect to unsupported scheme '${nextUrl.scheme}'")
                        }
                        if (policy.blockPrivateNetworks) {
                            PublicOnlyDns.lookup(nextUrl.host)
                        }
                        val nextMethod = when (resp.code) {
                            303 -> if (currentMethod == "HEAD") "HEAD" else "GET"
                            301, 302 -> if (currentMethod == "POST") "GET" else currentMethod
                            else -> currentMethod
                        }
                        if (nextMethod !in policy.allowedMethods) {
                            throw SecurityException("HTTP method '$nextMethod' is not allowed by policy")
                        }
                        val crossOrigin = !nextUrl.host.equals(currentUrl.host, ignoreCase = true) ||
                            nextUrl.port != currentUrl.port ||
                            nextUrl.scheme != currentUrl.scheme
                        val nextHeadersBuilder = currentHeaders.newBuilder()
                        if (crossOrigin) {
                            nextHeadersBuilder.removeAll("Authorization")
                            nextHeadersBuilder.removeAll("Cookie")
                        }
                        if (nextMethod != currentMethod && !HttpMethod.permitsRequestBody(nextMethod)) {
                            currentBody = null
                            nextHeadersBuilder.removeAll("Content-Type")
                            nextHeadersBuilder.removeAll("Content-Length")
                        }
                        currentUrl = nextUrl
                        currentMethod = nextMethod
                        currentHeaders = nextHeadersBuilder.build()
                        redirects++
                        return@executeCancellable
                    }

                    val bodyStream = resp.body.byteStream()
                    val streamTarget = request.saveTargetFile
                    val buf = ByteArray(16 * 1024)
                    var truncated = false
                    var savedBytes: Long? = null
                    val bodyBytes: ByteArray
                    if (streamTarget != null && currentMethod != "HEAD") {
                        streamTarget.parentFile?.mkdirs()
                        var written = 0L
                        try {
                            streamTarget.outputStream().use { fos ->
                                while (true) {
                                    currentCoroutineContext().ensureActive()
                                    val read = bodyStream.read(buf)
                                    if (read == -1) break
                                    if (written + read > cap) {
                                        throw IllegalStateException(
                                            "Download size exceeds limit (${cap / (1024 * 1024)} MB / $cap bytes)"
                                        )
                                    }
                                    fos.write(buf, 0, read)
                                    written += read
                                }
                            }
                            savedBytes = written
                            bodyBytes = ByteArray(0)
                        } catch (e: Exception) {
                            runCatching { streamTarget.delete() }
                            throw e
                        }
                    } else {
                        val out = ByteArrayOutputStream()
                        if (currentMethod != "HEAD") {
                            while (true) {
                                currentCoroutineContext().ensureActive()
                                val read = bodyStream.read(buf)
                                if (read == -1) break
                                val remaining = cap - out.size().toLong()
                                if (remaining <= 0L) {
                                    truncated = true
                                    break
                                }
                                if (read.toLong() > remaining) {
                                    out.write(buf, 0, remaining.toInt())
                                    truncated = true
                                    break
                                }
                                out.write(buf, 0, read)
                            }
                        }
                        bodyBytes = out.toByteArray()
                    }
                    val respHeaders = ArrayList<Pair<String, String>>(resp.headers.size)
                    for (i in 0 until resp.headers.size) {
                        respHeaders.add(resp.headers.name(i) to resp.headers.value(i))
                    }
                    return@withContext ShellHttpResponse(
                        statusCode = resp.code,
                        statusMessage = resp.message,
                        protocol = resp.protocol.toString().uppercase(),
                        finalUrl = redactSecrets(resp.request.url.toString()),
                        headers = respHeaders,
                        body = bodyBytes,
                        truncated = truncated,
                        savedBytes = savedBytes,
                    )
                }
            }
            } catch (e: CancellationException) {
                throw e
            } catch (e: SecurityException) {
                throw SecurityException(redactSecrets(e.message ?: "HTTP security error"))
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                if (resolvedSecrets.isEmpty()) throw e
                throw RuntimeException(redactSecrets(e.message ?: e.javaClass.simpleName))
            }
            error("Unreachable")
        }

    companion object {
        private val SECRET_PLACEHOLDER_RE = Regex("""\$\{secret:([A-Z][A-Z0-9_]{0,47})\}""")
    }

    private object PublicOnlyDns : Dns {
        override fun lookup(hostname: String): List<InetAddress> {
            val addresses = Dns.SYSTEM.lookup(hostname)
            val filtered = addresses.filterNot(::isPrivateOrLocal)
            if (filtered.isEmpty()) {
                throw UnknownHostException("Blocked non-public address for host '$hostname'")
            }
            return filtered
        }

        private fun isPrivateOrLocal(addr: InetAddress): Boolean {
            if (addr.isLoopbackAddress || addr.isAnyLocalAddress || addr.isLinkLocalAddress || addr.isMulticastAddress || addr.isSiteLocalAddress) {
                return true
            }
            return when (addr) {
                is Inet4Address -> {
                    val b = addr.address
                    val b0 = b[0].toInt() and 0xFF
                    val b1 = b[1].toInt() and 0xFF
                    b0 == 0 || (b0 == 100 && b1 in 64..127)
                }
                is Inet6Address -> {
                    val b0 = addr.address[0].toInt() and 0xFF
                    (b0 and 0xFE) == 0xFC
                }
                else -> false
            }
        }
    }
}

/**
 * Binds an OkHttp [Call] to the current coroutine's cancellation lifecycle while executing [block].
 * Prevents blocked streaming/non-streaming reads from leaking IO threads after coroutine cancellation.
 */
suspend inline fun <T> executeCancellable(call: Call, block: (Response) -> T): T {
    val ctx = currentCoroutineContext()
    ctx.ensureActive()
    val finished = AtomicBoolean(false)
    val cancelWatcher = CoroutineScope(ctx).launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
        try {
            awaitCancellation()
        } finally {
            if (!finished.get()) {
                try {
                    call.cancel()
                } catch (_: Throwable) {
                }
            }
        }
    }
    return try {
        call.execute().use(block)
    } catch (t: Throwable) {
        if (t is CancellationException) throw t
        ctx.ensureActive()
        throw t
    } finally {
        finished.set(true)
        cancelWatcher.cancel()
    }
}
