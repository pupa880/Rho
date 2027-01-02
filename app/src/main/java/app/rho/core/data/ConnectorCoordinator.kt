package app.rho.core.data

import app.rho.core.model.AppSettings
import app.rho.core.model.ConnectorCacheStats
import app.rho.core.model.ConnectorConfig
import app.rho.core.model.ConnectorId
import app.rho.core.model.ConnectorPermission
import app.rho.core.model.McpSecretsBundle
import app.rho.core.model.McpServerConfig
import app.rho.core.model.McpServerSecret
import app.rho.core.model.McpToolInfo
import app.rho.core.protocol.cli.ConnectorExecutionContext
import app.rho.core.protocol.cli.VirtualCliRouter
import app.rho.core.protocol.connectors.device.DeviceConnector
import app.rho.core.protocol.connectors.device.DeviceDriver
import app.rho.core.protocol.connectors.device.DeviceInteractionGate
import app.rho.core.protocol.connectors.device.DeviceOsPermission
import app.rho.core.protocol.connectors.device.DevicePermissionStatus
import app.rho.core.protocol.connectors.device.ScheduledReminder
import app.rho.core.protocol.connectors.device.UnavailableDeviceDriver
import app.rho.core.protocol.mcp.McpClient
import app.rho.core.protocol.mcp.McpConnector
import app.rho.core.protocol.tools.ImageToolDriver
import app.rho.core.protocol.tools.PdfToolDriver
import app.rho.core.protocol.tools.TtsToolDriver
import app.rho.shell.core.OkHttpTransport
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import okhttp3.OkHttpClient
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Coordinates MCP servers, Android device connector & approval gate,
 * persistent connector cache, and the shared [VirtualCliRouter].
 */
