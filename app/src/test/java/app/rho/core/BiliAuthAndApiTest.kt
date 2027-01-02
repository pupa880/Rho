package app.rho.core

import app.rho.core.protocol.connectors.bili.BiliApiClient
import app.rho.core.protocol.connectors.bili.BiliApiException
import app.rho.core.protocol.connectors.bili.BiliAppDeviceIds
import app.rho.core.protocol.connectors.bili.BiliAppLoginClient
import app.rho.core.protocol.connectors.bili.BiliAppSigner
import app.rho.core.protocol.connectors.bili.BiliAuthClient
import app.rho.core.protocol.connectors.bili.BiliCookieRefreshOutcome
import app.rho.core.protocol.connectors.bili.BiliCookieUtils
import app.rho.core.protocol.connectors.bili.BiliCorrespondPath
import app.rho.core.protocol.connectors.bili.BiliCredential
import app.rho.core.protocol.connectors.bili.BiliGeetestResult
import app.rho.core.protocol.connectors.bili.BiliPasswordLoginOutcome
import app.rho.core.protocol.connectors.bili.BiliQrPollResult
import app.rho.core.protocol.connectors.bili.BiliRsaCrypto
import app.rho.core.protocol.connectors.bili.BiliSendSmsOutcome
import app.rho.core.protocol.connectors.bili.BiliSmsLoginOutcome
import com.sun.net.httpserver.HttpExchange
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.StandardCharsets
import java.security.KeyPairGenerator
import java.util.Base64
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.Cipher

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

    @Test
    fun followingTimelineRequestsFeedAllWithAuthAndParsesItems() = runTest {
        var capturedQuery = ""
        var capturedReferer = ""
        var capturedOrigin = ""
        var capturedCookie = ""
        withLocalServer(
            handler = { exchange ->
                when (exchange.requestURI.path) {
                    "/x/frontend/finger/spi" -> replyJson(
                        exchange,
                        """{"code":0,"data":{"b_3":"buvid3_tl","b_4":"buvid4_tl"}}""",
                    )
                    "/x/polymer/web-dynamic/v1/feed/all" -> {
                        capturedQuery = exchange.requestURI.rawQuery.orEmpty()
                        capturedReferer = exchange.requestHeaders.getFirst("Referer").orEmpty()
                        capturedOrigin = exchange.requestHeaders.getFirst("Origin").orEmpty()
                        capturedCookie = exchange.requestHeaders.getFirst("Cookie").orEmpty()
                        replyJson(
                            exchange,
                            """{"code":0,"data":{"has_more":true,"offset":"off_999","items":[
                                {
                                    "id_str":"1234567890",
                                    "type":"DYNAMIC_TYPE_AV",
                                    "modules":{
                                        "module_author":{"name":"UP主X","mid":42,"pub_ts":1735000000,"pub_time":"刚刚"},
                                        "module_dynamic":{"major":{"type":"MAJOR_TYPE_ARCHIVE","archive":{"bvid":"BV1xx411c7mD","title":"新视频","desc":"简介","cover":"http://i0.hdslb.com/bfs/archive/cover.jpg"}}},
                                        "module_stat":{"forward":{"count":1},"comment":{"count":2},"like":{"count":3}}
                                    }
                                }
                            ]}}""",
                        )
                    }
                    else -> replyJson(exchange, """{"code":-404}""", 404)
                }
            },
        ) { baseUrl ->
            val api = BiliApiClient(client, apiBaseUrl = baseUrl)

            val noAuth = api.getFollowingTimeline("video", "", 10, cookie = null, userAgent = ua).exceptionOrNull()
            assertTrue(noAuth is BiliApiException && noAuth.requiresLoginHint)

            val res = api.getFollowingTimeline("video", "off_1", 10, cookie = "SESSDATA=s1", userAgent = ua).getOrThrow()
            assertEquals("video", res.type)
            assertEquals("off_999", res.offset)
            assertTrue(res.hasMore)
            assertEquals(1, res.items.size)
            assertEquals("BV1xx411c7mD", res.items.first().videoBvid)
            assertEquals("UP主X", res.items.first().authorName)
            assertEquals("https://i0.hdslb.com/bfs/archive/cover.jpg", res.items.first().images.first().url)
            assertTrue(capturedQuery.contains("type=video"))
            assertTrue(capturedQuery.contains("offset=off_1"))
            assertTrue(capturedQuery.contains("platform=web"))
            assertEquals("https://t.bilibili.com/", capturedReferer)
            assertEquals("https://t.bilibili.com", capturedOrigin)
            assertTrue(capturedCookie.contains("SESSDATA=s1"))
            assertTrue(capturedCookie.contains("buvid3=buvid3_tl"))
        }
    }

    @Test
    fun appSignerAndDeviceIdsAndRsaWork() {
        val params = linkedMapOf("b" to "hello world", "a" to "1+2/3=")
        val sig = BiliAppSigner.sign(params, appKey = "k", appSec = "s", timestampSeconds = 1700000000L)
        assertEquals(32, sig.length)
        assertEquals(sig, params["sign"])
        assertEquals("k", params["appkey"])
        assertEquals("1700000000", params["ts"])
        assertEquals("1%2B2%2F3%3D", BiliAppSigner.encodeUriComponent("1+2/3="))

        val buvid = BiliAppDeviceIds.generateBuvid()
        assertTrue(buvid.startsWith("XY"))
        assertEquals(37, buvid.length)
        val devId = BiliAppDeviceIds.generateDeviceId()
        assertEquals(34, devId.length)

        val kp = KeyPairGenerator.getInstance("RSA").apply { initialize(1024) }.generateKeyPair()
        val pem = "-----BEGIN PUBLIC KEY-----\n" +
            Base64.getEncoder().encodeToString(kp.public.encoded) +
            "\n-----END PUBLIC KEY-----"
        val enc = BiliRsaCrypto.encryptPkcs1Base64(pem, "salt_secret123")
        val dec = Cipher.getInstance("RSA/ECB/PKCS1Padding").run {
            init(Cipher.DECRYPT_MODE, kp.private)
            String(doFinal(Base64.getDecoder().decode(enc)), StandardCharsets.UTF_8)
        }
        assertEquals("salt_secret123", dec)
    }

    @Test
    fun appPasswordSmsAndRiskLoginFlowsWork() = runTest {
        val kp = KeyPairGenerator.getInstance("RSA").apply { initialize(1024) }.generateKeyPair()
        val pemJson = ("-----BEGIN PUBLIC KEY-----\\n" +
            Base64.getEncoder().encodeToString(kp.public.encoded) +
            "\\n-----END PUBLIC KEY-----")
        val pwdAttempts = AtomicInteger(0)
        val smsAttempts = AtomicInteger(0)
        var lastRiskReferer = ""

        val successPayload = """{"token_info":{"access_token":"acc_tok_1","refresh_token":"app_rt_1"},"cookie_info":{"cookies":[{"name":"SESSDATA","value":"sess_app"},{"name":"bili_jct","value":"csrf_app"},{"name":"DedeUserID","value":"888"}]}}"""

        withLocalServer(
            handler = { ex ->
                val body = ex.requestBody.readBytes().toString(StandardCharsets.UTF_8)
                when (ex.requestURI.path) {
                    "/x/passport-login/web/key" -> replyJson(
                        ex,
                        """{"code":0,"data":{"hash":"salt_","key":"$pemJson"}}""",
                    )
                    "/x/passport-login/oauth2/login" -> {
                        when (pwdAttempts.incrementAndGet()) {
                            1 -> replyJson(
                                ex,
                                """{"code":-105,"message":"need captcha","data":{"url":"https://www.bilibili.com/h5/login?gee_gt=gt_1&gee_challenge=ch_1&recaptcha_token=tok_1"}}""",
                            )
                            2 -> {
                                assertTrue(body.contains("gee_validate=val_1"))
                                assertTrue(body.contains("sign="))
                                replyJson(ex, """{"code":0,"data":$successPayload}""")
                            }
                            else -> replyJson(
                                ex,
                                """{"code":0,"data":{"status":2,"message":"risk","url":"https://passport.bilibili.com/h5-app/passport/risk/verify?tmp_token=tmp_9&request_id=req_9&source=risk"}}""",
                            )
                        }
                    }
                    "/x/safecenter/user/info" -> replyJson(
                        ex,
                        """{"code":0,"data":{"account_info":{"hide_tel":"138****8888","hide_mail":"a***@b.com","tel_verify":true}}}""",
                    )
                    "/x/safecenter/captcha/pre" -> replyJson(
                        ex,
                        """{"code":0,"data":{"gee_gt":"gt_pre","gee_challenge":"ch_pre","recaptcha_token":"tok_pre"}}""",
                    )
                    "/x/safecenter/common/sms/send" -> {
                        lastRiskReferer = ex.requestHeaders.getFirst("Referer").orEmpty()
                        replyJson(ex, """{"code":0,"data":{"captcha_key":"risk_ck_1"}}""")
                    }
                    "/x/safecenter/login/tel/verify" -> replyJson(
                        ex,
                        """{"code":0,"data":{"code":"oauth_code_1"}}""",
                    )
                    "/x/passport-login/oauth2/access_token" -> replyJson(
                        ex,
                        """{"code":0,"data":$successPayload}""",
                    )
                    "/x/passport-login/sms/send" -> {
                        if (smsAttempts.incrementAndGet() == 1) {
                            replyJson(
                                ex,
                                """{"code":0,"data":{"recaptcha_url":"https://www.bilibili.com/h5?gee_gt=gt_sms&gee_challenge=ch_sms&recaptcha_token=tok_sms"}}""",
                            )
                        } else {
                            assertTrue(body.contains("gee_seccode=sec_sms"))
                            replyJson(ex, """{"code":0,"data":{"captcha_key":"sms_ck_1","recaptcha_url":""}}""")
                        }
                    }
                    "/x/passport-login/login/sms" -> {
                        assertTrue(body.contains("captcha_key=sms_ck_1"))
                        replyJson(ex, """{"code":0,"data":$successPayload}""")
                    }
                    else -> replyJson(ex, """{"code":-404}""", 404)
                }
            },
        ) { baseUrl ->
            val appAuth = BiliAppLoginClient(
                httpClient = client,
                passportBaseUrl = baseUrl,
                clockEpochMs = { 1700000000000L },
                buvid = "XY1234567890",
                deviceId = "dev_001",
            )

            // 1. Password login -> NeedCaptcha -> retry with Geetest -> Success
            val first = appAuth.loginByPassword("user@test.com", "pwd123")
            assertTrue(first is BiliPasswordLoginOutcome.NeedCaptcha)
            val ch = (first as BiliPasswordLoginOutcome.NeedCaptcha).challenge
            assertEquals("gt_1", ch.gt)
            val second = appAuth.loginByPassword(
                "user@test.com",
                "pwd123",
                BiliGeetestResult(challenge = "ch_1", validate = "val_1", seccode = "sec_1", recaptchaToken = ch.recaptchaToken),
            )
            assertTrue(second is BiliPasswordLoginOutcome.Success)
            val cred = (second as BiliPasswordLoginOutcome.Success).credential
            assertEquals("sess_app", BiliCookieUtils.getCookieValue(cred.cookie, "SESSDATA"))
            assertEquals("acc_tok_1", cred.accessToken)
            assertEquals("app_rt_1", cred.appRefreshToken)

            // 2. Password login -> Risk verify -> preCapture -> sendRiskSms -> verifyRiskSmsAndLogin
            val risk = appAuth.loginByPassword("user@test.com", "pwd123")
            assertTrue(risk is BiliPasswordLoginOutcome.NeedRiskVerify)
            val riskSession = (risk as BiliPasswordLoginOutcome.NeedRiskVerify).session
            assertEquals("138****8888", riskSession.hideTel)
            val pre = appAuth.preCapture().getOrThrow()
            assertEquals("gt_pre", pre.gt)
            val riskCk = appAuth.sendRiskSmsCode(
                riskSession,
                BiliGeetestResult("ch_pre", "val_pre", "sec_pre", pre.recaptchaToken),
            ).getOrThrow()
            assertEquals("risk_ck_1", riskCk)
            assertTrue(lastRiskReferer.contains("tmp_token=tmp_9"))
            val riskCred = appAuth.verifyRiskSmsAndLogin(riskSession, "123456", riskCk).getOrThrow()
            assertEquals("sess_app", BiliCookieUtils.getCookieValue(riskCred.cookie, "SESSDATA"))

            // 3. SMS login -> NeedCaptcha -> retry send -> loginBySms
            val sms1 = appAuth.sendSmsCode(86, "13800138000")
            assertTrue(sms1 is BiliSendSmsOutcome.NeedCaptcha)
            val smsCh = (sms1 as BiliSendSmsOutcome.NeedCaptcha).challenge
            val sms2 = appAuth.sendSmsCode(
                86,
                "13800138000",
                BiliGeetestResult(smsCh.challenge, "val_sms", "sec_sms", smsCh.recaptchaToken),
            )
            assertEquals(BiliSendSmsOutcome.Sent("sms_ck_1"), sms2)
            val smsLogin = appAuth.loginBySms(86, "13800138000", "654321", "sms_ck_1")
            assertTrue(smsLogin is BiliSmsLoginOutcome.Success)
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
