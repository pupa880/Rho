package app.rho.ui.screens.chat

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import app.rho.core.model.BuiltInToolId
import app.rho.core.model.ConnectorConfig
import app.rho.core.model.ConnectorId
import app.rho.core.model.ModelConfig
import app.rho.core.model.ProviderConfig
import app.rho.core.model.WebProviderConfig
import app.rho.ui.components.ImageViewerDialog
import app.rho.ui.components.ImageViewerRequest
import app.rho.core.model.AttachmentImportResult
import java.io.File

@Immutable
internal data class ChatOverlayDialogState(
    val providers: List<ProviderConfig>,
    val selectedPair: Pair<ProviderConfig, ModelConfig>?,
    val connectorConfigs: Map<ConnectorId, ConnectorConfig>,
    val isRhoAgent: Boolean,
    val activeWorkspaceDir: File?,
    val showModelSheet: Boolean,
    val showToolsSheet: Boolean,
    val showWorkspaceSheet: Boolean,
    val currentEnabledTools: Set<BuiltInToolId>,
    val configuredWebProviders: List<WebProviderConfig>,
    val activeWebProvider: WebProviderConfig?,
    val currentEnabledConnectors: Set<ConnectorId>,
    val renameTarget: DrawerConversationItem?,
    val imageViewerRequest: ImageViewerRequest?,
    val unsupportedAttachmentDialog: AttachmentImportResult.Unsupported?,
)

@Immutable
internal data class ChatOverlayDialogActions(
    val onDismissModelSheet: () -> Unit,
    val onDismissToolsSheet: () -> Unit,
    val onOpenWorkspaceSheet: () -> Unit,
    val onDismissWorkspaceSheet: () -> Unit,
    val onWorkspaceImportError: (AttachmentImportResult.Unsupported) -> Unit,
    val onDismissRename: () -> Unit,
    val onDismissImageViewer: () -> Unit,
    val onDismissUnsupportedAttachment: () -> Unit,
)

@Composable
internal fun ChatOverlayDialogs(
    state: ChatOverlayDialogState,
    actions: ChatActions,
    dialogActions: ChatOverlayDialogActions,
) {
    if (state.showModelSheet) {
        val enabledProviders = remember(state.providers) {
            state.providers.filter { it.enabled && it.models.isNotEmpty() }
        }
        ModelSwitchBottomSheet(
            providers = enabledProviders,
            selectedPair = state.selectedPair,
            effectiveSupportsTools = actions.effectiveSupportsTools,
            onDismiss = dialogActions.onDismissModelSheet,
            onSelect = { p, m ->
                actions.onSelectModel(p, m)
                dialogActions.onDismissModelSheet()
            },
            onOpenProviders = {
                dialogActions.onDismissModelSheet()
                actions.onOpenProviders()
            },
        )
    }

    if (state.showToolsSheet) {
        val modelSupportsTools = state.selectedPair?.let { (p, m) -> actions.effectiveSupportsTools(p, m) } == true
        ToolsQuickSheet(
            state = ToolsSheetState(
                enabledTools = state.currentEnabledTools,
                configuredProviders = state.configuredWebProviders,
                activeProvider = state.activeWebProvider,
                enabledConnectors = state.currentEnabledConnectors,
                connectorConfigs = state.connectorConfigs,
                supportsTools = modelSupportsTools,
                isRhoAgent = state.isRhoAgent,
            ),
            actions = ToolsSheetActions(
                onToggleTool = actions.onToggleTool,
                onSelectProvider = actions.onSelectWebProvider,
                onManageProviders = {
                    dialogActions.onDismissToolsSheet()
                    actions.onOpenWebToolsSettings()
                },
                onToggleConnector = actions.onToggleConnector,
                onManageConnectors = {
                    dialogActions.onDismissToolsSheet()
                    actions.onOpenConnectorsSettings()
                },
                onOpenConnectorDetail = { id ->
                    dialogActions.onDismissToolsSheet()
                    actions.onOpenConnectorDetail(id)
                },
                onManageQuickJs = {
                    dialogActions.onDismissToolsSheet()
                    actions.onOpenQuickJsSettings()
                },
                onManageCurl = {
                    dialogActions.onDismissToolsSheet()
                    actions.onOpenCurlSettings()
                },
                onOpenWorkspaceFiles = {
                    dialogActions.onDismissToolsSheet()
                    dialogActions.onOpenWorkspaceSheet()
                },
                onDismiss = dialogActions.onDismissToolsSheet,
            ),
        )
    }

    if (state.showWorkspaceSheet) {
        WorkspaceFilesSheet(
            workspaceRoot = state.activeWorkspaceDir,
            onListFiles = actions.onListWorkspaceFiles,
            onImportFile = actions.onImportWorkspaceFile,
            onDeleteFile = actions.onDeleteWorkspaceFile,
            onOpenCodeViewer = actions.onOpenCodeViewer,
            onImportError = dialogActions.onWorkspaceImportError,
            onOpenWorkspaceSettings = actions.onOpenWorkspaceSettings,
            onDismiss = dialogActions.onDismissWorkspaceSheet,
        )
    }

    state.renameTarget?.let { target ->
        RenameConversationDialog(
            target = target,
            onConfirm = { newTitle ->
                actions.onRenameConversation(target.id, newTitle)
                dialogActions.onDismissRename()
            },
            onDismiss = dialogActions.onDismissRename,
        )
    }

    state.imageViewerRequest?.let { request ->
        ImageViewerDialog(
            request = request,
            onDismiss = dialogActions.onDismissImageViewer,
        )
    }

    state.unsupportedAttachmentDialog?.let { info ->
        AlertDialog(
            onDismissRequest = dialogActions.onDismissUnsupportedAttachment,
            title = { Text(info.title) },
            text = { Text(info.message) },
            confirmButton = {
                TextButton(onClick = dialogActions.onDismissUnsupportedAttachment) {
                    Text("知道了")
                }
            },
        )
    }
}
