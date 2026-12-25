package app.rho.ui.components

import android.content.ClipData
import android.graphics.Rect as AndroidRect
import android.os.SystemClock
import android.view.ActionMode
import android.view.Menu
import android.view.MenuItem
import android.view.View
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.text.contextmenu.data.TextContextMenuData
import androidx.compose.foundation.text.contextmenu.data.TextContextMenuItem
import androidx.compose.foundation.text.contextmenu.data.TextContextMenuKeys
import androidx.compose.foundation.text.contextmenu.data.TextContextMenuSession
import androidx.compose.foundation.text.contextmenu.provider.LocalTextContextMenuToolbarProvider
import androidx.compose.foundation.text.contextmenu.provider.TextContextMenuDataProvider
import androidx.compose.foundation.text.contextmenu.provider.TextContextMenuProvider
import androidx.compose.foundation.text.input.OutputTransformation
import androidx.compose.foundation.text.input.TextFieldBuffer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.Clipboard
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.TextToolbar
import androidx.compose.ui.platform.TextToolbarStatus
import androidx.compose.ui.platform.nativeClipboardManager
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.unit.sp
import app.rho.core.model.ContentBlock
import java.util.UUID
import kotlin.math.roundToInt

/**
 * Sentinel character occupying a single index in [TextFieldValue.text] for each inline quote block.
 * Backspace / Delete removes the single placeholder char so the entire quote deletes atomically.
 */
const val QUOTE_PLACEHOLDER_CHAR: Char = '\uFFFC'

data class ComposerQuote(
    val id: String = UUID.randomUUID().toString(),
    val text: String,
)

data class QuoteVisualSpan(
    val quoteId: String,
    val transformedStart: Int,
    val transformedEnd: Int,
)

data class ComposerChangeResult(
    val value: TextFieldValue,
    val quotes: List<ComposerQuote>,
)

interface QuoteOffsetMapping {
    fun originalToTransformed(offset: Int): Int
    fun transformedToOriginal(offset: Int): Int

    companion object {
        val Identity: QuoteOffsetMapping = object : QuoteOffsetMapping {
            override fun originalToTransformed(offset: Int): Int = offset
            override fun transformedToOriginal(offset: Int): Int = offset
        }
    }
}

data class TransformedQuote(
    val text: AnnotatedString,
    val offsetMapping: QuoteOffsetMapping,
    val spans: List<QuoteVisualSpan>,
)

object QuoteComposer {
    private val whitespaceRegex = Regex("""[\s\u00A0\u3000]+""")

    fun trimQuoteText(raw: String): String =
        raw.trim { it.isWhitespace() || it == '\u00A0' || it == '\u3000' }

    fun formatChipText(fullText: String, maxChars: Int = 10): String {
        val singleLine = trimQuoteText(fullText).replace(whitespaceRegex, " ")
        val short = if (singleLine.length <= maxChars) {
            singleLine
        } else {
            singleLine.take(maxChars).trimEnd() + "…"
        }
        val atomic = short.replace(' ', '\u00A0')
        // Outer \u00A0 on both sides acts as visual horizontal margin outside the drawn pill background.
        return "\u00A0\u00A0❝\u00A0$atomic\u00A0❞\u00A0\u00A0"
    }

    fun formatPreviewLine(fullText: String, maxChars: Int = 36): String {
        val singleLine = trimQuoteText(fullText).replace(whitespaceRegex, " ")
        return if (singleLine.length <= maxChars) singleLine else singleLine.take(maxChars).trimEnd() + "…"
    }

