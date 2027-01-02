package app.rho.ui.components

import android.content.ClipData
import android.graphics.Rect as AndroidRect
import android.os.SystemClock
import android.view.ActionMode
import android.view.Menu
import android.view.MenuItem
import android.view.View
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.text.contextmenu.data.TextContextMenuItem
import androidx.compose.foundation.text.contextmenu.data.TextContextMenuKeys
import androidx.compose.foundation.text.contextmenu.data.TextContextMenuSession
import androidx.compose.foundation.text.contextmenu.provider.LocalTextContextMenuToolbarProvider
import androidx.compose.foundation.text.contextmenu.provider.TextContextMenuDataProvider
import androidx.compose.foundation.text.contextmenu.provider.TextContextMenuProvider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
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
import kotlin.coroutines.resume
import kotlin.math.roundToInt
import kotlinx.coroutines.suspendCancellableCoroutine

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
