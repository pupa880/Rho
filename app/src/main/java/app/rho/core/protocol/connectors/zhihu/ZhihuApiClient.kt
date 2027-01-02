package app.rho.core.protocol.connectors.zhihu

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
import app.rho.core.protocol.cli.rBool
import app.rho.core.protocol.cli.rLong
import app.rho.core.protocol.cli.rObject
import app.rho.core.protocol.cli.rString

/** Web API routes and request identity follow Hydrogen; no browser next-URL is ever fetched verbatim. */
internal class ZhihuApiClient(client: OkHttpClient, private val baseUrl: String = "https://www.zhihu.com") {
    private val http = ReadApiHttp(client)

    suspend fun me(cookie: String, ua: String): ZhihuItem {
        val root = get("/api/v4/me", emptyMap(), cookie, ua)
        if (root.rString("id").isBlank()) throw ReadApiException(CliErrorCode.AUTH_REQUIRED, "Zhihu session is invalid. Please sign in again.")
        return ZhihuItem(root.rString("id"), "user", root.rString("name"), author = root.rString("name"), text = root.rString("headline"))
    }

    suspend fun search(query: String, type: String, offset: Int, limit: Int, cookie: String, ua: String): ZhihuPage {
        val params = linkedMapOf("q" to query, "t" to "general", "offset" to "$offset", "limit" to "$limit")
        if (type == "question") params["t"] = "question"
        else if (type != "all") {
            params["vertical"] = type
            params["search_source"] = "Filter"
            params["gk_version"] = "gz-gaokao"
            params["correction"] = "1"
        }
        val root = get("/api/v4/search_v3", params, cookie, ua)
        return page(root, offset, limit) { raw ->
            val target = raw.rObject("target").ifEmpty { raw.rObject("object").ifEmpty { raw } }
            val kind = target.rString("type")
            if (kind !in setOf("answer", "question", "article") || (type != "all" && kind != type)) null else item(target, kind, false)
        }
    }

    suspend fun detail(
        kind: String,
        id: String,
        cookie: String,
        ua: String,
        offset: Int = 0,
        limit: Int = DEFAULT_DETAIL_CHARS,
    ): ZhihuItem {
        val include = when (kind) {
            "question" -> "detail,excerpt,answer_count,comment_count,follower_count,author,created,updated_time"
            else -> "author,content,excerpt,voteup_count,comment_count,question,created_time,updated_time"
        }
        val root = get("/api/v4/${kind}s/$id", mapOf("include" to include), cookie, ua)
        return item(root, kind, full = true, offset = offset, maxChars = limit)
            ?: throw ReadApiException(CliErrorCode.UPSTREAM_ERROR, "Zhihu returned an incomplete $kind.")
    }

    suspend fun answers(id: String, offset: Int, limit: Int, sort: String, cookie: String, ua: String): ZhihuPage {
        val root = get("/api/v4/questions/$id/feeds", mapOf("include" to "excerpt,voteup_count,comment_count,created_time,updated_time,author,question", "offset" to "$offset", "limit" to "$limit", "order" to sort), cookie, ua)
        return page(root, offset, limit) { raw -> item(raw.rObject("target").ifEmpty { raw }, "answer", false) }
    }

    suspend fun comments(id: String, page: Int, limit: Int, sort: String, cookie: String, ua: String, full: Boolean = false): ZhihuPage {
        val offset = (page - 1) * limit
        val root = get("/api/v4/answers/$id/root_comments", mapOf("offset" to "$offset", "limit" to "$limit", "order" to sort), cookie, ua)
        return page(root, offset, limit) { raw ->
            raw.rString("id").takeIf { it.isNotBlank() }?.let {
                val cleaned = ReadContentText.clean(raw.rString("content"))
                val truncated = !full && cleaned.length > MAX_COMMENT_CHARS
                ZhihuItem(
                    id = it,
                    type = "comment",
                    author = raw.rObject("author").rObject("member").rString("name"),
                    text = if (truncated) cleaned.take(MAX_COMMENT_CHARS).trimEnd() + "…" else cleaned,
                    voteCount = raw.rLong("vote_count"),
                    commentCount = raw.rLong("child_comment_count"),
                    createdAt = ConnectorTimeFormat.formatUnixSec(raw.rLong("created_time")),
                    isTruncated = truncated,
                )
            }
        }
    }

