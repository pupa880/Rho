package app.rho.core.protocol.cli

import app.rho.core.model.CoreJson
import java.net.URI
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit
import app.rho.core.protocol.llm.ProtocolJson

internal fun JsonObject.rString(key: String): String = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
internal fun JsonObject.rLong(key: String): Long = rString(key).toLongOrNull() ?: 0L
internal fun JsonObject.rObject(key: String): JsonObject = get(key) as? JsonObject ?: JsonObject(emptyMap())
internal fun JsonObject.rArray(key: String): List<JsonObject> = (get(key) as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
internal fun JsonObject.rBool(key: String): Boolean = rString(key) in setOf("true", "1")

internal class ReadApiHttp(client: OkHttpClient) {
    private val http = client.newBuilder().callTimeout(25, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS)
        .followRedirects(false).followSslRedirects(false).build()

    suspend fun json(request: Request, onCookies: ((List<String>) -> Unit)? = null): JsonObject = withContext(Dispatchers.IO) {
        try {
            ProtocolJson.executeCancellable(http.newCall(request)) { response ->
                val code = when (response.code) {
                    401 -> CliErrorCode.AUTH_REQUIRED
                    403, 429 -> CliErrorCode.UPSTREAM_ERROR
                    404, 410 -> CliErrorCode.NOT_FOUND
                    else -> null
                }
                if (!response.isSuccessful) throw ReadApiException(code ?: CliErrorCode.UPSTREAM_ERROR,
                    "Upstream HTTP ${response.code}.${if (response.code in setOf(403, 429)) " Open the site's login page to complete any verification, then retry." else ""}")
                val body = response.body
                // Keep unexpectedly large HTML/error responses out of memory and tool output.
                val source = body.source()
                source.request(MAX_BODY_BYTES + 1)
                if (source.buffer.size > MAX_BODY_BYTES) throw ReadApiException(CliErrorCode.UPSTREAM_ERROR, "Upstream response is too large.")
                val root = CoreJson.Default.parseToJsonElement(source.readUtf8()) as? JsonObject
                    ?: throw ReadApiException(CliErrorCode.UPSTREAM_ERROR, "Unexpected upstream response format.")
                onCookies?.invoke(response.headers.values("Set-Cookie"))
                root
            }
        } catch (e: CancellationException) { throw e }
        catch (e: ReadApiException) { throw e }
        catch (_: Exception) { throw ReadApiException(CliErrorCode.UPSTREAM_ERROR, "Network request failed or returned invalid JSON.") }
    }

    private companion object { const val MAX_BODY_BYTES = 8L * 1024 * 1024 }
}

internal object ReadContentText {
    private val unsafe = Regex("<(script|style)[^>]*>.*?</\\1>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val breaks = Regex("<br\\s*/?>|</(?:p|div|li|h[1-6]|blockquote)>", RegexOption.IGNORE_CASE)
    private val tags = Regex("<[^>]+>")
    private val entities = Regex("&#(x[0-9a-fA-F]+|[0-9]+);")
    private val images = Regex("<img\\b[^>]*>", RegexOption.IGNORE_CASE)
    private val imageSource = Regex("(?:data-original|data-actualsrc|data-src|src)\\s*=\\s*[\"']([^\"']+)[\"']", RegexOption.IGNORE_CASE)
    private val blankLines = Regex("\\n[ \\t]*\\n[ \\t]*\\n+")
    private val escapedUnicode = Regex("\\\\u([0-9a-fA-F]{4})")

    fun clean(raw: String): String = blankLines.replace(entities.replace(tags.replace(breaks.replace(unsafe.replace(raw, ""), "\n"), "")) { match ->
        val number = match.groupValues[1]
        runCatching { String(Character.toChars(if (number.startsWith('x')) number.drop(1).toInt(16) else number.toInt())) }.getOrDefault(match.value)
    }.replace("&nbsp;", " ").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'").replace("&amp;", "&"), "\n\n").trim()

    fun unescape(raw: String): String = escapedUnicode.replace(raw) { it.groupValues[1].toInt(16).toChar().toString() }.replace("\\/", "/")
    fun https(raw: String): String? {
        val value = unescape(raw).trim().let { if (it.startsWith("//")) "https:$it" else it.replaceFirst("http://", "https://") }
        return value.takeIf { runCatching { URI(it).let { u -> u.scheme == "https" && !u.host.isNullOrBlank() && u.userInfo == null } }.getOrDefault(false) }
    }
    fun imageUrls(html: String): List<String> = images.findAll(html).mapNotNull { tag ->
        val attrs = imageSource.findAll(tag.value).associate { it.value.substringBefore('=').trim().lowercase() to it.groupValues[1] }
        listOf("data-original", "data-actualsrc", "data-src", "src").firstNotNullOfOrNull { attrs[it]?.let(::https) }
    }.distinct().toList()
    fun appendImages(out: StringBuilder, urls: List<String>, referer: String) {
        if (urls.isNotEmpty()) { out.appendLine("Images:"); urls.forEach { out.appendLine("$it (referer: $referer)") } }
    }
}

internal object ConnectorTimeFormat {
    private val DATE_TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.US)

    fun formatUnixSec(unixSec: Long, zoneId: ZoneId = ZoneId.systemDefault()): String {
        if (unixSec <= 0L) return ""
        return Instant.ofEpochSecond(unixSec).atZone(zoneId).format(DATE_TIME)
    }
}

internal inline fun <reified T> readOutput(value: T, text: String) = ReadOutput(CoreJson.Default.encodeToJsonElement(value), text)
