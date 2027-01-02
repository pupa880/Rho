package app.rho.core.protocol.connectors.tieba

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
import app.rho.core.protocol.cli.pageFlag
import app.rho.core.protocol.cli.readOutput
import app.rho.core.protocol.cli.sortFlag

internal class TiebaConnector(private val api: TiebaApiClient) : ReadOnlyConnector() {
    override val id = ConnectorId.TIEBA
    override val summary = "Baidu Tieba search, forums, threads, floor replies, and account info"
    override val permissions = listOf(
        ConnectorPermission("search", "搜索帖子", "按关键词搜索贴吧帖子"),
        ConnectorPermission("forum.read", "吧内帖子列表", "浏览指定贴吧的帖子列表"),
        ConnectorPermission("thread.read", "帖子正文与回复", "分页读取帖子楼层与楼中楼回复"),
        ConnectorPermission("me.info", "个人账号资料", "查看当前登录账号资料", requiresAuth = true),
    )
    override val commands = listOf(
        ReadCommand("search", "search", "query", query = true, flags = listOf(pageFlag(), limitFlag(), sortFlag("relevance", "relevance", "time")), schema = PAGE,
            description = "Search threads"),
        ReadCommand("forum", "forum.read", "name|url", TiebaIdParser::forum, flags = listOf(pageFlag(), limitFlag(), sortFlag("reply", "reply", "time")), schema = PAGE,
            description = "Forum thread list"),
        ReadCommand("thread", "thread.read", "id|url", TiebaIdParser::thread,
            flags = listOf(pageFlag(), limitFlag(), ReadFlag("only-author", "0", choices = setOf("0", "1")), fullFlag()), schema = PAGE,
            description = "Thread posts and floors"),
        ReadCommand("replies", "thread.read", "thread-id|url", TiebaIdParser::thread,
            flags = listOf(ReadFlag("post", "", pattern = TiebaIdParser.numeric, required = true), pageFlag(), limitFlag(), fullFlag()), schema = PAGE,
            description = "Floor sub-replies"),
        ReadCommand("me info", "me.info", auth = true, schema = ITEM, ttlMs = 0,
            description = "Signed-in account info"),
    )
    override suspend fun read(call: ReadCall, context: ConnectorExecutionContext): ReadOutput {
        val cookie = context.readCookie()
        val ua = context.defaultUserAgent
        if (call.command.path == "me info") return api.me(cookie.orEmpty(), ua).let { readOutput(it, TiebaCliFormatters.item(it)) }
        val page = when (call.command.path) {
            "search" -> api.search(call.target, call.int("page"), call.int("limit"), call.flag("sort"), cookie, ua)
            "forum" -> api.forum(call.target, call.int("page"), call.int("limit"), call.flag("sort"), cookie, ua)
            "thread" -> api.thread(call.target, call.int("page"), call.int("limit"), call.flag("only-author") == "1", cookie, ua, full = call.bool("full"))
            else -> api.replies(call.target, call.flag("post"), call.int("page"), call.int("limit"), cookie, ua, full = call.bool("full"))
        }
        return readOutput(page, TiebaCliFormatters.page(page))
    }
    private companion object {
        const val ITEM = "{id,type,title,url,forum,author,authorId,text,images,imageCount,replyCount,likeCount,floor,createdAt,isPinned,isTruncated}"
        const val PAGE = "{title,targetId,items:[$ITEM],page,nextPage,hasMore,total}"
    }
}
