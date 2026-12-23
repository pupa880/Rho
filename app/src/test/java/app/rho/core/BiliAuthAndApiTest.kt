package app.rho.core

import app.rho.core.protocol.BiliApiClient
import app.rho.core.protocol.BiliApiException
import app.rho.core.protocol.BiliAuthClient
import app.rho.core.protocol.BiliCookieRefreshOutcome
import app.rho.core.protocol.BiliCookieUtils
import app.rho.core.protocol.BiliCorrespondPath
import app.rho.core.protocol.BiliCredential
import app.rho.core.protocol.BiliQrPollResult
import com.sun.net.httpserver.HttpExchange
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicInteger

class BiliAuthAndApiTest {

    private val client = OkHttpClient()
    private val ua = "TestUA/1.0"

    @Test
    fun credentialCodecSupportsJsonAndLegacyRawCookie() {
        val cred = BiliCredential(
            cookie = "SESSDATA=abc; bili_jct=csrf123",
            refreshToken = "rt_1",
            lastRefreshCheckAt = 100L,
            updatedAt = 200L,
        )
        assertTrue(cred.canAutoRefresh)
        assertEquals(cred, BiliCredential.decode(cred.encode()))

        val legacy = BiliCredential.decode("SESSDATA=old; DedeUserID=42")
        assertNotNull(legacy)
        assertEquals("SESSDATA=old; DedeUserID=42", legacy?.cookie)
        assertEquals(null, legacy?.refreshToken)
        assertFalse(legacy!!.canAutoRefresh)
    }

    @Test
    fun correspondPathEncryptsToLowercaseHex() {
        val hex = BiliCorrespondPath.encrypt(1684466082562L)
        assertEquals(256, hex.length)
        assertTrue(hex.all { it in '0'..'9' || it in 'a'..'f' })
    }

    @Test
    fun cookieUtilsHandleMergeFillAndHtmlExtraction() {
        val merged = BiliCookieUtils.mergeCookies(
            base = "SESSDATA=old; DedeUserID=1",
            updates = mapOf("SESSDATA" to "new", "bili_jct" to "jct"),
        )
        assertEquals("new", BiliCookieUtils.getCookieValue(merged, "SESSDATA"))
        assertEquals("1", BiliCookieUtils.getCookieValue(merged, "DedeUserID"))
        assertEquals("jct", BiliCookieUtils.getCookieValue(merged, "bili_jct"))

        val filled = BiliCookieUtils.fillMissingCookies(
            base = "buvid3=user_b3; SESSDATA=abc",
            defaults = mapOf("buvid3" to "spi_b3", "buvid4" to "spi_b4"),
        )
        assertEquals("user_b3", BiliCookieUtils.getCookieValue(filled, "buvid3"))
        assertEquals("spi_b4", BiliCookieUtils.getCookieValue(filled, "buvid4"))

        val csrf = BiliCookieUtils.extractRefreshCsrf("""<html><body><div id="1-name">abc123def</div></body></html>""")
        assertEquals("abc123def", csrf)

        val fromUrl = BiliCookieUtils.extractCookiesFromRedirectUrl(
            "https://passport.biligame.com/x/passport-login/web/crossDomain?SESSDATA=s1&bili_jct=j1&DedeUserID=99&other=skip"
        )
        assertEquals(mapOf("DedeUserID" to "99", "SESSDATA" to "s1", "bili_jct" to "j1"), fromUrl)
    }

