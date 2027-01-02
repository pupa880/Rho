package app.rho.core.protocol.connectors.tieba

import java.security.MessageDigest
import kotlinx.serialization.json.JsonObject
import okhttp3.FormBody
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
import app.rho.core.protocol.cli.rBool
import app.rho.core.protocol.cli.rLong
import app.rho.core.protocol.cli.rObject
import app.rho.core.protocol.cli.rString

/** Independently implemented from TiebaApp's endpoint/field contracts (Web/Mini/Official APIs). */
internal class TiebaApiClient(
    client: OkHttpClient,
    private val webBase: String = "https://tieba.baidu.com",
    private val appBase: String = "https://tiebac.baidu.com",
) {
    private val http = ReadApiHttp(client)

    suspend fun me(cookie: String, ua: String): TiebaItem {
        val root = web("/mo/q/newmoindex", mapOf("need_user" to "1"), cookie, ua, auth = true)
        val data = root.rObject("data")
        if (!data.rBool("is_login") || data.rString("uid") in setOf("", "0")) throw ReadApiException(CliErrorCode.AUTH_REQUIRED, "Tieba session is invalid. Please sign in again.")
        return TiebaItem(data.rString("uid"), "user", data.rString("name_show").ifBlank { data.rString("name") }, text = data.rString("intro"))
    }

    suspend fun search(query: String, page: Int, limit: Int, sort: String, cookie: String?, ua: String): TiebaPage {
        val root = web("/mo/q/search/thread", mapOf("word" to query, "pn" to "$page", "st" to if (sort == "time") "1" else "0", "tt" to "1", "ct" to "2"), cookie, ua)
        val data = root.rObject("data")
        val items = data.rArray("post_list").take(limit).mapNotNull { raw ->
            val main = raw.rObject("main_post").ifEmpty { raw }
            val tid = main.rString("tid").ifBlank { raw.rString("tid") }
            if (!TiebaIdParser.numeric.matches(tid)) return@mapNotNull null
            val user = raw.rObject("user").ifEmpty { main.rObject("user") }
            val text = clean(raw.rString("content"))
            val mediaCount = raw.rArray("media").count { ReadContentText.https(it.rString("big_pic").ifBlank { it.rString("src") }) != null }
            val truncated = text.length > MAX_LIST_TEXT_CHARS
            TiebaItem(tid, "thread", clean(main.rString("title").ifBlank { raw.rString("title") }), "https://tieba.baidu.com/p/$tid",
                clean(raw.rString("forum_name").ifBlank { raw.rObject("forum_info").rString("forum_name") }),
                clean(user.rString("show_nickname").ifBlank { user.rString("user_name") }), user.rString("user_id"),
                if (truncated) text.take(MAX_LIST_TEXT_CHARS).trimEnd() + "…" else text,
                images = emptyList(), imageCount = mediaCount,
                replyCount = raw.rLong("post_num"), likeCount = raw.rLong("like_num"),
                createdAt = ConnectorTimeFormat.formatUnixSec(raw.rLong("time")), isTruncated = truncated)
        }
        return TiebaPage(query, items = items, page = page, nextPage = page + 1, hasMore = data.rBool("has_more"))
    }

    suspend fun forum(name: String, page: Int, limit: Int, sort: String, cookie: String?, ua: String): TiebaPage {
        val root = app("/c/f/frs/page", mapOf("kw" to name, "pn" to "$page", "rn" to "$limit", "sort_type" to if (sort == "time") "1" else "0"), cookie, ua)
        val forum = root.rObject("forum")
        val users = root.rArray("user_list").associateBy { it.rString("id") }
        val items = root.rArray("thread_list").take(limit).mapNotNull { raw ->
            val id = raw.rString("id").takeIf(TiebaIdParser.numeric::matches) ?: return@mapNotNull null
            val user = raw.rObject("author").ifEmpty { users[raw.rString("author_id")] ?: JsonObject(emptyMap()) }
            val text = raw.rArray("abstract").joinToString("\n") { clean(it.rString("text")) }
            val mediaCount = raw.rArray("media").count { ReadContentText.https(it.rString("big_pic").ifBlank { it.rString("src_pic") }) != null }
            val truncated = text.length > MAX_LIST_TEXT_CHARS
            TiebaItem(id, "thread", clean(raw.rString("title")), "https://tieba.baidu.com/p/$id", forum.rString("name").ifBlank { name },
                user.rString("name_show").ifBlank { user.rString("name") }, user.rString("id"),
                if (truncated) text.take(MAX_LIST_TEXT_CHARS).trimEnd() + "…" else text,
                images = emptyList(), imageCount = mediaCount,
                replyCount = raw.rLong("reply_num"), likeCount = raw.rObject("agree").rLong("agree_num"),
                createdAt = ConnectorTimeFormat.formatUnixSec(raw.rLong("create_time")), isPinned = raw.rBool("is_top"), isTruncated = truncated)
        }
        return page(root, forum.rString("name").ifBlank { name }, forum.rString("id"), items, page)
    }

    suspend fun thread(id: String, page: Int, limit: Int, onlyAuthor: Boolean, cookie: String?, ua: String, full: Boolean = false): TiebaPage {
        val root = app("/c/f/pb/page", mapOf("kz" to id, "pn" to "$page", "rn" to "$limit", "lz" to if (onlyAuthor) "1" else "0", "with_floor" to "1"), cookie, ua)
        val title = clean(root.rObject("thread").rString("title"))
        val forum = root.rObject("forum").rString("name")
        return page(root, title, id, root.rArray("post_list").take(limit).mapIndexedNotNull { index, raw ->
            val maxText = if (full) Int.MAX_VALUE else if (page == 1 && index == 0) MAX_FIRST_FLOOR_CHARS else MAX_FLOOR_CHARS
            val maxImages = if (full) Int.MAX_VALUE else MAX_FLOOR_IMAGES
            post(raw, forum, maxText = maxText, maxImages = maxImages)
        }, page)
    }

    suspend fun replies(id: String, postId: String, page: Int, limit: Int, cookie: String?, ua: String, full: Boolean = false): TiebaPage {
        val root = app("/c/f/pb/floor", mapOf("kz" to id, "pid" to postId, "pn" to "$page", "rn" to "$limit"), cookie, ua)
        val maxText = if (full) Int.MAX_VALUE else MAX_REPLY_CHARS
        val maxImages = if (full) Int.MAX_VALUE else MAX_REPLY_IMAGES
        return page(root, clean(root.rObject("thread").rString("title")), postId,
            root.rArray("subpost_list").take(limit).mapNotNull { post(it, root.rObject("forum").rString("name"), maxText = maxText, maxImages = maxImages) }, page)
    }

    private fun post(raw: JsonObject, forum: String, maxText: Int = MAX_REPLY_CHARS, maxImages: Int = MAX_FLOOR_IMAGES): TiebaItem? {
        val id = raw.rString("id").takeIf(TiebaIdParser.numeric::matches) ?: return null
        val parts = raw.rArray("content")
        val text = parts.filter { it.rString("type") != "3" }.joinToString("") { clean(it.rString("text")) }
        val allImages = parts.filter { it.rString("type") == "3" }.mapNotNull {
            ReadContentText.https(it.rString("origin_src").ifBlank { it.rString("big_cdn_src").ifBlank { it.rString("src") } })
        }.distinct()
        val user = raw.rObject("author")
        val truncated = text.length > maxText
        return TiebaItem(id, "post", clean(raw.rString("title")), forum = forum,
            author = user.rString("name_show").ifBlank { user.rString("name") }, authorId = user.rString("id"),
            text = if (truncated) text.take(maxText).trimEnd() + "…" else text,
            images = allImages.take(maxImages), imageCount = allImages.size,
            replyCount = raw.rLong("sub_post_number"), likeCount = raw.rObject("agree").rLong("agree_num"),
            floor = raw.rLong("floor"), createdAt = ConnectorTimeFormat.formatUnixSec(raw.rLong("time")), isTruncated = truncated)
    }

    private fun page(root: JsonObject, title: String, id: String, items: List<TiebaItem>, current: Int): TiebaPage {
        val p = root.rObject("page")
        val hasMore = if (p.containsKey("has_more")) p.rBool("has_more") else p.rLong("current_page") < p.rLong("total_page")
        return TiebaPage(title, id, items, current, current + 1, hasMore, p.rLong("total_count").takeIf { it > 0 } ?: p.rLong("total_num"))
    }

    private suspend fun web(path: String, params: Map<String, String>, cookie: String?, ua: String, auth: Boolean = false): JsonObject {
        val url = webBase.toHttpUrl().newBuilder().encodedPath(path).apply { params.forEach { (k, v) -> addQueryParameter(k, v) } }.build()
        return checked(http.json(request(url.toString(), cookie, ua).build()), auth)
    }

    private suspend fun app(path: String, params: Map<String, String>, cookie: String?, ua: String): JsonObject {
        val fields = params.toMutableMap().apply {
            put("_client_version", "12.35.1.0")
            ConnectorWebSession.parseCookies(cookie.orEmpty())["BDUSS"]?.let { put("BDUSS", it) }
        }
        val input = fields.toSortedMap().entries.joinToString("") { "${it.key}=${it.value}" } + "tiebaclient!!!"
        val sign = MessageDigest.getInstance("MD5").digest(input.encodeToByteArray()).joinToString("") { "%02X".format(it.toInt() and 255) }
        val body = FormBody.Builder().apply { fields.toSortedMap().forEach { (k, v) -> add(k, v) }; add("sign", sign) }.build()
        return checked(http.json(request(appBase.trimEnd('/') + path, cookie, ua).post(body).build()))
    }

    private fun request(url: String, cookie: String?, ua: String) = Request.Builder().url(url).header("User-Agent", ua)
        .header("Referer", "https://tieba.baidu.com/").header("Accept", "application/json").apply { if (!cookie.isNullOrBlank()) header("Cookie", cookie) }

    private fun checked(root: JsonObject, auth: Boolean = false): JsonObject {
        val code = root.rString("error_code").ifBlank { root.rString("no") }.ifBlank { "0" }
        if (code != "0") throw ReadApiException(if (auth || code in setOf("4", "160002")) CliErrorCode.AUTH_REQUIRED else CliErrorCode.UPSTREAM_ERROR,
            "Tieba rejected the request (code $code). Check sign-in or retry later.")
        return root
    }
    private fun clean(value: String): String = ReadContentText.clean(ReadContentText.unescape(value))

    private companion object {
        const val MAX_LIST_TEXT_CHARS = 240
        const val MAX_FIRST_FLOOR_CHARS = 3_000
        const val MAX_FLOOR_CHARS = 400
        const val MAX_REPLY_CHARS = 280
        const val MAX_FLOOR_IMAGES = 6
        const val MAX_REPLY_IMAGES = 4
    }
}
