package app.rho.ui.screens.chat

import android.net.Uri
import androidx.compose.runtime.Immutable
import app.rho.core.model.AppReleaseInfo
import app.rho.core.model.Attachment
import app.rho.core.model.BuiltInToolId
import app.rho.core.model.ConnectorConfig
import app.rho.core.model.ConnectorId
import app.rho.core.model.ContentBlock
import app.rho.core.model.Conversation
import app.rho.core.model.ModelCapabilities
import app.rho.core.model.ModelConfig
import app.rho.core.model.ModelPricing
import app.rho.core.model.ProviderConfig
import app.rho.core.model.ReasoningEffort
import app.rho.core.model.WebPreviewNetworkPolicy
import app.rho.core.model.WebProviderConfig
import app.rho.core.protocol.workspace.WorkspaceFileInfo
import app.rho.core.protocol.workspace.WorkspaceUsageStats
import app.rho.ui.audio.AudioTrackSource
import app.rho.platform.AttachmentImportResult
import java.io.File

@Immutable
data class PinnedAgentDrawerState(
    val isStreaming: Boolean = false,
    val activeTaskCount: Int = 0,
    val unreadProactiveCount: Int = 0,
)

@Immutable
data class ChatUiState(
    val providers: List<ProviderConfig>,
    val drawerConversations: List<DrawerConversationItem>,
    val pinnedAgentState: PinnedAgentDrawerState = PinnedAgentDrawerState(),
    val activeConversation: Conversation?,
    val suggestCompaction: Boolean = false,
    val isCompactingAgent: Boolean = false,
    val draftReasoningEffort: ReasoningEffort,
    val draftEnabledTools: Set<BuiltInToolId> = emptySet(),
    val draftEnabledConnectors: Set<ConnectorId> = emptySet(),
    val connectorConfigs: Map<ConnectorId, ConnectorConfig> = emptyMap(),
    val webProviders: List<WebProviderConfig> = emptyList(),
    val activeWebProviderId: String? = null,
    val selectedPair: Pair<ProviderConfig, ModelConfig>?,
    val streamingMessageId: String?,
    val queuedMessages: List<QueuedChatMessage> = emptyList(),
    val pendingComposerRestore: ComposerRestoreRequest? = null,
    val statusBanner: String?,
    val scrollToUserMessageId: String?,
    val scrollToItemKey: String? = null,
    val pendingJumpToLastUserTurn: Boolean = false,
    val pendingQuotedText: String? = null,
    val emptyStateDismissed: Boolean = false,
    val savedScrollPosition: Pair<Int, Int>? = null,
    val isForeground: Boolean = true,
    val usageConvertToCny: Boolean = false,
    val usageUsdToCnyRate: Double = 7.2,
    val registryReady: Boolean = true,
    val registryUpdatedAt: Long = 0L,
    val activeWorkspaceDir: File? = null,
    val webPreviewNetworkPolicy: WebPreviewNetworkPolicy = WebPreviewNetworkPolicy.ASK,
    val pendingUpdate: AppReleaseInfo? = null,
)

@Immutable
data class ChatActions(
    val onDismissEmptyState: () -> Unit = {},
    val onUpdatePromptShown: (String) -> Unit = {},
    val onSaveScrollPosition: (conversationId: String, firstVisibleItemIndex: Int, firstVisibleItemScrollOffset: Int) -> Unit = { _, _, _ -> },
    val onAcknowledgeJumpToLastUserTurn: () -> Unit = {},
    val onAcknowledgePendingQuotedText: () -> Unit = {},
    val lookupCapabilities: (String) -> ModelCapabilities? = { null },
    val resolveMessagePricing: (ProviderConfig?, String?) -> ModelPricing? = { _, _ -> null },
    val effectiveSupportsTools: (ProviderConfig, ModelConfig) -> Boolean = { _, m -> m.capabilities.effectiveSupportsTools },
    val onAcknowledgeUserScroll: (String) -> Unit,
    val onAcknowledgeItemScroll: (String) -> Unit = {},
    val onLocateAudioTrack: (AudioTrackSource) -> Unit = {},
    val onDismissBanner: () -> Unit,
    val onSelectModel: (ProviderConfig, ModelConfig) -> Unit,
    val onSelectReasoningEffort: (ReasoningEffort) -> Unit,
    val onToggleTool: (BuiltInToolId) -> Unit = {},
    val onToggleConnector: (ConnectorId) -> Unit = {},
    val onSelectWebProvider: (String?) -> Unit = {},
    val onNewConversation: () -> Unit,
    val onOpenRhoAgent: () -> Unit = {},
    val onOpenRhoAgentHub: () -> Unit = {},
    val onCompactRhoAgent: () -> Unit = {},
    val onFoldRhoAgentContext: () -> Unit = {},
    val onRunAgentTaskNow: (String) -> Unit = {},
    val onContinueProactiveMessage: () -> Unit = {},
    val onOpenConversation: (String) -> Unit,
    val findConversation: (String) -> Conversation? = { null },
    val streamingMessageIdFor: (String) -> String? = { null },
    val onRenameConversation: (String, String) -> Unit,
    val onDeleteConversation: (String) -> Unit,
    val onSendMessage: (List<ContentBlock>, List<Attachment>) -> Unit,
    val onSendQueuedMessagesNow: () -> Unit = {},
    val onRemoveQueuedMessage: (String) -> Unit = {},
    val onAcknowledgeComposerRestore: (conversationId: String, requestId: String) -> Unit = { _, _ -> },
    val onEditAndResendMessage: (String, List<ContentBlock>, List<Attachment>) -> Unit,
    val onRegenerateMessage: (String) -> Unit,
    val onRetryFromUserMessage: (String) -> Unit = {},
    val onRetryCurrentRound: (String) -> Unit = {},
    val onSwitchBranch: (String) -> Unit = {},
    val onStopStreaming: () -> Unit,
    val onOpenUsageStats: () -> Unit = {},
    val onOpenSettings: () -> Unit,
    val onOpenProviders: () -> Unit,
    val onOpenWebToolsSettings: () -> Unit = {},
    val onOpenConnectorsSettings: () -> Unit = {},
    val onOpenConnectorDetail: (ConnectorId) -> Unit = {},
    val onOpenQuickJsSettings: () -> Unit = {},
    val onOpenCurlSettings: () -> Unit = {},
    val onOpenWorkspaceSettings: () -> Unit = {},
    val onPreviewHtml: (html: String, title: String) -> Unit,
    val onOpenHtmlCode: (html: String, title: String) -> Unit = { html, title -> onPreviewHtml(html, title) },
    val onPreviewWidget: (code: String, title: String) -> Unit = { code, title -> onPreviewHtml(code, title) },
    val onOpenWidgetCode: (code: String, title: String) -> Unit = { code, title -> onOpenHtmlCode(code, title) },
    val onOpenCodeViewer: ((code: String, language: String) -> Unit)? = null,
    val onResolveAttachment: suspend (uri: Uri, deleteTempCacheFile: Boolean) -> AttachmentImportResult,
    val onListWorkspaceFiles: suspend () -> Pair<List<WorkspaceFileInfo>, WorkspaceUsageStats> = {
        emptyList<WorkspaceFileInfo>() to WorkspaceUsageStats(0, 0L)
    },
    val onImportWorkspaceFile: suspend (uri: Uri) -> AttachmentImportResult = {
        AttachmentImportResult.Unsupported("导入失败", "工作区未初始化")
    },
    val onDeleteWorkspaceFile: suspend (relativePath: String) -> Boolean = { false },
)
