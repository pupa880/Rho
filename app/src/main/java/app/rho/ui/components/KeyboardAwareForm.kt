package app.rho.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.add
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SheetValue
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties

internal val EditorKeyboardGap = 12.dp

/** Count the scaffold's bottom inset only once and leave a little room above the keyboard. */
@Composable
internal fun Modifier.imeAwareContent(innerPadding: PaddingValues): Modifier =
    padding(innerPadding)
        .consumeWindowInsets(innerPadding)
        .windowInsetsPadding(WindowInsets.ime.add(WindowInsets(bottom = EditorKeyboardGap)))

/** Keep the IME inset outside the scroll container so Compose can bring its focused child into view. */
@Composable
internal fun Modifier.scrollableForm(innerPadding: PaddingValues): Modifier =
    imeAwareContent(innerPadding).verticalScroll(rememberScrollState())

/** Constrain the dialog to the visible window. Only the fields scroll, keeping both actions reachable. */
@Composable
internal fun FormDialog(
    onDismissRequest: () -> Unit,
    title: @Composable () -> Unit,
    text: @Composable () -> Unit,
    confirmButton: @Composable () -> Unit,
    dismissButton: @Composable () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismissRequest,
        properties = DialogProperties(decorFitsSystemWindows = false),
        modifier = Modifier.safeDrawingPadding(),
        title = title,
        text = { Box(Modifier.verticalScroll(rememberScrollState())) { text() } },
        confirmButton = confirmButton,
        dismissButton = dismissButton,
    )
}

// A partially expanded sheet can leave its search field below the top of the IME.
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun rememberFormSheetState() = rememberBottomSheetState(
    initialValue = SheetValue.Hidden,
    enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
)
