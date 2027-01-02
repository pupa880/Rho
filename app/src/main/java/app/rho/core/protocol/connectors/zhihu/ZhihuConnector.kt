package app.rho.core.protocol.connectors.zhihu

import app.rho.core.model.ConnectorId
import app.rho.core.model.ConnectorPermission
import app.rho.core.protocol.cli.ConnectorExecutionContext
import app.rho.core.protocol.cli.ReadCall
import app.rho.core.protocol.cli.ReadCommand
import app.rho.core.protocol.cli.ReadFlag
import app.rho.core.protocol.cli.ReadOnlyConnector
import app.rho.core.protocol.cli.ReadOutput
import app.rho.core.protocol.cli.fullFlag
import app.rho.core.protocol.cli.limitFlag
import app.rho.core.protocol.cli.offsetFlag
import app.rho.core.protocol.cli.pageFlag
import app.rho.core.protocol.cli.readOutput
import app.rho.core.protocol.cli.sortFlag

internal class ZhihuConnector(private val api: ZhihuApiClient) : ReadOnlyConnector() {
    override val id = ConnectorId.ZHIHU
    override val summary = "Zhihu search, questions, answers, comments, articles, and account info"
    override val permissions = listOf(
        ConnectorPermission("search", "搜索问题与回答", "搜索知乎问题、回答及文章", requiresAuth = true),
        ConnectorPermission("question.read", "问题与回答列表", "查看问题详情与分页回答列表", requiresAuth = true),
        ConnectorPermission("answer.read", "回答与评论", "查看回答全文及分页评论", requiresAuth = true),
        ConnectorPermission("article.read", "文章详情", "查看知乎专栏文章全文", requiresAuth = true),
        ConnectorPermission("me.info", "个人账号资料", "查看当前登录账号资料", requiresAuth = true),
    )
    override val commands = listOf(
        ReadCommand("search", "search", "query", query = true, auth = true,
            flags = listOf(ReadFlag("type", "all", "t", choices = setOf("all", "answer", "question", "article")), offsetFlag(), limitFlag()), schema = PAGE,
            description = "Search questions, answers, and articles"),
        ReadCommand("question info", "question.read", "id|url", ZhihuIdParser::question, auth = true,
            flags = listOf(offsetFlag(), detailCharsFlag()), schema = ITEM,
            description = "Question details"),
        ReadCommand("question answers", "question.read", "id|url", ZhihuIdParser::question, auth = true,
            flags = listOf(offsetFlag(), limitFlag(), sortFlag("default", "default", "updated")), schema = PAGE,
            description = "Question answer list"),
        ReadCommand("answer", "answer.read", "id|url", ZhihuIdParser::answer, auth = true,
            flags = listOf(offsetFlag(), detailCharsFlag()), schema = ITEM,
            description = "Answer text (char-sliced by offset/limit)"),
        ReadCommand("comments", "answer.read", "answer-id|url", ZhihuIdParser::answer, auth = true,
            flags = listOf(pageFlag(), limitFlag(), sortFlag("normal", "normal", "reverse"), fullFlag()), schema = PAGE,
            description = "Answer comments"),
        ReadCommand("article", "article.read", "id|url", ZhihuIdParser::article, auth = true,
            flags = listOf(offsetFlag(), detailCharsFlag()), schema = ITEM,
            description = "Column article text (char-sliced by offset/limit)"),
        ReadCommand("me info", "me.info", auth = true, schema = ITEM, ttlMs = 0,
            description = "Signed-in account info"),
    )

    override suspend fun read(call: ReadCall, context: ConnectorExecutionContext): ReadOutput {
        val cookie = context.readCookie().orEmpty()
        val ua = context.defaultUserAgent
        return when (call.command.path) {
            "search" -> api.search(call.target, call.flag("type"), call.int("offset"), call.int("limit"), cookie, ua).let { readOutput(it, ZhihuCliFormatters.page(it)) }
            "question answers" -> api.answers(call.target, call.int("offset"), call.int("limit"), call.flag("sort"), cookie, ua).let { readOutput(it, ZhihuCliFormatters.page(it)) }
            "comments" -> api.comments(call.target, call.int("page"), call.int("limit"), call.flag("sort"), cookie, ua, full = call.bool("full")).let { readOutput(it, ZhihuCliFormatters.page(it)) }
            else -> {
                val item = if (call.command.path == "me info") api.me(cookie, ua)
                else api.detail(call.command.path.substringBefore(' '), call.target, cookie, ua, call.int("offset"), call.int("limit"))
                readOutput(item, ZhihuCliFormatters.item(item))
            }
        }
    }

    private companion object {
        fun detailCharsFlag() = ReadFlag(
            "limit",
            ZhihuApiClient.DEFAULT_DETAIL_CHARS.toString(),
            "n",
            ZhihuApiClient.MIN_DETAIL_CHARS..ZhihuApiClient.MAX_DETAIL_CHARS,
        )

        const val ITEM = "{id,type,title,url,author,text,images,imageCount,voteCount,commentCount,answerCount,followerCount,questionId,createdAt,updatedAt,isTruncated,offset,nextOffset,totalChars,hasMore}"
        const val PAGE = "{items:[$ITEM],offset,nextOffset,hasMore}"
    }
}
