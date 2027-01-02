package app.rho.ui.navigation

import androidx.compose.runtime.Composable
import app.rho.ui.RhoScreen
import app.rho.ui.RhoViewModel

@Composable
internal fun OverlayScreenHost(
    screen: RhoScreen,
    viewModel: RhoViewModel,
) {
    when (screen) {
        RhoScreen.Onboarding,
        RhoScreen.Chat,
        -> Unit

        RhoScreen.UsageStats -> UsageStatsRoute(viewModel)
        RhoScreen.Settings -> SettingsRoute(viewModel)
        RhoScreen.PermissionsSettings -> PermissionsSettingsRoute(viewModel)
        RhoScreen.RemindersSettings -> RemindersSettingsRoute(viewModel)
        RhoScreen.ToolsSettings -> ToolsSettingsRoute(viewModel)
        RhoScreen.QuickJsSettings -> QuickJsSettingsRoute(viewModel)
        RhoScreen.CurlSettings -> CurlSettingsRoute(viewModel)
        RhoScreen.WorkspaceSettings -> WorkspaceSettingsRoute(viewModel)
        RhoScreen.SystemPromptSettings -> SystemPromptSettingsRoute(viewModel)
        RhoScreen.StorageUsage -> StorageUsageRoute(viewModel)
        is RhoScreen.ConversationStorage -> ConversationStorageRoute(screen, viewModel)
        RhoScreen.About -> AboutRoute(viewModel)

        RhoScreen.ConnectorsSettings -> ConnectorsSettingsRoute(viewModel)
        RhoScreen.McpSettings -> McpSettingsRoute(viewModel)
        is RhoScreen.ConnectorDetail -> ConnectorDetailRoute(screen, viewModel)
        is RhoScreen.ConnectorLogin -> ConnectorLoginRoute(screen, viewModel)
        RhoScreen.CoolapkVerification -> CoolapkVerificationRoute(viewModel)
        RhoScreen.WebToolsSettings -> WebToolsSettingsRoute(viewModel)
        is RhoScreen.WebProviderEditor -> WebProviderEditorRoute(screen, viewModel)
        RhoScreen.Providers -> ProvidersRoute(viewModel)
        is RhoScreen.ProviderEditor -> ProviderEditorRoute(screen, viewModel)

        is RhoScreen.HtmlPreview -> HtmlPreviewRoute(screen, viewModel)
        is RhoScreen.CodeViewer -> CodeViewerRoute(screen, viewModel)
        RhoScreen.RhoAgentHub -> RhoAgentHubRoute(viewModel)
    }
}
