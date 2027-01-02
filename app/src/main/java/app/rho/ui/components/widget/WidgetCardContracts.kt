package app.rho.ui.components.widget

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.ui.graphics.Color

@Stable
internal data class WidgetToolbarState(
    val displayTitle: String,
    val isStreaming: Boolean,
    val isNativeFlow: Boolean,
    val isActive: Boolean,
    val showSource: Boolean,
    val copied: Boolean,
    val lineCount: Int,
    val hasPreviewFullscreen: Boolean,
    val toolbarBgColor: State<Color>,
    val toolbarIconTint: State<Color>,
)

@Immutable
internal data class WidgetToolbarActions(
    val onReload: () -> Unit,
    val onFullscreen: () -> Unit,
    val onToggleSource: () -> Unit,
    val onCopy: () -> Unit,
)

@Stable
internal data class LiveWidgetHostState(
    val widgetKey: String,
    val widgetTitle: String = "",
    val snapshotKey: String,
    val code: String,
    val reloadNonce: Int = 0,
    val themeTokens: WidgetThemeTokens,
    val bodyColor: Color,
    val heightDp: Int,
    val fallbackSnapshot: CachedWidgetSnapshot?,
)

@Immutable
internal data class LiveWidgetHostActions(
    val onHeightDpChanged: (Int) -> Unit,
    val onScriptError: (String) -> Unit,
)

internal data class WidgetWebViewBindSpec(
    val widgetKey: String,
    val widgetTitle: String = "",
    val snapshotKey: String,
    val heightDp: Int,
    val surfaceArgb: Int,
    val page: WidgetPage,
    val loadKey: String,
    val callbacks: WidgetWebViewCallbacks,
    val warmThemeScript: String? = null,
)
