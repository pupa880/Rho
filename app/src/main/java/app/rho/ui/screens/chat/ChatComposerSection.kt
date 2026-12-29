package app.rho.ui.screens.chat

import android.content.Context
import android.net.Uri
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateSetOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.core.content.FileProvider
import app.rho.core.model.Attachment
import app.rho.core.model.ChatMessage
import app.rho.core.model.ContentBlock
import app.rho.core.model.ModelConfig
import app.rho.core.model.ProviderConfig
import app.rho.core.model.ReasoningEffort
import app.rho.ui.components.ComposerQuote
import app.rho.ui.components.QuoteComposer
import app.rho.ui.components.RecentPhoto
import java.io.File

@Stable
internal class ChatComposerState {
    val inputState = TextFieldState("")
    var composerQuotes by mutableStateOf<List<ComposerQuote>>(emptyList())
    var editingMessage by mutableStateOf<ChatMessage?>(null)
    var savedDraftBeforeEdit: Triple<TextFieldValue, List<ComposerQuote>, List<Attachment>>? = null
    var showAttachmentPanel by mutableStateOf(false)
    val selectedAttachments = mutableStateListOf<Attachment>()
    private val pendingImports = mutableStateSetOf<String>()
    val importingAttachments: Boolean get() = pendingImports.isNotEmpty()

    suspend fun trackAttachmentImport(source: String, block: suspend () -> Unit) {
        if (!pendingImports.add(source)) return
        try {
            block()
        } finally {
            pendingImports.remove(source)
        }
    }

    /** Maps gallery `content://` URIs to imported private-storage [Attachment.id] values. */
    val recentPhotoAttachmentIds = mutableStateMapOf<String, String>()

    val isBlankIdle: Boolean
        get() = editingMessage == null &&
            inputState.text.isEmpty() &&
            composerQuotes.isEmpty() &&
            selectedAttachments.isEmpty() && !importingAttachments

    private fun currentValue(): TextFieldValue =
        TextFieldValue(text = inputState.text.toString(), selection = inputState.selection)

    private fun setValue(value: TextFieldValue) {
        inputState.edit {
            replace(0, length, value.text)
            val safeStart = value.selection.start.coerceIn(0, length)
            val safeEnd = value.selection.end.coerceIn(0, length)
            selection = TextRange(safeStart, safeEnd)
        }
    }

    fun addAttachmentIfAbsent(att: Attachment) {
        if (selectedAttachments.none { it.uri == att.uri }) {
            selectedAttachments.add(att)
        }
    }

    fun removeAttachmentById(id: String) {
        selectedAttachments.removeAll { it.id == id }
        val keysToRemove = recentPhotoAttachmentIds.entries.filter { it.value == id }.map { it.key }
        keysToRemove.forEach { recentPhotoAttachmentIds.remove(it) }
    }

    fun isRecentPhotoSelected(sourceUri: String): Boolean {
        val mappedId = recentPhotoAttachmentIds[sourceUri]
        if (mappedId != null && selectedAttachments.any { it.id == mappedId }) return true
        return selectedAttachments.any { it.uri == sourceUri }
    }

    fun registerRecentPhotoAttachment(sourceUri: String, att: Attachment) {
        addAttachmentIfAbsent(att)
        recentPhotoAttachmentIds[sourceUri] = att.id
    }

    fun removeRecentPhoto(sourceUri: String): Boolean {
        val mappedId = recentPhotoAttachmentIds.remove(sourceUri)
        val removedMapped = if (mappedId != null) selectedAttachments.removeAll { it.id == mappedId } else false
        val removedDirect = selectedAttachments.removeAll { it.uri == sourceUri }
        return removedMapped || removedDirect
    }

    fun insertQuote(quoted: String) {
        val inserted = QuoteComposer.insertQuote(
            currentValue = currentValue(),
            currentQuotes = composerQuotes,
            quotedText = quoted,
        )
        setValue(inserted.value)
        composerQuotes = inserted.quotes
    }

    fun startEditing(msg: ChatMessage) {
        if (editingMessage == null) {
            savedDraftBeforeEdit = Triple(
                currentValue(),
                composerQuotes,
                selectedAttachments.toList(),
            )
        }
        val restored = QuoteComposer.fromContentBlocks(msg.blocks)
        setValue(restored.value)
        composerQuotes = restored.quotes
        selectedAttachments.clear()
        selectedAttachments.addAll(msg.attachments)
        editingMessage = msg
        showAttachmentPanel = false
    }

    fun clearEditing() {
        editingMessage = null
        savedDraftBeforeEdit = null
    }

    fun cancelEdit() {
        val prev = savedDraftBeforeEdit
        editingMessage = null
        savedDraftBeforeEdit = null
        if (prev != null) {
            setValue(prev.first)
            composerQuotes = prev.second
            selectedAttachments.clear()
            selectedAttachments.addAll(prev.third)
        } else {
            setValue(TextFieldValue(""))
            composerQuotes = emptyList()
            selectedAttachments.clear()
        }
    }

