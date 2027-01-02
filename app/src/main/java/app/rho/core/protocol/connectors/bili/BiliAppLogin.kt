package app.rho.core.protocol.connectors.bili

import app.rho.core.model.CoreJson
import app.rho.core.model.asArrayOrNull
import app.rho.core.model.asObjectOrNull
import app.rho.core.model.bool
import app.rho.core.model.int
import app.rho.core.model.str
import app.rho.core.protocol.llm.ProtocolJson.cancellableRunCatching
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.nio.charset.StandardCharsets
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import java.util.Calendar
import java.util.TimeZone
import javax.crypto.Cipher
import app.rho.core.protocol.llm.ProtocolJson
data class BiliWebKey(
    val hash: String,
    val key: String,
)

data class BiliGeetestChallenge(
    val gt: String,
    val challenge: String,
    val recaptchaToken: String,
)

data class BiliGeetestResult(
    val challenge: String,
    val validate: String,
    val seccode: String,
    val recaptchaToken: String,
)

data class BiliRiskVerifySession(
    val tmpToken: String,
    val requestId: String,
    val source: String,
    val refererUrl: String,
    val hideTel: String,
    val hideMail: String,
    val telVerifySupported: Boolean,
)

sealed interface BiliPasswordLoginOutcome {
    data class Success(val credential: BiliCredential) : BiliPasswordLoginOutcome
    data class NeedCaptcha(val challenge: BiliGeetestChallenge) : BiliPasswordLoginOutcome
    data class NeedRiskVerify(val session: BiliRiskVerifySession) : BiliPasswordLoginOutcome
    data class Error(val message: String) : BiliPasswordLoginOutcome
}

sealed interface BiliSendSmsOutcome {
    data class Sent(val captchaKey: String) : BiliSendSmsOutcome
    data class NeedCaptcha(val challenge: BiliGeetestChallenge) : BiliSendSmsOutcome
    data class Error(val message: String) : BiliSendSmsOutcome
}

sealed interface BiliSmsLoginOutcome {
    data class Success(val credential: BiliCredential) : BiliSmsLoginOutcome
    data class Error(val message: String) : BiliSmsLoginOutcome
}

/**
 * Signs Bilibili Android HD App API form/query payloads (matching PiliPlus `AppSign.appSign`).
 */
object BiliAppSigner {
    const val APP_KEY: String = "dfca71928277209b"
    const val APP_SEC: String = "b5475a8825547a4fc26c7d518eaaa02e"
    const val APP_USER_AGENT: String =
        "Mozilla/5.0 BiliDroid/2.0.1 (bbcallen@gmail.com) os/android model/android_hd " +
            "mobi_app/android_hd build/2001100 channel/master innerVer/2001100 osVer/15 network/2"
    const val APP_STATISTICS: String =
        """{"appId":5,"platform":3,"version":"2.0.1","abtest":""}"""
    const val APP_TRACE_ID: String =
        "11111111111111111111111111111111:1111111111111111:0:0"

    private val HEX_LOWER = "0123456789abcdef".toCharArray()
    private val HEX_UPPER = "0123456789ABCDEF".toCharArray()

    fun sign(
        params: MutableMap<String, String>,
        appKey: String = APP_KEY,
        appSec: String = APP_SEC,
        timestampSeconds: Long = System.currentTimeMillis() / 1000L,
    ): String {
        params["appkey"] = appKey
        params["ts"] = timestampSeconds.toString()
        val query = params.entries
            .sortedBy { it.key }
            .joinToString("&") { (k, v) ->
                "${encodeUriComponent(k)}=${encodeUriComponent(v)}"
            }
        val signature = md5Hex((query + appSec).toByteArray(StandardCharsets.UTF_8))
        params["sign"] = signature
        return signature
    }

