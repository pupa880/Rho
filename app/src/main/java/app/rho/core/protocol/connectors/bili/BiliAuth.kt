package app.rho.core.protocol.connectors.bili

import app.rho.core.model.CoreJson
import app.rho.core.model.asObjectOrNull
import app.rho.core.model.bool
import app.rho.core.model.int
import app.rho.core.model.long
import app.rho.core.model.str
import app.rho.core.protocol.llm.ProtocolJson.cancellableRunCatching
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.nio.charset.StandardCharsets
import java.security.KeyFactory
import java.security.spec.MGF1ParameterSpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.OAEPParameterSpec
import javax.crypto.spec.PSource
import app.rho.core.protocol.llm.ProtocolJson
/**
 * Persisted Bilibili session bundle encrypted in the local credential store.
 * Backward compatible with legacy raw cookie strings stored before refresh support was added.
 */
@Serializable
data class BiliCredential(
    val cookie: String,
    val refreshToken: String? = null,
    val accessToken: String? = null,
    val appRefreshToken: String? = null,
    val lastRefreshCheckAt: Long = 0L,
    val updatedAt: Long = 0L,
) {
    val canAutoRefresh: Boolean
        get() = !refreshToken.isNullOrBlank() && !BiliCookieUtils.getCookieValue(cookie, "bili_jct").isNullOrBlank()

    fun encode(): String = CoreJson.Default.encodeToString(this)

    companion object {
        fun decode(raw: String?): BiliCredential? {
            val trimmed = raw?.trim().orEmpty()
            if (trimmed.isEmpty()) return null
            if (trimmed.startsWith("{")) {
                try {
                    val decoded = CoreJson.Default.decodeFromString<BiliCredential>(trimmed)
                    if (decoded.cookie.isNotBlank()) return decoded
                } catch (_: Exception) {
                    // Fall back to legacy raw cookie string below.
                }
            }
            return BiliCredential(cookie = trimmed)
        }
    }
}

@Serializable
data class BiliQrLoginSession(
    val url: String,
    val qrcodeKey: String,
)

sealed interface BiliQrPollResult {
    data object Waiting : BiliQrPollResult
    data object ScannedPendingConfirm : BiliQrPollResult
    data object Expired : BiliQrPollResult
    data class Success(val credential: BiliCredential) : BiliQrPollResult
    data class Error(val message: String) : BiliQrPollResult
}

data class BiliCookieInfo(
    val needRefresh: Boolean,
    val timestamp: Long,
)

sealed interface BiliCookieRefreshOutcome {
    data object NotNeeded : BiliCookieRefreshOutcome
    data object SkippedNoRefreshToken : BiliCookieRefreshOutcome
    data object AuthExpired : BiliCookieRefreshOutcome
    data class Refreshed(val credential: BiliCredential) : BiliCookieRefreshOutcome
    data class Failed(val message: String) : BiliCookieRefreshOutcome
}

data class BiliBuvidCookies(
    val buvid3: String,
    val buvid4: String,
    val bNut: String,
    val fetchedAtMs: Long,
) {
    fun asMap(): Map<String, String> = linkedMapOf(
        "buvid3" to buvid3,
        "buvid4" to buvid4,
        "b_nut" to bNut,
    ).filterValues { it.isNotBlank() }

    fun toCookieHeader(): String = asMap().entries.joinToString("; ") { "${it.key}=${it.value}" }
}

/**
 * Generates the RSA-OAEP(SHA-256) `correspondPath` required by Bilibili's web cookie refresh endpoint.
 */
object BiliCorrespondPath {
    private const val PUBLIC_KEY_BASE64 =
        "MIGfMA0GCSqGSIb3DQEBAQUAA4GNADCBiQKBgQDLgd2OAkcGVtoE3ThUREbio0Eg" +
            "Uc/prcajMKXvkCKFCWhJYJcLkcM2DKKcSeFpD/j6Boy538YXnR6VhcuUJOhH2x71" +
            "nzPjfdTcqMz7djHum0qSZA0AyCBDABUqCrfNgCiJ00Ra7GmRj+YCK1NJEuewlb40" +
            "JNrRuoEUXpabUzGB8QIDAQAB"

    private val HEX_CHARS = "0123456789abcdef".toCharArray()

