package app.rho.ui.screens.chat

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.interaction.FocusInteraction
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import app.rho.core.model.BuiltInToolId
import app.rho.core.model.ModelConfig
import app.rho.core.model.ProviderConfig
import app.rho.core.model.ReasoningEffort
import app.rho.core.model.AttachmentImportResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Narrow, streaming-invariant slice of chat state consumed by [ChatComposerHost].
 * Decouples the input bar from [ChatUiState.activeConversation] so streaming token updates
 * never recompose the composer subtree.
 */
@Immutable
internal data class ChatComposerHostState(
    val activeConvId: String?,
    val isRhoAgent: Boolean,
    val currentReasoningEffort: ReasoningEffort,
    val selectedPair: Pair<ProviderConfig, ModelConfig>?,
    val isStreaming: Boolean,
    val queuedMessages: List<QueuedChatMessage>,
    val pendingQuotedText: String?,
    val pendingComposerRestore: ComposerRestoreRequest?,
    val hasProviders: Boolean,
    val drawerClosed: Boolean,
    val activeToolCount: Int,
)

@Immutable
internal data class ChatComposerHostActions(
    val isMessagesEmptyProvider: () -> Boolean,
    val onOpenToolsSheet: () -> Unit,
    val onUnsupportedAttachment: (AttachmentImportResult.Unsupported) -> Unit,
    val onOverlayHeightChanged: (Int) -> Unit,
)

