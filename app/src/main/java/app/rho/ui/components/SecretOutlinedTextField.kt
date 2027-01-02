package app.rho.ui.components

import android.content.ClipData
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import app.rho.ui.icons.RhoIcons
import app.rho.ui.theme.RhoThemeTokens
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.nativeClipboardManager
import androidx.compose.ui.text.input.KeyboardType
import app.rho.ui.motion.RhoToggleIcon
import app.rho.ui.motion.RhoToggleIconColors
import app.rho.ui.motion.RhoToolbarActionReveal

/**
 * Secret input field that enforces OS-level secure masking while hidden, and switches to a
 * standard [OutlinedTextField] while revealed so users can freely select and copy the plaintext.
 */
@Composable
fun SecretOutlinedTextField(
    state: TextFieldState,
    visible: Boolean,
    onToggleVisible: () -> Unit,
    label: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    placeholder: (@Composable () -> Unit)? = null,
    showCopyWhenVisible: Boolean = true,
) {
    val clipboard = LocalClipboard.current
    val copyFeedback = rememberCopyFeedback(visible)

    val trailingIcons: @Composable () -> Unit = {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (showCopyWhenVisible) {
                RhoToolbarActionReveal(visible = visible && state.text.isNotEmpty()) {
                    IconButton(
                        onClick = {
                            val text = state.text.toString()
                            if (text.isNotEmpty()) {
                                clipboard.nativeClipboardManager.setPrimaryClip(
                                    ClipData.newPlainText(null, text),
                                )
                                copyFeedback.markCopied()
                            }
                        },
                    ) {
                        RhoToggleIcon(
                            active = copyFeedback.copied,
                            activeIcon = RhoIcons.Check,
                            inactiveIcon = RhoIcons.Copy,
                            contentDescription = "复制密钥",
                            activeContentDescription = "已复制",
                            colors = RhoToggleIconColors(
                                tint = RhoThemeTokens.colors.mutedContent,
                                activeTint = RhoThemeTokens.colors.success,
                            ),
                            label = "secret_copy_icon",
                        )
                    }
                }
            }
            IconButton(onClick = onToggleVisible) {
                RhoToggleIcon(
                    active = visible,
                    activeIcon = RhoIcons.VisibilityOff,
                    inactiveIcon = RhoIcons.Visibility,
                    contentDescription = "显示 API Key",
                    activeContentDescription = "隐藏 API Key",
                    label = "secret_visibility_icon",
                )
            }
        }
    }

    if (visible) {
        OutlinedTextField(
            state = state,
            label = { label() },
            placeholder = placeholder,
            lineLimits = TextFieldLineLimits.SingleLine,
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Password,
                autoCorrectEnabled = false,
            ),
            trailingIcon = trailingIcons,
            modifier = modifier,
        )
    } else {
        OutlinedSecureTextField(
            state = state,
            label = { label() },
            placeholder = placeholder,
            textObfuscationMode = TextObfuscationMode.RevealLastTyped,
            trailingIcon = trailingIcons,
            modifier = modifier,
        )
    }
}
