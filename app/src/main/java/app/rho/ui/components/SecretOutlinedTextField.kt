package app.rho.ui.components

import android.content.ClipData
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.nativeClipboardManager
import androidx.compose.ui.text.input.KeyboardType
import app.rho.ui.motion.RhoToggleIcon
import app.rho.ui.motion.RhoToolbarActionReveal
import kotlinx.coroutines.delay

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
    var copied by remember { mutableStateOf(false) }

    LaunchedEffect(copied) {
        if (copied) {
            delay(1500)
            copied = false
        }
    }

    LaunchedEffect(visible) {
        if (!visible) copied = false
    }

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
                                copied = true
                            }
                        },
                    ) {
                        RhoToggleIcon(
                            active = copied,
                            activeIcon = Icons.Outlined.Check,
                            inactiveIcon = Icons.Outlined.ContentCopy,
                            contentDescription = "复制密钥",
                            activeContentDescription = "已复制",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            activeTint = MaterialTheme.colorScheme.primary,
                            label = "secret_copy_icon",
                        )
                    }
                }
            }
            IconButton(onClick = onToggleVisible) {
                RhoToggleIcon(
                    active = visible,
                    activeIcon = Icons.Outlined.VisibilityOff,
                    inactiveIcon = Icons.Outlined.Visibility,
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