    /**
     * Reconciles edits on [TextFieldValue] so deleting/replacing any [QUOTE_PLACEHOLDER_CHAR]
     * removes the corresponding [ComposerQuote] cleanly, and literal placeholders pasted by the user
     * are stripped to preserve the 1:1 invariant between placeholder chars and [quotes].
     */
    fun applyChange(
        oldValue: TextFieldValue,
        newValue: TextFieldValue,
        oldQuotes: List<ComposerQuote>,
    ): ComposerChangeResult {
        val oldText = oldValue.text
        val rawNewText = newValue.text
        if (oldText == rawNewText) {
            return ComposerChangeResult(newValue, oldQuotes)
        }

        // Compute minimal changed span [prefix, oldEnd) -> [prefix, newEnd)
        val minLen = minOf(oldText.length, rawNewText.length)
        var prefix = 0
        while (prefix < minLen && oldText[prefix] == rawNewText[prefix]) {
            prefix++
        }
        var suffix = 0
        while (
            suffix < (oldText.length - prefix) &&
            suffix < (rawNewText.length - prefix) &&
            oldText[oldText.length - 1 - suffix] == rawNewText[rawNewText.length - 1 - suffix]
        ) {
            suffix++
        }

        val oldEnd = oldText.length - suffix
        val newEnd = rawNewText.length - suffix
        val insertedRaw = rawNewText.substring(prefix, newEnd)
        val insertedClean = insertedRaw.filter { it != QUOTE_PLACEHOLDER_CHAR }

        val quotesBefore = oldText.substring(0, prefix).count { it == QUOTE_PLACEHOLDER_CHAR }
        val quotesRemoved = oldText.substring(prefix, oldEnd).count { it == QUOTE_PLACEHOLDER_CHAR }

        val nextQuotes = if (quotesRemoved > 0 && quotesBefore < oldQuotes.size) {
            val safeEnd = (quotesBefore + quotesRemoved).coerceAtMost(oldQuotes.size)
            oldQuotes.subList(0, quotesBefore) + oldQuotes.subList(safeEnd, oldQuotes.size)
        } else {
            oldQuotes
        }

        val finalValue = if (insertedClean.length == insertedRaw.length) {
            newValue
        } else {
            val rebuilt = rawNewText.substring(0, prefix) + insertedClean + rawNewText.substring(newEnd)
            val removedChars = insertedRaw.length - insertedClean.length
            val selStart = adjustSelectionAfterStrip(newValue.selection.start, prefix, newEnd, removedChars, rebuilt.length)
            val selEnd = adjustSelectionAfterStrip(newValue.selection.end, prefix, newEnd, removedChars, rebuilt.length)
            newValue.copy(text = rebuilt, selection = TextRange(selStart, selEnd))
        }

        return ComposerChangeResult(finalValue, nextQuotes)
    }

    private fun adjustSelectionAfterStrip(
        pos: Int,
        rangeStart: Int,
        rangeEnd: Int,
        removed: Int,
        maxLen: Int,
    ): Int = when {
        pos <= rangeStart -> pos
        pos >= rangeEnd -> pos - removed
        else -> (pos - removed).coerceAtLeast(rangeStart)
    }.coerceIn(0, maxLen)

    /**
     * Inserts a new inline quote block at the current cursor position (replacing active selection).
     */
    fun insertQuote(
        currentValue: TextFieldValue,
        currentQuotes: List<ComposerQuote>,
        quotedText: String,
    ): ComposerChangeResult {
        val cleaned = trimQuoteText(quotedText)
        if (cleaned.isEmpty()) return ComposerChangeResult(currentValue, currentQuotes)

        val text = currentValue.text
        val selStart = currentValue.selection.min.coerceIn(0, text.length)
        val selEnd = currentValue.selection.max.coerceIn(0, text.length)

        val quotesBefore = text.substring(0, selStart).count { it == QUOTE_PLACEHOLDER_CHAR }
        val quotesRemoved = text.substring(selStart, selEnd).count { it == QUOTE_PLACEHOLDER_CHAR }

        val newQuote = ComposerQuote(text = cleaned)
        val updatedQuotes = buildList {
            addAll(currentQuotes.take(quotesBefore))
            add(newQuote)
            val afterIdx = (quotesBefore + quotesRemoved).coerceAtMost(currentQuotes.size)
            addAll(currentQuotes.drop(afterIdx))
        }

        val updatedText = text.substring(0, selStart) + QUOTE_PLACEHOLDER_CHAR + text.substring(selEnd)
        val newCursor = (selStart + 1).coerceIn(0, updatedText.length)
        return ComposerChangeResult(
            value = TextFieldValue(text = updatedText, selection = TextRange(newCursor)),
            quotes = updatedQuotes,
        )
    }