    /** Encodes a string following JS/Dart `Uri.encodeComponent` (RFC 2396 unreserved + `!~*'()`). */
    fun encodeUriComponent(value: String): String {
        val bytes = value.toByteArray(StandardCharsets.UTF_8)
        val out = StringBuilder(bytes.size)
        for (b in bytes) {
            val c = b.toInt() and 0xFF
            if (isUnescapedUriComponentChar(c)) {
                out.append(c.toChar())
            } else {
                out.append('%')
                out.append(HEX_UPPER[(c shr 4) and 0xF])
                out.append(HEX_UPPER[c and 0xF])
            }
        }
        return out.toString()
    }

    fun encodeFormBody(params: Map<String, String>): String =
        params.entries.joinToString("&") { (k, v) ->
            "${encodeUriComponent(k)}=${encodeUriComponent(v)}"
        }

    fun md5Hex(bytes: ByteArray, uppercase: Boolean = false): String {
        val digest = MessageDigest.getInstance("MD5").digest(bytes)
        val chars = if (uppercase) HEX_UPPER else HEX_LOWER
        return buildString(digest.size * 2) {
            for (b in digest) {
                val i = b.toInt() and 0xFF
                append(chars[(i shr 4) and 0xF])
                append(chars[i and 0xF])
            }
        }
    }

    private fun isUnescapedUriComponentChar(c: Int): Boolean =
        (c in 'A'.code..'Z'.code) ||
            (c in 'a'.code..'z'.code) ||
            (c in '0'.code..'9'.code) ||
            c == '-'.code || c == '_'.code || c == '.'.code ||
            c == '!'.code || c == '~'.code || c == '*'.code ||
            c == '\''.code || c == '('.code || c == ')'.code
}

object BiliAppDeviceIds {
    private val random = SecureRandom()
    private const val ALNUM = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789"

    fun generateBuvid(): String {
        val bytes = ByteArray(16).also { random.nextBytes(it) }
        val md5 = BiliAppSigner.md5Hex(bytes, uppercase = true)
        return "XY${md5[2]}${md5[12]}${md5[22]}$md5"
    }

    fun generateDeviceId(): String {
        val cal = Calendar.getInstance(TimeZone.getDefault())
        val year = cal.get(Calendar.YEAR)
        val bytes = ByteArray(31)
        val prefix = ByteArray(16).also { random.nextBytes(it) }
        val suffix = ByteArray(8).also { random.nextBytes(it) }
        System.arraycopy(prefix, 0, bytes, 0, 16)
        bytes[16] = decToBcd(year / 100)
        bytes[17] = decToBcd(year % 100)
        bytes[18] = decToBcd(cal.get(Calendar.MONTH) + 1)
        bytes[19] = decToBcd(cal.get(Calendar.DAY_OF_MONTH))
        bytes[20] = decToBcd(cal.get(Calendar.HOUR_OF_DAY))
        bytes[21] = decToBcd(cal.get(Calendar.MINUTE))
        bytes[22] = decToBcd(cal.get(Calendar.SECOND))
        System.arraycopy(suffix, 0, bytes, 23, 8)
        var sum = 0
        for (b in bytes) sum += (b.toInt() and 0xFF)
        val check = "%02x".format(sum and 0xFF)
        return BiliAppSigner.md5Hex(bytes) + check
    }

    fun randomAlnum(length: Int): String = buildString(length) {
        repeat(length) { append(ALNUM[random.nextInt(ALNUM.length)]) }
    }

    private fun decToBcd(dec: Int): Byte {
        val clamped = dec.coerceIn(0, 99)
        return (((clamped / 10) shl 4) or (clamped % 10)).toByte()
    }
}