    private suspend fun get(path: String, params: Map<String, String>, cookie: String, ua: String): JsonObject {
        val url = baseUrl.toHttpUrl().newBuilder().encodedPath(path).apply { params.forEach { (k, v) -> addQueryParameter(k, v) } }.build()
        val request = Request.Builder().url(url).header("User-Agent", ua).header("Accept", "application/json")
            .header("Referer", "https://www.zhihu.com/").header("Cookie", cookie)
        ZhihuRequestSigner.headers(url, cookie).forEach { (k, v) -> request.header(k, v) }
        val root = http.json(request.build())
        if (root["error"] != null && root["error"] !is kotlinx.serialization.json.JsonNull) {
            val code = root.rObject("error").rLong("code")
            throw ReadApiException(if (code in setOf(10002L, 10003L, 401L)) CliErrorCode.AUTH_REQUIRED else CliErrorCode.UPSTREAM_ERROR,
                "Zhihu rejected the request. Open Zhihu sign-in to check the session and any verification prompt.")
        }
        return root
    }

    private fun page(root: JsonObject, offset: Int, limit: Int, parse: (JsonObject) -> ZhihuItem?): ZhihuPage {
        val raw = root.rArray("data")
        val paging = root.rObject("paging")
        val next = runCatching { paging.rString("next").toHttpUrl().queryParameter("offset")?.toIntOrNull() }.getOrNull()
        return ZhihuPage(raw.mapNotNull(parse).take(limit), offset, next?.takeIf { it > offset } ?: (offset + raw.size),
            if (paging.containsKey("is_end")) !paging.rBool("is_end") else raw.size >= limit)
    }

    private fun item(
        raw: JsonObject,
        kind: String,
        full: Boolean,
        offset: Int = 0,
        maxChars: Int = DEFAULT_DETAIL_CHARS,
    ): ZhihuItem? {
        val id = raw.rString("id").takeIf { it.isNotBlank() } ?: return null
        val question = raw.rObject("question")
        val html = if (full) raw.rString(if (kind == "question") "detail" else "content") else raw.rString("excerpt")
        val text = ReadContentText.clean(html)
        val title = ReadContentText.clean(raw.rString("title").ifBlank { question.rString("title") })
        val url = when (kind) {
            "question" -> "https://www.zhihu.com/question/$id"
            "article" -> "https://zhuanlan.zhihu.com/p/$id"
            else -> if (question.rString("id").isNotBlank()) "https://www.zhihu.com/question/${question.rString("id")}/answer/$id" else "https://www.zhihu.com/answer/$id"
        }
        val allImages = ReadContentText.imageUrls(html)
        val createdAt = ConnectorTimeFormat.formatUnixSec(raw.rLong("created_time").takeIf { it > 0 } ?: raw.rLong("created"))
        val updatedAt = ConnectorTimeFormat.formatUnixSec(raw.rLong("updated_time"))
        if (!full) {
            val truncated = text.length > MAX_LIST_EXCERPT_CHARS
            val snippet = if (truncated) text.take(MAX_LIST_EXCERPT_CHARS).trimEnd() + "…" else text
            return ZhihuItem(
                id = id,
                type = kind,
                title = title,
                url = url,
                author = raw.rObject("author").rString("name"),
                text = snippet,
                images = emptyList(),
                imageCount = allImages.size,
                voteCount = raw.rLong("voteup_count"),
                commentCount = raw.rLong("comment_count"),
                answerCount = raw.rLong("answer_count"),
                followerCount = raw.rLong("follower_count"),
                questionId = question.rString("id"),
                createdAt = createdAt,
                updatedAt = updatedAt,
                isTruncated = truncated,
            )
        }
        val totalChars = text.length
        val safeOffset = offset.coerceIn(0, totalChars)
        val safeLimit = maxChars.coerceIn(MIN_DETAIL_CHARS, MAX_DETAIL_CHARS)
        val end = (safeOffset + safeLimit).coerceAtMost(totalChars)
        val hasMore = end < totalChars
        return ZhihuItem(
            id = id,
            type = kind,
            title = title,
            url = url,
            author = raw.rObject("author").rString("name"),
            text = text.substring(safeOffset, end),
            images = if (safeOffset == 0) allImages else emptyList(),
            imageCount = allImages.size,
            voteCount = raw.rLong("voteup_count"),
            commentCount = raw.rLong("comment_count"),
            answerCount = raw.rLong("answer_count"),
            followerCount = raw.rLong("follower_count"),
            questionId = question.rString("id"),
            createdAt = createdAt,
            updatedAt = updatedAt,
            isTruncated = hasMore,
            offset = safeOffset,
            nextOffset = if (hasMore) end else null,
            totalChars = totalChars,
            hasMore = hasMore,
        )
    }

    companion object {
        const val DEFAULT_DETAIL_CHARS: Int = 4_000
        const val MIN_DETAIL_CHARS: Int = 200
        const val MAX_DETAIL_CHARS: Int = 12_000
        private const val MAX_LIST_EXCERPT_CHARS: Int = 260
        private const val MAX_COMMENT_CHARS: Int = 280
    }
}