@Composable
internal fun ChatComposerHost(
    hostState: ChatComposerHostState,
    actions: ChatActions,
    hostActions: ChatComposerHostActions,
    composerState: ChatComposerState,
    inputFocusRequester: FocusRequester,
    inputInteractionSource: MutableInteractionSource,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current

    val activeConvId = hostState.activeConvId
    val selectedPair = hostState.selectedPair
    val isStreaming = hostState.isStreaming

    // Preserve composer draft across conversation switches; only detach old-conversation edit target.
    var lastObservedConvId by remember { mutableStateOf(activeConvId) }
    LaunchedEffect(activeConvId) {
        if (activeConvId != lastObservedConvId) {
            lastObservedConvId = activeConvId
            if (composerState.editingMessage != null) {
                composerState.clearEditing()
            }
        }
    }

    var pendingFocusAfterQuote by remember { mutableStateOf(false) }
    LaunchedEffect(hostState.pendingQuotedText) {
        val quoted = hostState.pendingQuotedText ?: return@LaunchedEffect
        composerState.insertQuote(quoted)
        actions.onAcknowledgePendingQuotedText()
        pendingFocusAfterQuote = true
    }
    LaunchedEffect(pendingFocusAfterQuote) {
        if (!pendingFocusAfterQuote) return@LaunchedEffect
        delay(280L)
        withFrameNanos { }
        try {
            inputFocusRequester.requestFocus()
        } catch (_: Throwable) {
        }
        keyboard?.show()
        pendingFocusAfterQuote = false
    }

    LaunchedEffect(hostState.pendingComposerRestore?.id) {
        val restore = hostState.pendingComposerRestore ?: return@LaunchedEffect
        composerState.restoreQueuedContent(restore.blocks, restore.attachments)
        actions.onAcknowledgeComposerRestore(restore.conversationId, restore.id)
        if (restore.focusInput) {
            composerState.showAttachmentPanel = false
            withFrameNanos { }
            try {
                inputFocusRequester.requestFocus()
            } catch (_: Throwable) {
            }
            keyboard?.show()
        }
    }

    val currentOnUnsupported by rememberUpdatedState(hostActions.onUnsupportedAttachment)
    var pendingCameraUri by remember { mutableStateOf<Uri?>(null) }
    suspend fun importAttachment(uri: Uri, fromCamera: Boolean = false, recent: Boolean = false) {
        val source = uri.toString()
        composerState.trackAttachmentImport(source) {
            val result = try {
                actions.onResolveAttachment(uri, fromCamera)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                AttachmentImportResult.Unsupported("附件导入失败", "无法读取附件，请重试或重新选择。")
            }
            when (result) {
                is AttachmentImportResult.Success -> if (recent) {
                    composerState.registerRecentPhotoAttachment(source, result.attachment)
                } else {
                    composerState.addAttachmentIfAbsent(result.attachment)
                }
                is AttachmentImportResult.Unsupported -> currentOnUnsupported(result)
            }
        }
    }

    val photoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia(),
    ) { uris ->
        scope.launch {
            uris.forEach { uri -> importAttachment(uri) }
        }
    }
    val filePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch { importAttachment(uri) }
    }
    val cameraLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.TakePicture(),
    ) { success ->
        val uri = pendingCameraUri
        if (success && uri != null) {
            scope.launch { importAttachment(uri, fromCamera = true) }
        }
        pendingCameraUri = null
    }

    val currentOnDismissEmptyState by rememberUpdatedState(actions.onDismissEmptyState)
    val currentIsMessagesEmptyProvider by rememberUpdatedState(hostActions.isMessagesEmptyProvider)
    val currentHasProviders by rememberUpdatedState(hostState.hasProviders)
    LaunchedEffect(inputInteractionSource) {
        inputInteractionSource.interactions.collect { interaction ->
            if (interaction is FocusInteraction.Focus || interaction is PressInteraction.Press) {
                if (currentIsMessagesEmptyProvider() && currentHasProviders) currentOnDismissEmptyState()
                if (composerState.showAttachmentPanel) composerState.showAttachmentPanel = false
            }
        }
    }

    val currentOnOpenToolsSheet by rememberUpdatedState(hostActions.onOpenToolsSheet)
    val currentOnOverlayHeightChanged by rememberUpdatedState(hostActions.onOverlayHeightChanged)
    val inputActions = remember(
        actions,
        composerState,
        context,
        focusManager,
        keyboard,
        photoPickerLauncher,
        filePickerLauncher,
        cameraLauncher,
    ) {
        ChatInputActions(
            onSelectReasoningEffort = actions.onSelectReasoningEffort,
            onOpenToolsSheet = {
                focusManager.clearFocus()
                keyboard?.hide()
                currentOnOpenToolsSheet()
            },
            onStopStreaming = actions.onStopStreaming,
            onSendMessage = actions.onSendMessage,
            onSendQueuedMessagesNow = actions.onSendQueuedMessagesNow,
            onRemoveQueuedMessage = actions.onRemoveQueuedMessage,
            onEditAndResendMessage = actions.onEditAndResendMessage,
            onTakePhoto = {
                val uri = createTempImageUri(context)
                pendingCameraUri = uri
                cameraLauncher.launch(uri)
            },
            onPickFromGallery = {
                photoPickerLauncher.launch(
                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                )
            },
            onPickFile = { filePickerLauncher.launch(arrayOf("*/*")) },
            onToggleRecentPhoto = { photo ->
                val source = photo.uri.toString()
                if (!composerState.removeRecentPhoto(source)) {
                    scope.launch { importAttachment(photo.uri, recent = true) }
                }
            },
            onInputFocused = {
                if (currentIsMessagesEmptyProvider() && currentHasProviders) currentOnDismissEmptyState()
                if (composerState.showAttachmentPanel) composerState.showAttachmentPanel = false
            },
            onHideKeyboardAndClearFocus = {
                keyboard?.hide()
                focusManager.clearFocus()
            },
            onOverlayHeightChanged = { currentOnOverlayHeightChanged(it) },
        )
    }

    val inputCapabilities = ChatInputCapabilities(
        selectedPair = selectedPair,
        supportsVision = selectedPair?.second?.capabilities?.supportsVision == true,
        supportsReasoning = selectedPair?.second?.capabilities?.let {
            it.supportsReasoning || it.supportsEffortControl
        } == true,
        currentEffort = hostState.currentReasoningEffort,
        supportsTools = selectedPair?.let { (p, m) -> actions.effectiveSupportsTools(p, m) } == true,
        activeToolCount = hostState.activeToolCount,
        isStreaming = isStreaming,
        queuedMessages = hostState.queuedMessages,
        applyImePadding = hostState.drawerClosed,
        isRhoAgent = hostState.isRhoAgent,
    )

    ChatComposerOverlaySection(
        composerState = composerState,
        capabilities = inputCapabilities,
        actions = inputActions,
        inputFocusRequester = inputFocusRequester,
        inputInteractionSource = inputInteractionSource,
        modifier = modifier,
    )
}

internal fun computeActiveToolCount(
    enabledTools: Set<BuiltInToolId>,
    activeWebProvider: app.rho.core.model.WebProviderConfig?,
    enabledConnectors: Set<app.rho.core.model.ConnectorId>,
): Int {
    val webCount = if (activeWebProvider == null) 0
    else enabledTools.count { tool ->
        when (tool) {
            BuiltInToolId.WEB_SEARCH -> activeWebProvider.supportsSearch
            BuiltInToolId.WEB_IMAGE_SEARCH -> activeWebProvider.supportsImageSearch
            BuiltInToolId.WEB_FETCH -> activeWebProvider.supportsFetch
            BuiltInToolId.WORKSPACE, BuiltInToolId.CURL, BuiltInToolId.READ_IMAGE, BuiltInToolId.RUN_JS -> false
        }
    }
    val standaloneCount = listOf(BuiltInToolId.WORKSPACE, BuiltInToolId.CURL, BuiltInToolId.READ_IMAGE, BuiltInToolId.RUN_JS)
        .count { it in enabledTools }
    return webCount + standaloneCount + enabledConnectors.size
}