    private val publicKey by lazy {
        val keyBytes = Base64.getDecoder().decode(PUBLIC_KEY_BASE64)
        KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(keyBytes))
    }

    fun encrypt(timestampMs: Long): String {
        val cipher = Cipher.getInstance("RSA/ECB/OAEPWithSHA-256AndMGF1Padding")
        val oaepSpec = OAEPParameterSpec(
            "SHA-256",
            "MGF1",
            MGF1ParameterSpec.SHA256,
            PSource.PSpecified.DEFAULT,
        )
        cipher.init(Cipher.ENCRYPT_MODE, publicKey, oaepSpec)
        val encrypted = cipher.doFinal("refresh_$timestampMs".toByteArray(StandardCharsets.UTF_8))
        return buildString(encrypted.size * 2) {
            for (b in encrypted) {
                append(HEX_CHARS[(b.toInt() shr 4) and 0xF])
                append(HEX_CHARS[b.toInt() and 0xF])
            }
        }
    }
}

object BiliCookieUtils {
    private val REFRESH_CSRF_RE = Regex("""<div\s+id="1-name"\s*>([^<]+)</div>""")
    private val RANDOM_ALNUM = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789"

    fun parseMap(cookieHeader: String?): LinkedHashMap<String, String> {
        val map = LinkedHashMap<String, String>()
        if (cookieHeader.isNullOrBlank()) return map
        for (part in cookieHeader.split(';')) {
            val eq = part.indexOf('=')
            if (eq <= 0) continue
            val key = part.substring(0, eq).trim()
            val value = part.substring(eq + 1).trim()
            if (key.isNotEmpty() && value.isNotEmpty()) {
                map[key] = value
            }
        }
        return map
    }

    fun formatMap(map: Map<String, String>): String =
        map.entries.joinToString("; ") { "${it.key}=${it.value}" }

    fun getCookieValue(cookieHeader: String?, name: String): String? =
        parseMap(cookieHeader)[name]

    fun extractSetCookies(headers: List<String>): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        for (line in headers) {
            val firstPair = line.substringBefore(';')
            val eq = firstPair.indexOf('=')
            if (eq <= 0) continue
            val key = firstPair.substring(0, eq).trim()
            val value = firstPair.substring(eq + 1).trim()
            if (key.isNotEmpty() && value.isNotEmpty()) {
                out[key] = value
            }
        }
        return out
    }

    /** Merges updates on top of [base], letting [updates] override matching keys. */
    fun mergeCookies(base: String?, updates: Map<String, String>): String {
        val merged = parseMap(base)
        for ((k, v) in updates) {
            if (k.isNotBlank() && v.isNotBlank()) merged[k] = v
        }
        return formatMap(merged)
    }

    /** Fills missing keys from [defaults] without overriding any existing key in [base]. */
    fun fillMissingCookies(base: String?, defaults: Map<String, String>): String {
        val merged = parseMap(base)
        for ((k, v) in defaults) {
            if (k.isNotBlank() && v.isNotBlank() && !merged.containsKey(k)) {
                merged[k] = v
            }
        }
        return formatMap(merged)
    }

    fun extractCookiesFromRedirectUrl(url: String?): Map<String, String> {
        val parsed = url?.toHttpUrlOrNull() ?: return emptyMap()
        val allowed = setOf("DedeUserID", "DedeUserID__ckMd5", "SESSDATA", "bili_jct", "sid")
        val out = LinkedHashMap<String, String>()
        for (name in allowed) {
            val value = parsed.queryParameter(name)
            if (!value.isNullOrBlank()) out[name] = value
        }
        return out
    }

    fun extractRefreshCsrf(html: String): String? =
        REFRESH_CSRF_RE.find(html)?.groupValues?.get(1)?.trim()?.takeIf { it.isNotEmpty() }

    /** Builds a random Base64 string matching PiliPlus's `dm_img_str`/`dm_cover_img_str` anti-risk params. */
    fun randomBase64Param(minLen: Int, maxLen: Int): String {
        val len = (minLen..maxLen).random()
        val raw = buildString(len) {
            repeat(len) { append(RANDOM_ALNUM.random()) }
        }
        return Base64.getEncoder().withoutPadding()
            .encodeToString(raw.toByteArray(StandardCharsets.UTF_8))
    }
}

