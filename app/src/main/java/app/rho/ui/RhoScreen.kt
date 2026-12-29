package app.rho.ui

import app.rho.core.model.ConnectorId
import app.rho.core.model.WebProviderKind

sealed interface RhoScreen {
    data object Onboarding : RhoScreen
    data object Chat : RhoScreen
    data object Settings : RhoScreen
    data object UsageStats : RhoScreen
    data object Providers : RhoScreen
    data class ProviderEditor(val editingProviderId: String?) : RhoScreen
    data object ToolsSettings : RhoScreen
    data object WebToolsSettings : RhoScreen
    data class WebProviderEditor(val kind: WebProviderKind) : RhoScreen
    data object ConnectorsSettings : RhoScreen
    data object McpSettings : RhoScreen
    data class ConnectorDetail(val connectorId: ConnectorId) : RhoScreen
    data class ConnectorLogin(val connectorId: ConnectorId) : RhoScreen
    data object CoolapkVerification : RhoScreen
    data object QuickJsSettings : RhoScreen
    data object CurlSettings : RhoScreen
    data object WorkspaceSettings : RhoScreen
    data object PermissionsSettings : RhoScreen
    data object RemindersSettings : RhoScreen
    data object SystemPromptSettings : RhoScreen
    data object StorageUsage : RhoScreen
    data class ConversationStorage(val conversationId: String) : RhoScreen
    data object RhoAgentHub : RhoScreen
    data class HtmlPreview(
        val html: String,
        val title: String = "HTML 预览",
        val isWidget: Boolean = false,
        val startInCode: Boolean = false,
    ) : RhoScreen
    data class CodeViewer(val code: String, val language: String = "") : RhoScreen
    data object About : RhoScreen
}
