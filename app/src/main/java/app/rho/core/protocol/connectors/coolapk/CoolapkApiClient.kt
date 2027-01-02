package app.rho.core.protocol.connectors.coolapk

import java.security.MessageDigest
import java.net.URLEncoder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import app.rho.core.model.CoreJson
import okhttp3.Cookie
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import app.rho.core.protocol.cli.CliErrorCode
import app.rho.core.protocol.cli.ConnectorTimeFormat
import app.rho.core.protocol.cli.ConnectorWebSession
import app.rho.core.protocol.cli.ReadApiException
import app.rho.core.protocol.cli.ReadApiHttp
import app.rho.core.protocol.cli.ReadContentText
import app.rho.core.protocol.cli.rArray
import app.rho.core.protocol.cli.rLong
import app.rho.core.protocol.cli.rObject
import app.rho.core.protocol.cli.rString

/** API routes/fields reference c001apk. Only allowlisted API hosts receive client identity or sessions. */
internal class CoolapkApiClient(
    client: OkHttpClient,
    private val credentialProvider: () -> CoolapkCredential,
    private val persistSession: (String, List<String>) -> Unit = { _, _ -> },
    private val baseUrl: String = "https://api.coolapk.com",
    private val persistValidation: (String, CoolapkValidation?) -> Unit = { _, _ -> },
) {
    private val http = ReadApiHttp(client)
    private val sessions = mutableMapOf<String, List<Cookie>>()
    @Volatile private var pendingVerification: PendingVerification? = null

    fun clearSessions() {
        synchronized(sessions) { sessions.clear() }
        pendingVerification = null
    }

    private data class PendingVerification(
        val challenge: CoolapkAccessChallenge, val path: String, val params: Map<String, String>, val cookie: String, val device: String,
    )

    suspend fun prepareVerification(ua: String): Result<CoolapkAccessChallenge?> = withContext(Dispatchers.IO) {
        try {
            val current = credentialProvider()
            val pending = pendingVerification?.takeIf { it.cookie == current.cookie && it.device == current.device }
            if (pending != null) return@withContext Result.success(pending.challenge)
            val feed = search("酷安", "feed", 1, 1, "default", "", current.cookie, ua).items.firstOrNull()
                ?: throw ReadApiException(CliErrorCode.UPSTREAM_ERROR, "无法获取用于检查访问状态的动态，请稍后重试")
            detail(feed.id, current.cookie, ua)
            Result.success(null)
        } catch (e: CancellationException) { throw e }
        catch (e: CoolapkVerificationRequired) { Result.success(e.challenge) }
        catch (e: Exception) { Result.failure(e) }
    }

    suspend fun completeVerification(challenge: CoolapkAccessChallenge, validate: String, ua: String): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            require(validProof.matches(validate)) { "验证结果无效，请重试" }
            val pending = pendingVerification ?: error("验证请求已失效，请重新打开验证页面")
            val current = credentialProvider()
            check(pending.challenge == challenge && pending.cookie == current.cookie && pending.device == current.device) { "账号或设备状态已变化，请重新验证" }
            val proof = "NEC:${challenge.captchaId.take(8)}:$validate"
            get(pending.path, pending.params, pending.cookie, ua, challenge to proof)
            val after = credentialProvider()
            check(after.cookie == pending.cookie && after.device == pending.device) { "账号状态已变化，请重新验证" }
            if (challenge.field.isBlank()) {
                val value = URLEncoder.encode(proof, "UTF-8").replace("+", "%20")
                persistValidation(pending.cookie, CoolapkValidation(value, System.currentTimeMillis() + 86_400_000, sessionScope(after)))
            }
            pendingVerification = null
            Result.success(Unit)
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { Result.failure(e) }
    }

    suspend fun me(cookie: String, ua: String): CoolapkItem {
        val data = get("/v6/account/checkLoginInfo", emptyMap(), cookie, ua).rObject("data")
        val uid = data.rString("uid").ifBlank { data.rObject("userInfo").rString("uid") }
        if (!CoolapkIdParser.numeric.matches(uid)) throw ReadApiException(CliErrorCode.AUTH_REQUIRED, "Coolapk session is invalid. Please sign in again.")
        return CoolapkItem(uid, "user", data.rString("username").ifBlank { data.rObject("userInfo").rString("username") }, "https://www.coolapk.com/u/$uid")
    }

    fun credentialFor(cookie: String): CoolapkCredential {
        val credential = credentialProvider()
        val cookies = synchronized(sessions) { sessions[scope("${credential.device}|$cookie")]?.map(Cookie::toString) }
        return credential.copy(cookie = cookie, apiCookies = cookies ?: if (credential.cookie == cookie) credential.apiCookies else emptyList(),
            validation = credential.validation.takeIf { credential.cookie == cookie })
    }

    suspend fun search(query: String, type: String, page: Int, limit: Int, sort: String, lastId: String, cookie: String?, ua: String): CoolapkPage =
        list("/v6/search", mapOf("searchValue" to query, "type" to type, "feedType" to "all", "sort" to sort, "isStrict" to "0", "showAnonymous" to "-1"), page, limit, lastId, cookie, ua)

    suspend fun detail(id: String, cookie: String?, ua: String): CoolapkItem =
        item(get("/v6/feed/detail", mapOf("id" to id), cookie, ua).rObject("data"), "feed", full = true)
            ?: throw ReadApiException(CliErrorCode.NOT_FOUND, "Coolapk feed was not found.")

    suspend fun comments(id: String, page: Int, limit: Int, sort: String, lastId: String, replies: Boolean, cookie: String?, ua: String): CoolapkPage =
        list("/v6/feed/replyList", mapOf("id" to id, "listType" to if (replies) "" else sort, "discussMode" to if (replies) "0" else "1",
            "feedType" to if (replies) "feed_reply" else "feed", "blockStatus" to "0", "fromFeedAuthor" to "0"), page, limit, lastId, cookie, ua)

    suspend fun user(id: String, cookie: String?, ua: String): CoolapkItem =
        item(get("/v6/user/space", mapOf("uid" to id), cookie, ua).rObject("data"), "user", full = true)
            ?: throw ReadApiException(CliErrorCode.NOT_FOUND, "Coolapk user was not found.")

    suspend fun app(pkg: String, cookie: String?, ua: String): CoolapkItem =
        item(get("/v6/apk/detail", mapOf("id" to pkg), cookie, ua).rObject("data"), "apk", full = true)
            ?: throw ReadApiException(CliErrorCode.NOT_FOUND, "Coolapk app was not found.")

    private suspend fun list(path: String, params: Map<String, String>, page: Int, limit: Int, lastId: String, cookie: String?, ua: String): CoolapkPage {
        val root = get(path, params + mapOf("page" to "$page") + if (lastId.isNotBlank()) mapOf("lastItem" to lastId) else emptyMap(), cookie, ua)
        val raw = root.rArray("data")
        val items = raw.flatMap(::unwrap).mapNotNull { item(it, if (path.endsWith("replyList")) "feed_reply" else it.rString("entityType")) }.take(limit)
        return CoolapkPage(items, page, page + 1, raw.isNotEmpty() && raw.none { it.rString("entityTemplate") == "noMoreDataCard" },
            items.lastOrNull()?.id.orEmpty())
    }

    private fun unwrap(raw: JsonObject): List<JsonObject> = when {
        raw.rString("entityType") in setOf("feed", "feed_reply", "user", "apk", "topic", "feedTopic") -> listOf(raw)
        raw["entities"] is JsonArray -> raw.rArray("entities").flatMap { if (it.rString("entityType") in setOf("feed", "user", "apk", "topic")) listOf(it) else emptyList() }
        else -> emptyList()
    }

    private fun item(raw: JsonObject, kind: String, full: Boolean = false, depth: Int = 0): CoolapkItem? {
        val id = raw.rString("id").ifBlank { raw.rString("uid") }.takeIf { it.isNotBlank() } ?: return null
        val title = ReadContentText.clean(raw.rString("message_title").ifBlank { raw.rString("title").ifBlank { raw.rString("username") } })
        val html = raw.rString("message").ifBlank { raw.rString("bio").ifBlank { raw.rString("description") } }
        val text = ReadContentText.clean(html)
        val cap = if (full) 50000 else 1500
        val picArray = raw["picArr"] as? JsonArray
        val pictures = picArray?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.let(ReadContentText::https) }.orEmpty() + ReadContentText.imageUrls(html)
        val user = raw.rObject("userInfo")
        val url = when (kind) {
            "feed" -> "https://www.coolapk.com/feed/$id"
            "user" -> "https://www.coolapk.com/u/$id"
            "apk" -> "https://www.coolapk.com/apk/${raw.rString("apkname")}"
            else -> ReadContentText.https(raw.rString("url")).orEmpty()
        }
        return CoolapkItem(id, kind, title, url, raw.rString("username").ifBlank { user.rString("username") }, raw.rString("uid").ifBlank { user.rString("uid") },
            text.take(cap), pictures.distinct(), raw.rLong("likenum"), raw.rLong("replynum").takeIf { it > 0 } ?: raw.rLong("commentnum"),
            ConnectorTimeFormat.formatUnixSec(raw.rLong("dateline")),
            raw.rString("apkname"), raw.rString("score"), raw.rString("apkversionname"), text.length > cap,
            if (depth < 2) raw.rObject("forwardSourceFeed").takeIf { it.isNotEmpty() }?.let { item(it, "feed", full, depth + 1) } else null)
    }

    private suspend fun get(path: String, params: Map<String, String>, cookie: String?, ua: String, verification: Pair<CoolapkAccessChallenge, String>? = null): JsonObject = withContext(Dispatchers.IO) {
        val credential = credentialProvider()
        val authCookie = cookie.orEmpty()
        val key = scope("${credential.device}|$authCookie")
        val query = if (verification != null && verification.first.field.isNotBlank()) params + (verification.first.field to verification.second) else params
        val url = baseUrl.toHttpUrl().newBuilder().encodedPath(path).apply { query.forEach { (k, v) -> addQueryParameter(k, v) } }.build()
        val allSessionCookies = synchronized(sessions) {
            sessions.getOrPut(key) { if (credential.cookie == authCookie) credential.apiCookies.mapNotNull { Cookie.parse(url, it) } else emptyList() }
                .filter { it.expiresAt > System.currentTimeMillis() }
        }
        val session = allSessionCookies.filter { it.matches(url) }
        val savedProof = credential.validation?.takeIf { credential.cookie == authCookie && it.expiresAt > System.currentTimeMillis() && it.sessionScope == sessionScope(credential) }?.cookieValue
        val proofCookie = if (verification?.first?.field?.isBlank() == true) URLEncoder.encode(verification.second, "UTF-8").replace("+", "%20") else savedProof
        // The website's SESSID must not shadow the API's independently renewed SESSID.
        val account = ConnectorWebSession.parseCookies(authCookie).filterKeys { it in setOf("uid", "username", "token") }
            .entries.joinToString("; ") { "${it.key}=${it.value}" }
        val cookies = listOf(account) + session.map { "${it.name}=${it.value}" } + listOfNotNull(proofCookie?.let { "validate=$it" })
        val request = Request.Builder().url(url).header("User-Agent", CoolapkRequestIdentity.USER_AGENT).header("Accept", "application/json")
            .header("Referer", "https://www.coolapk.com/").header("X-Requested-With", "XMLHttpRequest")
            .header("X-App-Id", "com.coolapk.market").header("X-App-Token", CoolapkRequestIdentity.token(credential.device))
            .header("X-App-Device", credential.device).header("X-App-Code", CoolapkRequestIdentity.APP_CODE)
            .header("X-App-Version", CoolapkRequestIdentity.APP_VERSION).header("X-Api-Version", "16")
            .header("X-Sdk-Int", "33").header("X-Sdk-Locale", "zh-CN").header("X-App-Mode", "universal")
            .header("X-App-Channel", "coolapk").header("X-App-Supported", CoolapkRequestIdentity.APP_CODE)
            .header("Cookie", cookies.filter { it.isNotBlank() }.joinToString("; "))
        val root = http.json(request.build()) { values ->
            val incoming = values.mapNotNull { Cookie.parse(url, it) }.filter { it.name in setOf("SESSID", "PHPSESSID") && it.matches(url) }
            if (incoming.isNotEmpty()) {
                val merged = (allSessionCookies + incoming).associateBy { Triple(it.name, it.domain, it.path) }.values.filter { it.expiresAt > System.currentTimeMillis() }
                synchronized(sessions) { sessions[key] = merged }
                persistSession(authCookie, merged.map(Cookie::toString))
            }
        }
        if (root["data"] == null || root["data"] is kotlinx.serialization.json.JsonNull) {
            val status = root.rString("messageStatus")
            if (status == "err_request_captcha_v2") {
                val challenge = parseChallenge(root)
                pendingVerification = PendingVerification(challenge, path, params, authCookie, credential.device)
                if (credential.cookie == authCookie && savedProof != null) persistValidation(authCookie, null)
                throw CoolapkVerificationRequired(challenge)
            }
            throw ReadApiException(if (status.contains("login") || root.rString("status") == "-1") CliErrorCode.AUTH_REQUIRED else CliErrorCode.UPSTREAM_ERROR,
                if (status.contains("captcha") || status.contains("validate")) "Coolapk requires verification. Open Coolapk sign-in, complete the verification and retry."
                else "Coolapk rejected the request. Check sign-in or retry later.")
        }
        root
    }
    private fun parseChallenge(root: JsonObject): CoolapkAccessChallenge {
        val extra = root["messageExtra"] ?: root["extra"]
        val config = when (extra) {
            is JsonObject -> extra
            is JsonPrimitive -> runCatching { CoreJson.Default.parseToJsonElement(extra.content) as? JsonObject }.getOrNull()
            else -> null
        } ?: root
        val id = config.rString("captchaId").takeIf { captchaId.matches(it) } ?: "414e5c9b866a03db03f860a1a9101672"
        val field = config.rString("captchaField").takeIf { config.containsKey("captchaField") && (it.isBlank() || captchaField.matches(it)) } ?: "_v2_post_token"
        return CoolapkAccessChallenge(id, field)
    }
    private fun sessionScope(credential: CoolapkCredential): String {
        val url = baseUrl.toHttpUrl()
        // Renewed expiry attributes do not change the session identity; an actual value/domain/path change does.
        val identities = credential.apiCookies.mapNotNull { Cookie.parse(url, it) }
            .filter { it.expiresAt > System.currentTimeMillis() }
            .map { "${it.name}=${it.value};${it.domain};${it.path}" }.sorted()
        return scope(credential.device + "|" + identities.joinToString("|"))
    }
    private fun scope(cookie: String): String = MessageDigest.getInstance("SHA-256").digest(cookie.encodeToByteArray()).joinToString("") { "%02x".format(it.toInt() and 255) }

    private companion object {
        val captchaId = Regex("[a-zA-Z0-9]{16,64}")
        val captchaField = Regex("_[a-zA-Z0-9_]{1,63}")
        val validProof = Regex("[^\\s\\x00-\\x1f]{1,8192}")
    }
}
