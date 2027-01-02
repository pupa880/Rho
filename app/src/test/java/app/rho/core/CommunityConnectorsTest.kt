package app.rho.core

import app.rho.core.model.ConnectorId
import app.rho.core.model.ConnectorPermission
import app.rho.core.model.CoreJson
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.net.URLDecoder
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.*
import okhttp3.OkHttpClient
import org.junit.Assert.*
import org.junit.Test
import app.rho.core.protocol.cli.CliErrorCode
import app.rho.core.protocol.cli.CliResult
import app.rho.core.protocol.cli.ConnectorExecutionContext
import app.rho.core.protocol.cli.VirtualCliConnector
import app.rho.core.protocol.cli.VirtualCliRouter
import app.rho.core.protocol.connectors.coolapk.CoolapkApiClient
import app.rho.core.protocol.connectors.coolapk.CoolapkConnector
import app.rho.core.protocol.connectors.coolapk.CoolapkCredential
import app.rho.core.protocol.connectors.coolapk.CoolapkIdParser
import app.rho.core.protocol.connectors.coolapk.CoolapkRequestIdentity
import app.rho.core.protocol.connectors.coolapk.CoolapkVerificationGate
import app.rho.core.protocol.connectors.tieba.TiebaApiClient
import app.rho.core.protocol.connectors.tieba.TiebaConnector
import app.rho.core.protocol.connectors.tieba.TiebaIdParser
import app.rho.core.protocol.connectors.weibo.WeiboStatus
import app.rho.core.protocol.connectors.zhihu.ZhihuApiClient
import app.rho.core.protocol.connectors.zhihu.ZhihuConnector
import app.rho.core.protocol.connectors.zhihu.ZhihuIdParser

class CommunityConnectorsTest {
    private val client = OkHttpClient()
    private fun context(connector: VirtualCliConnector, loggedIn: Boolean = false, permissions: Set<String>? = null, cookie: String? = null) =
        ConnectorExecutionContext(loggedIn, permissions ?: connector.permissions.map { it.id }.toSet(), "TestFirefox/1", { cookie })
    private fun obj(text: String) = CoreJson.Default.parseToJsonElement(text).jsonObject

    @Test fun referencesRejectOtherSitesAndNormalizeSupportedLinks() {
        assertEquals("123", ZhihuIdParser.question("https://www.zhihu.com/question/123?utm=1"))
        assertEquals("456", ZhihuIdParser.answer("https://www.zhihu.com/question/123/answer/456"))
        assertEquals("456", ZhihuIdParser.answer("https://www.zhihu.com/answer/456"))
        assertEquals("123", ZhihuIdParser.article("https://zhuanlan.zhihu.com/p/123"))
        assertNull(ZhihuIdParser.answer("https://evil.example/answer/123"))
        assertNull(ZhihuIdParser.question("https://www.zhihu.com.evil.example/question/123"))
        assertEquals("123", TiebaIdParser.thread("https://tieba.baidu.com/p/123?pn=2"))
        assertEquals("安卓", TiebaIdParser.forum("https://tieba.baidu.com/f?kw=%E5%AE%89%E5%8D%93"))
        assertNull(TiebaIdParser.thread("https://evil.example/p/123"))
        assertEquals("123", CoolapkIdParser.feed("https://www.coolapk.com/feed/123?share=1"))
        assertEquals("123", CoolapkIdParser.user("https://www.coolapk.com/u/123"))
        assertEquals("com.coolapk.market", CoolapkIdParser.app("https://www.coolapk.com/apk/com.coolapk.market"))
        assertNull(CoolapkIdParser.app("file:///apk/com.coolapk.market"))
        assertNull(CoolapkIdParser.feed("https://evil.example/feed/123"))
    }

