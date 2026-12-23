package app.rho.ui.screens.chat

import android.net.Uri
import androidx.compose.runtime.Immutable
import app.rho.core.model.Attachment
import app.rho.core.model.BuiltInToolId
import app.rho.core.model.ConnectorConfig
import app.rho.core.model.ConnectorId
import app.rho.core.model.ContentBlock
import app.rho.core.model.Conversation
import app.rho.core.model.ModelCapabilities
import app.rho.core.model.ModelConfig
import app.rho.core.model.ProviderConfig
import app.rho.core.model.ReasoningEffort
import app.rho.core.model.WebProviderConfig

@Immutable
data class ChatUiState(
    val providers: List<ProviderConfig>,
    val conversations: List<Conversation>,
    val activeConversation: Conversation?,
    val draftReasoningEffort: ReasoningEffort,
    val draftEnabledTools: Set<BuiltInToolId> = emptySet(),
    val draftEnabledConnectors: Set<ConnectorId> = emptySet(),
    val connectorConfigs: Map<ConnectorId, ConnectorConfig> = emptyMap(),
    val webProviders: List<WebProviderConfig> = emptyList(),
    val activeWebProviderId: String? = null,
    val selectedPair: Pair<ProviderConfig, ModelConfig>?,
    val streamingMessageId: String?,
    val streamingConversationIds: Set<String> = emptySet(),
    val statusBanner: String?,
    val scrollToUserMessageId: String?,
    val pendingJumpToLastUserTurn: Boolean = false,
    val pendingQuotedText: String? = null,
    val emptyStateDismissed: Boolean = false,
    val defaultSaveDirUri: String? = null,
    val defaultSaveDirName: String? = null,
    val savedScrollPosition: Pair<Int, Int>? = null,
)

@Immutable
data class ChatActions(
    val onDismissEmptyState: () -> Unit = {},
    val onSaveScrollPosition: (conversationId: String, firstVisibleItemIndex: Int, firstVisibleItemScrollOffset: Int) -> Unit = { _, _, _ -> },
    val onAcknowledgeJumpToLastUserTurn: () -> Unit = {},
    val onAcknowledgePendingQuotedText: () -> Unit = {},
    val lookupCapabilities: (String) -> ModelCapabilities? = { null },
    val effectiveSupportsTools: (ProviderConfig, ModelConfig) -> Boolean = { _, m -> m.capabilities.effectiveSupportsTools },
    val onAcknowledgeUserScroll: (String) -> Unit,
    val onDismissBanner: () -> Unit,
    val onSelectModel: (ProviderConfig, ModelConfig) -> Unit,
    val onSelectReasoningEffort: (ReasoningEffort) -> Unit,
    val onToggleTool: (BuiltInToolId) -> Unit = {},
    val onToggleConnector: (ConnectorId) -> Unit = {},
    val onSelectWebProvider: (String?) -> Unit = {},
    val onNewConversation: () -> Unit,
    val onOpenConversation: (String) -> Unit,
    val onRenameConversation: (String, String) -> Unit,
    val onDeleteConversation: (String) -> Unit,
    val onSendMessage: (List<ContentBlock>, List<Attachment>) -> Unit,
    val onEditAndResendMessage: (String, List<ContentBlock>, List<Attachment>) -> Unit,
    val onRegenerateMessage: (String) -> Unit,
    val onRetryCurrentRound: (String) -> Unit = {},
    val onSwitchBranch: (String) -> Unit = {},
    val onStopStreaming: () -> Unit,
    val onOpenUsageStats: () -> Unit = {},
    val onOpenSettings: () -> Unit,
    val onOpenProviders: () -> Unit,
    val onOpenWebToolsSettings: () -> Unit = {},
    val onOpenConnectorsSettings: () -> Unit = {},
    val onOpenQuickJsSettings: () -> Unit = {},
    val onPreviewHtml: (html: String, title: String) -> Unit,
    val onOpenCodeViewer: ((code: String, language: String) -> Unit)? = null,
    val onResolveAttachment: suspend (Uri) -> Attachment?,
)
