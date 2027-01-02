package app.rho.core.protocol.cli

import java.net.URI

/** Wait for SSO to land and its destination cookies to settle before saving a session. */
class ConnectorWebSession(
    private val completionHosts: Set<String>,
    private val hasRequiredCookies: (Map<String, String>) -> Boolean,
    private val settleMs: Long = 1_500L,
) {
    private var candidate: String? = null
    private var candidateSince = 0L

    fun capture(cookie: String, pageUrl: String?, pageLoading: Boolean, nowMs: Long): String? {
        val host = runCatching { URI(pageUrl.orEmpty()).host?.lowercase() }.getOrNull()
        if (pageLoading || host !in completionHosts || !hasRequiredCookies(parseCookies(cookie))) {
            reset()
            return null
        }
        if (candidate != cookie) {
            candidate = cookie
            candidateSince = nowMs
            return null
        }
        return cookie.takeIf { nowMs - candidateSince >= settleMs }
    }

    fun reset() {
        candidate = null
        candidateSince = 0L
    }

    companion object {
        // Keep the first, most specific path cookie, matching browser header order.
        fun parseCookies(header: String): Map<String, String> = buildMap {
            header.split(';').forEach { part ->
                val eq = part.indexOf('=')
                if (eq <= 0) return@forEach
                val name = part.substring(0, eq).trim()
                val value = part.substring(eq + 1).trim()
                if (name.isNotEmpty() && value.isNotEmpty() && name !in this) put(name, value)
            }
        }
    }
}
