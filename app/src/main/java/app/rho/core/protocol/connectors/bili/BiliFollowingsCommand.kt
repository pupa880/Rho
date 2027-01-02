package app.rho.core.protocol.connectors.bili

import app.rho.core.model.ConnectorId
import app.rho.core.model.ConnectorPermission
import app.rho.core.protocol.cli.ConnectorExecutionContext
import app.rho.core.protocol.cli.ReadCall
import app.rho.core.protocol.cli.ReadCommand
import app.rho.core.protocol.cli.ReadOnlyConnector
import app.rho.core.protocol.cli.ReadOutput
import app.rho.core.protocol.cli.limitFlag
import app.rho.core.protocol.cli.pageFlag
import app.rho.core.protocol.cli.readOutput

/** A separate command module keeps the legacy Bilibili router from growing another handler. */
internal class BiliFollowingsCommand(private val api: BiliApiClient) : ReadOnlyConnector() {
    override val id = ConnectorId.BILIBILI
    override val summary = "Bilibili user following list"
    override val permissions = listOf(ConnectorPermission(
        BiliConnector.PERM_USER_FOLLOWINGS, "用户关注列表", "查看指定用户公开的关注列表；遵循对方隐私设置",
        groupId = BiliConnector.GROUP_USER, groupLabel = "UP 主",
    ))
    override val commands = listOf(ReadCommand(
        "user followings", BiliConnector.PERM_USER_FOLLOWINGS, "UID|space_url",
        normalizeTarget = { BiliUserIdParser.parse(it)?.takeIf { mid -> mid > 0 }?.toString() },
        flags = listOf(pageFlag(), limitFlag()),
        schema = "{mid,page,totalCount,hasMore,nextPage,items:[{mid,name,url,sign,face,followedAt,officialTitle}]}",
        ttlMs = 0, // Recheck server privacy on every read, even if a previous list was public.
        description = "Following list (subject to privacy)",
    ))

    override suspend fun read(call: ReadCall, context: ConnectorExecutionContext): ReadOutput {
        val result = api.getUserFollowings(call.target, call.int("page"), call.int("limit"), context.readCookie(), context.defaultUserAgent).getOrThrow()
        return readOutput(result, buildString {
            appendLine("Following list for ${result.mid} | Page ${result.page} | Total ${result.totalCount}")
            if (result.items.isEmpty()) appendLine("No following users on this page.")
            result.items.forEachIndexed { index, user ->
                appendLine("${index + 1}. ${user.name} (${user.mid})\n${user.url}")
                if (user.sign.isNotBlank()) appendLine("Bio: ${user.sign}")
                if (user.officialTitle.isNotBlank()) appendLine("Verified: ${user.officialTitle}")
            }
            result.nextPage?.let { append("Next: bili user followings ${result.mid} --page $it --limit ${call.int("limit")}") }
        }.trimEnd())
    }
}