object BiliRsaCrypto {
    fun encryptPkcs1Base64(publicKeyPem: String, plaintext: String): String {
        val stripped = publicKeyPem
            .replace("-----BEGIN PUBLIC KEY-----", "")
            .replace("-----END PUBLIC KEY-----", "")
            .replace("\\s+".toRegex(), "")
        val keyBytes = Base64.getDecoder().decode(stripped)
        val pubKey = KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(keyBytes))
        val cipher = Cipher.getInstance("RSA/ECB/PKCS1Padding")
        cipher.init(Cipher.ENCRYPT_MODE, pubKey)
        val encrypted = cipher.doFinal(plaintext.toByteArray(StandardCharsets.UTF_8))
        return Base64.getEncoder().encodeToString(encrypted)
    }
}

/**
 * Implements Bilibili Android HD App login flows modeled after PiliPlus:
 * - Password login (with RSA encryption, Geetest human verification, and safeCenter SMS risk verification)
 * - Phone SMS login (with country dial prefix and Geetest human verification)
 */
class BiliAppLoginClient(
    private val httpClient: OkHttpClient,
    private val json: Json = CoreJson.Default,
    private val passportBaseUrl: String = "https://passport.bilibili.com",
    private val clockEpochMs: () -> Long = { System.currentTimeMillis() },
    private val buvid: String = BiliAppDeviceIds.generateBuvid(),
    private val deviceId: String = BiliAppDeviceIds.generateDeviceId(),
) {
    suspend fun getWebKey(): Result<BiliWebKey> = withContext(Dispatchers.IO) {
        cancellableRunCatching {
            val req = Request.Builder()
                .url("$passportBaseUrl/x/passport-login/web/key")
                .header("User-Agent", BiliAppSigner.APP_USER_AGENT)
                .header("Accept", "application/json, text/plain, */*")
                .get()
                .build()
            val root = executeJson(req)
            val code = root.int("code") ?: -1
            if (code != 0) {
                throw BiliApiException(code, message = root.str("message") ?: "获取加密密钥失败 (code=$code)")
            }
            val data = root.asObjectOrNull("data")
                ?: throw BiliApiException(null, message = "密钥响应缺少 data")
            val hash = data.str("hash")?.takeIf { it.isNotBlank() }
                ?: throw BiliApiException(null, message = "密钥响应缺少 hash")
            val key = data.str("key")?.takeIf { it.isNotBlank() }
                ?: throw BiliApiException(null, message = "密钥响应缺少 key")
            BiliWebKey(hash = hash, key = key)
        }
    }

    suspend fun loginByPassword(
        username: String,
        password: String,
        captcha: BiliGeetestResult? = null,
    ): BiliPasswordLoginOutcome = withContext(Dispatchers.IO) {
        val cleanedUser = username.trim()
        if (cleanedUser.isEmpty() || password.isEmpty()) {
            return@withContext BiliPasswordLoginOutcome.Error("账号和密码不能为空")
        }
        val webKey = getWebKey().getOrElse { err ->
            return@withContext BiliPasswordLoginOutcome.Error(err.message ?: "获取加密密钥失败")
        }
        val encryptedPwd = cancellableRunCatching {
            BiliRsaCrypto.encryptPkcs1Base64(webKey.key, webKey.hash + password)
        }.getOrElse { err ->
            return@withContext BiliPasswordLoginOutcome.Error("密码加密失败：${err.message}")
        }
        val dt = cancellableRunCatching {
            BiliAppSigner.encodeUriComponent(
                BiliRsaCrypto.encryptPkcs1Base64(webKey.key, BiliAppDeviceIds.randomAlnum(16)),
            )
        }.getOrElse { err ->
            return@withContext BiliPasswordLoginOutcome.Error("设备参数加密失败：${err.message}")
        }

        val data = LinkedHashMap<String, String>().apply {
            put("bili_local_id", deviceId)
            put("build", "2001100")
            put("buvid", buvid)
            put("c_locale", "zh_CN")
            put("channel", "master")
            put("device", "phone")
            put("device_id", deviceId)
            put("device_name", "vivo")
            put("device_platform", "Android14vivo")
            put("disable_rcmd", "0")
            put("dt", dt)
            put("from_pv", "main.homepage.avatar-nologin.all.click")
            put("from_url", BiliAppSigner.encodeUriComponent("bilibili://pegasus/promo"))
            if (captcha != null) {
                put("gee_challenge", captcha.challenge)
                put("gee_seccode", captcha.seccode)
                put("gee_validate", captcha.validate)
                put("recaptcha_token", captcha.recaptchaToken)
            }
            put("local_id", buvid)
            put("mobi_app", "android_hd")
            put("password", encryptedPwd)
            put("permission", "ALL")
            put("platform", "android")
            put("s_locale", "zh_CN")
            put("statistics", BiliAppSigner.APP_STATISTICS)
            put("username", cleanedUser)
        }
        BiliAppSigner.sign(data, timestampSeconds = clockEpochMs() / 1000L)

        val root = cancellableRunCatching {
            postAppForm("$passportBaseUrl/x/passport-login/oauth2/login", data)
        }.getOrElse { err ->
            return@withContext BiliPasswordLoginOutcome.Error(err.message ?: "登录请求失败")
        }

        val code = root.int("code") ?: -1
        val msg = root.str("message").orEmpty()
        val payload = root.asObjectOrNull("data")
        if (code == 0) {
            if (payload == null) {
                return@withContext BiliPasswordLoginOutcome.Error("登录异常，接口未返回数据：$msg")
            }
            if (payload.int("status") == 2) {
                val riskUrl = payload.str("url").orEmpty()
                val parsed = riskUrl.toHttpUrlOrNull()
                val tmpToken = parsed?.queryParameter("tmp_token").orEmpty()
                val requestId = parsed?.queryParameter("request_id").orEmpty()
                val source = parsed?.queryParameter("source").orEmpty().ifBlank { "risk" }
                if (tmpToken.isBlank()) {
                    return@withContext BiliPasswordLoginOutcome.Error(
                        payload.str("message")?.takeIf { it.isNotBlank() }
                            ?: "本次登录环境存在风险，请尝试短信或扫码登录",
                    )
                }
                val info = fetchSafeCenterInfo(tmpToken).getOrElse { err ->
                    return@withContext BiliPasswordLoginOutcome.Error(
                        "获取风控验证信息失败，请尝试短信或扫码登录（${err.message}）",
                    )
                }
                if (!info.telVerifySupported) {
                    return@withContext BiliPasswordLoginOutcome.Error("当前账号不支持手机号风控验证，请尝试短信或扫码登录")
                }
                return@withContext BiliPasswordLoginOutcome.NeedRiskVerify(
                    BiliRiskVerifySession(
                        tmpToken = tmpToken,
                        requestId = requestId,
                        source = source,
                        refererUrl = riskUrl,
                        hideTel = info.hideTel,
                        hideMail = info.hideMail,
                        telVerifySupported = info.telVerifySupported,
                    ),
                )
            }
            val credential = extractCredentialFromAppPayload(payload)
                ?: return@withContext BiliPasswordLoginOutcome.Error(
                    "登录异常，未返回有效身份信息，可能触发风控，请尝试短信或扫码登录",
                )
            return@withContext BiliPasswordLoginOutcome.Success(credential)
        }

        if (code == -105) {
            val challenge = parseGeetestFromUrl(payload?.str("url"))
                ?: return@withContext BiliPasswordLoginOutcome.Error("需要人机验证，但未返回有效的极验参数，请重试")
            return@withContext BiliPasswordLoginOutcome.NeedCaptcha(challenge)
        }

        BiliPasswordLoginOutcome.Error(msg.ifBlank { "登录失败 (code=$code)" })
    }

    suspend fun sendSmsCode(
        cid: Int,
        tel: String,
        captcha: BiliGeetestResult? = null,
    ): BiliSendSmsOutcome = withContext(Dispatchers.IO) {
        val cleanedTel = tel.trim()
        if (cleanedTel.isEmpty()) {
            return@withContext BiliSendSmsOutcome.Error("手机号不能为空")
        }
        val nowMs = clockEpochMs()
        val loginSessionId = BiliAppSigner.md5Hex(
            (buvid + nowMs.toString()).toByteArray(StandardCharsets.UTF_8),
        )
        val data = LinkedHashMap<String, String>().apply {
            put("build", "2001100")
            put("buvid", buvid)
            put("c_locale", "zh_CN")
            put("channel", "master")
            put("cid", cid.toString())
            put("disable_rcmd", "0")
            if (captcha != null) {
                put("gee_challenge", captcha.challenge)
                put("gee_seccode", captcha.seccode)
                put("gee_validate", captcha.validate)
                put("recaptcha_token", captcha.recaptchaToken)
            }
            put("local_id", buvid)
            put("login_session_id", loginSessionId)
            put("mobi_app", "android_hd")
            put("platform", "android")
            put("s_locale", "zh_CN")
            put("statistics", BiliAppSigner.APP_STATISTICS)
            put("tel", cleanedTel)
        }
        BiliAppSigner.sign(data, timestampSeconds = nowMs / 1000L)

        val root = cancellableRunCatching {
            postAppForm("$passportBaseUrl/x/passport-login/sms/send", data)
        }.getOrElse { err ->
            return@withContext BiliSendSmsOutcome.Error(err.message ?: "发送验证码失败")
        }

        val code = root.int("code") ?: -1
        val msg = root.str("message").orEmpty()
        val payload = root.asObjectOrNull("data")
        val recaptchaUrl = payload?.str("recaptcha_url").orEmpty()

        if (code == 0 && recaptchaUrl.isEmpty()) {
            val captchaKey = payload?.str("captcha_key")?.takeIf { it.isNotBlank() }
                ?: return@withContext BiliSendSmsOutcome.Error("发送成功但未返回 captcha_key，请重试")
            return@withContext BiliSendSmsOutcome.Sent(captchaKey)
        }

        if (code == 0 || code == -105) {
            val fromUrl = parseGeetestFromUrl(recaptchaUrl)
            val challenge = fromUrl ?: preCapture().getOrElse { err ->
                return@withContext BiliSendSmsOutcome.Error(
                    "获取人机验证参数失败，请尝试其他登录方式（${err.message}）",
                )
            }
            return@withContext BiliSendSmsOutcome.NeedCaptcha(challenge)
        }

        BiliSendSmsOutcome.Error(msg.ifBlank { "发送短信验证码失败 (code=$code)" })
    }

    suspend fun loginBySms(
        cid: Int,
        tel: String,
        smsCode: String,
        captchaKey: String,
    ): BiliSmsLoginOutcome = withContext(Dispatchers.IO) {
        val cleanedTel = tel.trim()
        val cleanedCode = smsCode.trim()
        if (cleanedTel.isEmpty() || cleanedCode.isEmpty() || captchaKey.isBlank()) {
            return@withContext BiliSmsLoginOutcome.Error("请填写手机号并先获取短信验证码")
        }
        val webKey = getWebKey().getOrElse { err ->
            return@withContext BiliSmsLoginOutcome.Error(err.message ?: "获取加密密钥失败")
        }
        val dt = cancellableRunCatching {
            BiliAppSigner.encodeUriComponent(
                BiliRsaCrypto.encryptPkcs1Base64(webKey.key, BiliAppDeviceIds.randomAlnum(16)),
            )
        }.getOrElse { err ->
            return@withContext BiliSmsLoginOutcome.Error("设备参数加密失败：${err.message}")
        }

        val data = LinkedHashMap<String, String>().apply {
            put("bili_local_id", deviceId)
            put("build", "2001100")
            put("buvid", buvid)
            put("c_locale", "zh_CN")
            put("captcha_key", captchaKey)
            put("channel", "master")
            put("cid", cid.toString())
            put("code", cleanedCode)
            put("device", "phone")
            put("device_id", deviceId)
            put("device_name", "vivo")
            put("device_platform", "Android14vivo")
            put("disable_rcmd", "0")
            put("dt", dt)
            put("from_pv", "main.my-information.my-login.0.click")
            put("from_url", BiliAppSigner.encodeUriComponent("bilibili://user_center/mine"))
            put("local_id", buvid)
            put("mobi_app", "android_hd")
            put("platform", "android")
            put("s_locale", "zh_CN")
            put("statistics", BiliAppSigner.APP_STATISTICS)
            put("tel", cleanedTel)
        }
        BiliAppSigner.sign(data, timestampSeconds = clockEpochMs() / 1000L)

        val root = cancellableRunCatching {
            postAppForm("$passportBaseUrl/x/passport-login/login/sms", data)
        }.getOrElse { err ->
            return@withContext BiliSmsLoginOutcome.Error(err.message ?: "短信登录请求失败")
        }

        val code = root.int("code") ?: -1
        if (code != 0) {
            return@withContext BiliSmsLoginOutcome.Error(root.str("message")?.ifBlank { null } ?: "短信登录失败 (code=$code)")
        }
        val payload = root.asObjectOrNull("data")
            ?: return@withContext BiliSmsLoginOutcome.Error("短信登录响应缺少 data")
        val credential = extractCredentialFromAppPayload(payload)
            ?: return@withContext BiliSmsLoginOutcome.Error("短信登录未返回有效凭证，请重试")
        BiliSmsLoginOutcome.Success(credential)
    }

    suspend fun preCapture(): Result<BiliGeetestChallenge> = withContext(Dispatchers.IO) {
        cancellableRunCatching {
            val req = Request.Builder()
                .url("$passportBaseUrl/x/safecenter/captcha/pre")
                .header("User-Agent", BiliAppSigner.APP_USER_AGENT)
                .header("Accept", "application/json, text/plain, */*")
                .post("".toRequestBody(FORM_MEDIA_TYPE))
                .build()
            val root = executeJson(req)
            val code = root.int("code") ?: -1
            if (code != 0) {
                throw BiliApiException(code, message = root.str("message") ?: "获取风控人机验证失败 (code=$code)")
            }
            val data = root.asObjectOrNull("data")
                ?: throw BiliApiException(null, message = "风控人机验证响应缺少 data")
            val gt = data.str("gee_gt")?.takeIf { it.isNotBlank() }
                ?: throw BiliApiException(null, message = "风控人机验证缺少 gee_gt")
            val challenge = data.str("gee_challenge")?.takeIf { it.isNotBlank() }
                ?: throw BiliApiException(null, message = "风控人机验证缺少 gee_challenge")
            val token = data.str("recaptcha_token")?.takeIf { it.isNotBlank() }
                ?: throw BiliApiException(null, message = "风控人机验证缺少 recaptcha_token")
            BiliGeetestChallenge(gt = gt, challenge = challenge, recaptchaToken = token)
        }
    }

    suspend fun sendRiskSmsCode(
        session: BiliRiskVerifySession,
        captcha: BiliGeetestResult,
    ): Result<String> = withContext(Dispatchers.IO) {
        cancellableRunCatching {
            val data = LinkedHashMap<String, String>().apply {
                put("disable_rcmd", "0")
                put("sms_type", "loginTelCheck")
                put("tmp_code", session.tmpToken)
                put("gee_challenge", captcha.challenge)
                put("gee_seccode", captcha.seccode)
                put("gee_validate", captcha.validate)
                put("recaptcha_token", captcha.recaptchaToken)
            }
            BiliAppSigner.sign(data, timestampSeconds = clockEpochMs() / 1000L)
            val root = postForm(
                url = "$passportBaseUrl/x/safecenter/common/sms/send",
                params = data,
                extraHeaders = mapOf("Referer" to session.refererUrl),
            )
            val code = root.int("code") ?: -1
            if (code != 0) {
                throw BiliApiException(code, message = root.str("message") ?: "发送风控短信验证码失败 (code=$code)")
            }
            root.asObjectOrNull("data")?.str("captcha_key")?.takeIf { it.isNotBlank() }
                ?: throw BiliApiException(null, message = "未返回风控短信 captcha_key")
        }
    }

    suspend fun verifyRiskSmsAndLogin(
        session: BiliRiskVerifySession,
        smsCode: String,
        captchaKey: String,
    ): Result<BiliCredential> = withContext(Dispatchers.IO) {
        cancellableRunCatching {
            require(smsCode.isNotBlank()) { "请输入短信验证码" }
            require(captchaKey.isNotBlank()) { "请先发送短信验证码" }

            val verifyParams = LinkedHashMap<String, String>().apply {
                put("type", "loginTelCheck")
                put("code", smsCode.trim())
                put("tmp_code", session.tmpToken)
                put("request_id", session.requestId)
                put("source", session.source)
                put("captcha_key", captchaKey)
            }
            BiliAppSigner.sign(verifyParams, timestampSeconds = clockEpochMs() / 1000L)
            val verifyRoot = postForm(
                url = "$passportBaseUrl/x/safecenter/login/tel/verify",
                params = verifyParams,
                extraHeaders = mapOf("Referer" to session.refererUrl),
            )
            val verifyCode = verifyRoot.int("code") ?: -1
            if (verifyCode != 0) {
                throw BiliApiException(
                    verifyCode,
                    message = verifyRoot.str("message") ?: "验证风控短信失败 (code=$verifyCode)",
                )
            }
            val oauthCode = verifyRoot.asObjectOrNull("data")?.str("code")?.takeIf { it.isNotBlank() }
                ?: throw BiliApiException(null, message = "风控验证通过但未返回 oauth code")

            val tokenParams = LinkedHashMap<String, String>().apply {
                put("build", "2001100")
                put("buvid", buvid)
                put("code", oauthCode)
                put("disable_rcmd", "0")
                put("grant_type", "authorization_code")
                put("local_id", buvid)
                put("mobi_app", "android_hd")
                put("platform", "android")
            }
            BiliAppSigner.sign(tokenParams, timestampSeconds = clockEpochMs() / 1000L)
            val tokenRoot = postAppForm("$passportBaseUrl/x/passport-login/oauth2/access_token", tokenParams)
            val tokenCode = tokenRoot.int("code") ?: -1
            if (tokenCode != 0) {
                throw BiliApiException(
                    tokenCode,
                    message = tokenRoot.str("message") ?: "换取登录凭证失败 (code=$tokenCode)",
                )
            }
            val payload = tokenRoot.asObjectOrNull("data")
                ?: throw BiliApiException(null, message = "换取登录凭证缺少 data")
            extractCredentialFromAppPayload(payload)
                ?: throw BiliApiException(null, message = "接口未返回有效 Cookie/Token，请尝试其他登录方式")
        }
    }

    private data class SafeCenterInfo(
        val hideTel: String,
        val hideMail: String,
        val telVerifySupported: Boolean,
    )

    private suspend fun fetchSafeCenterInfo(tmpToken: String): Result<SafeCenterInfo> = cancellableRunCatching {
        val url = "$passportBaseUrl/x/safecenter/user/info?tmp_code=${BiliAppSigner.encodeUriComponent(tmpToken)}"
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", BiliAppSigner.APP_USER_AGENT)
            .header("Accept", "application/json, text/plain, */*")
            .get()
            .build()
        val root = executeJson(req)
        val code = root.int("code") ?: -1
        if (code != 0) {
            throw BiliApiException(code, message = root.str("message") ?: "获取安全验证信息失败 (code=$code)")
        }
        val acct = root.asObjectOrNull("data")?.asObjectOrNull("account_info")
            ?: throw BiliApiException(null, message = "安全验证信息缺少 account_info")
        SafeCenterInfo(
            hideTel = acct.str("hide_tel").orEmpty(),
            hideMail = acct.str("hide_mail").orEmpty(),
            telVerifySupported = acct.bool("tel_verify") == true,
        )
    }

    internal fun extractCredentialFromAppPayload(payload: JsonObject): BiliCredential? {
        val tokenInfo = payload.asObjectOrNull("token_info") ?: return null
        val cookiesArray = payload.asObjectOrNull("cookie_info")?.asArrayOrNull("cookies") ?: return null
        val cookieMap = LinkedHashMap<String, String>()
        for (elem in cookiesArray) {
            val obj = elem as? JsonObject ?: continue
            val name = obj.str("name")?.trim().orEmpty()
            val value = obj.str("value")?.trim().orEmpty()
            if (name.isNotEmpty() && value.isNotEmpty()) {
                cookieMap[name] = value
            }
        }
        val mergedCookie = BiliCookieUtils.formatMap(cookieMap)
        if (!mergedCookie.contains("SESSDATA=")) return null
        val now = clockEpochMs()
        return BiliCredential(
            cookie = mergedCookie,
            refreshToken = null,
            accessToken = tokenInfo.str("access_token")?.takeIf { it.isNotBlank() },
            appRefreshToken = tokenInfo.str("refresh_token")?.takeIf { it.isNotBlank() },
            lastRefreshCheckAt = now,
            updatedAt = now,
        )
    }

    internal fun parseGeetestFromUrl(url: String?): BiliGeetestChallenge? {
        val parsed = url?.toHttpUrlOrNull() ?: return null
        val gt = parsed.queryParameter("gee_gt")?.takeIf { it.isNotBlank() } ?: return null
        val challenge = parsed.queryParameter("gee_challenge")?.takeIf { it.isNotBlank() } ?: return null
        val token = parsed.queryParameter("recaptcha_token")?.takeIf { it.isNotBlank() } ?: return null
        return BiliGeetestChallenge(gt = gt, challenge = challenge, recaptchaToken = token)
    }

    private suspend fun postAppForm(url: String, params: Map<String, String>): JsonObject =
        postForm(
            url = url,
            params = params,
            extraHeaders = mapOf(
                "buvid" to buvid,
                "env" to "prod",
                "app-key" to "android_hd",
                "User-Agent" to BiliAppSigner.APP_USER_AGENT,
                "x-bili-trace-id" to BiliAppSigner.APP_TRACE_ID,
                "x-bili-aurora-eid" to "",
                "x-bili-aurora-zone" to "",
                "bili-http-engine" to "cronet",
            ),
        )

    private suspend fun postForm(
        url: String,
        params: Map<String, String>,
        extraHeaders: Map<String, String> = emptyMap(),
    ): JsonObject {
        val body = BiliAppSigner.encodeFormBody(params).toRequestBody(FORM_MEDIA_TYPE)
        val builder = Request.Builder()
            .url(url)
            .header("User-Agent", BiliAppSigner.APP_USER_AGENT)
            .header("Accept", "application/json, text/plain, */*")
            .post(body)
        extraHeaders.forEach { (k, v) -> builder.header(k, v) }
        return executeJson(builder.build())
    }

    private suspend fun executeJson(request: Request): JsonObject =
        ProtocolJson.executeCancellable(httpClient.newCall(request)) { resp ->
            val body = resp.body.string()
            if (!resp.isSuccessful) {
                throw BiliApiException(resp.code, message = "B 站登录接口 HTTP ${resp.code}")
            }
            json.parseToJsonElement(body) as? JsonObject
                ?: throw BiliApiException(null, message = "B 站登录接口返回了非 JSON 内容")
        }

    companion object {
        private val FORM_MEDIA_TYPE = "application/x-www-form-urlencoded; charset=utf-8".toMediaType()
    }
}
