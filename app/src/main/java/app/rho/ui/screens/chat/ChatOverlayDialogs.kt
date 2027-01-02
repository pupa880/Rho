package app.rho.ui.screens.chat

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import app.rho.core.model.BuiltInToolId
import app.rho.core.model.ConnectorConfig
import app.rho.core.model.ConnectorId
import app.rho.core.model.ModelConfig
import app.rho.core.model.ProviderConfig
import app.rho.core.model.WebProviderConfig
import app.rho.ui.components.ImageViewerDialog
import app.rho.ui.components.ImageViewerRequest
import app.rho.platform.AttachmentImportResult
import java.io.File

@Composable
internal fun ChatOverlayDialogs(
    providers: List<ProviderConfig>,
    selectedPair: Pair<ProviderConfig, ModelConfig>?,
    connectorConfigs: Map<ConnectorId, ConnectorConfig>,
    isRhoAgent: Boolean,
    activeWorkspaceDir: File?,
    actions: ChatActions,
    showModelSheet: Boolean,
    onDismissModelSheet: () -> Unit,
    showToolsSheet: Boolean,
    onDismissToolsSheet: () -> Unit,
    showWorkspaceSheet: Boolean,
    onOpenWorkspaceSheet: () -> Unit,
    onDismissWorkspaceSheet: () -> Unit,
    onWorkspaceImportError: (AttachmentImportResult.Unsupported) -> Unit,
    currentEnabledTools: Set<BuiltInToolId>,
    configuredWebProviders: List<WebProviderConfig>,
    activeWebProvider: WebProviderConfig?,
    currentEnabledConnectors: Set<ConnectorId>,
    renameTarget: DrawerConversationItem?,
    onDismissRename: () -> Unit,
    imageViewerRequest: ImageViewerRequest?,
    onDismissImageViewer: () -> Unit,
    unsupportedAttachmentDialog: AttachmentImportResult.Unsupported?,
    onDismissUnsupportedAttachment: () -> Unit,
) {
    if (showModelSheet) {
        val enabledProviders = remember(providers) {
            providers.filter { it.enabled && it.models.isNotEmpty() }
        }
        ModelSwitchBottomSheet(
            providers = enabledProviders,
            selectedPair = selectedPair,
            effectiveSupportsTools = actions.effectiveSupportsTools,
            onDismiss = onDismissModelSheet,
            onSelect = { p, m ->
                actions.onSelectModel(p, m)
                onDismissModelSheet()
            },
            onOpenProviders = {
                onDismissModelSheet()
                actions.onOpenProviders()
            },
        )
    }

    if (showToolsSheet) {
        val modelSupportsTools = selectedPair?.let { (p, m) -> actions.effectiveSupportsTools(p, m) } == true
        ToolsQuickSheet(
            state = ToolsSheetState(
                enabledTools = currentEnabledTools,
                configuredProviders = configuredWebProviders,
                activeProvider = activeWebProvider,
                enabledConnectors = currentEnabledConnectors,
                connectorConfigs = connectorConfigs,
                supportsTools = modelSupportsTools,
                isRhoAgent = isRhoAgent,
            ),
            actions = ToolsSheetActions(
                onToggleTool = actions.onToggleTool,
                onSelectProvider = actions.onSelectWebProvider,
                onManageProviders = {
                    onDismissToolsSheet()
                    actions.onOpenWebToolsSettings()
                },
                onToggleConnector = actions.onToggleConnector,
                onManageConnectors = {
                    onDismissToolsSheet()
                    actions.onOpenConnectorsSettings()
                },
                onOpenConnectorDetail = { id ->
                    onDismissToolsSheet()
                    actions.onOpenConnectorDetail(id)
                },
                onManageQuickJs = {
                    onDismissToolsSheet()
                    actions.onOpenQuickJsSettings()
                },
                onManageCurl = {
                    onDismissToolsSheet()
                    actions.onOpenCurlSettings()
                },
                onOpenWorkspaceFiles = {
                    onDismissToolsSheet()
                    onOpenWorkspaceSheet()
                },
                onDismiss = onDismissToolsSheet,
            ),
        )
    }

    if (showWorkspaceSheet) {
        WorkspaceFilesSheet(
            workspaceRoot = activeWorkspaceDir,
            onListFiles = actions.onListWorkspaceFiles,
            onImportFile = actions.onImportWorkspaceFile,
            onDeleteFile = actions.onDeleteWorkspaceFile,
            onOpenCodeViewer = actions.onOpenCodeViewer,
            onImportError = onWorkspaceImportError,
            onOpenWorkspaceSettings = actions.onOpenWorkspaceSettings,
            onDismiss = onDismissWorkspaceSheet,
        )
    }

    renameTarget?.let { target ->
        RenameConversationDialog(
            target = target,
            onConfirm = { newTitle ->
                actions.onRenameConversation(target.id, newTitle)
                onDismissRename()
            },
            onDismiss = onDismissRename,
        )
    }

    imageViewerRequest?.let { request ->
        ImageViewerDialog(
            request = request,
            onDismiss = onDismissImageViewer,
        )
    }

    unsupportedAttachmentDialog?.let { info ->
        AlertDialog(
            onDismissRequest = onDismissUnsupportedAttachment,
            title = { Text(info.title) },
            text = { Text(info.message) },
            confirmButton = {
                TextButton(onClick = onDismissUnsupportedAttachment) {
                    Text("知道了")
                }
            },
        )
    }
}
