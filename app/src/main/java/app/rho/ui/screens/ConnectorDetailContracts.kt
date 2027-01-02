package app.rho.ui.screens

import androidx.compose.runtime.Immutable
import app.rho.core.model.ConnectorConfig
import app.rho.core.model.ConnectorId
import app.rho.core.model.ConnectorPermission

@Immutable
data class ConnectorDetailUiState(
    val connectorId: ConnectorId,
    val config: ConnectorConfig,
    val isEnabled: Boolean,
    val permissions: List<ConnectorPermission>,
    val howItWorksText: String,
    val autoRefreshEnabled: Boolean = false,
)

@Immutable
data class ConnectorDetailActions(
    val onToggleEnabled: (Boolean) -> Unit,
    val onTogglePermission: (String) -> Unit,
    val onSetPermissions: (Collection<String>, Boolean) -> Unit,
    val onLogin: () -> Unit,
    val onLogout: () -> Unit,
    val onBack: () -> Unit,
    val devicePermissionsActions: DeviceOsPermissionsActions? = null,
)