internal class ConnectorCoordinator(
    private val store: JsonStore,
    private val persistence: PersistenceScheduler,
    private val credentialStore: ConnectorCredentialStore,
    private val authCoordinator: ConnectorAuthCoordinator,
    private val connectorCommandCache: PersistentConnectorCache,
    standardHttpClient: OkHttpClient,
    deviceDriver: DeviceDriver?,
    pdfDriver: PdfToolDriver?,
    imageDriver: ImageToolDriver?,
    ttsDriver: TtsToolDriver? = null,
    private val settingsProvider: () -> AppSettings,
    private val updateSettings: ((AppSettings) -> AppSettings) -> Unit,
) {
    private val mcpServersSavePending = AtomicBoolean(false)

    private val mcpClient = McpClient(standardHttpClient)
    private val _mcpServers = MutableStateFlow(store.loadMcpServers())
    val mcpServers: StateFlow<List<McpServerConfig>> = _mcpServers.asStateFlow()

    private val mcpConnector = McpConnector(
        mcpClient = mcpClient,
        serversProvider = { _mcpServers.value },
        secretProvider = ::mcpSecretFor,
    )

    val deviceInteractionGate = DeviceInteractionGate(
        isScopeAutoApproved = { scope -> scope in settingsProvider().autoApprovedDeviceScopes },
        onScopeAutoApproved = { scope ->
            updateSettings { it.copy(autoApprovedDeviceScopes = it.autoApprovedDeviceScopes + scope) }
        },
    )
    private val activeDeviceDriver: DeviceDriver = deviceDriver ?: UnavailableDeviceDriver
    private val deviceConnector = DeviceConnector(
        driver = activeDeviceDriver,
        interactionGate = deviceInteractionGate,
    )
    val devicePendingPrompt = deviceInteractionGate.currentPrompt

    val connectorCacheStats: StateFlow<ConnectorCacheStats> = connectorCommandCache.stats

    val cliRouter = VirtualCliRouter(
        connectors = authCoordinator.connectors + listOf(mcpConnector, deviceConnector),
        commandCache = connectorCommandCache,
        cacheEnabledProvider = { settingsProvider().connectorCacheEnabled },
        pdfDriver = pdfDriver,
        imageDriver = imageDriver,
        ttsDriver = ttsDriver,
        httpTransport = OkHttpTransport(standardHttpClient),
    )

    fun resolveDevicePrompt(promptId: String, accepted: Boolean, alwaysAllow: Boolean = false) =
        deviceInteractionGate.resolve(promptId, accepted, alwaysAllow)

    fun setDeviceApprovalScopeAllowed(scope: String, allowed: Boolean) {
        updateSettings { current ->
            val next = if (allowed) {
                current.autoApprovedDeviceScopes + scope
            } else {
                current.autoApprovedDeviceScopes - scope
            }
            current.copy(autoApprovedDeviceScopes = next)
        }
    }

    fun clearAutoApprovedDeviceScopes() {
        updateSettings { it.copy(autoApprovedDeviceScopes = emptySet()) }
    }

    fun listDeviceReminders(): List<ScheduledReminder> =
        activeDeviceDriver.listReminders().sortedBy { it.triggerAtEpochMs }

    fun cancelDeviceReminder(id: String): Result<Boolean> =
        activeDeviceDriver.cancelReminder(id)

    fun devicePermissionStatuses(): List<DevicePermissionStatus> =
        activeDeviceDriver.permissionStatuses()

    fun isDevicePermissionGranted(permission: DeviceOsPermission): Boolean =
        activeDeviceDriver.isGranted(permission)

    fun openExactAlarmSettings() = activeDeviceDriver.openExactAlarmSettings()
    fun openAppPermissionSettings() = activeDeviceDriver.openAppPermissionSettings()

    fun permissionsForConnector(id: ConnectorId): List<ConnectorPermission> =
        cliRouter.connectorFor(id)?.permissions.orEmpty()

    fun connectorHowItWorksText(id: ConnectorId): String =
        cliRouter.connectorFor(id)?.howItWorksText().orEmpty()

    fun connectorContextFor(id: ConnectorId): ConnectorExecutionContext {
        val cfg = authCoordinator.connectorConfigs.value[id] ?: ConnectorConfig(id = id)
        val perms = permissionsForConnector(id)
        val rawSecret = credentialStore.getSecret(id)
        val hasSecret = authCoordinator.hasConnectorSecret(id, rawSecret)
        val loggedIn = cfg.isLoggedIn && hasSecret
        val accountScope = if (loggedIn && !rawSecret.isNullOrBlank()) {
            "auth:${shortHash(rawSecret)}"
        } else {
            "anon"
        }
        return ConnectorExecutionContext(
            isLoggedIn = loggedIn,
            grantedPermissions = cfg.effectivePermissions(perms),
            defaultUserAgent = settingsProvider().defaultUserAgent,
            cookieProvider = { authCoordinator.cookieFor(id) },
            beforeExecute = if (id == ConnectorId.BILIBILI) {
                { authCoordinator.refreshBiliCookieIfNeeded(force = false) }
            } else {
                null
            },
            accountScope = accountScope,
        )
    }

    fun toggleConnectorPermission(id: ConnectorId, permissionId: String) {
        authCoordinator.toggleConnectorPermission(id, permissionId, permissionsForConnector(id))
    }

    fun setConnectorPermissions(id: ConnectorId, permissionIds: Collection<String>, enabled: Boolean) {
        authCoordinator.setConnectorPermissions(id, permissionIds, enabled, permissionsForConnector(id))
    }

    fun setConnectorCacheEnabled(enabled: Boolean) {
        updateSettings { it.copy(connectorCacheEnabled = enabled) }
    }

    suspend fun refreshConnectorCacheStats(): ConnectorCacheStats =
        connectorCommandCache.refreshStats()

    suspend fun clearConnectorCache() {
        connectorCommandCache.clear()
    }

    suspend fun invalidateConnectorCache(id: ConnectorId) {
        connectorCommandCache.invalidateConnector(id)
    }

    fun mcpSecretFor(serverId: String): McpServerSecret? =
        McpSecretsBundle.decode(credentialStore.getSecret(ConnectorId.MCP)).servers[serverId]

    fun saveMcpServer(config: McpServerConfig, secret: McpServerSecret?) {
        mcpClient.invalidateCache(config.id)
        _mcpServers.update { list ->
            val idx = list.indexOfFirst { it.id == config.id }
            if (idx >= 0) list.toMutableList().apply { this[idx] = config } else list + config
        }
        val bundle = McpSecretsBundle.decode(credentialStore.getSecret(ConnectorId.MCP))
        val nextMap = LinkedHashMap(bundle.servers)
        if (secret != null && secret.hasAnySecret) {
            nextMap[config.id] = secret
        } else {
            nextMap.remove(config.id)
        }
        if (nextMap.isEmpty()) {
            credentialStore.clearSecret(ConnectorId.MCP)
        } else {
            credentialStore.saveSecret(ConnectorId.MCP, McpSecretsBundle(nextMap).encode())
        }
        persistence.schedule(mcpServersSavePending) { store.saveMcpServers(_mcpServers.value) }
    }

    fun deleteMcpServer(serverId: String) {
        mcpClient.invalidateCache(serverId)
        _mcpServers.update { list -> list.filterNot { it.id == serverId } }
        val bundle = McpSecretsBundle.decode(credentialStore.getSecret(ConnectorId.MCP))
        if (serverId in bundle.servers) {
            val nextMap = LinkedHashMap(bundle.servers).apply { remove(serverId) }
            if (nextMap.isEmpty()) {
                credentialStore.clearSecret(ConnectorId.MCP)
            } else {
                credentialStore.saveSecret(ConnectorId.MCP, McpSecretsBundle(nextMap).encode())
            }
        }
        persistence.schedule(mcpServersSavePending) { store.saveMcpServers(_mcpServers.value) }
    }

    fun toggleMcpServer(serverId: String, enabled: Boolean) {
        _mcpServers.update { list ->
            list.map { if (it.id == serverId) it.copy(enabled = enabled, updatedAt = System.currentTimeMillis()) else it }
        }
        persistence.schedule(mcpServersSavePending) { store.saveMcpServers(_mcpServers.value) }
    }

    fun toggleMcpTool(serverId: String, toolName: String, enabled: Boolean) {
        _mcpServers.update { list ->
            list.map { server ->
                if (server.id != serverId) server
                else {
                    val nextDisabled = if (enabled) server.disabledTools - toolName else server.disabledTools + toolName
                    server.copy(disabledTools = nextDisabled, updatedAt = System.currentTimeMillis())
                }
            }
        }
        persistence.schedule(mcpServersSavePending) { store.saveMcpServers(_mcpServers.value) }
    }

    suspend fun testMcpServer(server: McpServerConfig, secret: McpServerSecret?): Result<List<McpToolInfo>> =
        mcpClient.listTools(server, secret, forceRefresh = true)
}
