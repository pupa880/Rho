package app.rho.core.data

import app.rho.core.model.ConnectorConfig
import app.rho.core.model.ConnectorId
import app.rho.core.model.ConnectorPermission
import app.rho.core.model.McpSecretsBundle
import app.rho.core.protocol.cli.VirtualCliConnector
import app.rho.core.protocol.connectors.bili.BiliApiClient
import app.rho.core.protocol.connectors.bili.BiliAppLoginClient
import app.rho.core.protocol.connectors.bili.BiliAuthClient
import app.rho.core.protocol.connectors.bili.BiliConnector
import app.rho.core.protocol.connectors.bili.BiliCookieRefreshOutcome
import app.rho.core.protocol.connectors.bili.BiliCredential
import app.rho.core.protocol.connectors.bili.BiliGeetestChallenge
import app.rho.core.protocol.connectors.bili.BiliGeetestResult
import app.rho.core.protocol.connectors.bili.BiliNavInfo
import app.rho.core.protocol.connectors.bili.BiliPasswordLoginOutcome
import app.rho.core.protocol.connectors.bili.BiliQrLoginSession
import app.rho.core.protocol.connectors.bili.BiliQrPollResult
import app.rho.core.protocol.connectors.bili.BiliRiskVerifySession
import app.rho.core.protocol.connectors.bili.BiliSendSmsOutcome
import app.rho.core.protocol.connectors.bili.BiliSmsLoginOutcome
import app.rho.core.protocol.connectors.coolapk.CoolapkAccessChallenge
import app.rho.core.protocol.connectors.coolapk.CoolapkCredential
import app.rho.core.protocol.connectors.douban.DoubanApiClient
import app.rho.core.protocol.connectors.douban.DoubanConnector
import app.rho.core.protocol.connectors.douban.DoubanCredential
import app.rho.core.protocol.connectors.hupu.HupuApiClient
import app.rho.core.protocol.connectors.hupu.HupuConnector
import app.rho.core.protocol.connectors.ths.ThsApiClient
import app.rho.core.protocol.connectors.ths.ThsConnector
import app.rho.core.protocol.connectors.weibo.WeiboApiClient
import app.rho.core.protocol.connectors.weibo.WeiboConnector
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Coordinates connector account configurations, credentials, login/refresh flows,
 * Coolapk verification gate, and permission toggles.
 */