    @Test
    fun webQrGenerateAndPollFlowsWork() = runTest {
        val pollCount = AtomicInteger(0)
        withLocalServer(
            handler = { exchange ->
                when (exchange.requestURI.path) {
                    "/x/passport-login/web/qrcode/generate" -> replyJson(
                        exchange,
                        """{"code":0,"message":"0","data":{"url":"https://passport.bilibili.com/h5-app/passport/login/scan?qrcode_key=k1","qrcode_key":"k1"}}""",
                    )
                    "/x/passport-login/web/qrcode/poll" -> {
                        when (pollCount.incrementAndGet()) {
                            1 -> replyJson(exchange, """{"code":0,"data":{"code":86101,"message":"未扫码"}}""")
                            2 -> replyJson(exchange, """{"code":0,"data":{"code":86090,"message":"已扫码"}}""")
                            3 -> replyJson(exchange, """{"code":0,"data":{"code":86038,"message":"已失效"}}""")
                            else -> {
                                exchange.responseHeaders.add("Set-Cookie", "SESSDATA=sess_new; Path=/; HttpOnly")
                                exchange.responseHeaders.add("Set-Cookie", "bili_jct=csrf_new; Path=/")
                                replyJson(
                                    exchange,
                                    """{"code":0,"data":{"code":0,"url":"https://example.com?DedeUserID=777","refresh_token":"rt_new"}}""",
                                )
                            }
                        }
                    }
                    else -> replyJson(exchange, """{"code":-404}""", 404)
                }
            },
        ) { baseUrl ->
            val auth = BiliAuthClient(client, passportBaseUrl = baseUrl, webBaseUrl = baseUrl, apiBaseUrl = baseUrl)
            val qr = auth.generateWebQrCode(ua).getOrThrow()
            assertEquals("k1", qr.qrcodeKey)
            assertEquals(BiliQrPollResult.Waiting, auth.pollWebQrCode("k1", ua))
            assertEquals(BiliQrPollResult.ScannedPendingConfirm, auth.pollWebQrCode("k1", ua))
            assertEquals(BiliQrPollResult.Expired, auth.pollWebQrCode("k1", ua))
            val success = auth.pollWebQrCode("k1", ua) as BiliQrPollResult.Success
            assertEquals("sess_new", BiliCookieUtils.getCookieValue(success.credential.cookie, "SESSDATA"))
            assertEquals("csrf_new", BiliCookieUtils.getCookieValue(success.credential.cookie, "bili_jct"))
            assertEquals("777", BiliCookieUtils.getCookieValue(success.credential.cookie, "DedeUserID"))
            assertEquals("rt_new", success.credential.refreshToken)
        }
    }

    @Test
    fun cookieRefreshRunsFullFourStepHandshake() = runTest {
        var confirmBody = ""
        var confirmCookie = ""
        var refreshBody = ""
        withLocalServer(
            handler = { exchange ->
                when {
                    exchange.requestURI.path == "/x/passport-login/web/cookie/info" -> replyJson(
                        exchange,
                        """{"code":0,"data":{"refresh":true,"timestamp":1700000000000}}""",
                    )
                    exchange.requestURI.path.startsWith("/correspond/1/") -> replyText(
                        exchange,
                        """<html><div id="1-name">rc_999</div></html>""",
                        "text/html; charset=utf-8",
                    )
                    exchange.requestURI.path == "/x/passport-login/web/cookie/refresh" -> {
                        refreshBody = exchange.requestBody.readBytes().toString(StandardCharsets.UTF_8)
                        exchange.responseHeaders.add("Set-Cookie", "SESSDATA=sess_v2; Path=/")
                        exchange.responseHeaders.add("Set-Cookie", "bili_jct=csrf_v2; Path=/")
                        replyJson(exchange, """{"code":0,"data":{"refresh_token":"rt_v2"}}""")
                    }
                    exchange.requestURI.path == "/x/passport-login/web/confirm/refresh" -> {
                        confirmCookie = exchange.requestHeaders.getFirst("Cookie").orEmpty()
                        confirmBody = exchange.requestBody.readBytes().toString(StandardCharsets.UTF_8)
                        replyJson(exchange, """{"code":0,"message":"0"}""")
                    }
                    else -> replyJson(exchange, """{"code":-404}""", 404)
                }
            },
        ) { baseUrl ->
            val auth = BiliAuthClient(client, passportBaseUrl = baseUrl, webBaseUrl = baseUrl, apiBaseUrl = baseUrl)
            val oldCred = BiliCredential(
                cookie = "SESSDATA=sess_v1; bili_jct=csrf_v1; DedeUserID=42",
                refreshToken = "rt_v1",
            )
            val outcome = auth.refreshCookie(oldCred, ua) as BiliCookieRefreshOutcome.Refreshed
            assertEquals("sess_v2", BiliCookieUtils.getCookieValue(outcome.credential.cookie, "SESSDATA"))
            assertEquals("csrf_v2", BiliCookieUtils.getCookieValue(outcome.credential.cookie, "bili_jct"))
            assertEquals("42", BiliCookieUtils.getCookieValue(outcome.credential.cookie, "DedeUserID"))
            assertEquals("rt_v2", outcome.credential.refreshToken)
            assertTrue(refreshBody.contains("refresh_csrf=rc_999"))
            assertTrue(refreshBody.contains("refresh_token=rt_v1"))
            // Confirm must use NEW cookie/csrf and OLD refresh_token.
            assertTrue(confirmCookie.contains("SESSDATA=sess_v2"))
            assertTrue(confirmBody.contains("csrf=csrf_v2"))
            assertTrue(confirmBody.contains("refresh_token=rt_v1"))
        }
    }