    @Test fun clientIdentityMatchesIndependentReferenceVectors() {
        assertEquals("v3JDJ5JDA0JE5qazRNREJsT0RBdk16VXhZemxsTnVOeS96WDhRWDE5NXNheklDN05mbE1ZRy9EaDN4cEhP",
            CoolapkRequestIdentity.token("synthetic-test-device", 1770000000))
        assertEquals("v3JDJ5JDA0JE5tRmpaVGhrWXpFdlkyUmtaREkxWmVzMnNhSDd3eklCLkEuRG1naEVNc1J6cjNMQjRkVUhH",
            CoolapkRequestIdentity.token("synthetic-test-device", 1791921600))
        assertNotEquals(CoolapkRequestIdentity.newDevice(), CoolapkRequestIdentity.newDevice())
    }

    @Test fun permissionsAuthHelpAndStrictArgumentsAreEnforcedBeforeNetwork() = runTest {
        val zhihu = ZhihuConnector(ZhihuApiClient(client))
        assertEquals(CliErrorCode.AUTH_REQUIRED, zhihu.execute(listOf("search", "test"), context(zhihu)).errorCode)
        assertTrue(zhihu.quickPrompt(context(zhihu)).contains("anonymous"))
        assertFalse(zhihu.quickPrompt(context(zhihu)).contains("zhihu search"))
        val restricted = context(zhihu, true, setOf("answer.read"), "d_c0=test; z_c0=secret")
        assertTrue(zhihu.quickPrompt(restricted).contains("signed in"))
        assertFalse(zhihu.quickPrompt(restricted).contains("zhihu search"))
        assertFalse(zhihu.quickPrompt(restricted).contains("zhihu answer"))
        assertEquals(CliErrorCode.PERMISSION_DENIED, zhihu.execute(listOf("search", "test"), restricted).errorCode)
        assertTrue(zhihu.execute(emptyList(), restricted).output.contains("[denied]"))
        assertTrue(zhihu.execute(emptyList(), context(zhihu)).output.contains("[auth required]"))
        assertTrue(zhihu.execute(listOf("question", "-h"), restricted).output.contains("question answers"))
        assertTrue(zhihu.execute(listOf("answer", "-h"), restricted).output.contains("images"))
        assertFalse(zhihu.execute(listOf("answer", "-h"), restricted).isError)
        val tieba = TiebaConnector(TiebaApiClient(client))
        listOf(listOf("search", "q", "--page", "0"), listOf("search", "q", "--limit", "21"), listOf("search", "q", "--sort", "invalid"),
            listOf("thread", "123", "extra"), listOf("replies", "123"), listOf("search", "q", "--unknown")).forEach {
            val r = tieba.execute(it, context(tieba)); assertEquals(it.toString(), CliErrorCode.INVALID_ARGS, r.errorCode); assertTrue(r.output.contains("Usage:"))
        }
        assertEquals(CliErrorCode.UNKNOWN_COMMAND, tieba.execute(listOf("searhc"), context(tieba)).errorCode)
    }

    @Test fun cacheKeysNormalizeDefaultsShortFlagsAndUrlsWithoutSecrets() {
        val zhihu = ZhihuConnector(ZhihuApiClient(client))
        val zctx = context(zhihu, true, cookie = "d_c0=x; z_c0=never-in-key")
        assertEquals(zhihu.resolveCachePolicy(listOf("answer", "123"), zctx), zhihu.resolveCachePolicy(listOf("answer", "https://www.zhihu.com/question/99/answer/123"), zctx))
        assertEquals(zhihu.resolveCachePolicy(listOf("search", "q", "-n", "8", "-o", "0"), zctx), zhihu.resolveCachePolicy(listOf("search", "q"), zctx))
        assertFalse(zhihu.resolveCachePolicy(listOf("answer", "123"), zctx)!!.canonicalKey.contains("never-in-key"))
        assertNull(zhihu.resolveCachePolicy(listOf("answer", "123"), context(zhihu)))
        assertNull(zhihu.resolveCachePolicy(listOf("me", "info"), zctx))
        val tieba = TiebaConnector(TiebaApiClient(client)); val tctx = context(tieba)
        assertEquals(tieba.resolveCachePolicy(listOf("thread", "123"), tctx), tieba.resolveCachePolicy(listOf("thread", "https://tieba.baidu.com/p/123", "-p", "1", "-n", "8"), tctx))
        assertTrue(tieba.resolveCachePolicy(listOf("thread", "123"), tctx)!!.scopeByAuth)
        assertNull(tieba.resolveCachePolicy(listOf("search", "q", "--page", "-1"), tctx))
        assertNull(tieba.resolveCachePolicy(listOf("replies", "123"), tctx))
        assertNull(tieba.resolveCachePolicy(listOf("thread", "123", "-h"), tctx))
        assertNull(tieba.resolveCachePolicy(listOf("thread", "123"), context(tieba, permissions = emptySet())))
        val cool = CoolapkConnector(CoolapkApiClient(client, { CoolapkCredential(device = "test") }))
        val cctx = context(cool)
        assertEquals(cool.resolveCachePolicy(listOf("feed", "123"), cctx), cool.resolveCachePolicy(listOf("feed", "https://www.coolapk.com/feed/123"), cctx))
        assertNotEquals(cool.resolveCachePolicy(listOf("search", "q"), cctx), cool.resolveCachePolicy(listOf("search", "q", "--last-id", "123"), cctx))
    }