internal class ConnectorAuthCoordinator(
    private val store: JsonStore,
    private val persistence: PersistenceScheduler,
    private val credentialStore: ConnectorCredentialStore,
    private val connectorCommandCache: PersistentConnectorCache,
    standardHttpClient: OkHttpClient,
    private val defaultUserAgentProvider: () -> String,
) {
    private val connectorsSavePending = AtomicBoolean(false)
    private val biliRefreshMutex = Mutex()

    private val biliAuthClient = BiliAuthClient(standardHttpClient)
    private val biliAppLoginClient = BiliAppLoginClient(standardHttpClient)
    private val biliApiClient = BiliApiClient(standardHttpClient, authClient = biliAuthClient)
    private val biliConnector = BiliConnector(biliApiClient)
    private val doubanApiClient = DoubanApiClient(standardHttpClient)
    private val doubanConnector = DoubanConnector(doubanApiClient)
    private val hupuApiClient = HupuApiClient(standardHttpClient)
    private val hupuConnector = HupuConnector(hupuApiClient)
    private val weiboApiClient = WeiboApiClient(standardHttpClient)
    private val weiboConnector = WeiboConnector(weiboApiClient)
    private val thsConnector = ThsConnector(ThsApiClient(standardHttpClient))
    private val communityConnectors = CommunityConnectorServices(
        client = standardHttpClient,
        credentials = credentialStore,
        userAgent = defaultUserAgentProvider,
    )

    val connectors: List<VirtualCliConnector> =
        listOf(biliConnector, doubanConnector, hupuConnector, weiboConnector, thsConnector) + communityConnectors.connectors

    val coolapkVerificationRequested = communityConnectors.verificationGate.requested

    private val _connectorConfigs = MutableStateFlow(loadNormalizedConnectorConfigs())
    val connectorConfigs: StateFlow<Map<ConnectorId, ConnectorConfig>> = _connectorConfigs.asStateFlow()

    fun beginCoolapkVerification() = communityConnectors.verificationGate.begin()
    fun dismissCoolapkVerificationRequest() = communityConnectors.verificationGate.dismiss()
    fun finishCoolapkVerification() = communityConnectors.verificationGate.finish()

    fun cookieFor(id: ConnectorId): String? = when (id) {
        ConnectorId.BILIBILI -> BiliCredential.decode(credentialStore.getSecret(id))?.cookie
        ConnectorId.DOUBAN -> DoubanCredential.decode(credentialStore.getSecret(id))?.let {
            it.effectiveCookie ?: it.effectiveAccessToken
        }
        ConnectorId.HUPU -> credentialStore.getSecret(id)
        ConnectorId.WEIBO -> credentialStore.getSecret(id)
        ConnectorId.ZHIHU, ConnectorId.TIEBA, ConnectorId.COOLAPK -> communityConnectors.cookieFor(id)
        ConnectorId.TONGHUASHUN, ConnectorId.MCP, ConnectorId.DEVICE -> null
    }

    fun hasConnectorSecret(id: ConnectorId, raw: String?): Boolean = when (id) {
        ConnectorId.BILIBILI -> BiliCredential.decode(raw) != null
        ConnectorId.DOUBAN -> DoubanCredential.decode(raw) != null
        ConnectorId.HUPU -> !raw.isNullOrBlank()
        ConnectorId.WEIBO -> !raw.isNullOrBlank()
        ConnectorId.ZHIHU, ConnectorId.TIEBA -> !raw.isNullOrBlank()
        ConnectorId.COOLAPK -> !CoolapkCredential.decode(raw)?.cookie.isNullOrBlank()
        ConnectorId.TONGHUASHUN -> false
        ConnectorId.MCP -> McpSecretsBundle.decode(raw).servers.isNotEmpty()
        ConnectorId.DEVICE -> false
    }

    fun toggleConnectorPermission(
        id: ConnectorId,
        permissionId: String,
        available: List<ConnectorPermission>,
    ) {
        updateConnectorConfig(id) { current ->
            val effective = current.effectivePermissions(available)
            val next = if (permissionId in effective) effective - permissionId else effective + permissionId
            current.copy(
                enabledPermissions = next,
                updatedAt = System.currentTimeMillis(),
            )
        }
    }

    fun setConnectorPermissions(
        id: ConnectorId,
        permissionIds: Collection<String>,
        enabled: Boolean,
        available: List<ConnectorPermission>,
    ) {
        val allowedIds = available.map { it.id }.toSet()
        val targets = permissionIds.filter { it in allowedIds }.toSet()
        if (targets.isEmpty()) return
        updateConnectorConfig(id) { current ->
            val effective = current.effectivePermissions(available)
            val next = if (enabled) effective + targets else effective - targets
            current.copy(
                enabledPermissions = next,
                updatedAt = System.currentTimeMillis(),
            )
        }
    }

    fun getBiliCredential(): BiliCredential? =
        BiliCredential.decode(credentialStore.getSecret(ConnectorId.BILIBILI))

    suspend fun generateBiliQrLogin(): Result<BiliQrLoginSession> =
        biliAuthClient.generateWebQrCode(defaultUserAgentProvider())

    suspend fun pollBiliQrLogin(qrcodeKey: String): BiliQrPollResult =
        biliAuthClient.pollWebQrCode(qrcodeKey, defaultUserAgentProvider())

    suspend fun loginBiliByPassword(
        username: String,
        password: String,
        captcha: BiliGeetestResult? = null,
    ): BiliPasswordLoginOutcome =
        biliAppLoginClient.loginByPassword(username, password, captcha)

    suspend fun sendBiliSmsCode(
        cid: Int,
        tel: String,
        captcha: BiliGeetestResult? = null,
    ): BiliSendSmsOutcome =
        biliAppLoginClient.sendSmsCode(cid, tel, captcha)

    suspend fun loginBiliBySms(
        cid: Int,
        tel: String,
        smsCode: String,
        captchaKey: String,
    ): BiliSmsLoginOutcome =
        biliAppLoginClient.loginBySms(cid, tel, smsCode, captchaKey)

    suspend fun preCaptureBiliGeetest(): Result<BiliGeetestChallenge> =
        biliAppLoginClient.preCapture()

    suspend fun sendBiliRiskSmsCode(
        session: BiliRiskVerifySession,
        captcha: BiliGeetestResult,
    ): Result<String> =
        biliAppLoginClient.sendRiskSmsCode(session, captcha)

    suspend fun verifyBiliRiskSmsAndLogin(
        session: BiliRiskVerifySession,
        smsCode: String,
        captchaKey: String,
    ): Result<BiliCredential> =
        biliAppLoginClient.verifyRiskSmsAndLogin(session, smsCode, captchaKey)

    suspend fun saveBiliCredential(credential: BiliCredential): Result<BiliNavInfo> {
        val cleanedCookie = credential.cookie.trim()
        if (cleanedCookie.isEmpty()) {
            return Result.failure(IllegalArgumentException("Cookie 为空，请完成登录后再试"))
        }
        val navResult = biliApiClient.fetchNavInfo(cleanedCookie, defaultUserAgentProvider())
        return navResult.map { nav ->
            if (!nav.isLogin) {
                throw IllegalStateException("未检测到有效的 B 站登录态，请确认已完成登录")
            }
            val now = System.currentTimeMillis()
            val normalized = credential.copy(
                cookie = cleanedCookie,
                lastRefreshCheckAt = credential.lastRefreshCheckAt.takeIf { it > 0L } ?: now,
                updatedAt = now,
            )
            credentialStore.saveSecret(ConnectorId.BILIBILI, normalized.encode())
            updateConnectorConfig(ConnectorId.BILIBILI) { current ->
                current.copy(
                    isLoggedIn = true,
                    accountLabel = nav.uname ?: nav.mid?.let { "UID $it" },
                    updatedAt = now,
                )
            }
            connectorCommandCache.invalidateConnector(ConnectorId.BILIBILI)
            nav
        }
    }

    suspend fun refreshBiliCookieIfNeeded(force: Boolean = false): BiliCookieRefreshOutcome {
        return biliRefreshMutex.withLock {
            val current = getBiliCredential() ?: return@withLock BiliCookieRefreshOutcome.AuthExpired
            val now = System.currentTimeMillis()
            if (!force && now - current.lastRefreshCheckAt < BILI_REFRESH_CHECK_INTERVAL_MS) {
                return@withLock BiliCookieRefreshOutcome.NotNeeded
            }
            val outcome = biliAuthClient.refreshCookie(current, defaultUserAgentProvider())
            when (outcome) {
                is BiliCookieRefreshOutcome.Refreshed -> {
                    credentialStore.saveSecret(ConnectorId.BILIBILI, outcome.credential.encode())
                    updateConnectorConfig(ConnectorId.BILIBILI) { cfg ->
                        cfg.copy(isLoggedIn = true, updatedAt = outcome.credential.updatedAt)
                    }
                }
                BiliCookieRefreshOutcome.NotNeeded,
                BiliCookieRefreshOutcome.SkippedNoRefreshToken -> {
                    credentialStore.saveSecret(
                        ConnectorId.BILIBILI,
                        current.copy(lastRefreshCheckAt = now).encode(),
                    )
                }
                BiliCookieRefreshOutcome.AuthExpired -> {
                    credentialStore.clearSecret(ConnectorId.BILIBILI)
                    updateConnectorConfig(ConnectorId.BILIBILI) { cfg ->
                        cfg.copy(isLoggedIn = false, accountLabel = null, updatedAt = now)
                    }
                    connectorCommandCache.invalidateConnector(ConnectorId.BILIBILI)
                }
                is BiliCookieRefreshOutcome.Failed -> Unit
            }
            outcome
        }
    }

    suspend fun saveDoubanCookie(rawCookie: String): Result<String> = runCatching {
        val cleaned = rawCookie.trim()
        require(cleaned.isNotEmpty() && cleaned.contains("dbcl2=")) {
            "未检测到豆瓣登录态（dbcl2），请完成登录后再试"
        }
        val user = doubanApiClient.fetchMe(cleaned).getOrThrow()
        val label = user.name.ifBlank { user.id.ifBlank { "豆瓣账号" } }
        val cred = DoubanCredential(
            cookie = cleaned,
            userId = user.id.ifBlank { null },
            userName = user.name.ifBlank { null },
        )
        val now = System.currentTimeMillis()
        credentialStore.saveSecret(ConnectorId.DOUBAN, cred.encode())
        updateConnectorConfig(ConnectorId.DOUBAN) { current ->
            current.copy(isLoggedIn = true, accountLabel = label, updatedAt = now)
        }
        connectorCommandCache.invalidateConnector(ConnectorId.DOUBAN)
        label
    }

    suspend fun saveHupuCookie(cookie: String): Result<String> = runCatching {
        val cleaned = cookie.trim()
        require(cleaned.isNotEmpty()) { "Cookie 不能为空" }
        val user = hupuApiClient.fetchMyInfo(cleaned).getOrThrow()
        val label = user.nickname.ifBlank { "puid ${user.puid}" }
        val now = System.currentTimeMillis()
        credentialStore.saveSecret(ConnectorId.HUPU, cleaned)
        updateConnectorConfig(ConnectorId.HUPU) { current ->
            current.copy(isLoggedIn = true, accountLabel = label, updatedAt = now)
        }
        connectorCommandCache.invalidateConnector(ConnectorId.HUPU)
        label
    }

    suspend fun saveWeiboCookie(cookie: String): Result<String> = runCatching {
        val cleaned = cookie.trim()
        require(cleaned.isNotEmpty() && cleaned.contains("SUB=")) {
            "未检测到微博登录态（SUB），请完成登录后再试"
        }
        val user = weiboApiClient.fetchMe(cleaned).getOrThrow()
        val label = user.screenName.ifBlank { "uid ${user.id}" }
        val now = System.currentTimeMillis()
        credentialStore.saveSecret(ConnectorId.WEIBO, cleaned)
        updateConnectorConfig(ConnectorId.WEIBO) { current ->
            current.copy(isLoggedIn = true, accountLabel = label, updatedAt = now)
        }
        connectorCommandCache.invalidateConnector(ConnectorId.WEIBO)
        label
    }

    suspend fun saveZhihuCookie(cookie: String): Result<String> = saveReadConnectorCookie(ConnectorId.ZHIHU, cookie)
    suspend fun saveTiebaCookie(cookie: String): Result<String> = saveReadConnectorCookie(ConnectorId.TIEBA, cookie)
    suspend fun saveCoolapkCookie(cookie: String): Result<String> = saveReadConnectorCookie(ConnectorId.COOLAPK, cookie)

    suspend fun prepareCoolapkVerification(): Result<CoolapkAccessChallenge?> =
        communityConnectors.prepareVerification()

    suspend fun completeCoolapkVerification(challenge: CoolapkAccessChallenge, validate: String): Result<Unit> =
        communityConnectors.completeVerification(challenge, validate)

    private suspend fun saveReadConnectorCookie(id: ConnectorId, cookie: String): Result<String> = withContext(Dispatchers.IO) {
        try {
            val label = communityConnectors.saveCookie(id, cookie.trim())
            updateConnectorConfig(id) { it.copy(isLoggedIn = true, accountLabel = label, updatedAt = System.currentTimeMillis()) }
            connectorCommandCache.invalidateConnector(id)
            Result.success(label)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun logoutConnector(id: ConnectorId) {
        if (id == ConnectorId.COOLAPK) communityConnectors.logoutCoolapk() else credentialStore.clearSecret(id)
        updateConnectorConfig(id) { current ->
            current.copy(
                isLoggedIn = false,
                accountLabel = null,
                updatedAt = System.currentTimeMillis(),
            )
        }
        persistence.launchSuspendIo { connectorCommandCache.invalidateConnector(id) }
    }

    fun replaceFromBackup(nextConnectors: Map<ConnectorId, ConnectorConfig>) {
        _connectorConfigs.value = nextConnectors
        persistence.schedule(connectorsSavePending) { store.saveConnectors(_connectorConfigs.value.values.toList()) }
    }

    private fun updateConnectorConfig(id: ConnectorId, transform: (ConnectorConfig) -> ConnectorConfig) {
        _connectorConfigs.update { currentMap ->
            val base = currentMap[id] ?: ConnectorConfig(id = id)
            val nextMap = LinkedHashMap(currentMap)
            nextMap[id] = transform(base)
            nextMap
        }
        persistence.schedule(connectorsSavePending) { store.saveConnectors(_connectorConfigs.value.values.toList()) }
    }

    private fun loadNormalizedConnectorConfigs(): Map<ConnectorId, ConnectorConfig> {
        val loaded = store.loadConnectors().associateBy { it.id }
        val result = LinkedHashMap<ConnectorId, ConnectorConfig>()
        for (id in ConnectorId.entries) {
            val existing = loaded[id] ?: ConnectorConfig(id = id)
            val raw = credentialStore.getSecret(id)
            val hasSecret = hasConnectorSecret(id, raw)
            result[id] = if (existing.isLoggedIn && !hasSecret) {
                existing.copy(isLoggedIn = false, accountLabel = null)
            } else {
                existing
            }
        }
        return result
    }

    companion object {
        private const val BILI_REFRESH_CHECK_INTERVAL_MS = 12L * 60L * 60L * 1000L
    }
}
