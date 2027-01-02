package app.rho.core.protocol.connectors.bili

import app.rho.core.model.asArrayOrNull
import app.rho.core.model.asObjectOrNull
import app.rho.core.model.str
import kotlinx.serialization.json.JsonObject
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.nio.charset.StandardCharsets
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import java.util.Calendar
import java.util.TimeZone
import javax.crypto.Cipher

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

internal object BiliAppLoginParsers {

    fun extractCredentialFromAppPayload(payload: JsonObject, nowMs: Long): BiliCredential? {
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
        return BiliCredential(
            cookie = mergedCookie,
            refreshToken = null,
            accessToken = tokenInfo.str("access_token")?.takeIf { it.isNotBlank() },
            appRefreshToken = tokenInfo.str("refresh_token")?.takeIf { it.isNotBlank() },
            lastRefreshCheckAt = nowMs,
            updatedAt = nowMs,
        )
    }

    fun parseGeetestFromUrl(url: String?): BiliGeetestChallenge? {
        val parsed = url?.toHttpUrlOrNull() ?: return null
        val gt = parsed.queryParameter("gee_gt")?.takeIf { it.isNotBlank() } ?: return null
        val challenge = parsed.queryParameter("gee_challenge")?.takeIf { it.isNotBlank() } ?: return null
        val token = parsed.queryParameter("recaptcha_token")?.takeIf { it.isNotBlank() } ?: return null
        return BiliGeetestChallenge(gt = gt, challenge = challenge, recaptchaToken = token)
    }
}