    @Test fun zhihuParsesWrappedSearchQuestionAnswersFullTextAndImages() = runTest {
        server({ ex ->
            assertEquals("TestFirefox/1", ex.requestHeaders.getFirst("User-Agent"))
            assertEquals("d_c0=synthetic; z_c0=secret", ex.requestHeaders.getFirst("Cookie"))
            assertTrue(ex.requestHeaders.getFirst("x-zse-96").startsWith("2.0_"))
            when (ex.requestURI.path) {
                "/api/v4/search_v3" -> reply(ex, """{"data":[{"type":"search_header"},{"type":"search_result","object":{"id":456,"type":"answer","question":{"id":123,"title":"Question"},"author":{"name":"Author"},"excerpt":"<em>Match</em>","voteup_count":7}},{"object":{"id":777,"type":"article","title":"Article","excerpt":"Text"}}],"paging":{"is_end":false,"next":"https://www.zhihu.com/api/v4/search_v3?offset=17"}}""")
                "/api/v4/questions/123/feeds" -> reply(ex, """{"data":[{"target":{"id":456,"author":{"name":"A"},"excerpt":"Summary"}}],"paging":{"is_end":true}}""")
                "/api/v4/questions/123" -> reply(ex, """{"id":123,"title":"Question","detail":"<p>Detail</p>","answer_count":5}""")
                "/api/v4/answers/456" -> reply(ex, """{"id":456,"question":{"id":123,"title":"Question"},"author":{"name":"A"},"content":"<p>Full &amp; text</p><img src=\"//pic.zhimg.com/small.jpg\" data-original=\"http://pic.zhimg.com/full.jpg\">","voteup_count":7,"created_time":1735000000,"updated_time":1735003600}""")
                else -> reply(ex, """{"error":{"code":10002,"message":"secret internal message"}}""")
            }
        }) { base ->
            val connector = ZhihuConnector(ZhihuApiClient(client, base)); val ctx = context(connector, true, cookie = "d_c0=synthetic; z_c0=secret")
            val search = obj(connector.execute(listOf("search", "q", "--limit", "1", "--json"), ctx).output)
            assertEquals(17, search["nextOffset"]!!.jsonPrimitive.int)
            assertEquals("answer", search["items"]!!.jsonArray[0].jsonObject["type"]!!.jsonPrimitive.content)
            val articles = obj(connector.execute(listOf("search", "q", "--type", "article", "--limit", "1", "--json"), ctx).output)
            assertEquals("777", articles["items"]!!.jsonArray.single().jsonObject["id"]!!.jsonPrimitive.content)
            assertFalse(connector.execute(listOf("question", "answers", "123", "--json"), ctx).isError)
            assertTrue(connector.execute(listOf("question", "info", "123"), ctx).output.contains("Answers: 5"))
            val detail = connector.execute(listOf("answer", "456"), ctx)
            assertTrue(detail.output.contains("Full & text"))
            assertTrue(detail.output.contains("https://pic.zhimg.com/full.jpg (referer: https://www.zhihu.com/)"))
            assertFalse(detail.output.contains("z_c0"))
            val detailJson = obj(connector.execute(listOf("answer", "456", "--json"), ctx).output)
            assertTrue(detailJson["createdAt"]!!.jsonPrimitive.content.matches(Regex("""\d{4}-\d{2}-\d{2} \d{2}:\d{2}""")))
            assertTrue(detailJson["updatedAt"]!!.jsonPrimitive.content.matches(Regex("""\d{4}-\d{2}-\d{2} \d{2}:\d{2}""")))
            val error = connector.execute(listOf("article", "999"), ctx)
            assertEquals(CliErrorCode.AUTH_REQUIRED, error.errorCode)
            assertFalse(error.output.contains("secret internal message"))
        }
    }