    @Test
    fun recommendRelatedUserSearchAndVoucherDetectionWork() = runTest {
        var userSearchQuery = ""
        var userSearchOrigin = ""
        var rcmdCookie = ""
        withLocalServer(
            handler = { exchange ->
                when (exchange.requestURI.path) {
                    "/x/frontend/finger/spi" -> replyJson(
                        exchange,
                        """{"code":0,"data":{"b_3":"buvid3_val","b_4":"buvid4_val"}}""",
                    )
                    "/x/web-interface/nav" -> replyJson(
                        exchange,
                        """{"code":0,"data":{"isLogin":false,"wbi_img":{"img_url":"https://i0.hdslb.com/bfs/wbi/7cd084941338484aae1ad9425b84077c.png","sub_url":"https://i0.hdslb.com/bfs/wbi/4932caff0ff746eab6f01bf08b70ac45.png"}}}""",
                    )
                    "/x/web-interface/wbi/index/top/feed/rcmd" -> {
                        rcmdCookie = exchange.requestHeaders.getFirst("Cookie").orEmpty()
                        replyJson(
                            exchange,
                            """{"code":0,"data":{"item":[
                                {"goto":"live","bvid":"","title":"LiveAd"},
                                {"goto":"av","id":101,"bvid":"BV1aa411c7mD","title":"Rec Video","duration":125,"pubdate":1700000000,"owner":{"name":"UP1","mid":11},"stat":{"view":5000,"danmaku":12}}
                            ]}}""",
                        )
                    }
                    "/x/web-interface/archive/related" -> replyJson(
                        exchange,
                        """{"code":0,"data":[
                            {"aid":202,"bvid":"BV1bb411c7mD","title":"Related Video","duration":90,"pubdate":1700000001,"owner":{"name":"UP2","mid":22},"stat":{"view":8888,"danmaku":34}}
                        ]}""",
                    )
                    "/x/space/wbi/arc/search" -> {
                        userSearchQuery = exchange.requestURI.rawQuery.orEmpty()
                        userSearchOrigin = exchange.requestHeaders.getFirst("Origin").orEmpty()
                        replyJson(
                            exchange,
                            """{"code":0,"data":{"page":{"count":1},"list":{"vlist":[
                                {"bvid":"BV1cc411c7mD","title":"Kotlin Tips","length":"05:30","play":1234,"comment":56,"created":1700000002}
                            ]}}}""",
                        )
                    }
                    "/x/web-interface/wbi/search/type" -> replyJson(
                        exchange,
                        """{"code":0,"data":{"v_voucher":"voucher_xyz","numResults":0,"result":[]}}""",
                    )
                    else -> replyJson(exchange, """{"code":-404}""", 404)
                }
            },
        ) { baseUrl ->
            val api = BiliApiClient(client, apiBaseUrl = baseUrl)

            val recs = api.getRecommendVideos(page = 1, limit = 10, cookie = null, userAgent = ua).getOrThrow()
            assertEquals(1, recs.size)
            assertEquals("BV1aa411c7mD", recs.first().bvid)
            assertEquals("2:05", recs.first().duration)
            assertTrue(rcmdCookie.contains("buvid3=buvid3_val"))

            val (_, related) = api.getRelatedVideos("BV1aa411c7mD", limit = 5, cookie = null, userAgent = ua).getOrThrow()
            assertEquals(1, related.size)
            assertEquals("BV1bb411c7mD", related.first().bvid)

            val userRes = api.getUserVideos(
                rawUser = "12345",
                page = 1,
                limit = 10,
                sort = "click",
                cookie = null,
                userAgent = ua,
                keyword = "Kotlin",
            ).getOrThrow()
            assertEquals("Kotlin", userRes.keyword)
            assertEquals(1, userRes.items.size)
            assertTrue(userSearchQuery.contains("keyword=Kotlin"))
            assertTrue(userSearchQuery.contains("platform=web"))
            assertTrue(userSearchQuery.contains("dm_img_str="))
            assertEquals("https://space.bilibili.com", userSearchOrigin)

            val riskErr = api.searchVideos("test", 1, 10, "default", cookie = null, userAgent = ua).exceptionOrNull()
            assertTrue(riskErr is BiliApiException && riskErr.requiresLoginHint)
        }
    }

    private fun replyJson(exchange: HttpExchange, json: String, status: Int = 200) =
        replyText(exchange, json, "application/json; charset=utf-8", status)

    private fun replyText(exchange: HttpExchange, body: String, contentType: String, status: Int = 200) {
        val bytes = body.toByteArray(StandardCharsets.UTF_8)
        exchange.responseHeaders.add("Content-Type", contentType)
        exchange.sendResponseHeaders(status, bytes.size.toLong())
        exchange.responseBody.use { it.write(bytes) }
    }
}
