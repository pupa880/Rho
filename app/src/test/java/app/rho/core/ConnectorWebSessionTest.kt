package app.rho.core

import app.rho.core.protocol.cli.ConnectorWebSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ConnectorWebSessionTest {
    private fun session(required: String = "SUB") = ConnectorWebSession(
        completionHosts = setOf("m.weibo.cn"),
        hasRequiredCookies = { !it[required].isNullOrBlank() },
    )

    @Test
    fun intermediateSsoCookiesAreNeverSavedEvenOnManualChecks() {
        val session = session()
        val cookie = "SUB=intermediate"
        assertNull(session.capture(cookie, "https://passport.weibo.com/sso/signin", false, 0))
        assertNull(session.capture(cookie, "https://passport.weibo.com/sso/signin", false, 10_000))
        assertNull(session.capture(cookie, "https://m.weibo.cn/", true, 20_000))
        assertNull(session.capture(cookie, "https://m.weibo.cn/", false, 30_000))
        assertEquals(cookie, session.capture(cookie, "https://m.weibo.cn/", false, 31_500))
    }

    @Test
    fun rotatingCookiesAndNewNavigationRestartTheSettleWindow() {
        val session = session()
        assertNull(session.capture("SUB=first", "https://m.weibo.cn/", false, 0))
        assertNull(session.capture("SUB=final; MLOGIN=1", "https://m.weibo.cn/", false, 1_500))
        assertNull(session.capture("SUB=final; MLOGIN=1", "https://m.weibo.cn/", false, 2_000))
        session.reset()
        assertNull(session.capture("SUB=final; MLOGIN=1", "https://m.weibo.cn/", false, 3_000))
        assertEquals("SUB=final; MLOGIN=1", session.capture("SUB=final; MLOGIN=1", "https://m.weibo.cn/", false, 4_500))
    }

    @Test
    fun invalidPagesAndMissingCredentialsResetPendingSession() {
        val session = session()
        for (url in listOf(null, "not a url", "https://m.weibo.cn.evil.example/")) {
            assertNull(session.capture("SUB=valid", url, false, 10_000))
        }
        assertNull(session.capture("MLOGIN=1", "https://m.weibo.cn/", false, 20_000))
        assertNull(session.capture("MLOGIN=1", "https://m.weibo.cn/", false, 30_000))
    }

    @Test
    fun cookieParsingPreservesBrowserSpecificityAndEqualsInValues() {
        assertEquals(
            mapOf("SUB" to "specific==", "MLOGIN" to "1"),
            ConnectorWebSession.parseCookies("SUB=specific==; SUB=parent; MLOGIN=1; empty=; invalid"),
        )
    }

    @Test
    fun sharedSessionGateAlsoProtectsDoubanAndHupu() {
        for ((host, loginHost, key) in listOf(
            Triple("m.douban.com", "accounts.douban.com", "dbcl2"),
            Triple("m.hupu.com", "passport.hupu.com", "euid"),
        )) {
            val session = ConnectorWebSession(setOf(host), { !it[key].isNullOrBlank() })
            val cookie = "$key=valid"
            assertNull(session.capture(cookie, "https://$loginHost/", false, 0))
            assertNull(session.capture(cookie, "https://$host/", false, 2_000))
            assertEquals(cookie, session.capture(cookie, "https://$host/", false, 3_500))
        }
    }
}