    /**
     * Converts composer text + quotes into ordered [ContentBlock]s preserving text before/between/after quotes.
     */
    fun toContentBlocks(text: String, quotes: List<ComposerQuote>): List<ContentBlock> {
        val blocks = ArrayList<ContentBlock>()
        val buf = StringBuilder()
        var quoteIdx = 0

        fun flushText() {
            val s = buf.toString().trim()
            if (s.isNotEmpty()) {
                blocks.add(ContentBlock.TextBlock(text = s))
            }
            buf.setLength(0)
        }

        for (ch in text) {
            if (ch == QUOTE_PLACEHOLDER_CHAR) {
                flushText()
                quotes.getOrNull(quoteIdx)?.let { q ->
                    blocks.add(ContentBlock.QuoteBlock(id = q.id, text = q.text))
                }
                quoteIdx++
            } else {
                buf.append(ch)
            }
        }
        flushText()
        return blocks
    }

    /**
     * Reconstructs composer text + quotes when editing an existing user message.
     */
    fun fromContentBlocks(blocks: List<ContentBlock>): ComposerChangeResult {
        val sb = StringBuilder()
        val quotes = ArrayList<ComposerQuote>()
        var lastWasText = false

        for (block in blocks) {
            when (block) {
                is ContentBlock.TextBlock -> {
                    if (block.text.isNotEmpty()) {
                        if (lastWasText && sb.isNotEmpty()) sb.append("\n")
                        sb.append(block.text)
                        lastWasText = true
                    }
                }
                is ContentBlock.QuoteBlock -> {
                    sb.append(QUOTE_PLACEHOLDER_CHAR)
                    quotes.add(ComposerQuote(id = block.id, text = block.text))
                    lastWasText = false
                }
                else -> Unit
            }
        }
        val text = sb.toString()
        return ComposerChangeResult(
            value = TextFieldValue(text = text, selection = TextRange(text.length)),
            quotes = quotes,
        )
    }

    /**
     * Builds the transformed [AnnotatedString], exact [QuoteOffsetMapping], and visual pill spans.
     */
    fun buildTransformed(
        original: AnnotatedString,
        quotes: List<ComposerQuote>,
        quoteTextColor: Color,
        quoteBackgroundColor: Color,
    ): TransformedQuote {
        val raw = original.text
        if (quotes.isEmpty() || !raw.contains(QUOTE_PLACEHOLDER_CHAR)) {
            return TransformedQuote(original, QuoteOffsetMapping.Identity, emptyList())
        }

        val origToTrans = IntArray(raw.length + 1)
        val transToOrigList = ArrayList<Int>(raw.length * 4 + 1)
        val spans = ArrayList<QuoteVisualSpan>()

        var quoteIdx = 0
        val out = buildAnnotatedString {
            for (i in raw.indices) {
                val ch = raw[i]
                origToTrans[i] = length
                if (ch == QUOTE_PLACEHOLDER_CHAR) {
                    val q = quotes.getOrNull(quoteIdx)
                    val chip = formatChipText(q?.text.orEmpty())
                    val tStart = length
                    pushStyle(
                        SpanStyle(
                            color = quoteTextColor,
                            background = quoteBackgroundColor,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium,
                        )
                    )
                    append(chip)
                    pop()
                    val tEnd = length
                    if (q != null) {
                        // Trim 1 outer margin space on each side so the rounded pill has clean horizontal spacing.
                        val pillStart = (tStart + 1).coerceAtMost(tEnd)
                        val pillEnd = (tEnd - 1).coerceAtLeast(pillStart)
                        spans.add(QuoteVisualSpan(q.id, pillStart, pillEnd))
                    }
                    // Map the first half of the pill to before placeholder, second half to after.
                    val half = chip.length / 2
                    for (k in 0 until chip.length) {
                        transToOrigList.add(if (k < half) i else i + 1)
                    }
                    quoteIdx++
                } else {
                    append(ch)
                    transToOrigList.add(i)
                }
            }
            origToTrans[raw.length] = length
            transToOrigList.add(raw.length)
        }

        val transLen = out.length
        val origLen = raw.length
        val transToOrig = transToOrigList.toIntArray()

        val mapping = object : QuoteOffsetMapping {
            override fun originalToTransformed(offset: Int): Int {
                return origToTrans[offset.coerceIn(0, origLen)].coerceIn(0, transLen)
            }

            override fun transformedToOriginal(offset: Int): Int {
                return transToOrig[offset.coerceIn(0, transLen)].coerceIn(0, origLen)
            }
        }
        return TransformedQuote(out, mapping, spans)
    }
}