    @Test fun tiebaReadsRealFieldShapesAndKeepsSubpostIdsAndHttpsImages() = runTest {
        server({ ex ->
            when (ex.requestURI.path) {
                "/mo/q/search/thread" -> reply(ex, """{"no":0,"data":{"has_more":1,"post_list":[{"tid":"123","pid":555,"title":"<em>Title</em>","content":"\\u4f60\\u597d","forum_name":"Android","user":{"show_nickname":"Tester","user_id":77}}]}}""")
                "/c/f/frs/page" -> {
                    val form = ex.requestBody.readBytes().decodeToString()
                    assertTrue(form.contains("sign=")); assertTrue(form.contains("kw=android"))
                    reply(ex, """{"error_code":0,"forum":{"id":1,"name":"android"},"user_list":[{"id":77,"name_show":"Tester"}],"thread_list":[{"id":123,"title":"Title","author_id":77,"abstract":[{"text":"Summary"}],"is_top":1}],"page":{"has_more":1}}""")
                }
                "/c/f/pb/page" -> reply(ex, """{"error_code":0,"thread":{"id":123,"title":"Title"},"post_list":[{"id":555,"floor":1,"author":{"id":77,"name_show":"Tester"},"content":[{"type":0,"text":"Body"},{"type":3,"origin_src":"http://tiebapic.baidu.com/original.jpg"}],"sub_post_number":3}],"page":{"current_page":1,"total_page":2,"total_count":40}}""")
                "/c/f/pb/floor" -> reply(ex, """{"error_code":"0","subpost_list":[{"id":"777","content":[{"type":0,"text":"Child reply"}],"author":{"id":8,"name":"Replier"}}],"page":{"current_page":"1","total_page":"1"}}""")
                else -> reply(ex, """{"no":1,"data":{"is_login":false}}""")
            }
        }) { base ->
            val connector = TiebaConnector(TiebaApiClient(client, base, base)); val ctx = context(connector)
            assertTrue(connector.execute(listOf("search", "android"), ctx).output.contains("你好"))
            assertTrue(connector.execute(listOf("forum", "android"), ctx).output.contains("Tester"))
            val thread = connector.execute(listOf("thread", "123"), ctx)
            assertTrue(thread.output.contains("post 555")); assertTrue(thread.output.contains("https://tiebapic.baidu.com/original.jpg (referer: https://tieba.baidu.com/)"))
            assertTrue(thread.output.contains("hasMore=true"))
            val reply = connector.execute(listOf("replies", "123", "--post", "555"), ctx)
            assertTrue(reply.output.contains("post 777")); assertTrue(reply.output.contains("Child reply"))
        }
    }

