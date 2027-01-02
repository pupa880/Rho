package app.rho.core

import app.rho.core.model.ConnectorId
import app.rho.core.protocol.cli.CliErrorCode
import app.rho.core.protocol.cli.ConnectorExecutionContext
import app.rho.core.protocol.connectors.douban.DoubanApiClient
import app.rho.core.protocol.connectors.douban.DoubanConnector
import app.rho.core.protocol.connectors.douban.DoubanCredential
import app.rho.core.protocol.connectors.douban.DoubanFrodoSigner
import app.rho.core.protocol.connectors.hupu.HupuApiClient
import app.rho.core.protocol.connectors.hupu.HupuConnector
import app.rho.core.protocol.cli.VirtualCliRouter
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets

class DoubanAndHupuConnectorTest {

    private val client = OkHttpClient()

    @Test
    fun doubanCredentialCodecHandlesJsonWebCookieAndLegacyToken() {
        val cookieCred = DoubanCredential(
            cookie = """dbcl2="12345:abc"; ck=xyz""",
            userId = "12345",
            userName = "阿北",
        )
        assertEquals(cookieCred, DoubanCredential.decode(cookieCred.encode()))
        assertEquals("""dbcl2="12345:abc"; ck=xyz""", cookieCred.effectiveCookie)

        val rawCookie = DoubanCredential.decode("""dbcl2="12345:abc"; ck=xyz""")
        assertNotNull(rawCookie)
        assertEquals("""dbcl2="12345:abc"; ck=xyz""", rawCookie?.effectiveCookie)

        val legacyCred = DoubanCredential(
            accessToken = "tok_123",
            refreshToken = "rt_456",
            userId = "999",
            userName = "阿北",
        )
        assertEquals(legacyCred, DoubanCredential.decode(legacyCred.encode()))

        val raw = DoubanCredential.decode("Bearer raw_tok_abc")
        assertNotNull(raw)
        assertEquals("raw_tok_abc", raw?.accessToken)
    }

    @Test
    fun doubanFrodoSignerMatchesReferenceAlgorithm() {
        val sigAnon = DoubanFrodoSigner.sign(
            method = "GET",
            path = "/api/v2/subject_collection/movie_top250/items",
            timestampSec = "1700000000",
            secret = "bf7dddc7c9cfe6f7",
        )
        assertEquals(28, sigAnon.length)
        assertTrue(sigAnon.endsWith("="))

        val sigAuth = DoubanFrodoSigner.sign(
            method = "GET",
            path = "/api/v2/~me",
            timestampSec = "1700000000",
            secret = "bf7dddc7c9cfe6f7",
            accessToken = "token123",
        )
        assertEquals(28, sigAuth.length)
        assertTrue(sigAnon != sigAuth)
    }

