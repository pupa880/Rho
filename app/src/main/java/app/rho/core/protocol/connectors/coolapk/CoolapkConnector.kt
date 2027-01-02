package app.rho.core.protocol.connectors.coolapk

import app.rho.core.model.ConnectorId
import app.rho.core.model.ConnectorPermission
import app.rho.core.protocol.cli.CliErrorCode
import app.rho.core.protocol.cli.ConnectorExecutionContext
import app.rho.core.protocol.cli.ReadApiException
import app.rho.core.protocol.cli.ReadCall
import app.rho.core.protocol.cli.ReadCommand
import app.rho.core.protocol.cli.ReadFlag
import app.rho.core.protocol.cli.ReadOnlyConnector
import app.rho.core.protocol.cli.ReadOutput
import app.rho.core.protocol.cli.limitFlag
import app.rho.core.protocol.cli.pageFlag
import app.rho.core.protocol.cli.readOutput
import app.rho.core.protocol.cli.sortFlag

internal class CoolapkConnector(
    private val api: CoolapkApiClient,
    private val onVerificationRequired: suspend () -> Boolean = { false },
) : ReadOnlyConnector() {
    override val id = ConnectorId.COOLAPK
    override val summary = "Coolapk search, feeds, comments, users, apps, and account info"
    override val permissions = listOf(
        ConnectorPermission("search", "搜索动态与内容", "搜索酷安动态、用户、话题和应用"),
        ConnectorPermission("feed.read", "动态全文与评论", "查看动态全文、评论及楼中楼回复"),
        ConnectorPermission("user.read", "用户资料", "查看指定酷安用户的公开资料"),
        ConnectorPermission("app.read", "应用详情", "查看应用介绍、版本与评分"),
        ConnectorPermission("me.info", "个人账号资料", "查看当前登录账号资料", requiresAuth = true),
    )
    private val paging = listOf(pageFlag(), limitFlag(), ReadFlag("last-id", "", pattern = optionalId))
    override val commands = listOf(
        ReadCommand("search", "search", "query", query = true,
            flags = listOf(ReadFlag("type", "feed", "t", choices = setOf("feed", "user", "feedTopic", "apk")), sortFlag("default", "default", "hot", "new")) + paging, schema = PAGE,
            description = "Search feeds, users, topics, and apps"),
        ReadCommand("feed", "feed.read", "id|url", CoolapkIdParser::feed, schema = ITEM,
            description = "Feed detail"),
        ReadCommand("comments", "feed.read", "feed-id|url", CoolapkIdParser::feed,
            flags = listOf(sortFlag("lastupdate_desc", "lastupdate_desc", "dateline_desc", "popular")) + paging, schema = PAGE,
            description = "Feed comments"),
        ReadCommand("replies", "feed.read", "reply-id", { it.takeIf(CoolapkIdParser.numeric::matches) }, flags = paging, schema = PAGE,
            description = "Comment sub-replies"),
        ReadCommand("user", "user.read", "uid|url", CoolapkIdParser::user, schema = ITEM,
            description = "User profile"),
        ReadCommand("app", "app.read", "package|url", CoolapkIdParser::app, schema = ITEM,
            description = "App details"),
        ReadCommand("me info", "me.info", auth = true, schema = ITEM, ttlMs = 0,
            description = "Signed-in account info"),
    )
    override suspend fun read(call: ReadCall, context: ConnectorExecutionContext): ReadOutput {
        val cookie = context.readCookie()
        return try {
            readContent(call, context)
        } catch (e: CoolapkVerificationRequired) {
            if (!onVerificationRequired()) throw ReadApiException(CliErrorCode.UPSTREAM_ERROR,
                "Coolapk verification was declined, closed, or timed out. Ask the user before trying again.")
            if (context.readCookie() != cookie) throw ReadApiException(CliErrorCode.AUTH_REQUIRED,
                "Coolapk account changed during verification. Run the query again for the current account.")
            // Retry the original read once; a repeated challenge must not start an endless prompt loop.
            readContent(call, context)
        }
    }

    private suspend fun readContent(call: ReadCall, context: ConnectorExecutionContext): ReadOutput {
        val cookie = context.readCookie()
        val ua = context.defaultUserAgent
        return when (call.command.path) {
            "search" -> api.search(call.target, call.flag("type"), call.int("page"), call.int("limit"), call.flag("sort"), call.flag("last-id"), cookie, ua).let { readOutput(it, CoolapkCliFormatters.page(it)) }
            "comments", "replies" -> api.comments(call.target, call.int("page"), call.int("limit"), call.flags["sort"].orEmpty(), call.flag("last-id"), call.command.path == "replies", cookie, ua).let { readOutput(it, CoolapkCliFormatters.page(it)) }
            else -> {
                val item = when (call.command.path) {
                    "feed" -> api.detail(call.target, cookie, ua)
                    "user" -> api.user(call.target, cookie, ua)
                    "app" -> api.app(call.target, cookie, ua)
                    else -> api.me(cookie.orEmpty(), ua)
                }
                readOutput(item, CoolapkCliFormatters.item(item))
            }
        }
    }
    private companion object {
        val optionalId = Regex("(?:[1-9][0-9]{0,24})?")
        const val ITEM = "{id,type,title,url,author,authorId,text,images,likeCount,replyCount,createdAt,packageName,rating,version,isTruncated,forwarded}"
        const val PAGE = "{items:[$ITEM],page,nextPage,hasMore,lastId}"
    }
}
