package app.rho.debug

import app.rho.core.data.RhoRepository
import app.rho.core.model.ConnectorId
import app.rho.core.model.CoreJson
import app.rho.core.protocol.connectors.bili.BiliConnector
import app.rho.core.protocol.cli.ConnectorExecutionContext
import kotlinx.serialization.json.*

/** Real API probes report statuses only; list contents and credentials never enter the report. */
internal suspend fun checkBiliFollowings(repository: RhoRepository): String {
    val base = repository.connectorStore.connectorContextFor(ConnectorId.BILIBILI)
    val context = ConnectorExecutionContext(base.isLoggedIn,
        base.grantedPermissions + BiliConnector.PERM_USER_FOLLOWINGS + BiliConnector.PERM_ME_INFO,
        base.defaultUserAgent, base::readCookie, base::prepare, base.accountScope)
    val lines = mutableListOf<String>()
    suspend fun query(command: String) = repository.cliRouter.execute(command, setOf(ConnectorId.BILIBILI)) { context }
    suspend fun check(label: String, target: String, page: Int = 1) {
        val result = query("bili user followings $target --page $page --limit 2 --json")
        if (result.isError) {
            val privacy = result.output.contains("private") && result.errorCode == app.rho.core.protocol.cli.CliErrorCode.PERMISSION_DENIED
            lines += "$label: ${if (privacy) "PASS (server privacy refusal preserved)" else "FAIL"} ${result.output}"
        } else {
            val data = CoreJson.Default.parseToJsonElement(result.output).jsonObject
            val valid = data["mid"]?.jsonPrimitive?.content == target && data["page"]?.jsonPrimitive?.int == page && data["items"]!!.jsonArray.size <= 2
            lines += "$label: ${if (valid) "PASS" else "FAIL"} (items=${data["items"]!!.jsonArray.size}, hasMore=${data["hasMore"]})"
        }
    }
    val help = query("bili user followings -h")
    lines += "Followings command help: ${if (!help.isError && help.output.contains("nextPage")) "PASS" else "FAIL"}"
    check("Public target 2", "2")
    check("Public target 1", "1")
    if (context.isLoggedIn) {
        val account = query("bili me info --json --no-cache")
        val mid = if (account.isError) null else CoreJson.Default.parseToJsonElement(account.output).jsonObject["mid"]?.jsonPrimitive?.contentOrNull
        if (mid != null) {
            check("Own followings page 1", mid)
            check("Own followings page 2", mid, 2)
        } else lines += "Own followings: SKIP (account check unavailable)"
    } else lines += "Own followings: SKIP (not signed in)"
    return lines.joinToString("\n")
}