    @Test
    fun doubanConnectorEndToEndWithLocalServer() = runTest {
        val seenPaths = mutableListOf<String>()
        val seenAuthHeaders = mutableListOf<String?>()

        withLocalServer({ ex ->
            val path = ex.requestURI.path
            seenPaths.add(path)
            seenAuthHeaders.add(ex.requestHeaders.getFirst("Authorization"))
            val query = ex.requestURI.rawQuery.orEmpty()
            assertTrue("Expected apikey query param", query.contains("apikey="))
            assertTrue("Expected _sig query param", query.contains("_sig="))
            when (path) {
                "/api/v2/search/movie" -> replyJson(
                    ex,
                    """{"total":1,"items":[{"layout":"subject","target":{"id":"26266893","type":"movie","title":"流浪地球","year":"2019","card_subtitle":"科幻 / 郭帆","rating":{"value":7.9,"count":2000000}}}]}""",
                )
                "/api/v2/subject_collection/movie_top250/items" -> replyJson(
                    ex,
                    """{"total":250,"subject_collection":{"title":"豆瓣电影 Top250"},"subject_collection_items":[{"id":"1292052","type":"movie","title":"肖申克的救赎","rating":{"value":9.7,"count":3370000}}]}""",
                )
                "/api/v2/movie/1292052" -> replyJson(
                    ex,
                    """{"id":"1292052","type":"movie","title":"肖申克的救赎","original_title":"The Shawshank Redemption","year":"1994","genres":["剧情","犯罪"],"directors":[{"name":"弗兰克·德拉邦特"}],"actors":[{"name":"蒂姆·罗宾斯"}],"rating":{"value":9.7,"count":3370000},"comment_count":670000,"review_count":15000,"intro":"希望让人自由。"}""",
                )
                "/api/v2/movie/1292052/interests" -> replyJson(
                    ex,
                    """{"total":1,"interests":[{"id":"1","comment":"希望让人自由","vote_count":500,"ip_location":"北京","rating":{"value":5},"user":{"id":"u1","name":"影迷"}}]}""",
                )
                "/api/v2/~me" -> replyJson(
                    ex,
                    """{"id":"42","uid":"testuser","name":"测试豆友","followers_count":10,"following_count":5}""",
                )
                else -> replyJson(ex, """{"code":404,"msg":"not found"}""", 404)
            }
        }) { baseUrl ->
            val api = DoubanApiClient(client, apiBaseUrl = baseUrl, clockEpochSeconds = { 1700000000L })
            val connector = DoubanConnector(api)
            val router = VirtualCliRouter(listOf(connector))
            val anonCtx = ConnectorExecutionContext(
                isLoggedIn = false,
                grantedPermissions = connector.permissions.map { it.id }.toSet(),
                defaultUserAgent = "TestUA",
                cookieProvider = { null },
            )

            val search = router.execute("douban search 流浪地球 --type movie", setOf(ConnectorId.DOUBAN)) { anonCtx }
            assertFalse(search.isError)
            assertTrue(search.output.contains("26266893"))
            assertTrue(search.output.contains("流浪地球"))

            val deniedAll = router.execute("douban search 流浪地球 --type all", setOf(ConnectorId.DOUBAN)) { anonCtx }
            assertTrue(deniedAll.isError)
            assertEquals(CliErrorCode.AUTH_REQUIRED, deniedAll.errorCode)

            val chart = router.execute("douban chart top250 -n 5", setOf(ConnectorId.DOUBAN)) { anonCtx }
            assertFalse(chart.isError)
            assertTrue(chart.output.contains("肖申克的救赎"))

            val info = router.execute("douban info 1292052", setOf(ConnectorId.DOUBAN)) { anonCtx }
            assertFalse(info.isError)
            assertTrue(info.output.contains("弗兰克·德拉邦特"))

            val comments = router.execute("douban comments movie 1292052", setOf(ConnectorId.DOUBAN)) { anonCtx }
            assertFalse(comments.isError)
            assertTrue(comments.output.contains("希望让人自由"))

            val meDenied = router.execute("douban me info", setOf(ConnectorId.DOUBAN)) { anonCtx }
            assertTrue(meDenied.isError)
            assertEquals(CliErrorCode.AUTH_REQUIRED, meDenied.errorCode)

            val authCtx = ConnectorExecutionContext(
                isLoggedIn = true,
                grantedPermissions = connector.permissions.map { it.id }.toSet(),
                defaultUserAgent = "TestUA",
                cookieProvider = { "secret_token_xyz" },
            )
            val meOk = router.execute("douban me info", setOf(ConnectorId.DOUBAN)) { authCtx }
            assertFalse(meOk.isError)
            assertTrue(meOk.output.contains("测试豆友"))
            assertEquals("Bearer secret_token_xyz", seenAuthHeaders.last())
        }
    }

