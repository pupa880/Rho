package app.rho.core

import app.rho.core.model.ConnectorId
import app.rho.core.protocol.cli.CliErrorCode
import app.rho.core.protocol.cli.ConnectorExecutionContext
import app.rho.core.protocol.connectors.weibo.WeiboApiClient
import app.rho.core.protocol.connectors.weibo.WeiboConnector
import app.rho.core.protocol.connectors.weibo.WeiboIdParser
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets

class WeiboConnectorTest {

    private val client = OkHttpClient()

    @Test
    fun idParserAndHtmlCleanerWork() {
        assertEquals("5012345678901234", WeiboIdParser.parseStatusRef("5012345678901234"))
        assertEquals("O1aBcDeFg", WeiboIdParser.parseStatusRef("https://weibo.com/1195242865/O1aBcDeFg?from=page"))
        assertEquals("5012345678901234", WeiboIdParser.parseStatusRef("https://m.weibo.cn/detail/5012345678901234"))
        assertEquals("O1aBcDeFg", WeiboIdParser.parseStatusRef("https://m.weibo.cn/status/O1aBcDeFg#comment"))
        assertEquals("1195242865", WeiboIdParser.parseUid("https://weibo.com/u/1195242865"))
        assertEquals("1195242865", WeiboIdParser.parseUid("https://m.weibo.cn/profile/1195242865?tab=1"))
        assertEquals("1195242865", WeiboIdParser.parseUid("1195242865"))

        val cleaned = WeiboApiClient.cleanWeiboHtml(
            """<a href="/n/test">#测试话题#</a> 你好&amp;世界<br/>表情<span class="url-icon"><img alt="[允悲]" src="x.png"/></span>""",
        )
        assertEquals("#测试话题# 你好&世界\n表情[允悲]", cleaned)
    }

    @Test
    fun publicHotPostAndCommentsWorkAndExpandLongText() = runTest {
        withLocalServer({ ex ->
            val uri = ex.requestURI.toString()
            when {
                uri.startsWith("/ajax/statuses/hot_band") -> replyJson(
                    ex,
                    """{
                        "ok":1,
                        "data":{
                            "band_list":[
                                {"word":"广告词","is_ad":1,"num":999999},
                                {"realpos":1,"word":"AI新突破","category":"科技","icon_desc":"爆","num":2560000,"word_scheme":"#AI新突破#"},
                                {"realpos":2,"word":"周末去哪儿","category":"生活","label_name":"新","num":85000}
                            ]
                        }
                    }""",
                )
                uri.startsWith("/statuses/show?id=O1aBcDeFg") -> replyJson(
                    ex,
                    """{
                        "ok":1,
                        "data":{
                            "id":"5012345678901234",
                            "bid":"O1aBcDeFg",
                            "text":"短摘要…<a href=\"/status/5012345678901234\">全文</a>",
                            "isLongText":true,
                            "created_at":"2026-12-23 18:00",
                            "source":"微博网页版",
                            "region_name":"发布于 北京",
                            "reposts_count":12,
                            "comments_count":34,
                            "attitudes_count":56,
                            "user":{"id":10001,"screen_name":"科技观察者","verified_reason":"科技博主"},
                            "retweeted_status":{
                                "id":"5012340000000001",
                                "bid":"O0xyz1234",
                                "text":"这是原博内容",
                                "user":{"id":10002,"screen_name":"原作者"}
                            }
                        }
                    }""",
                )
                uri.startsWith("/statuses/extend?id=5012345678901234") -> replyJson(
                    ex,
                    """{"ok":1,"data":{"longTextContent":"这是展开后的完整长文内容<br/>第二段 <img alt=\"[赞]\" src=\"a.png\"/>"}}""",
                )
                uri.startsWith("/comments/hotflow?id=5012345678901234") -> replyJson(
                    ex,
                    """{
                        "ok":1,
                        "data":{
                            "total_number":120,
                            "max_id":99887766,
                            "max_id_type":0,
                            "data":[
                                {
                                    "id":"700001",
                                    "text":"写得太好了<img alt=\"[鼓掌]\" src=\"b.png\"/>",
                                    "created_at":"1小时前",
                                    "source":"来自广东",
                                    "like_count":88,
                                    "total_number":5,
                                    "user":{"id":20001,"screen_name":"热心网友"}
                                }
                            ]
                        }
                    }""",
                )
                uri.startsWith("/comments/hotFlowChild?cid=700001") -> replyJson(
                    ex,
                    """{
                        "ok":1,
                        "total_number":5,
                        "max_id":0,
                        "max_id_type":0,
                        "data":[
                            {
                                "id":"700002",
                                "text":"非常赞同",
                                "created_at":"30分钟前",
                                "like_count":3,
                                "user":{"id":20002,"screen_name":"楼中楼网友"},
                                "reply_comment":{"user":{"screen_name":"热心网友"}}
                            }
                        ]
                    }""",
                )
                else -> replyJson(ex, """{"ok":0}""", 404)
            }
        }) { baseUrl ->
            val api = WeiboApiClient(client, pcBaseUrl = baseUrl, mobileBaseUrl = baseUrl)
            val connector = WeiboConnector(api)
            val anonCtx = ConnectorExecutionContext(
                isLoggedIn = false,
                grantedPermissions = connector.permissions.map { it.id }.toSet(),
                defaultUserAgent = "TestAgent",
                cookieProvider = { null },
            )

            val hotRes = connector.execute(listOf("hot", "--limit", "5"), anonCtx)
            assertFalse(hotRes.output, hotRes.isError)
            assertTrue(hotRes.output.contains("AI新突破"))
            assertFalse(hotRes.output.contains("广告词"))

            val postRes = connector.execute(listOf("post", "https://weibo.com/10001/O1aBcDeFg"), anonCtx)
            assertFalse(postRes.output, postRes.isError)
            assertTrue(postRes.output.contains("这是展开后的完整长文内容"))
            assertTrue(postRes.output.contains("[赞]"))
            assertTrue(postRes.output.contains("@原作者"))

            val commentsRes = connector.execute(listOf("comments", "O1aBcDeFg"), anonCtx)
            assertFalse(commentsRes.output, commentsRes.isError)
            assertTrue(commentsRes.output.contains("热心网友"))
            assertTrue(commentsRes.output.contains("[鼓掌]"))
            assertTrue(commentsRes.output.contains("--cursor 99887766"))

            val childRes = connector.execute(listOf("replies", "700001"), anonCtx)
            assertFalse(childRes.output, childRes.isError)
            assertTrue(childRes.output.contains("回复 @热心网友：非常赞同"))

            val searchDenied = connector.execute(listOf("search", "AI"), anonCtx)
            assertTrue(searchDenied.isError)
            assertEquals(CliErrorCode.AUTH_REQUIRED, searchDenied.errorCode)

            assertNotNull(connector.resolveCachePolicy(listOf("hot"), anonCtx))
            assertNotNull(connector.resolveCachePolicy(listOf("post", "O1aBcDeFg"), anonCtx))
            assertNull(connector.resolveCachePolicy(listOf("search", "AI"), anonCtx))
        }
    }

