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
        text = { Text("当前酷安查询已暂停等待验证，验证成功后会自动继续。暂不验证或退出验证页将结束本次查询。") },
        confirmButton = { TextButton(onClick = onVerify) { Text("去验证") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("暂不验证") } },
    )
}
