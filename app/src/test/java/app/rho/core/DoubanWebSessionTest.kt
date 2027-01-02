package app.rho.core

import app.rho.core.protocol.connectors.douban.DoubanApiClient
import app.rho.core.protocol.connectors.douban.DoubanApiException
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.junit.Assert.*
import org.junit.Test

class DoubanWebSessionTest {
    @Test fun cookieValueAloneCannotAuthenticateAndForeignRedirectIsNeverFollowed() = runTest {
        var destination = "/accounts/login"
        var profileReads = 0
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { ex ->
            if (ex.requestURI.path == "/mine/") {
                ex.responseHeaders.add("Location", destination); ex.sendResponseHeaders(302, -1); ex.close()
            } else { profileReads++; ex.sendResponseHeaders(500, -1); ex.close() }
        }
        server.start()
        try {
            val base = "http://127.0.0.1:${server.address.port}"
            val api = DoubanApiClient(OkHttpClient(), webBaseUrl = base)
            val expired = api.fetchMe("dbcl2=42:forged; ck=synthetic")
            assertTrue(expired.isFailure)
            assertEquals(401, (expired.exceptionOrNull() as DoubanApiException).httpStatus)
            destination = "https://evil.example/people/42/"
            assertTrue(api.fetchMe("dbcl2=42:forged; ck=synthetic").isFailure)
            assertEquals(0, profileReads)
        } finally { server.stop(0) }
    }

    @Test fun confirmedBrowserSessionSurvivesOptionalProfileApiFailure() = runTest {
        var appEndpointReads = 0
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { ex ->
            when (ex.requestURI.path) {
                "/mine/" -> { ex.responseHeaders.add("Location", "/people/42/"); ex.sendResponseHeaders(302, -1); ex.close() }
                "/rexxar/api/v2/~me" -> { appEndpointReads++; ex.sendResponseHeaders(403, -1); ex.close() }
                else -> { ex.sendResponseHeaders(503, -1); ex.close() }
            }
        }
        server.start()
        try {
            val api = DoubanApiClient(OkHttpClient(), webBaseUrl = "http://127.0.0.1:${server.address.port}")
            val user = api.fetchMe("dbcl2=42:synthetic; ck=test").getOrThrow()
            assertEquals("42", user.id)
            assertEquals(0, appEndpointReads)
        } finally { server.stop(0) }
    }
}