class QuoteOutputTransformation(
    private val quotesProvider: () -> List<ComposerQuote>,
    private val quoteTextColorProvider: () -> Color,
) : OutputTransformation {
    override fun TextFieldBuffer.transformOutput() {
        val quotes = quotesProvider()
        if (quotes.isEmpty()) return
        val raw = asCharSequence().toString()
        if (!raw.contains(QUOTE_PLACEHOLDER_CHAR)) return

        val quoteTextColor = quoteTextColorProvider()
        var quoteIdx = 0
        var offsetDelta = 0
        for (i in raw.indices) {
            if (raw[i] != QUOTE_PLACEHOLDER_CHAR) continue
            val q = quotes.getOrNull(quoteIdx)
            val chip = QuoteComposer.formatChipText(q?.text.orEmpty())
            val start = i + offsetDelta
            replace(start, start + 1, chip)
            val end = start + chip.length
            addStyle(
                SpanStyle(
                    color = quoteTextColor,
                    background = Color.Transparent,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                ),
                start,
                end,
            )
            offsetDelta += chip.length - 1
            quoteIdx++
        }
    }
}

fun Clipboard.copyPlainText(text: String) {
    var target: Clipboard = this
    while (target is QuoteInterceptingClipboard) {
        target = target.delegate
    }
    target.nativeClipboardManager.setPrimaryClip(ClipData.newPlainText(null, text))
}

/**
 * Intercepts Compose's clipboard write when the user taps「引用」so we extract the selected text
 * without overwriting the system clipboard. Uses a short deadline window so both synchronous and
 * coroutine-dispatched `setClipEntry` calls from Compose `SelectionContainer` are captured.
 */
class QuoteInterceptingClipboard(
    internal val delegate: Clipboard,
    private val onQuoteCaptured: (String) -> Unit,
) : Clipboard {
    private var capturePending = false
    private var captureDeadlineMs = 0L

    fun captureVia(copyAction: (() -> Unit)?) {
        if (copyAction == null) return
        capturePending = true
        captureDeadlineMs = SystemClock.uptimeMillis() + CAPTURE_WINDOW_MS
        copyAction()
    }

    override suspend fun getClipEntry(): ClipEntry? = delegate.getClipEntry()

    override suspend fun setClipEntry(clipEntry: ClipEntry?) {
        if (capturePending && SystemClock.uptimeMillis() <= captureDeadlineMs) {
            capturePending = false
            val raw = clipEntry?.clipData
                ?.takeIf { it.itemCount > 0 }
                ?.getItemAt(0)
                ?.text
                ?.toString()
                .orEmpty()
            val text = QuoteComposer.trimQuoteText(raw)
            if (text.isNotEmpty()) {
                onQuoteCaptured(text)
            }
        } else {
            capturePending = false
            delegate.setClipEntry(clipEntry)
        }
    }

    companion object {
        private const val CAPTURE_WINDOW_MS = 350L
    }
}

private class LayoutCoordinatesHolder(var value: LayoutCoordinates? = null)

/**
 * Provides a native floating ActionMode selection toolbar for Compose 1.13's `SelectionContainer`
 * with a leading「引用」item right before「复制」. Does not rely on
 * `LocalTextContextMenuToolbarProvider.current` being pre-populated above the screen.
 */