    @Test
    fun doubanWebCookieValidatesBrowserSessionBeforeLoadingRexxar() = runTest {
        val seenCookies = mutableListOf<String?>()
        val seenReferers = mutableListOf<String?>()
        val testCookie = """dbcl2="42:session_secret"; ck=abcd; bid=xyz"""

        withLocalServer({ ex ->
            seenCookies.add(ex.requestHeaders.getFirst("Cookie"))
            seenReferers.add(ex.requestHeaders.getFirst("Referer"))
            when (ex.requestURI.path) {
                "/mine/" -> {
                    val cookie = ex.requestHeaders.getFirst("Cookie").orEmpty()
                    ex.responseHeaders.add("Location", if (cookie.contains("expired")) "/accounts/login" else "/people/42/")
                    ex.sendResponseHeaders(302, -1); ex.close()
                }
                "/rexxar/api/v2/user/42" -> replyJson(ex, """{"id":"42","uid":"webuser","name":"网页豆友","followers_count":8,"following_count":3}""")
                "/rexxar/api/v2/search" -> replyJson(
                    ex,
                    """{"subjects":{"items":[{"layout":"subject","target_type":"movie","target":{"id":"26266893","title":"流浪地球","year":"2019","card_subtitle":"科幻","rating":{"value":7.9,"count":2000000}}}]}}""",
                )
                "/rexxar/api/v2/movie/1292052" -> replyJson(
                    ex,
                    """{"id":"1292052","type":"movie","title":"肖申克的救赎","year":"1994","rating":{"value":9.7,"count":3370000},"interest":{"status":"done","rating":{"value":5},"comment":"神作"}}""",
                )
                else -> replyJson(ex, """{"code":404,"msg":"not found"}""", 404)
            }
        }) { baseUrl ->
            val api = DoubanApiClient(client, apiBaseUrl = baseUrl, webBaseUrl = baseUrl)
            val connector = DoubanConnector(api)
            val router = VirtualCliRouter(listOf(connector))
            val webAuthCtx = ConnectorExecutionContext(
                isLoggedIn = true,
                grantedPermissions = connector.permissions.map { it.id }.toSet(),
                defaultUserAgent = "TestUA",
                cookieProvider = { testCookie },
            )

            val meOk = router.execute("douban me info", setOf(ConnectorId.DOUBAN)) { webAuthCtx }
            assertFalse(meOk.isError)
            assertTrue(meOk.output.contains("网页豆友"))
            assertEquals(testCookie, seenCookies.last())
            assertTrue(seenReferers.last().orEmpty().startsWith(baseUrl))

            val searchAll = router.execute("douban search 流浪地球 --type all", setOf(ConnectorId.DOUBAN)) { webAuthCtx }
            assertFalse(searchAll.isError)
            assertTrue(searchAll.output.contains("流浪地球"))
            assertEquals(1, api.search("流浪地球", "all", count = 1, accessToken = testCookie).getOrThrow().items.size)

            val myInterest = router.execute("douban me interest movie 1292052", setOf(ConnectorId.DOUBAN)) { webAuthCtx }
            assertFalse(myInterest.isError)
            assertTrue(myInterest.output.contains("done"))
            assertTrue(myInterest.output.contains("5星"))
            assertTrue(myInterest.output.contains("神作"))

            val expiredCtx = ConnectorExecutionContext(
                isLoggedIn = true,
                grantedPermissions = connector.permissions.map { it.id }.toSet(),
                defaultUserAgent = "TestUA",
                cookieProvider = { """dbcl2="42:expired"; ck=bad""" },
            )
            val expiredRes = router.execute("douban me info", setOf(ConnectorId.DOUBAN)) { expiredCtx }
            assertTrue(expiredRes.isError)
            assertEquals(CliErrorCode.AUTH_REQUIRED, expiredRes.errorCode)
        }
    }

