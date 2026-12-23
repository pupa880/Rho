package app.rho.core

import app.rho.core.model.ConnectorId
import app.rho.core.model.groupConnectorPermissions
import app.rho.core.protocol.BiliApiClient
import app.rho.core.protocol.BiliConnector
import app.rho.core.protocol.BiliUserIdParser
import app.rho.core.protocol.BiliVideoIdParser
import app.rho.core.protocol.BiliVideoRef
import app.rho.core.protocol.CliArgvTokenizer
import app.rho.core.protocol.CliErrorCode
import app.rho.core.protocol.ConnectorExecutionContext
import app.rho.core.protocol.ParsedCliArgs
import app.rho.core.protocol.VirtualCliRouter
import app.rho.core.protocol.VirtualCliToolDefinition
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VirtualCliAndBiliTest {

    @Test
    fun tokenizerHandlesQuotesAndEscapes() {
        val res = CliArgvTokenizer.tokenize("""bili search "Kotlin 协程" --limit=5 --sort 'pubdate'""").getOrThrow()
        assertEquals(listOf("bili", "search", "Kotlin 协程", "--limit=5", "--sort", "pubdate"), res)

        val err = CliArgvTokenizer.tokenize("""bili search "unterminated""")
        assertTrue(err.isFailure)
    }

    @Test
    fun parsedCliArgsSupportsShortAndLongFlags() {
        val parsed = ParsedCliArgs.parse(
            args = listOf("BV1xx411c7mD", "-p", "2", "--limit=2000", "--ts"),
            valueFlags = setOf("part", "limit"),
            shortAliases = mapOf("p" to "part", "n" to "limit"),
            booleanFlags = setOf("help", "h", "ts"),
        ).getOrThrow()

        assertEquals(listOf("BV1xx411c7mD"), parsed.positionals)
        assertEquals(2, parsed.intFlag("part", default = 1).getOrThrow())
        assertEquals(2000, parsed.intFlag("limit", default = 4000).getOrThrow())
        assertTrue(parsed.hasFlag("ts"))
    }

    @Test
    fun biliIdParsersHandleCommonFormats() {
        assertEquals(BiliVideoRef.Bvid("BV1xx411c7mD"), BiliVideoIdParser.parse("BV1xx411c7mD"))
        assertEquals(
            BiliVideoRef.Bvid("BV1xx411c7mD"),
            BiliVideoIdParser.parse("https://www.bilibili.com/video/BV1xx411c7mD/?spm_id_from=333.1007"),
        )
        assertEquals(BiliVideoRef.Aid(170001L), BiliVideoIdParser.parse("av170001"))
        assertEquals(BiliVideoRef.Aid(170001L), BiliVideoIdParser.parse("https://m.bilibili.com/video/av170001"))
        assertEquals(BiliVideoRef.Aid(170001L), BiliVideoIdParser.parse("170001"))
        assertEquals(BiliVideoRef.ShortUrl("https://b23.tv/abc123"), BiliVideoIdParser.parse("https://b23.tv/abc123"))
        assertEquals(null, BiliVideoIdParser.parse("not-a-video"))

        assertEquals(123456L, BiliUserIdParser.parse("123456"))
        assertEquals(123456L, BiliUserIdParser.parse("mid:123456"))
        assertEquals(123456L, BiliUserIdParser.parse("https://space.bilibili.com/123456/video"))
        assertEquals(null, BiliUserIdParser.parse("invalid"))
    }

    @Test
    fun permissionGroupingCoversAllBiliPermissions() {
        val connector = BiliConnector(BiliApiClient(OkHttpClient()))
        val groups = groupConnectorPermissions(connector.permissions)
        assertEquals(listOf("discover", "video", "user", "me"), groups.map { it.id })
        assertEquals(connector.permissions.size, groups.sumOf { it.permissions.size })
        // User-facing descriptions must not leak CLI command strings.
        assertTrue(connector.permissions.none { it.description.contains("bili ") })
    }

    @Test
    fun routerBlocksDisabledPermissionsAndEnforcesAuthOnMeCommands() = runTest {
        val connector = BiliConnector(BiliApiClient(OkHttpClient()))
        val router = VirtualCliRouter(listOf(connector))
        val ctx = ConnectorExecutionContext(
            isLoggedIn = false,
            grantedPermissions = setOf(
                BiliConnector.PERM_SEARCH,
                BiliConnector.PERM_VIDEO_INFO,
                BiliConnector.PERM_ME_HISTORY,
            ),
            defaultUserAgent = "TestUA/1.0",
            cookieProvider = { null },
        )

        val blocked = router.execute("bili -h", emptySet()) { ctx }
        assertTrue(blocked.isError)
        assertEquals(CliErrorCode.PERMISSION_DENIED, blocked.errorCode)

        val help = router.execute("bili -h", setOf(ConnectorId.BILIBILI)) { ctx }
        assertFalse(help.isError)
        assertTrue(help.output.contains("recommend"))
        assertTrue(help.output.contains("video related"))
        assertTrue(help.output.contains("user search"))
        assertTrue(help.output.contains("video comments"))
        assertTrue(help.output.contains("me history"))
        assertTrue(help.output.contains("signed out"))

        val typo = router.execute("bili vid", setOf(ConnectorId.BILIBILI)) { ctx }
        assertTrue(typo.isError)
        assertEquals(CliErrorCode.UNKNOWN_COMMAND, typo.errorCode)
        assertTrue(typo.output.contains("video"))

        val denied = router.execute("bili video comments BV1xx411c7mD", setOf(ConnectorId.BILIBILI)) { ctx }
        assertTrue(denied.isError)
        assertEquals(CliErrorCode.PERMISSION_DENIED, denied.errorCode)

        val deniedRec = router.execute("bili recommend", setOf(ConnectorId.BILIBILI)) { ctx }
        assertTrue(deniedRec.isError)
        assertEquals(CliErrorCode.PERMISSION_DENIED, deniedRec.errorCode)

        val deniedRelated = router.execute("bili video related BV1xx411c7mD", setOf(ConnectorId.BILIBILI)) { ctx }
        assertTrue(deniedRelated.isError)
        assertEquals(CliErrorCode.PERMISSION_DENIED, deniedRelated.errorCode)

        val authErr = router.execute("bili me history", setOf(ConnectorId.BILIBILI)) { ctx }
        assertTrue(authErr.isError)
        assertEquals(CliErrorCode.AUTH_REQUIRED, authErr.errorCode)

        var prepareCount = 0
        val ctxWithPrepare = ConnectorExecutionContext(
            isLoggedIn = false,
            grantedPermissions = setOf(BiliConnector.PERM_SEARCH),
            defaultUserAgent = "TestUA/1.0",
            cookieProvider = { null },
            beforeExecute = { prepareCount++ },
        )
        router.execute("bili -h", setOf(ConnectorId.BILIBILI)) { ctxWithPrepare }
        assertEquals(1, prepareCount)

        val prompt = router.buildSystemPromptSection(setOf(ConnectorId.BILIBILI)) { ctx }
        assertTrue(prompt.contains("run_command"))
        assertTrue(prompt.contains("**Overview**"))
        assertTrue(prompt.contains("**Command syntax**"))
        assertTrue(prompt.contains("**Common examples**"))
        assertTrue(prompt.contains("bili search"))
        assertTrue(prompt.contains("bili me"))
        assertFalse(prompt.contains("bili user"))
        assertFalse(prompt.contains("-h"))
        assertFalse(VirtualCliToolDefinition.RUN_COMMAND.description.contains("bili"))
        assertFalse(VirtualCliToolDefinition.RUN_COMMAND.parametersJson.contains("bili"))
        assertFalse(VirtualCliToolDefinition.RUN_COMMAND.description.contains("-h"))
        assertEquals("", router.buildSystemPromptSection(emptySet()) { ctx })
    }
}