class QuoteTextContextMenuProvider(
    private val view: View,
    private val coordinatesProvider: () -> LayoutCoordinates?,
    private val onQuoteAction: (onCopyRequested: (() -> Unit)?) -> Unit,
) : TextContextMenuProvider {
    private var activeActionMode: ActionMode? = null

    fun hide() {
        activeActionMode?.finish()
        activeActionMode = null
    }

    override suspend fun showTextContextMenu(dataProvider: TextContextMenuDataProvider) {
        hide()
        suspendCancellableCoroutine<Unit> { continuation ->
            var closed = false
            var modeRef: ActionMode? = null
            val session = object : TextContextMenuSession {
                override fun close() {
                    if (!closed) {
                        closed = true
                        modeRef?.finish()
                        if (activeActionMode === modeRef) {
                            activeActionMode = null
                        }
                        if (continuation.isActive) {
                            continuation.resume(Unit)
                        }
                    }
                }
            }
            val callback = object : ActionMode.Callback2() {
                private var itemsById: Map<Int, TextContextMenuItem> = emptyMap()
                private var copyItem: TextContextMenuItem? = null

                override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean {
                    val data = dataProvider.data()
                    val items = data.components.filterIsInstance<TextContextMenuItem>()
                    val copy = items.firstOrNull { it.key == TextContextMenuKeys.CopyKey }
                    copyItem = copy
                    val map = LinkedHashMap<Int, TextContextMenuItem>()
                    var order = 0
                    if (copy != null) {
                        menu.add(Menu.NONE, MENU_ID_QUOTE, order++, "引用")
                            .setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
                    }
                    items.forEachIndexed { idx, item ->
                        val id = MENU_ID_ITEM_BASE + idx
                        map[id] = item
                        val label = when (item.key) {
                            TextContextMenuKeys.CopyKey -> "复制"
                            TextContextMenuKeys.CutKey -> "剪切"
                            TextContextMenuKeys.PasteKey -> "粘贴"
                            TextContextMenuKeys.SelectAllKey -> "全选"
                            else -> item.label
                        }
                        menu.add(Menu.NONE, id, order++, label)
                            .setShowAsAction(
                                if (item.key == TextContextMenuKeys.CopyKey ||
                                    item.key == TextContextMenuKeys.CutKey ||
                                    item.key == TextContextMenuKeys.PasteKey ||
                                    item.key == TextContextMenuKeys.SelectAllKey
                                ) {
                                    MenuItem.SHOW_AS_ACTION_IF_ROOM
                                } else {
                                    MenuItem.SHOW_AS_ACTION_NEVER
                                }
                            )
                    }
                    itemsById = map
                    return menu.size() > 0
                }

                override fun onPrepareActionMode(mode: ActionMode, menu: Menu): Boolean = false

                override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean {
                    if (item.itemId == MENU_ID_QUOTE) {
                        val copy = copyItem ?: return false
                        onQuoteAction { copy.onClick(session) }
                        session.close()
                        return true
                    }
                    val target = itemsById[item.itemId] ?: return false
                    target.onClick(session)
                    session.close()
                    return true
                }

                override fun onDestroyActionMode(mode: ActionMode) {
                    if (activeActionMode === mode) {
                        activeActionMode = null
                    }
                    if (!closed) {
                        closed = true
                        if (continuation.isActive) {
                            continuation.resume(Unit)
                        }
                    }
                }

                override fun onGetContentRect(mode: ActionMode, view: View, outRect: AndroidRect) {
                    val coords = coordinatesProvider()
                    if (coords != null && coords.isAttached) {
                        val bounds = dataProvider.contentBounds(coords)
                        val rootOffset = coords.positionInRoot()
                        outRect.set(
                            (bounds.left + rootOffset.x).roundToInt(),
                            (bounds.top + rootOffset.y).roundToInt(),
                            (bounds.right + rootOffset.x).roundToInt(),
                            (bounds.bottom + rootOffset.y).roundToInt(),
                        )
                    } else {
                        super.onGetContentRect(mode, view, outRect)
                    }
                }
            }
            val started = view.startActionMode(callback, ActionMode.TYPE_FLOATING)
            modeRef = started
            activeActionMode = started
            if (started == null) {
                session.close()
            } else {
                continuation.invokeOnCancellation {
                    view.post { session.close() }
                }
            }
        }
    }

    companion object {
        private const val MENU_ID_QUOTE = 100
        private const val MENU_ID_ITEM_BASE = 200
    }
}

