package app.rho.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.rho.core.protocol.connectors.bili.BiliDialCode
import app.rho.core.protocol.connectors.bili.BiliDialCodes
import app.rho.core.protocol.connectors.bili.BiliGeetestChallenge
import app.rho.core.protocol.connectors.bili.BiliNavInfo
import app.rho.core.protocol.connectors.bili.BiliRiskVerifySession
import app.rho.ui.components.FormDialog
import app.rho.ui.components.GeetestCaptchaDialog
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
internal fun BiliRiskVerifyDialog(
    session: BiliRiskVerifySession,
    actions: BiliLoginActions,
    onVerifiedSuccess: (BiliNavInfo) -> Unit,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var smsCode by remember { mutableStateOf("") }
    var captchaKey by remember { mutableStateOf("") }
    var cooldownSeconds by remember { mutableIntStateOf(0) }
    var isSending by remember { mutableStateOf(false) }
    var isVerifying by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var isError by remember { mutableStateOf(false) }
    var pendingCaptcha by remember { mutableStateOf<BiliGeetestChallenge?>(null) }

    LaunchedEffect(cooldownSeconds) {
        if (cooldownSeconds > 0) {
            delay(1000L)
            cooldownSeconds = (cooldownSeconds - 1).coerceAtLeast(0)
        }
    }

    FormDialog(
        onDismissRequest = { if (!isVerifying) onDismiss() },
        title = { Text("安全验证") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "本次登录环境存在风险，需要验证绑定手机号：",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = session.hideTel.ifBlank { "已绑定手机号" },
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                OutlinedTextField(
                    value = smsCode,
                    onValueChange = { smsCode = it.filter { ch -> ch.isDigit() }.take(8) },
                    label = { Text("短信验证码") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    enabled = !isVerifying,
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (message != null) {
                    Text(
                        text = message.orEmpty(),
                        style = MaterialTheme.typography.bodySmall,
                        color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !isVerifying && !isSending && smsCode.isNotBlank() && captchaKey.isNotBlank(),
                onClick = {
                    isVerifying = true
                    isError = false
                    message = "正在验证并登录…"
                    scope.launch {
                        val credRes = actions.verifyRiskSmsAndLogin(session, smsCode, captchaKey)
                        val saved = credRes.fold(
                            onSuccess = { cred -> actions.saveCredential(cred) },
                            onFailure = { Result.failure(it) },
                        )
                        isVerifying = false
                        saved.fold(
                            onSuccess = onVerifiedSuccess,
                            onFailure = { err ->
                                isError = true
                                message = err.message ?: "风控验证失败，请重试"
                            },
                        )
                    }
                },
            ) {
                Text(if (isVerifying) "验证中…" else "确认")
            }
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(
                    enabled = !isSending && !isVerifying && cooldownSeconds == 0,
                    onClick = {
                        isSending = true
                        isError = false
                        message = "正在准备人机验证…"
                        scope.launch {
                            actions.preCapture().fold(
                                onSuccess = { challenge ->
                                    isSending = false
                                    pendingCaptcha = challenge
                                },
                                onFailure = { err ->
                                    isSending = false
                                    isError = true
                                    message = err.message ?: "获取人机验证失败"
                                },
                            )
                        }
                    },
                ) {
                    Text(if (cooldownSeconds > 0) "${cooldownSeconds}s" else "发送验证码")
                }
                TextButton(
                    enabled = !isVerifying,
                    onClick = onDismiss,
                ) {
                    Text("取消")
                }
            }
        },
    )

    pendingCaptcha?.let { challenge ->
        GeetestCaptchaDialog(
            challenge = challenge,
            onResult = { result ->
                pendingCaptcha = null
                isSending = true
                isError = false
                message = "正在发送短信验证码…"
                scope.launch {
                    actions.sendRiskSmsCode(session, result).fold(
                        onSuccess = { key ->
                            isSending = false
                            captchaKey = key
                            cooldownSeconds = SMS_COOLDOWN_SECONDS
                            isError = false
                            message = "短信验证码已发送，请查收"
                        },
                        onFailure = { err ->
                            isSending = false
                            isError = true
                            message = err.message ?: "发送短信验证码失败"
                        },
                    )
                }
            },
            onError = { msg ->
                pendingCaptcha = null
                isError = true
                message = msg
            },
            onDismiss = {
                pendingCaptcha = null
                message = "已取消人机验证"
            },
        )
    }
}

@Composable
internal fun DialCodePickerDialog(
    selected: BiliDialCode,
    onSelect: (BiliDialCode) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("选择国家/地区区号") },
        text = {
            LazyColumn(modifier = Modifier.heightIn(max = 360.dp)) {
                items(BiliDialCodes.ALL, key = { it.id }) { item ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onSelect(item) }
                            .padding(vertical = 12.dp, horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = item.name,
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (item.id == selected.id) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurface
                            },
                            fontWeight = if (item.id == selected.id) FontWeight.SemiBold else FontWeight.Normal,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = "+${item.countryId}",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}