/**
 * Handles Bilibili Web QR-code login (no WebView required), `buvid3`/`buvid4` SPI bootstrap,
 * and the official 4-step Web Cookie auto-refresh protocol.
 */
class BiliAuthClient(
    private val httpClient: OkHttpClient,
    private val json: Json = CoreJson.Default,
    private val passportBaseUrl: String = "https://passport.bilibili.com",
    private val webBaseUrl: String = "https://www.bilibili.com",
    private val apiBaseUrl: String = "https://api.bilibili.com",
) {
    suspend fun generateWebQrCode(userAgent: String): Result<BiliQrLoginSession> = withContext(Dispatchers.IO) {
        cancellableRunCatching {
            val req = Request.Builder()
                .url("$passportBaseUrl/x/passport-login/web/qrcode/generate")
                .header("User-Agent", userAgent)
                .header("Referer", "$webBaseUrl/")
                .header("Origin", webBaseUrl)
                .header("Accept", "application/json, text/plain, */*")
                .get()
                .build()
            val root = executeJson(req)
            val code = root.int("code") ?: -1
            if (code != 0) {
                throw BiliApiException(code, message = root.str("message") ?: "获取登录二维码失败 (code=$code)")
            }
            val data = root.asObjectOrNull("data")
                ?: throw BiliApiException(null, message = "二维码响应缺少 data 字段")
            val url = data.str("url")?.takeIf { it.isNotBlank() }
                ?: throw BiliApiException(null, message = "二维码响应缺少 url")
            val key = data.str("qrcode_key")?.takeIf { it.isNotBlank() }
                ?: throw BiliApiException(null, message = "二维码响应缺少 qrcode_key")
            BiliQrLoginSession(url = url, qrcodeKey = key)
        }
    }

    suspend fun pollWebQrCode(qrcodeKey: String, userAgent: String): BiliQrPollResult = withContext(Dispatchers.IO) {
        cancellableRunCatching {
            val encodedKey = BiliWbiSigner.urlEncode(qrcodeKey)
            val req = Request.Builder()
                .url("$passportBaseUrl/x/passport-login/web/qrcode/poll?qrcode_key=$encodedKey")
                .header("User-Agent", userAgent)
                .header("Referer", "$webBaseUrl/")
                .header("Origin", webBaseUrl)
                .header("Accept", "application/json, text/plain, */*")
                .get()
                .build()
            val (root, setCookieHeaders) = executeJsonWithCookies(req)
            val topCode = root.int("code") ?: -1
            if (topCode != 0) {
                return@cancellableRunCatching BiliQrPollResult.Error(root.str("message") ?: "轮询二维码状态失败 (code=$topCode)")
            }
            val data = root.asObjectOrNull("data")
                ?: return@cancellableRunCatching BiliQrPollResult.Error("轮询响应缺少 data 字段")
            when (val status = data.int("code") ?: -1) {
                86101 -> BiliQrPollResult.Waiting
                86090 -> BiliQrPollResult.ScannedPendingConfirm
                86038 -> BiliQrPollResult.Expired
                0 -> {
                    val cookieMap = LinkedHashMap<String, String>()
                    // Fallback from data.url query params first, then override with Set-Cookie headers.
                    cookieMap.putAll(BiliCookieUtils.extractCookiesFromRedirectUrl(data.str("url")))
                    cookieMap.putAll(BiliCookieUtils.extractSetCookies(setCookieHeaders))
                    val mergedCookie = BiliCookieUtils.formatMap(cookieMap)
                    if (!mergedCookie.contains("SESSDATA=")) {
                        return@cancellableRunCatching BiliQrPollResult.Error("扫码成功但未获取到 SESSDATA，请重试")
                    }
                    val refreshToken = data.str("refresh_token")?.takeIf { it.isNotBlank() }
                    val now = System.currentTimeMillis()
                    BiliQrPollResult.Success(
                        BiliCredential(
                            cookie = mergedCookie,
                            refreshToken = refreshToken,
                            lastRefreshCheckAt = now,
                            updatedAt = now,
                        )
                    )
                }
                else -> BiliQrPollResult.Error(data.str("message")?.takeIf { it.isNotBlank() } ?: "扫码登录状态异常 (code=$status)")
            }
        }.getOrElse { err ->
            BiliQrPollResult.Error(err.message ?: "轮询二维码失败")
        }
    }

    suspend fun fetchBuvidCookies(userAgent: String): Result<BiliBuvidCookies> = withContext(Dispatchers.IO) {
        cancellableRunCatching {
            val req = Request.Builder()
                .url("$apiBaseUrl/x/frontend/finger/spi")
                .header("User-Agent", userAgent)
                .header("Referer", "$webBaseUrl/")
                .header("Accept", "application/json, text/plain, */*")
                .get()
                .build()
            val root = executeJson(req)
            if ((root.int("code") ?: -1) != 0) {
                throw BiliApiException(root.int("code"), message = root.str("message") ?: "获取 buvid 失败")
            }
            val data = root.asObjectOrNull("data")
                ?: throw BiliApiException(null, message = "spi 响应缺少 data")
            val b3 = data.str("b_3").orEmpty()
            val b4 = data.str("b_4").orEmpty()
            val bNut = (System.currentTimeMillis() / 1000L).toString()
            BiliBuvidCookies(buvid3 = b3, buvid4 = b4, bNut = bNut, fetchedAtMs = System.currentTimeMillis())
        }
    }

    suspend fun checkCookieInfo(cookie: String, userAgent: String): Result<BiliCookieInfo> = withContext(Dispatchers.IO) {
        cancellableRunCatching {
            val csrf = BiliCookieUtils.getCookieValue(cookie, "bili_jct").orEmpty()
            val query = if (csrf.isNotBlank()) "?csrf=${BiliWbiSigner.urlEncode(csrf)}" else ""
            val req = Request.Builder()
                .url("$passportBaseUrl/x/passport-login/web/cookie/info$query")
                .header("User-Agent", userAgent)
                .header("Referer", "$webBaseUrl/")
                .header("Cookie", cookie)
                .header("Accept", "application/json, text/plain, */*")
                .get()
                .build()
            val root = executeJson(req)
            val code = root.int("code") ?: -1
            if (code == -101) {
                throw BiliApiException(-101, requiresLoginHint = true, message = "登录态已失效 (-101)")
            }
            if (code != 0) {
                throw BiliApiException(code, message = root.str("message") ?: "检查 Cookie 状态失败 (code=$code)")
            }
            val data = root.asObjectOrNull("data")
                ?: throw BiliApiException(null, message = "cookie/info 响应缺少 data")
            BiliCookieInfo(
                needRefresh = data.bool("refresh") == true,
                timestamp = data.long("timestamp") ?: System.currentTimeMillis(),
            )
        }
    }

    suspend fun refreshCookie(
        credential: BiliCredential,
        userAgent: String,
    ): BiliCookieRefreshOutcome = withContext(Dispatchers.IO) {
        val info = checkCookieInfo(credential.cookie, userAgent).getOrElse { err ->
            return@withContext if (err is BiliApiException && err.apiCode == -101) {
                BiliCookieRefreshOutcome.AuthExpired
            } else {
                BiliCookieRefreshOutcome.Failed(err.message ?: "检查 Cookie 状态失败")
            }
        }
        if (!info.needRefresh) {
            return@withContext BiliCookieRefreshOutcome.NotNeeded
        }
        val oldRefreshToken = credential.refreshToken?.takeIf { it.isNotBlank() }
            ?: return@withContext BiliCookieRefreshOutcome.SkippedNoRefreshToken
        val oldCsrf = BiliCookieUtils.getCookieValue(credential.cookie, "bili_jct")
            ?: return@withContext BiliCookieRefreshOutcome.Failed("Cookie 缺少 bili_jct，无法刷新")

        val refreshCsrf = cancellableRunCatching {
            val correspondPath = BiliCorrespondPath.encrypt(info.timestamp)
            val req = Request.Builder()
                .url("$webBaseUrl/correspond/1/$correspondPath")
                .header("User-Agent", userAgent)
                .header("Referer", "$webBaseUrl/")
                .header("Cookie", credential.cookie)
                .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                .get()
                .build()
            val html = ProtocolJson.executeCancellable(httpClient.newCall(req)) { resp ->
                if (!resp.isSuccessful) throw BiliApiException(resp.code, message = "获取 refresh_csrf HTTP ${resp.code}")
                resp.body.string()
            }
            BiliCookieUtils.extractRefreshCsrf(html)
                ?: throw BiliApiException(null, message = "未能从 correspond 页面解析出 refresh_csrf")
        }.getOrElse { err ->
            return@withContext BiliCookieRefreshOutcome.Failed(err.message ?: "获取 refresh_csrf 失败")
        }

        val (newCookie, newRefreshToken) = cancellableRunCatching {
            val form = FormBody.Builder()
                .add("csrf", oldCsrf)
                .add("refresh_csrf", refreshCsrf)
                .add("source", "main_web")
                .add("refresh_token", oldRefreshToken)
                .build()
            val req = Request.Builder()
                .url("$passportBaseUrl/x/passport-login/web/cookie/refresh")
                .header("User-Agent", userAgent)
                .header("Referer", "$webBaseUrl/")
                .header("Origin", webBaseUrl)
                .header("Cookie", credential.cookie)
                .header("Accept", "application/json, text/plain, */*")
                .post(form)
                .build()
            val (root, setCookies) = executeJsonWithCookies(req)
            val code = root.int("code") ?: -1
            if (code == -101) throw BiliApiException(-101, requiresLoginHint = true, message = "登录态已失效 (-101)")
            if (code != 0) throw BiliApiException(code, message = root.str("message") ?: "刷新 Cookie 失败 (code=$code)")
            val nextRefreshToken = root.asObjectOrNull("data")?.str("refresh_token")?.takeIf { it.isNotBlank() }
                ?: throw BiliApiException(null, message = "刷新响应缺少新的 refresh_token")
            val cookieUpdates = BiliCookieUtils.extractSetCookies(setCookies)
            val merged = BiliCookieUtils.mergeCookies(credential.cookie, cookieUpdates)
            if (cookieUpdates.isEmpty() || !merged.contains("SESSDATA=")) {
                throw BiliApiException(null, message = "刷新响应未返回有效的 Set-Cookie")
            }
            merged to nextRefreshToken
        }.getOrElse { err ->
            return@withContext if (err is BiliApiException && err.apiCode == -101) {
                BiliCookieRefreshOutcome.AuthExpired
            } else {
                BiliCookieRefreshOutcome.Failed(err.message ?: "刷新 Cookie 失败")
            }
        }

        // Confirm refresh with the NEW cookie/csrf and the OLD refresh_token to invalidate the old token.
        try {
            val newCsrf = BiliCookieUtils.getCookieValue(newCookie, "bili_jct") ?: oldCsrf
            val confirmForm = FormBody.Builder()
                .add("csrf", newCsrf)
                .add("refresh_token", oldRefreshToken)
                .build()
            val confirmReq = Request.Builder()
                .url("$passportBaseUrl/x/passport-login/web/confirm/refresh")
                .header("User-Agent", userAgent)
                .header("Referer", "$webBaseUrl/")
                .header("Origin", webBaseUrl)
                .header("Cookie", newCookie)
                .header("Accept", "application/json, text/plain, */*")
                .post(confirmForm)
                .build()
            executeJson(confirmReq)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // New cookie/refresh_token are already obtained; keep them even if confirm transiently fails.
        }

        val now = System.currentTimeMillis()
        BiliCookieRefreshOutcome.Refreshed(
            BiliCredential(
                cookie = newCookie,
                refreshToken = newRefreshToken,
                lastRefreshCheckAt = now,
                updatedAt = now,
            )
        )
    }

    private suspend fun executeJson(request: Request): JsonObject = executeJsonWithCookies(request).first

    private suspend fun executeJsonWithCookies(request: Request): Pair<JsonObject, List<String>> =
        ProtocolJson.executeCancellable(httpClient.newCall(request)) { resp ->
            val body = resp.body.string()
            if (!resp.isSuccessful) {
                throw BiliApiException(resp.code, message = "B 站接口 HTTP ${resp.code}")
            }
            val parsed = json.parseToJsonElement(body) as? JsonObject
                ?: throw BiliApiException(null, message = "B 站接口返回了非 JSON 内容")
            parsed to resp.headers("Set-Cookie")
        }
}