@Composable
fun ProvideQuoteTextContextMenu(
    interceptingClipboard: QuoteInterceptingClipboard,
    modifier: Modifier = Modifier,
    onHideReady: ((() -> Unit) -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    val view = LocalView.current
    val coordsHolder = remember { LayoutCoordinatesHolder() }
    val provider = remember(view, interceptingClipboard) {
        QuoteTextContextMenuProvider(
            view = view,
            coordinatesProvider = { coordsHolder.value },
            onQuoteAction = { onCopyRequested ->
                interceptingClipboard.captureVia(onCopyRequested)
            },
        )
    }
    DisposableEffect(provider) {
        onHideReady?.invoke { provider.hide() }
        onDispose { provider.hide() }
    }
    Box(
        modifier = modifier.onGloballyPositioned { coordsHolder.value = it },
    ) {
        CompositionLocalProvider(
            LocalClipboard provides interceptingClipboard,
            LocalTextContextMenuToolbarProvider provides provider,
            content = content,
        )
    }
}

/**
 * Native floating ActionMode toolbar (`复制` / `引用` / `全选`) anchored to the selection rect.
 */
class QuoteTextToolbar(
    private val view: View,
    private val onQuoteAction: (onCopyRequested: (() -> Unit)?) -> Unit,
) : TextToolbar {
    private var actionMode: ActionMode? = null

    override var status: TextToolbarStatus = TextToolbarStatus.Hidden
        private set

    override fun showMenu(
        rect: Rect,
        onCopyRequested: (() -> Unit)?,
        onPasteRequested: (() -> Unit)?,
        onCutRequested: (() -> Unit)?,
        onSelectAllRequested: (() -> Unit)?,
    ) {
        hide()
        val callback = object : ActionMode.Callback2() {
            override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean {
                var order = 0
                if (onCopyRequested != null) {
                    menu.add(Menu.NONE, MENU_ID_QUOTE, order++, "引用")
                        .setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
                    menu.add(Menu.NONE, MENU_ID_COPY, order++, "复制")
                        .setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
                }
                if (onCutRequested != null) {
                    menu.add(Menu.NONE, MENU_ID_CUT, order++, "剪切")
                        .setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
                }
                if (onPasteRequested != null) {
                    menu.add(Menu.NONE, MENU_ID_PASTE, order++, "粘贴")
                        .setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
                }
                return menu.size() > 0
            }

            override fun onPrepareActionMode(mode: ActionMode, menu: Menu): Boolean = false

            override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean {
                when (item.itemId) {
                    MENU_ID_COPY -> onCopyRequested?.invoke()
                    MENU_ID_QUOTE -> onQuoteAction(onCopyRequested)
                    MENU_ID_CUT -> onCutRequested?.invoke()
                    MENU_ID_PASTE -> onPasteRequested?.invoke()
                    MENU_ID_SELECT_ALL -> onSelectAllRequested?.invoke()
                    else -> return false
                }
                mode.finish()
                return true
            }

            override fun onDestroyActionMode(mode: ActionMode) {
                if (actionMode === mode) {
                    actionMode = null
                    status = TextToolbarStatus.Hidden
                }
            }

            override fun onGetContentRect(mode: ActionMode, view: View, outRect: AndroidRect) {
                outRect.set(
                    rect.left.roundToInt(),
                    rect.top.roundToInt(),
                    rect.right.roundToInt(),
                    rect.bottom.roundToInt(),
                )
            }
        }
        status = TextToolbarStatus.Shown
        actionMode = view.startActionMode(callback, ActionMode.TYPE_FLOATING)
    }

    override fun hide() {
        status = TextToolbarStatus.Hidden
        actionMode?.finish()
        actionMode = null
    }

    companion object {
        private const val MENU_ID_COPY = 1
        private const val MENU_ID_QUOTE = 2
        private const val MENU_ID_CUT = 3
        private const val MENU_ID_PASTE = 4
        private const val MENU_ID_SELECT_ALL = 5
    }
}