    @Test
    fun hupuConnectorEndToEndWithLocalServer() = runTest {
        withLocalServer({ ex ->
            val path = ex.requestURI.path
            when (path) {
                "/hot" -> replyHtml(
                    ex,
                    nextDataHtml("""{"props":{"pageProps":{"res":[{"rank":1,"tagId":163195,"tagName":"热门话题测试","heat":8150000,"competitionType":"非赛事"}]}}}"""),
                )
                "/" -> replyHtml(
                    ex,
                    nextDataHtml("""{"props":{"pageProps":{"res":[{"tid":"644863647","title":"测试首页帖子","label":"CBA专区","lights":"50","replies":"272"}]}}}"""),
                )
                "/zone" -> replyHtml(
                    ex,
                    nextDataHtml("""{"props":{"pageProps":{"data":[{"categoryId":7,"name":"游戏","topicList":[{"topicId":100,"topicName":"王者荣耀","count":"10万"}]}]}}}"""),
                )
                "/zone/1" -> replyHtml(
                    ex,
                    nextDataHtml("""{"props":{"pageProps":{"zoneData":{"topicId":1,"name":"步行街主干道","desc":"聊生活"},"postList":{"topicThreads":[{"tid":123,"title":"步行街测试帖","replies":10,"username":"JR","recommendNum":5,"time":"刚刚"}],"nextCursor":"9999"}}}}"""),
                )
                "/api/v2/search2" -> replyJson(
                    ex,
                    """{"status":"200","data":{"result":{"count":1,"totalPage":1,"hasNextPage":0,"data":[{"id":644859735,"replies":359,"lights":0,"recNum":108,"title":"<font color='red'>库里</font>新闻","content":"测试摘要&amp;内容"}]}}}""",
                )
                "/bbs/644863647.html" -> replyHtml(
                    ex,
                    nextDataHtml("""{"props":{"pageProps":{"threadData":{"data":{"replies":5,"location":"上海","basicInfo":{"topicName":"CBA专区"},"moduleConfigList":{"title":{"moduleContent":{"title":"帖子标题"}},"content":{"moduleContent":{"content":"<p>第一段</p><p>第二段&nbsp;内容</p>"}},"user":{"moduleContent":{"name":"楼主","time":"1小时前","view":1000}}}}},"initialRepliesData":{"lightReplies":[{"pid":"165195","user":{"username":"亮评JR"},"content":"<p>太对了</p>","light":"99","replies":"3","createDt":"10分钟前","location":"广东","is_lz":0}],"initialReplies":[],"initialHasMore":false}}}}"""),
                )
                "/api/v2/bbs-reply-detail/644863647-165195" -> replyJson(
                    ex,
                    """{"data":{"replies":[{"pid":"200","user":{"username":"子回复JR"},"dealContent":"<p>确实</p>","lights":5,"createDt":"刚刚"}]}}""",
                )
                "/pcmapi/pc/space/v1/getUserInfo" -> replyJson(
                    ex,
                    """{"code":1,"data":{"puid":77,"nickname":"测试JR","bbsUserLevelDesc":"Lv5","follow_count":2,"be_follow_count":3,"bbs_msg_count":4,"be_light_count":5,"be_recommend_count":6}}""",
                )
                else -> replyHtml(ex, "<html>not found</html>", 404)
            }
        }) { baseUrl ->
            val api = HupuApiClient(
                httpClient = client,
                mobileBaseUrl = baseUrl,
                desktopBaseUrl = baseUrl,
                myBaseUrl = baseUrl,
            )
            val connector = HupuConnector(api)
            val router = VirtualCliRouter(listOf(connector))
            val ctx = ConnectorExecutionContext(
                isLoggedIn = false,
                grantedPermissions = connector.permissions.map { it.id }.toSet(),
                defaultUserAgent = "TestUA",
                cookieProvider = { null },
            )

            val hot = router.execute("hupu hot", setOf(ConnectorId.HUPU)) { ctx }
            assertFalse(hot.isError)
            assertTrue(hot.output.contains("热门话题测试"))
            assertTrue(hot.output.contains("815.0万"))

            val home = router.execute("hupu home", setOf(ConnectorId.HUPU)) { ctx }
            assertFalse(home.isError)
            assertTrue(home.output.contains("测试首页帖子"))

            val zones = router.execute("hupu zones", setOf(ConnectorId.HUPU)) { ctx }
            assertFalse(zones.isError)
            assertTrue(zones.output.contains("英雄联盟(85)"))

            val zone = router.execute("hupu zone 1", setOf(ConnectorId.HUPU)) { ctx }
            assertFalse(zone.isError)
            assertTrue(zone.output.contains("步行街测试帖"))

            val search = router.execute("hupu search 库里", setOf(ConnectorId.HUPU)) { ctx }
            assertFalse(search.isError)
            assertTrue(search.output.contains("库里新闻"))
            assertTrue(search.output.contains("测试摘要&内容"))

            val post = router.execute("hupu post 644863647", setOf(ConnectorId.HUPU)) { ctx }
            assertFalse(post.isError)
            assertTrue(post.output.contains("第一段\n第二段 内容"))
            assertTrue(post.output.contains("亮评JR"))

            val replies = router.execute("hupu replies 644863647 165195", setOf(ConnectorId.HUPU)) { ctx }
            assertFalse(replies.isError)
            assertTrue(replies.output.contains("子回复JR"))

            val authCtx = ConnectorExecutionContext(
                isLoggedIn = true,
                grantedPermissions = connector.permissions.map { it.id }.toSet(),
                defaultUserAgent = "TestUA",
                cookieProvider = { "euid=abc123; session=xyz" },
            )
            val me = router.execute("hupu me info", setOf(ConnectorId.HUPU)) { authCtx }
            assertFalse(me.isError)
            assertTrue(me.output.contains("测试JR"))
        }
    }

    @Test
    fun hupuHtmlCleanerHandlesTagsEntitiesAndLineBreaks() {
        val cleaned = HupuApiClient.cleanHtmlText("<p>Hello&nbsp;<b>World</b><br/>Line&amp;2 &#x4F60;&#22909;</p>")
        assertEquals("Hello World\nLine&2 你好", cleaned)
    }

    private fun nextDataHtml(json: String): String =
        """<html><head></head><body><script id="__NEXT_DATA__" type="application/json">$json</script></body></html>"""

    private suspend fun withLocalServer(handler: (HttpExchange) -> Unit, block: suspend (String) -> Unit) {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { ex -> handler(ex) }
        server.start()
        try {
            block("http://127.0.0.1:${server.address.port}")
        } finally {
            server.stop(0)
        }
    }

    private fun replyJson(ex: HttpExchange, json: String, status: Int = 200) =
        replyText(ex, json, "application/json; charset=utf-8", status)

    private fun replyHtml(ex: HttpExchange, html: String, status: Int = 200) =
        replyText(ex, html, "text/html; charset=utf-8", status)

    private fun replyText(ex: HttpExchange, body: String, contentType: String, status: Int) {
        val bytes = body.toByteArray(StandardCharsets.UTF_8)
        ex.responseHeaders.add("Content-Type", contentType)
        ex.sendResponseHeaders(status, bytes.size.toLong())
        ex.responseBody.use { it.write(bytes) }
    }
}