    @Test
    fun signedInSearchUserFeedAndMeWork() = runTest {
        withLocalServer({ ex ->
            val cookie = ex.requestHeaders.getFirst("Cookie").orEmpty()
            val uri = ex.requestURI.toString()
            if (!cookie.contains("SUB=valid_sub")) {
                replyJson(ex, """{"ok":-100,"url":"https://passport.weibo.com/sso/signin"}""")
                return@withLocalServer
            }
            when {
                uri.startsWith("/api/config") -> replyJson(
                    ex,
                    """{"ok":1,"data":{"login":true,"uid":"888888","st":"abcd"}}""",
                )
                uri.contains("type=uid&value=888888") && !uri.contains("107603") -> replyJson(
                    ex,
                    """{
                        "ok":1,
                        "data":{
                            "userInfo":{
                                "id":888888,
                                "screen_name":"测试小号",
                                "description":"个人简介",
                                "followers_count_str":"1.2万",
                                "follow_count":120,
                                "statuses_count":56,
                                "verified":true,
                                "verified_reason":"认证说明"
                            }
                        }
                    }""",
                )
                uri.contains("containerid=107603888888") -> replyJson(
                    ex,
                    """{
                        "ok":1,
                        "data":{
                            "cards":[
                                {
                                    "card_type":9,
                                    "mblog":{
                                        "id":"509990001",
                                        "bid":"P1userPost",
                                        "text":"用户的第一条微博",
                                        "user":{"id":888888,"screen_name":"测试小号"}
                                    }
                                }
                            ]
                        }
                    }""",
                )
                uri.contains("100103type%3D1") -> replyJson(
                    ex,
                    """{
                        "ok":1,
                        "data":{
                            "cards":[
                                {
                                    "card_type":11,
                                    "card_group":[
                                        {
                                            "card_type":9,
                                            "mblog":{
                                                "id":"509990002",
                                                "bid":"P2searchHit",
                                                "text":"搜索命中的微博内容",
                                                "user":{"id":30001,"screen_name":"搜到作者"}
                                            }
                                        }
                                    ]
                                }
                            ]
                        }
                    }""",
                )
                uri.contains("100103type%3D3") -> replyJson(
                    ex,
                    """{
                        "ok":1,
                        "data":{
                            "cards":[
                                {
                                    "card_type":11,
                                    "card_group":[
                                        {
                                            "card_type":10,
                                            "user":{
                                                "id":30001,
                                                "screen_name":"搜到作者",
                                                "description":"深度评测",
                                                "followers_count_str":"50万"
                                            }
                                        }
                                    ]
                                }
                            ]
                        }
                    }""",
                )
                uri.startsWith("/feed/friends") -> replyJson(
                    ex,
                    """{
                        "ok":1,
                        "data":{
                            "max_id":"509990000",
                            "statuses":[
                                {
                                    "id":"509990003",
                                    "bid":"P3friend",
                                    "text":"关注好友的新动态",
                                    "user":{"id":40001,"screen_name":"好友A"}
                                }
                            ]
                        }
                    }""",
                )
                else -> replyJson(ex, """{"ok":0}""", 404)
            }
        }) { baseUrl ->
            val api = WeiboApiClient(client, pcBaseUrl = baseUrl, mobileBaseUrl = baseUrl)
            val connector = WeiboConnector(api)
            val authCtx = ConnectorExecutionContext(
                isLoggedIn = true,
                grantedPermissions = connector.permissions.map { it.id }.toSet(),
                defaultUserAgent = "TestAgent",
                cookieProvider = { "SUB=valid_sub; MLOGIN=1" },
            )

            assertEquals(ConnectorId.WEIBO, connector.id)

            val meRes = connector.execute(listOf("me", "info"), authCtx)
            assertFalse(meRes.output, meRes.isError)
            assertTrue(meRes.output.contains("测试小号"))

            val searchRes = connector.execute(listOf("search", "测试"), authCtx)
            assertFalse(searchRes.output, searchRes.isError)
            assertTrue(searchRes.output.contains("搜索命中的微博内容"))

            val userSearchRes = connector.execute(listOf("search", "作者", "--type", "user"), authCtx)
            assertFalse(userSearchRes.output, userSearchRes.isError)
            assertTrue(userSearchRes.output.contains("搜到作者"))

            val userPostsRes = connector.execute(listOf("user", "posts", "888888"), authCtx)
            assertFalse(userPostsRes.output, userPostsRes.isError)
            assertTrue(userPostsRes.output.contains("用户的第一条微博"))

            val timelineRes = connector.execute(listOf("me", "timeline"), authCtx)
            assertFalse(timelineRes.output, timelineRes.isError)
            assertTrue(timelineRes.output.contains("关注好友的新动态"))
            assertTrue(timelineRes.output.contains("--cursor 509990000"))

            assertNull(connector.resolveCachePolicy(listOf("feed"), authCtx))
            assertNull(connector.resolveCachePolicy(listOf("me", "timeline"), authCtx))
            assertNotNull(connector.resolveCachePolicy(listOf("search", "测试"), authCtx))
            assertNotNull(connector.resolveCachePolicy(listOf("user", "info", "888888"), authCtx))

            val expiredCtx = ConnectorExecutionContext(
                isLoggedIn = true,
                grantedPermissions = connector.permissions.map { it.id }.toSet(),
                defaultUserAgent = "TestAgent",
                cookieProvider = { "SUB=expired" },
            )
            val expiredRes = connector.execute(listOf("search", "测试"), expiredCtx)
            assertTrue(expiredRes.isError)
            assertEquals(CliErrorCode.AUTH_REQUIRED, expiredRes.errorCode)
        }
    }

    private suspend fun withLocalServer(
        handler: (HttpExchange) -> Unit,
        block: suspend (baseUrl: String) -> Unit,
    ) {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { ex ->
            try {
                handler(ex)
            } finally {
                ex.close()
            }
        }
        server.start()
        try {
            block("http://127.0.0.1:${server.address.port}")
        } finally {
            server.stop(0)
        }
    }

    private fun replyJson(ex: HttpExchange, json: String, status: Int = 200) {
        val bytes = json.toByteArray(StandardCharsets.UTF_8)
        ex.responseHeaders.add("Content-Type", "application/json; charset=utf-8")
        ex.sendResponseHeaders(status, bytes.size.toLong())
        ex.responseBody.write(bytes)
    }
}