    @Test fun coolapkPreservesAccountScopedApiSessionAndForwardedImages() = runTest {
        var credential = CoolapkCredential(device = "synthetic-test-device", cookie = "uid=1; token=secret; SESSID=browser-session; tracking=web")
        var requests = 0
        server({ ex ->
            assertTrue(ex.requestHeaders.getFirst("X-App-Token").startsWith("v3"))
            assertFalse(ex.requestHeaders.getFirst("Cookie").contains("browser-session"))
            assertFalse(ex.requestHeaders.getFirst("Cookie").contains("tracking="))
            if (requests++ == 0) ex.responseHeaders.add("Set-Cookie", "SESSID=session-one; Path=/; HttpOnly")
            else if (ex.requestHeaders.getFirst("Cookie").contains("uid=1")) assertTrue(ex.requestHeaders.getFirst("Cookie").contains("SESSID=session-one"))
            else assertFalse(ex.requestHeaders.getFirst("Cookie").contains("session-one"))
            when (ex.requestURI.path) {
                "/v6/search" -> reply(ex, """{"data":[{"entityType":"feed","id":123,"message":"Summary","username":"Tester"},{"entityType":"feed","id":124,"message":"Next result"}]}""")
                "/v6/feed/detail" -> reply(ex, """{"data":{"entityType":"feed","id":123,"message":"<p>Full</p>","picArr":["http://image.coolapk.com/a.jpg"],"forwardSourceFeed":{"id":99,"message":"Forwarded text","picArr":["//image.coolapk.com/b.jpg"]}}}""")
                "/v6/feed/replyList" -> reply(ex, """{"data":[{"id":456,"entityType":"feed_reply","message":"Reply","replynum":3}]}""")
                else -> reply(ex, """{"messageStatus":"err_request_captcha_v2","message":"sensitive upstream details"}""")
            }
        }) { base ->
            val api = CoolapkApiClient(client, { credential }, { cookie, sessions -> if (cookie == credential.cookie) credential = credential.copy(apiCookies = sessions) }, base)
            val gate = CoolapkVerificationGate()
            val connector = CoolapkConnector(api, gate::awaitVerification); val ctx = context(connector, true, cookie = credential.cookie)
            assertFalse(connector.execute(listOf("search", "q"), ctx).isError)
            assertTrue(credential.apiCookies.any { it.contains("session-one") })
            val limited = obj(connector.execute(listOf("search", "q", "--limit", "1", "--json"), ctx).output)
            assertEquals(1, limited["items"]!!.jsonArray.size)
            assertEquals("123", limited["lastId"]!!.jsonPrimitive.content)
            val feed = connector.execute(listOf("feed", "123"), ctx)
            assertTrue(feed.output.contains("https://image.coolapk.com/a.jpg (referer: https://www.coolapk.com/)"))
            assertTrue(feed.output.contains("https://image.coolapk.com/b.jpg (referer: https://www.coolapk.com/)"))
            val json = obj(connector.execute(listOf("comments", "123", "--json"), ctx).output)
            assertEquals("456", json["lastId"]!!.jsonPrimitive.content)
            // A different account/anonymous request must never reuse the previous account's API cookie.
            assertFalse(connector.execute(listOf("search", "q"), context(connector)).isError)
            val waiting = async { connector.execute(listOf("user", "999"), ctx) }
            gate.requested.first { it }
            assertFalse(waiting.isCompleted)
            gate.dismiss()
            val error = waiting.await()
            assertTrue(error.output.contains("verification")); assertFalse(error.output.contains("sensitive upstream"))
            connector.execute(listOf("user", "999"), ctx)
            assertFalse(gate.requested.value)
        }
    }

    @Test fun upstreamHtmlAndRedirectsAreSanitizedAndNeverFollowed() = runTest {
        var redirected = false
        server({ ex ->
            if (ex.requestURI.path == "/leak") redirected = true
            ex.responseHeaders.add("Location", "/leak")
            reply(ex, "<html>secret token</html>", 302)
        }) { base ->
            val c = TiebaConnector(TiebaApiClient(client, base, base))
            val result = c.execute(listOf("search", "q"), context(c, true, cookie = "BDUSS=secret"))
            assertEquals(CliErrorCode.UPSTREAM_ERROR, result.errorCode)
            assertFalse(result.output.contains("secret")); assertFalse(redirected)
        }
    }

