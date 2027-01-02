package app.rho.core

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.junit.Assert.*
import org.junit.Test
import app.rho.core.protocol.connectors.coolapk.CoolapkApiClient
import app.rho.core.protocol.connectors.coolapk.CoolapkCredential

class CoolapkVerificationTest {
    @Test fun acceptedProofSurvivesRestartAndIsBoundToSession() = runTest {
        var credential = CoolapkCredential(cookie = "uid=1; token=synthetic", device = "synthetic-test-device")
        var validated = false
        var sentProof = false
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { ex ->
            val cookie = ex.requestHeaders.getFirst("Cookie").orEmpty()
            val body = when {
                ex.requestURI.path.endsWith("/search") -> """{"data":[{"id":123,"entityType":"feed","message":"Test"}]}"""
                cookie.contains("validate=NEC%3A414e5c9b%3Asynthetic-proof") -> {
                    validated = true; sentProof = true
                    ex.responseHeaders.add("Set-Cookie", "SESSID=accepted-session; Path=/; HttpOnly")
                    """{"data":{"id":123,"message":"Body"}}"""
                }
                else -> """{"messageStatus":"err_request_captcha_v2","messageExtra":{"captchaId":"414e5c9b866a03db03f860a1a9101672","captchaField":""}}"""
            }
            val bytes = body.encodeToByteArray(); ex.sendResponseHeaders(200, bytes.size.toLong()); ex.responseBody.use { it.write(bytes) }
        }
        server.start()
        val base = "http://127.0.0.1:${server.address.port}"
        fun api() = CoolapkApiClient(OkHttpClient(), { credential }, { cookie, sessions ->
            if (cookie == credential.cookie) credential = credential.copy(apiCookies = sessions)
        }, base, { cookie, proof -> if (cookie == credential.cookie) credential = credential.copy(validation = proof) })
        try {
            val first = api()
            val challenge = first.prepareVerification("test").getOrThrow()!!
            assertEquals("", challenge.field)
            assertTrue(first.completeVerification(challenge, "synthetic-proof", "test").isSuccess)
            assertTrue(validated); assertNotNull(credential.validation)
            assertTrue(credential.apiCookies.any { it.contains("accepted-session") })
            // Recreate the client from encrypted-persistence-shaped state, without the old in-memory session.
            sentProof = false
            assertEquals("123", api().detail("123", credential.cookie, "test").id)
            assertTrue(sentProof)
            credential = credential.copy(apiCookies = credential.apiCookies.map { "$it; Max-Age=3600" })
            sentProof = false
            assertEquals("123", api().detail("123", credential.cookie, "test").id)
            assertTrue("Renewing expiry must not invalidate an accepted proof", sentProof)
            credential = credential.copy(apiCookies = emptyList())
            sentProof = false
            assertTrue(api().prepareVerification("test").isSuccess)
            assertFalse("Old proof must not be reused after an API session change", sentProof)
        } finally { server.stop(0) }
    }

    @Test fun rejectedProofAndChangedAccountNeverPersistValidation() = runTest {
        var credential = CoolapkCredential(cookie = "uid=1; token=synthetic", device = "synthetic-test-device")
        var saves = 0
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { ex ->
            val body = if (ex.requestURI.path.endsWith("/search")) """{"data":[{"id":123,"entityType":"feed"}]}"""
            else """{"messageStatus":"err_request_captcha_v2","messageExtra":"{\"captchaId\":\"bad'id\",\"captchaField\":\"not_allowed\"}"}"""
            val bytes = body.encodeToByteArray(); ex.sendResponseHeaders(200, bytes.size.toLong()); ex.responseBody.use { it.write(bytes) }
        }
        server.start()
        try {
            val api = CoolapkApiClient(OkHttpClient(), { credential }, baseUrl = "http://127.0.0.1:${server.address.port}", persistValidation = { _, _ -> saves++ })
            val challenge = api.prepareVerification("test").getOrThrow()!!
            assertEquals("414e5c9b866a03db03f860a1a9101672", challenge.captchaId)
            assertEquals("_v2_post_token", challenge.field)
            assertTrue(api.completeVerification(challenge, "rejected-proof", "test").isFailure)
            assertEquals(0, saves)
            credential = credential.copy(cookie = "uid=2; token=other")
            assertTrue(api.completeVerification(challenge, "old-account-proof", "test").isFailure)
            assertEquals(0, saves)
        } finally { server.stop(0) }
    }
}
