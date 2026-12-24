package app.rho.ui.screens

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable

@Composable
fun CoolapkVerificationPrompt(onVerify: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("酷安需要人机验证") },
        text = { Text("刚才的酷安查询被服务端要求验证。是否现在前往验证？完成后可重试刚才的查询；暂不验证不会影响其他连接器。") },
        confirmButton = { TextButton(onClick = onVerify) { Text("去验证") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("暂不验证") } },
    )
}
