package app.rho.core.protocol.connectors.bili

import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import app.rho.core.protocol.cli.CliErrorCode
import app.rho.core.protocol.cli.ConnectorTimeFormat
import app.rho.core.protocol.cli.ReadApiException
import app.rho.core.protocol.cli.ReadApiHttp
import app.rho.core.protocol.cli.ReadContentText
import app.rho.core.protocol.cli.rArray
import app.rho.core.protocol.cli.rLong
import app.rho.core.protocol.cli.rObject
import app.rho.core.protocol.cli.rString

/** Read route/parameters reference PiliPlus lib/http/follow.dart; privacy refusals never fall back. */
internal class BiliFollowingsApiClient(client: OkHttpClient, private val baseUrl: String) {
    private val http = ReadApiHttp(client)

    suspend fun get(target: String, page: Int, limit: Int, cookie: String?, ua: String): Result<BiliUserFollowingsResult> = try {
        val mid = BiliUserIdParser.parse(target)?.takeIf { it > 0 }
            ?: throw ReadApiException(CliErrorCode.INVALID_ARGS, "Unrecognized Bilibili user UID or profile URL.")
        if (page !in 1..100 || limit !in 1..30) throw ReadApiException(CliErrorCode.INVALID_ARGS, "Page must be 1..100 and limit must be 1..30.")
        val url = "$baseUrl/x/relation/followings".toHttpUrl().newBuilder()
            .addQueryParameter("vmid", mid.toString()).addQueryParameter("pn", page.toString())
            .addQueryParameter("ps", limit.toString()).addQueryParameter("order", "desc")
            .addQueryParameter("order_type", "").build()
        val request = Request.Builder().url(url).header("User-Agent", ua)
            .header("Referer", "https://space.bilibili.com/$mid/fans/follow")
            .header("Accept", "application/json")
            .apply { if (!cookie.isNullOrBlank()) header("Cookie", cookie) }.build()
        val root = http.json(request)
        val code = root.rString("code").toIntOrNull() ?: malformed()
        if (code != 0) reject(code, root.rString("message"))
        val data = root["data"] as? JsonObject ?: malformed()
        val total = data.rString("total").toLongOrNull()?.takeIf { it >= 0 } ?: malformed()
        val raw = data["list"]
        val entries = when {
            raw is JsonArray -> data.rArray("list")
            (raw == null || raw is JsonNull) && total == 0L -> emptyList()
            else -> malformed()
        }
        val items = entries.mapNotNull { item ->
            val uid = item.rLong("mid").takeIf { it > 0 } ?: return@mapNotNull null
            BiliFollowingUser(uid, item.rString("uname"), "https://space.bilibili.com/$uid",
                sign = ReadContentText.clean(item.rString("sign")).take(1000),
                face = ReadContentText.https(item.rString("face")).orEmpty(),
                followedAt = ConnectorTimeFormat.formatUnixSec(item.rLong("mtime")),
                officialTitle = item.rObject("official_verify").rString("desc"))
        }.take(limit)
        val hasMore = entries.isNotEmpty() && page.toLong() * limit < total
        Result.success(BiliUserFollowingsResult(mid, page, total, hasMore, if (hasMore) page + 1 else null, items))
    } catch (e: CancellationException) { throw e }
    catch (e: ReadApiException) { Result.failure(e) }
    catch (_: Exception) { Result.failure(ReadApiException(CliErrorCode.UPSTREAM_ERROR, "Failed to fetch Bilibili user followings.")) }

    private fun reject(code: Int, message: String): Nothing {
        val privacy = message.contains("隐私") || message.contains("不公开") || message.contains("privacy", true) || message.contains("private", true)
        val error = when {
            privacy -> CliErrorCode.PERMISSION_DENIED to "The user has made their following list private; access is denied."
            code == -101 -> CliErrorCode.AUTH_REQUIRED to "Bilibili sign-in is required to view this following list."
            code == -352 || code == -412 -> CliErrorCode.UPSTREAM_ERROR to "Bilibili risk control blocked this request; retry later."
            code == -404 -> CliErrorCode.NOT_FOUND to "Bilibili user not found."
            else -> CliErrorCode.UPSTREAM_ERROR to "Bilibili refused access to this following list."
        }
        throw ReadApiException(error.first, "${error.second} (Bilibili code $code)")
    }

    private fun malformed(): Nothing = throw ReadApiException(CliErrorCode.UPSTREAM_ERROR, "Invalid Bilibili following-list response.")
}
