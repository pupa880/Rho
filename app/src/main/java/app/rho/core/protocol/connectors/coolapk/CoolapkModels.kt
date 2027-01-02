package app.rho.core.protocol.connectors.coolapk

import app.rho.core.model.CoreJson
import java.net.URI
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import app.rho.core.protocol.cli.CliErrorCode
import app.rho.core.protocol.cli.ReadApiException

/** Encrypted-only data, including the stable synthetic device and API session cookies. */
@Serializable
internal data class CoolapkCredential(
    val cookie: String = "",
    val device: String,
    val apiCookies: List<String> = emptyList(),
    val validation: CoolapkValidation? = null,
) {
    fun encode(): String = CoreJson.Default.encodeToString(this)
    companion object {
        fun decode(raw: String?): CoolapkCredential? = raw?.let { runCatching { CoreJson.Default.decodeFromString<CoolapkCredential>(it) }.getOrNull() }
    }
}

@Serializable
internal data class CoolapkValidation(val cookieValue: String, val expiresAt: Long, val sessionScope: String)

data class CoolapkAccessChallenge(val captchaId: String, val field: String)

internal class CoolapkVerificationRequired(val challenge: CoolapkAccessChallenge) : ReadApiException(
    CliErrorCode.UPSTREAM_ERROR, "Coolapk requires human verification. Open Coolapk connector settings > Verify access before retrying. Do not retry automatically.",
)

@Serializable
internal data class CoolapkItem(
    val id: String,
    val type: String,
    val title: String = "",
    val url: String = "",
    val author: String = "",
    val authorId: String = "",
    val text: String = "",
    val images: List<String> = emptyList(),
    val likeCount: Long = 0,
    val replyCount: Long = 0,
    val createdAt: String = "",
    val packageName: String = "",
    val rating: String = "",
    val version: String = "",
    val isTruncated: Boolean = false,
    val forwarded: CoolapkItem? = null,
)

@Serializable
internal data class CoolapkPage(
    val items: List<CoolapkItem>,
    val page: Int,
    val nextPage: Int,
    val hasMore: Boolean,
    val lastId: String = "",
)

internal object CoolapkIdParser {
    val numeric = Regex("[1-9][0-9]{0,24}")
    private val feedPath = Regex("/feed/(\\d+)/?")
    private val userPath = Regex("/u/(\\d+)/?")
    private val apkPath = Regex("/apk/([A-Za-z][A-Za-z0-9_.]+)/?")
    private val pkg = Regex("[A-Za-z][A-Za-z0-9_]*(?:\\.[A-Za-z0-9_]+)+")
    fun feed(raw: String): String? = parse(raw, feedPath, numeric)
    fun user(raw: String): String? = parse(raw, userPath, numeric)
    fun app(raw: String): String? = parse(raw, apkPath, pkg)
    private fun parse(raw: String, pattern: Regex, bare: Regex): String? {
        val value = raw.trim()
        if (bare.matches(value)) return value
        val uri = runCatching { URI(value) }.getOrNull() ?: return null
        if (uri.scheme !in setOf("https", "http") || uri.host !in setOf("www.coolapk.com", "coolapk.com", "www.coolapk1s.com")) return null
        return pattern.matchEntire(uri.path)?.groupValues?.get(1)?.takeIf(bare::matches)
    }
}
