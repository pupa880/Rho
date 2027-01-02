package app.rho.core.data

import app.rho.core.model.ConnectorId
import okhttp3.OkHttpClient
import app.rho.core.protocol.cli.ConnectorWebSession
import app.rho.core.protocol.cli.VirtualCliConnector
import app.rho.core.protocol.connectors.coolapk.CoolapkAccessChallenge
import app.rho.core.protocol.connectors.coolapk.CoolapkApiClient
import app.rho.core.protocol.connectors.coolapk.CoolapkConnector
import app.rho.core.protocol.connectors.coolapk.CoolapkCredential
import app.rho.core.protocol.connectors.coolapk.CoolapkRequestIdentity
import app.rho.core.protocol.connectors.coolapk.CoolapkVerificationGate
import app.rho.core.protocol.connectors.tieba.TiebaApiClient
import app.rho.core.protocol.connectors.tieba.TiebaConnector
import app.rho.core.protocol.connectors.zhihu.ZhihuApiClient
import app.rho.core.protocol.connectors.zhihu.ZhihuConnector

/** Account/API plumbing for the community readers; UI and ordinary JSON settings never see secrets. */
internal class CommunityConnectorServices(
    client: OkHttpClient,
    private val credentials: ConnectorCredentialStore,
    private val userAgent: () -> String,
) {
    private val credentialLock = Any()
    private val zhihu = ZhihuApiClient(client)
    private val tieba = TiebaApiClient(client)
    private val coolapk = CoolapkApiClient(client, ::coolapkCredential,
        persistSession = { cookie, sessions -> updateCoolapk(cookie) { it.copy(apiCookies = sessions) } },
        persistValidation = { cookie, proof -> updateCoolapk(cookie) { it.copy(validation = proof) } },
    )
    val verificationGate = CoolapkVerificationGate()
    val connectors: List<VirtualCliConnector> = listOf(ZhihuConnector(zhihu), TiebaConnector(tieba), CoolapkConnector(coolapk, verificationGate::awaitVerification))

    fun cookieFor(id: ConnectorId): String? = if (id == ConnectorId.COOLAPK) {
        CoolapkCredential.decode(credentials.getSecret(id))?.cookie?.takeIf { it.isNotBlank() }
    } else credentials.getSecret(id)

    suspend fun saveCookie(id: ConnectorId, cookie: String): String {
        val parsed = ConnectorWebSession.parseCookies(cookie)
        val label = when (id) {
            ConnectorId.ZHIHU -> {
                require(!parsed["z_c0"].isNullOrBlank()) { "未检测到知乎登录态，请完成登录后重试" }
                zhihu.me(cookie, userAgent()).title
            }
            ConnectorId.TIEBA -> {
                require(!parsed["BDUSS"].isNullOrBlank()) { "未检测到贴吧登录态，请完成登录后重试" }
                tieba.me(cookie, userAgent()).title
            }
            ConnectorId.COOLAPK -> {
                require(!parsed["uid"].isNullOrBlank() && !parsed["token"].isNullOrBlank()) { "未检测到酷安登录态，请完成登录后重试" }
                coolapk.me(cookie, userAgent()).title
            }
            else -> error("Unsupported connector")
        }.ifBlank { id.label + "账号" }
        if (id == ConnectorId.COOLAPK) synchronized(credentialLock) {
            if (coolapkCredential().cookie != cookie) verificationGate.finish()
            credentials.saveSecret(id, coolapk.credentialFor(cookie).encode())
        } else credentials.saveSecret(id, cookie)
        return label
    }

    suspend fun prepareVerification(): Result<CoolapkAccessChallenge?> {
        verificationGate.begin()
        return coolapk.prepareVerification(userAgent()).onSuccess { if (it == null) verificationGate.succeed() }
    }
    suspend fun completeVerification(challenge: CoolapkAccessChallenge, validate: String) = coolapk.completeVerification(challenge, validate, userAgent()).onSuccess { verificationGate.succeed() }

    fun logoutCoolapk() = synchronized(credentialLock) {
        val current = CoolapkCredential.decode(credentials.getSecret(ConnectorId.COOLAPK))
        verificationGate.finish()
        coolapk.clearSessions()
        // Keep the install's synthetic device stable across account changes; remove all account/session data.
        if (current == null) credentials.clearSecret(ConnectorId.COOLAPK)
        else credentials.saveSecret(ConnectorId.COOLAPK, current.copy(cookie = "", apiCookies = emptyList(), validation = null).encode())
    }

    private fun coolapkCredential(): CoolapkCredential = synchronized(credentialLock) {
        CoolapkCredential.decode(credentials.getSecret(ConnectorId.COOLAPK))
            ?: CoolapkCredential(device = CoolapkRequestIdentity.newDevice()).also { credentials.saveSecret(ConnectorId.COOLAPK, it.encode()) }
    }

    private fun updateCoolapk(cookie: String, transform: (CoolapkCredential) -> CoolapkCredential) = synchronized(credentialLock) {
        val current = coolapkCredential()
        if (current.cookie == cookie) credentials.saveSecret(ConnectorId.COOLAPK, transform(current).encode())
    }
}