    fun resetDraft() {
        editingMessage = null
        savedDraftBeforeEdit = null
        setValue(TextFieldValue(""))
        composerQuotes = emptyList()
        selectedAttachments.clear()
        recentPhotoAttachmentIds.clear()
        showAttachmentPanel = false
    }

    /**
     * Restores queued message blocks/attachments back into the composer, prepending before any
     * existing draft with a newline separator so nothing the user typed is lost.
     */
    fun restoreQueuedContent(
        blocks: List<ContentBlock>,
        attachments: List<Attachment>,
    ) {
        val restored = QuoteComposer.fromContentBlocks(blocks)
        if (editingMessage != null) {
            val prev = savedDraftBeforeEdit
            val mergedPrev = if (prev == null || (prev.first.text.isEmpty() && prev.second.isEmpty())) {
                Triple(
                    restored.value,
                    restored.quotes,
                    mergeUniqueAttachments(attachments, prev?.third.orEmpty()),
                )
            } else if (restored.value.text.isEmpty() && restored.quotes.isEmpty()) {
                Triple(
                    prev.first,
                    prev.second,
                    mergeUniqueAttachments(attachments, prev.third),
                )
            } else {
                val combinedText = "${restored.value.text}\n${prev.first.text}"
                Triple(
                    TextFieldValue(combinedText, TextRange(combinedText.length)),
                    restored.quotes + prev.second,
                    mergeUniqueAttachments(attachments, prev.third),
                )
            }
            savedDraftBeforeEdit = mergedPrev
            return
        }

        val currentText = inputState.text.toString()
        val hasCurrentText = currentText.isNotEmpty() || composerQuotes.isNotEmpty()
        val hasRestoredText = restored.value.text.isNotEmpty() || restored.quotes.isNotEmpty()
        if (hasRestoredText) {
            if (!hasCurrentText) {
                setValue(TextFieldValue(restored.value.text, TextRange(restored.value.text.length)))
                composerQuotes = restored.quotes
            } else {
                val combinedText = "${restored.value.text}\n$currentText"
                setValue(TextFieldValue(combinedText, TextRange(combinedText.length)))
                composerQuotes = restored.quotes + composerQuotes
            }
        }
        for (att in attachments) {
            addAttachmentIfAbsent(att)
        }
    }

    private fun mergeUniqueAttachments(
        first: List<Attachment>,
        second: List<Attachment>,
    ): List<Attachment> {
        val result = ArrayList<Attachment>(first.size + second.size)
        val seen = HashSet<String>()
        for (att in first) {
            if (seen.add(att.uri)) result.add(att)
        }
        for (att in second) {
            if (seen.add(att.uri)) result.add(att)
        }
        return result
    }
}

@Immutable
internal data class ChatInputCapabilities(
    val selectedPair: Pair<ProviderConfig, ModelConfig>?,
    val supportsVision: Boolean,
    val supportsReasoning: Boolean,
    val currentEffort: ReasoningEffort,
    val supportsTools: Boolean,
    val activeToolCount: Int,
    val isStreaming: Boolean,
    val queuedMessages: List<QueuedChatMessage> = emptyList(),
    val applyImePadding: Boolean = true,
    val isRhoAgent: Boolean = false,
)

@Immutable
internal data class ChatInputActions(
    val onSelectReasoningEffort: (ReasoningEffort) -> Unit,
    val onOpenToolsSheet: () -> Unit,
    val onStopStreaming: () -> Unit,
    val onSendMessage: (List<ContentBlock>, List<Attachment>) -> Unit,
    val onSendQueuedMessagesNow: () -> Unit = {},
    val onRemoveQueuedMessage: (String) -> Unit = {},
    val onEditAndResendMessage: (String, List<ContentBlock>, List<Attachment>) -> Unit,
    val onTakePhoto: () -> Unit,
    val onPickFromGallery: () -> Unit,
    val onPickFile: () -> Unit,
    val onToggleRecentPhoto: (RecentPhoto) -> Unit,
    val onInputFocused: () -> Unit,
    val onHideKeyboardAndClearFocus: () -> Unit,
    val onOverlayHeightChanged: (Int) -> Unit,
)

internal fun createTempImageUri(context: Context): Uri {
    val dir = File(context.cacheDir, "camera").apply { mkdirs() }
    val file = File(dir, "rho_${System.currentTimeMillis()}.jpg")
    return FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
}

/**
 * Isolates composer state reads (`inputValue`, quotes, attachments, edit target) inside its own
 * recomposition scope so typing or IME composition never recomposes `ChatScreen`, `LazyColumn`, or `ChatDrawer`.
 */
@Composable
internal fun ChatComposerOverlaySection(
    composerState: ChatComposerState,
    capabilities: ChatInputCapabilities,
    actions: ChatInputActions,
    inputFocusRequester: FocusRequester,
    inputInteractionSource: MutableInteractionSource,
    modifier: Modifier = Modifier,
) {
    ChatInputOverlay(
        composerState = composerState,
        capabilities = capabilities,
        actions = actions,
        inputFocusRequester = inputFocusRequester,
        inputInteractionSource = inputInteractionSource,
        modifier = modifier,
    )
}
