package app.rho.core

import app.rho.core.model.ConnectorId
import app.rho.core.model.CoreJson
import app.rho.core.model.groupConnectorPermissions
import app.rho.core.protocol.BiliApiClient
import app.rho.core.protocol.BiliCliFormatters
import app.rho.core.protocol.BiliConnector
import app.rho.core.protocol.BiliDynamicFeedResult
import app.rho.core.protocol.BiliDynamicIdParser
import app.rho.core.protocol.BiliDynamicParser
import app.rho.core.protocol.BiliFollowingTimelineResult
import app.rho.core.protocol.BiliUserIdParser
import app.rho.core.protocol.BiliVideoIdParser
import app.rho.core.protocol.BiliVideoRef
import app.rho.core.protocol.CliArgvTokenizer
import app.rho.core.protocol.CliErrorCode
import app.rho.core.protocol.ConnectorCachePolicies
import app.rho.core.protocol.ConnectorExecutionContext
import app.rho.core.protocol.CursorScanBatch
import app.rho.core.protocol.CursorScanParams
import app.rho.core.protocol.DoubanApiClient
import app.rho.core.protocol.DoubanConnector
import app.rho.core.protocol.HupuApiClient
import app.rho.core.protocol.HupuConnector
import app.rho.core.protocol.ParsedCliArgs
import app.rho.core.protocol.VirtualCliRouter
import app.rho.core.protocol.VirtualCliToolDefinition
import app.rho.core.protocol.WeiboApiClient
import app.rho.core.protocol.WeiboConnector
import app.rho.core.protocol.parseLooseTimestampSec
import app.rho.core.protocol.scanCursorStream
import java.time.ZoneId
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
        assertTrue(prompt.contains("### `bili`"))
        assertFalse(prompt.contains("**Common examples**"))
        assertTrue(prompt.contains("bili search"))
        assertTrue(prompt.contains("bili me"))
        assertFalse(prompt.contains("bili user"))
        assertFalse(prompt.contains("-h"))
        assertFalse(VirtualCliToolDefinition.RUN_COMMAND.description.contains("bili"))
        assertFalse(VirtualCliToolDefinition.RUN_COMMAND.parametersJson.contains("bili"))
        assertFalse(VirtualCliToolDefinition.RUN_COMMAND.description.contains("-h"))
        assertEquals("", router.buildSystemPromptSection(emptySet()) { ctx })
    }

    @Test
    fun biliDynamicParserFormatterAndCachePoliciesWork() = runTest {
        assertEquals("987654321012345678", BiliDynamicIdParser.parse("987654321012345678"))
        assertEquals(
            "987654321012345678",
            BiliDynamicIdParser.parse("https://t.bilibili.com/987654321012345678?tab=2"),
        )
        assertEquals(
            "987654321012345678",
            BiliDynamicIdParser.parse("https://www.bilibili.com/opus/987654321012345678"),
        )
        assertEquals(null, BiliDynamicIdParser.parse("not-a-dynamic"))

        val opusJson = CoreJson.parseObjectOrNull(
            """
            {
              "id_str": "112233445566",
              "type": "DYNAMIC_TYPE_FORWARD",
              "modules": {
                "module_author": {"name": "UP主A", "mid": 1001, "pub_ts": 1735000000, "pub_time": "2026-12-24"},
                "module_dynamic": {
                  "desc": {"text": "转发配图动态"}
                },
                "module_stat": {
                  "forward": {"count": 12},
                  "comment": {"count": 34},
                  "like": {"count": 567}
                }
              },
              "orig": {
                "id_str": "998877665544",
                "type": "DYNAMIC_TYPE_DRAW",
                "modules": {
                  "module_author": {"name": "原作者B", "mid": 2002},
                  "module_dynamic": {
                    "major": {
                      "type": "MAJOR_TYPE_OPUS",
                      "opus": {
                        "title": "画廊标题",
                        "summary": {"text": "今天拍的照片"},
                        "pics": [
                          {"url": "http://i0.hdslb.com/bfs/new_dyn/a.jpg", "width": 1920, "height": 1080},
                          {"url": "//i1.hdslb.com/bfs/new_dyn/b.png", "width": 800, "height": 600}
                        ]
                      }
                    }
                  }
                }
              }
            }
            """.trimIndent()
        )!!

        val parsed = BiliDynamicParser.parseItem(opusJson)!!
        assertEquals("112233445566", parsed.id)
        assertEquals("转发", parsed.typeLabel)
        assertEquals("998877665544", parsed.origin?.id)
        assertEquals(
            listOf("https://i0.hdslb.com/bfs/new_dyn/a.jpg", "https://i1.hdslb.com/bfs/new_dyn/b.png"),
            parsed.origin?.images?.map { it.url },
        )

        val detailText = BiliCliFormatters.formatDynamicDetailOutput(parsed)
        assertTrue(detailText.contains("https://i0.hdslb.com/bfs/new_dyn/a.jpg (referer: https://www.bilibili.com/) 1920x1080"))
        assertFalse(detailText.contains("建议传 referer"))

        val feedText = BiliCliFormatters.formatUserDynamicsOutput(
            BiliDynamicFeedResult(mid = 1001L, offset = "next_cursor", hasMore = true, items = listOf(parsed)),
        )
        assertTrue(feedText.contains("https://i0.hdslb.com/bfs/new_dyn/a.jpg (referer: https://www.bilibili.com/)"))
        assertTrue(feedText.contains("--offset next_cursor"))

        val ctx = ConnectorExecutionContext(
            isLoggedIn = false,
            grantedPermissions = setOf(BiliConnector.PERM_USER_DYNAMICS),
            defaultUserAgent = "TestUA/1.0",
            cookieProvider = { null },
        )
        val p1 = ConnectorCachePolicies.resolveBili(listOf("dynamic", "detail", "987654321012345678"), ctx)
        val p2 = ConnectorCachePolicies.resolveBili(listOf("dynamic", "https://t.bilibili.com/987654321012345678"), ctx)
        assertEquals(p1?.canonicalKey, p2?.canonicalKey)
        assertEquals(
            "user.dynamics|u=1001|o=|n=10|s=null|un=null|k=|t=|mp=1|json=false",
            ConnectorCachePolicies.resolveBili(listOf("user", "dynamics", "https://space.bilibili.com/1001"), ctx)?.canonicalKey,
        )

        val connector = BiliConnector(BiliApiClient(OkHttpClient()))
        val deniedCtx = ConnectorExecutionContext(
            isLoggedIn = false,
            grantedPermissions = emptySet(),
            defaultUserAgent = "TestUA/1.0",
            cookieProvider = { null },
        )
        val denied = connector.execute(listOf("user", "dynamics", "1001"), deniedCtx)
        assertEquals(CliErrorCode.PERMISSION_DENIED, denied.errorCode)
    }

    @Test
    fun biliFollowingTimelineHelpPermissionsFormatterAndCachePolicyWork() = runTest {
        val pgcJson = CoreJson.parseObjectOrNull(
            """
            {
              "id_str": "556677889900",
              "type": "DYNAMIC_TYPE_PGC_UNION",
              "modules": {
                "module_author": {"name": "番剧小助手", "mid": 999, "pub_ts": 1735000100, "pub_time": "2026-12-24"},
                "module_dynamic": {
                  "major": {
                    "type": "MAJOR_TYPE_PGC",
                    "pgc": {
                      "title": "某番剧 第12话",
                      "cover": "http://i0.hdslb.com/bfs/bangumi/ep12.jpg",
                      "jump_url": "//www.bilibili.com/bangumi/play/ep123"
                    }
                  }
                }
              }
            }
            """.trimIndent()
        )!!
        val pgcItem = BiliDynamicParser.parseItem(pgcJson)!!
        assertEquals("番剧", pgcItem.typeLabel)
        assertEquals("某番剧 第12话", pgcItem.title)
        assertEquals("https://www.bilibili.com/bangumi/play/ep123", pgcItem.articleUrl)
        assertEquals("https://i0.hdslb.com/bfs/bangumi/ep12.jpg", pgcItem.images.first().url)

        val liveJson = CoreJson.parseObjectOrNull(
            """
            {
              "id_str": "556677889901",
              "type": "DYNAMIC_TYPE_LIVE_RCMD",
              "modules": {
                "module_author": {"name": "主播A", "mid": 888, "pub_ts": 1735000200},
                "module_dynamic": {
                  "major": {
                    "type": "MAJOR_TYPE_LIVE_RCMD",
                    "live_rcmd": {
                      "content": "{\"live_play_info\":{\"title\":\"写代码直播\",\"cover\":\"//i0.hdslb.com/bfs/live/a.jpg\",\"link\":\"https://live.bilibili.com/12345\"}}"
                    }
                  }
                }
              }
            }
            """.trimIndent()
        )!!
        val liveItem = BiliDynamicParser.parseItem(liveJson)!!
        assertEquals("直播", liveItem.typeLabel)
        assertEquals("写代码直播", liveItem.title)
        assertEquals("https://i0.hdslb.com/bfs/live/a.jpg", liveItem.images.first().url)

        val text = BiliCliFormatters.formatFollowingTimelineOutput(
            BiliFollowingTimelineResult(type = "video", offset = "cursor_2", hasMore = true, items = listOf(pgcItem)),
        )
        assertTrue(text.contains("关注动态（视频"))
        assertTrue(text.contains("@番剧小助手"))
        assertTrue(text.contains("https://i0.hdslb.com/bfs/bangumi/ep12.jpg (referer: https://www.bilibili.com/)"))
        assertTrue(text.contains("bili me timeline --type video --offset cursor_2"))

        val connector = BiliConnector(BiliApiClient(OkHttpClient()))
        val signedInCtx = ConnectorExecutionContext(
            isLoggedIn = true,
            grantedPermissions = setOf(BiliConnector.PERM_ME_TIMELINE),
            defaultUserAgent = "TestUA/1.0",
            cookieProvider = { "SESSDATA=abc" },
        )
        assertEquals(null, ConnectorCachePolicies.resolveBili(listOf("me", "timeline"), signedInCtx))
        assertEquals(null, ConnectorCachePolicies.resolveBili(listOf("me", "following", "--type", "video"), signedInCtx))

        val rootHelp = connector.execute(listOf("-h"), signedInCtx)
        assertTrue(rootHelp.output.contains("me timeline"))
        val meHelp = connector.execute(listOf("me", "-h"), signedInCtx)
        assertTrue(meHelp.output.contains("timeline"))
        val leafHelp = connector.execute(listOf("me", "timeline", "-h"), signedInCtx)
        assertFalse(leafHelp.isError)
        assertTrue(leafHelp.output.contains("Usage:"))
        assertTrue(leafHelp.output.contains("--type"))
        assertTrue(leafHelp.output.contains("--max-pages"))
        assertTrue(leafHelp.output.contains("--json"))

        assertTrue(connector.quickPrompt(signedInCtx).contains("timeline"))

        val signedOutCtx = ConnectorExecutionContext(
            isLoggedIn = false,
            grantedPermissions = setOf(BiliConnector.PERM_ME_TIMELINE),
            defaultUserAgent = "TestUA/1.0",
            cookieProvider = { null },
        )
        assertEquals(CliErrorCode.AUTH_REQUIRED, connector.execute(listOf("me", "timeline"), signedOutCtx).errorCode)

        val deniedCtx = ConnectorExecutionContext(
            isLoggedIn = true,
            grantedPermissions = emptySet(),
            defaultUserAgent = "TestUA/1.0",
            cookieProvider = { "SESSDATA=abc" },
        )
        assertEquals(CliErrorCode.PERMISSION_DENIED, connector.execute(listOf("me", "timeline"), deniedCtx).errorCode)
        assertFalse(connector.quickPrompt(deniedCtx).contains("timeline"))
    }

    @Test
    fun cursorScanStreamRespectsBudgetAndIgnoresPinnedItemsForEarlyStop() = runTest {
        data class FakeItem(val id: Int, val ts: Long, val text: String, val pinned: Boolean = false)

        val pages = mapOf(
            0 to listOf(
                FakeItem(1, ts = 100L, text = "置顶旧帖 keyword", pinned = true),
                FakeItem(2, ts = 900L, text = "最新普通帖"),
                FakeItem(3, ts = 850L, text = "命中 keyword 一"),
            ),
            1 to listOf(
                FakeItem(4, ts = 750L, text = "命中 keyword 二"),
                FakeItem(5, ts = 500L, text = "早于 since 的普通帖 keyword"),
            ),
            2 to listOf(
                FakeItem(6, ts = 400L, text = "不应被拉取"),
            ),
        )
        var fetched = 0
        val out = scanCursorStream(
            initialCursor = 0,
            limit = 10,
            params = CursorScanParams(sinceSec = 700L, keyword = "keyword", maxPages = 5),
            interPageDelayMs = 0L,
            timestampSecOf = { it.ts },
            isPinnedOf = { it.pinned },
            matchesExtra = { it.text.contains("keyword") },
            fetchPage = { page ->
                fetched++
                val items = pages[page].orEmpty()
                Result.success(CursorScanBatch(items = items, nextCursor = page + 1, hasMore = page < 2))
            },
        ).getOrThrow()

        // Pinned old post (ts=100) must NOT trigger early stop on page 0; page 1 stops early at ts=500.
        assertEquals(2, fetched)
        assertEquals(listOf(3, 4), out.items.map { it.id })
        assertFalse(out.hasMore)
        assertFalse(out.hitScanLimit)
        assertEquals(5, out.scannedCount)

        // With maxPages=1 and limit=10, hitScanLimit must be true.
        val limited = scanCursorStream(
            initialCursor = 0,
            limit = 10,
            params = CursorScanParams(keyword = "keyword", maxPages = 1),
            interPageDelayMs = 0L,
            timestampSecOf = { it.ts },
            isPinnedOf = { it.pinned },
            matchesExtra = { it.text.contains("keyword") },
            fetchPage = { page ->
                Result.success(CursorScanBatch(items = pages[page].orEmpty(), nextCursor = page + 1, hasMore = true))
            },
        ).getOrThrow()
        assertTrue(limited.hitScanLimit)
        assertEquals(1, limited.nextCursor)

        // Weibo RFC timestamp parses cleanly; relative labels return null.
        val ts = parseLooseTimestampSec("Sun Dec 20 12:00:00 +0800 2026", ZoneId.of("Asia/Shanghai"))
        assertTrue(ts != null && ts > 0L)
        assertEquals(null, parseLooseTimestampSec("3分钟前"))
    }

    @Test
    fun weiboDoubanAndHupuProvideStandardizedRootAndLeafHelp() = runTest {
        val client = OkHttpClient()
        val anonDeniedCtx = ConnectorExecutionContext(
            isLoggedIn = false,
            grantedPermissions = emptySet(),
            defaultUserAgent = "TestUA/1.0",
            cookieProvider = { null },
        )

        val weibo = WeiboConnector(WeiboApiClient(client))
        val weiboRoot = weibo.execute(listOf("-h"), anonDeniedCtx)
        assertFalse(weiboRoot.isError)
        assertTrue(weiboRoot.output.contains("[denied]"))
        val weiboLeaf = weibo.execute(listOf("user", "posts", "-h"), anonDeniedCtx)
        assertFalse(weiboLeaf.isError)
        assertTrue(weiboLeaf.output.contains("Usage:"))
        assertTrue(weiboLeaf.output.contains("--max-pages"))

        val douban = DoubanConnector(DoubanApiClient(client))
        val doubanRoot = douban.execute(listOf("-h"), anonDeniedCtx)
        assertFalse(doubanRoot.isError)
        assertTrue(doubanRoot.output.contains("[denied]"))
        val doubanLeaf = douban.execute(listOf("info", "-h"), anonDeniedCtx)
        assertFalse(doubanLeaf.isError)
        assertTrue(doubanLeaf.output.contains("Usage:"))
        assertTrue(doubanLeaf.output.contains("--json"))

        val hupu = HupuConnector(HupuApiClient(client))
        val hupuRoot = hupu.execute(listOf("-h"), anonDeniedCtx)
        assertFalse(hupuRoot.isError)
        assertTrue(hupuRoot.output.contains("[denied]"))
        val hupuLeaf = hupu.execute(listOf("search", "-h"), anonDeniedCtx)
        assertFalse(hupuLeaf.isError)
        assertTrue(hupuLeaf.output.contains("Usage:"))
        assertTrue(hupuLeaf.output.contains("--json"))
    }
}