    @Test fun connectorSlimmingPaginatesLongZhihuDetailsAndCapsRunawayCliOutput() = runTest {
        val longBody = "A".repeat(450)
        server({ ex ->
            when (ex.requestURI.path) {
                "/api/v4/answers/888" -> reply(ex, """{"id":888,"question":{"id":123,"title":"Q"},"author":{"name":"A"},"content":"<p>$longBody</p><img src=\"https://pic.zhimg.com/a.jpg\">"}""")
                "/api/v4/answers/888/root_comments" -> reply(ex, """{"data":[{"id":"c1","author":{"member":{"name":"U"}},"content":"$longBody","vote_count":3,"child_comment_count":0,"created_time":1735000000}],"paging":{"is_end":true}}""")
                else -> reply(ex, "{}")
            }
        }) { base ->
            val zhihu = ZhihuConnector(ZhihuApiClient(client, base))
            val ctx = context(zhihu, true, cookie = "d_c0=s; z_c0=t")
            val p1 = obj(zhihu.execute(listOf("answer", "888", "--offset", "0", "--limit", "200", "--json"), ctx).output)
            assertEquals(200, p1["text"]!!.jsonPrimitive.content.length)
            assertEquals(true, p1["hasMore"]!!.jsonPrimitive.content.toBoolean())
            assertEquals(200, p1["nextOffset"]!!.jsonPrimitive.int)
            assertEquals(450, p1["totalChars"]!!.jsonPrimitive.int)
            assertEquals(1, p1["images"]!!.jsonArray.size)

            val p2 = obj(zhihu.execute(listOf("answer", "888", "--offset", "200", "--limit", "300", "--json"), ctx).output)
            assertEquals(250, p2["text"]!!.jsonPrimitive.content.length)
            assertFalse(p2["hasMore"]?.jsonPrimitive?.booleanOrNull ?: false)
            assertEquals(0, p2["images"]?.jsonArray?.size ?: 0)
            assertEquals(1, p2["imageCount"]!!.jsonPrimitive.int)

            // Comments truncate by default with trailing --full hint, and --full returns full text.
            val cShort = zhihu.execute(listOf("comments", "888"), ctx).output
            assertTrue(cShort.contains("re-run with --full"))
            val cFull = obj(zhihu.execute(listOf("comments", "888", "--full", "--json"), ctx).output)
            assertEquals(450, cFull["items"]!!.jsonArray.single().jsonObject["text"]!!.jsonPrimitive.content.length)
        }

        val slim = WeiboStatus(
            id = "1",
            verifiedReason = "学者",
            source = "学者",
            text = "B".repeat(300),
            picCount = 3,
            picUrls = listOf("https://wx1.sinaimg.cn/large/a.jpg"),
            pageTitle = "话题",
            pageUrl = "https://m.weibo.cn/search?q=long",
        ).toListSummary()
        assertTrue(slim.isTruncated)
        assertTrue(slim.text.length <= 241)
        assertEquals("", slim.source)
        assertTrue(slim.picUrls.isEmpty())
        assertEquals(3, slim.picCount)
        assertEquals("", slim.pageUrl)

        val giantConnector = object : VirtualCliConnector {
            override val id = ConnectorId.TIEBA
            override val permissions = emptyList<ConnectorPermission>()
            override fun quickPrompt(context: ConnectorExecutionContext) = "giant"
            override suspend fun execute(args: List<String>, context: ConnectorExecutionContext) =
                CliResult.ok("X".repeat(VirtualCliRouter.MAX_CONNECTOR_OUTPUT_CHARS + 5000))
        }
        val router = VirtualCliRouter(listOf(giantConnector))
        val capped = router.execute("tieba dump", setOf(ConnectorId.TIEBA)) { context(giantConnector) }
        assertFalse(capped.isError)
        assertTrue(capped.output.length < VirtualCliRouter.MAX_CONNECTOR_OUTPUT_CHARS + 400)
        assertTrue(capped.output.contains("output truncated:", ignoreCase = true))
    }

    private suspend fun server(handler: (HttpExchange) -> Unit, block: suspend (String) -> Unit) {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { ex -> try { handler(ex) } catch (e: Throwable) { reply(ex, "{}", 500); throw e } }
        server.start()
        try { block("http://127.0.0.1:${server.address.port}") } finally { server.stop(0) }
    }
    private fun reply(ex: HttpExchange, body: String, code: Int = 200) {
        val bytes = body.encodeToByteArray(); ex.responseHeaders.add("Content-Type", "application/json")
        ex.sendResponseHeaders(code, bytes.size.toLong()); ex.responseBody.use { it.write(bytes) }
    }
}
