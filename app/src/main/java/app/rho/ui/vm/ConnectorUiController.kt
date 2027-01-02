package app.rho.ui.vm

import app.rho.core.data.RhoRepository
import app.rho.core.model.ConnectorCacheStats
import app.rho.core.model.ConnectorConfig
import app.rho.core.model.ConnectorId
import app.rho.core.model.ConnectorPermission
import app.rho.core.model.Conversation
import app.rho.core.model.McpServerConfig
import app.rho.core.model.McpServerSecret
import app.rho.core.model.McpToolInfo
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
import app.rho.core.protocol.connectors.device.DeviceOsPermission
import app.rho.core.protocol.connectors.device.ScheduledReminder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class ConnectorUiController(
    private val repository: RhoRepository,
    private val scope: CoroutineScope,
    private val getActiveConversation: () -> Conversation?,
    private val getDraftEnabledConnectors: () -> Set<ConnectorId>,
    private val setDraftEnabledConnectors: (Set<ConnectorId>) -> Unit,
) {
    val connectorConfigs: StateFlow<Map<ConnectorId, ConnectorConfig>> = repository.connectorConfigs
    val connectorCacheStats: StateFlow<ConnectorCacheStats> = repository.connectorCacheStats
    val coolapkVerificationRequested = repository.coolapkVerificationRequested
    val devicePendingPrompt = repository.devicePendingPrompt
    val mcpServers: StateFlow<List<McpServerConfig>> = repository.mcpServers

    private val _biliAutoRefreshEnabled = MutableStateFlow(false)
    val biliAutoRefreshEnabled: StateFlow<Boolean> = _biliAutoRefreshEnabled.asStateFlow()

    fun initBiliAutoRefresh() {
        scope.launch(Dispatchers.IO) {
            val canAutoRefresh = repository.getBiliCredential()?.canAutoRefresh == true
            _biliAutoRefreshEnabled.value = canAutoRefresh
            if (canAutoRefresh) {
                repository.refreshBiliCookieIfNeeded(force = false)
                _biliAutoRefreshEnabled.value = repository.getBiliCredential()?.canAutoRefresh == true
            }
        }
    }

    fun beginCoolapkVerification() = repository.beginCoolapkVerification()

    fun dismissCoolapkVerificationRequest() = repository.dismissCoolapkVerificationRequest()

    fun finishCoolapkVerification() = repository.finishCoolapkVerification()

    fun resolveDevicePrompt(promptId: String, accepted: Boolean, alwaysAllow: Boolean = false) =
        repository.resolveDevicePrompt(promptId, accepted, alwaysAllow)

    fun setDeviceApprovalScopeAllowed(scope: String, allowed: Boolean) =
        repository.setDeviceApprovalScopeAllowed(scope, allowed)

    fun clearAutoApprovedDeviceScopes() = repository.clearAutoApprovedDeviceScopes()

    suspend fun loadDeviceReminders(): List<ScheduledReminder> =
        withContext(Dispatchers.IO) { repository.listDeviceReminders() }

    suspend fun cancelDeviceReminder(id: String): Result<Boolean> =
        withContext(Dispatchers.IO) { repository.cancelDeviceReminder(id) }

    fun devicePermissionStatuses() = repository.devicePermissionStatuses()

    fun isDevicePermissionGranted(permission: DeviceOsPermission) =
        repository.isDevicePermissionGranted(permission)

    fun openExactAlarmSettings() = repository.openExactAlarmSettings()

    fun openAppPermissionSettings() = repository.openAppPermissionSettings()

    fun toggleConnector(connectorId: ConnectorId) {
        val conv = getActiveConversation()
        val current = conv?.enabledConnectors ?: getDraftEnabledConnectors()
        setConnectorEnabled(connectorId, connectorId !in current)
    }

    fun setConnectorEnabled(connectorId: ConnectorId, enabled: Boolean) {
        val conv = getActiveConversation()
        if (conv?.isRhoAgent == true) {
            val next = if (enabled) conv.enabledConnectors + connectorId else conv.enabledConnectors - connectorId
            if (next != conv.enabledConnectors) {
                repository.upsertConversation(conv.copy(enabledConnectors = next))
            }
            return
        }
        val current = conv?.enabledConnectors ?: getDraftEnabledConnectors()
        val next = if (enabled) current + connectorId else current - connectorId
        repository.updateSettings { settings ->
            val nextDefault = if (enabled) {
                settings.defaultEnabledConnectors + connectorId
            } else {
                settings.defaultEnabledConnectors - connectorId
            }
            settings.copy(defaultEnabledConnectors = nextDefault)
        }
        if (conv != null) {
            if (next != conv.enabledConnectors) {
                repository.upsertConversation(conv.copy(enabledConnectors = next))
            }
        } else {
            setDraftEnabledConnectors(next)
        }
    }

    fun permissionsForConnector(connectorId: ConnectorId): List<ConnectorPermission> =
        repository.permissionsForConnector(connectorId)

    fun connectorHowItWorksText(connectorId: ConnectorId): String =
        repository.connectorHowItWorksText(connectorId)

    fun toggleConnectorPermission(connectorId: ConnectorId, permissionId: String) {
        repository.toggleConnectorPermission(connectorId, permissionId)
    }

    fun setConnectorPermissions(connectorId: ConnectorId, permissionIds: Collection<String>, enabled: Boolean) {
        repository.setConnectorPermissions(connectorId, permissionIds, enabled)
    }

    fun biliAutoRefreshEnabled(): Boolean =
        repository.getBiliCredential()?.canAutoRefresh == true

    suspend fun generateBiliQrLogin(): Result<BiliQrLoginSession> =
        repository.generateBiliQrLogin()

    suspend fun pollBiliQrLogin(qrcodeKey: String): BiliQrPollResult =
        repository.pollBiliQrLogin(qrcodeKey)

    suspend fun loginBiliByPassword(
        username: String,
        password: String,
        captcha: BiliGeetestResult? = null,
    ): BiliPasswordLoginOutcome =
        repository.loginBiliByPassword(username, password, captcha)

    suspend fun sendBiliSmsCode(
        cid: Int,
        tel: String,
        captcha: BiliGeetestResult? = null,
    ): BiliSendSmsOutcome =
        repository.sendBiliSmsCode(cid, tel, captcha)

    suspend fun loginBiliBySms(
        cid: Int,
        tel: String,
        smsCode: String,
        captchaKey: String,
    ): BiliSmsLoginOutcome =
        repository.loginBiliBySms(cid, tel, smsCode, captchaKey)

    suspend fun preCaptureBiliGeetest(): Result<BiliGeetestChallenge> =
        repository.preCaptureBiliGeetest()

    suspend fun sendBiliRiskSmsCode(
        session: BiliRiskVerifySession,
        captcha: BiliGeetestResult,
    ): Result<String> =
        repository.sendBiliRiskSmsCode(session, captcha)

    suspend fun verifyBiliRiskSmsAndLogin(
        session: BiliRiskVerifySession,
        smsCode: String,
        captchaKey: String,
    ): Result<BiliCredential> =
        repository.verifyBiliRiskSmsAndLogin(session, smsCode, captchaKey)

    private suspend fun <T> saveConnectorLogin(
        connectorId: ConnectorId,
        action: suspend () -> Result<T>,
    ): Result<T> {
        val wasLoggedIn = connectorConfigs.value[connectorId]?.isLoggedIn == true
        return action().onSuccess {
            if (!wasLoggedIn) {
                setConnectorEnabled(connectorId, true)
            }
        }
    }

    suspend fun saveBiliCredential(credential: BiliCredential): Result<BiliNavInfo> =
        saveConnectorLogin(ConnectorId.BILIBILI) { repository.saveBiliCredential(credential) }
            .onSuccess { _biliAutoRefreshEnabled.value = credential.canAutoRefresh }

    suspend fun saveDoubanCookie(cookie: String): Result<String> =
        saveConnectorLogin(ConnectorId.DOUBAN) { repository.saveDoubanCookie(cookie) }

    suspend fun saveHupuCookie(cookie: String): Result<String> =
        saveConnectorLogin(ConnectorId.HUPU) { repository.saveHupuCookie(cookie) }

    suspend fun saveWeiboCookie(cookie: String): Result<String> =
        saveConnectorLogin(ConnectorId.WEIBO) { repository.saveWeiboCookie(cookie) }

    suspend fun saveZhihuCookie(cookie: String): Result<String> =
        saveConnectorLogin(ConnectorId.ZHIHU) { repository.saveZhihuCookie(cookie) }

    suspend fun saveTiebaCookie(cookie: String): Result<String> =
        saveConnectorLogin(ConnectorId.TIEBA) { repository.saveTiebaCookie(cookie) }

    suspend fun saveCoolapkCookie(cookie: String): Result<String> =
        saveConnectorLogin(ConnectorId.COOLAPK) { repository.saveCoolapkCookie(cookie) }

    suspend fun prepareCoolapkVerification(): Result<CoolapkAccessChallenge?> =
        repository.prepareCoolapkVerification()

    suspend fun completeCoolapkVerification(
        challenge: CoolapkAccessChallenge,
        validate: String,
    ): Result<Unit> = repository.completeCoolapkVerification(challenge, validate)

    suspend fun loadMcpSecret(serverId: String): McpServerSecret? =
        withContext(Dispatchers.IO) { repository.mcpSecretFor(serverId) }

    fun saveMcpServer(config: McpServerConfig, secret: McpServerSecret?) {
        repository.saveMcpServer(config, secret)
    }

    fun deleteMcpServer(serverId: String) {
        repository.deleteMcpServer(serverId)
    }

    fun toggleMcpServer(serverId: String, enabled: Boolean) {
        repository.toggleMcpServer(serverId, enabled)
    }

    fun toggleMcpTool(serverId: String, toolName: String, enabled: Boolean) {
        repository.toggleMcpTool(serverId, toolName, enabled)
    }

    suspend fun testMcpServer(server: McpServerConfig, secret: McpServerSecret?): Result<List<McpToolInfo>> =
        repository.testMcpServer(server, secret)

    fun logoutConnector(connectorId: ConnectorId) {
        repository.logoutConnector(connectorId)
        if (connectorId == ConnectorId.BILIBILI) {
            _biliAutoRefreshEnabled.value = false
        }
    }

    fun setConnectorCacheEnabled(enabled: Boolean) {
        repository.setConnectorCacheEnabled(enabled)
    }

    suspend fun refreshConnectorCacheStats() {
        repository.refreshConnectorCacheStats()
    }

    suspend fun clearConnectorCache() {
        repository.clearConnectorCache()
    }
}
