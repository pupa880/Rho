package app.rho.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Login
import androidx.compose.material.icons.outlined.Clear
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.Phone
import androidx.compose.material.icons.outlined.Sms
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.rho.core.protocol.BiliDialCode
import app.rho.core.protocol.BiliDialCodes
import app.rho.core.protocol.BiliGeetestChallenge
import app.rho.core.protocol.BiliGeetestResult
import app.rho.core.protocol.BiliNavInfo
import app.rho.core.protocol.BiliPasswordLoginOutcome
import app.rho.core.protocol.BiliRiskVerifySession
import app.rho.core.protocol.BiliSendSmsOutcome
import app.rho.core.protocol.BiliSmsLoginOutcome
import app.rho.ui.components.FormDialog
import app.rho.ui.components.GeetestCaptchaDialog
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val SMS_COOLDOWN_SECONDS = 60
private const val SMS_CODE_VALID_MS = 5 * 60 * 1000L

@Composable
internal fun PasswordLoginTab(
    actions: BiliLoginActions,
    onBusyChange: (Boolean) -> Unit,
    onLoginSuccess: (BiliNavInfo) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var username by remember { mutableStateOf("") }
    val passwordState = rememberTextFieldState()
    var showPassword by remember { mutableStateOf(false) }
    var isSubmitting by remember { mutableStateOf(false) }
    var statusText by remember { mutableStateOf<String?>(null) }
    var isError by remember { mutableStateOf(false) }
    var pendingCaptcha by remember { mutableStateOf<BiliGeetestChallenge?>(null) }
    var pendingRiskSession by remember { mutableStateOf<BiliRiskVerifySession?>(null) }

    fun submitLogin(captcha: BiliGeetestResult? = null) {
        if (isSubmitting) return
        val u = username.trim()
        val pwd = passwordState.text.toString().filterNot { it.isWhitespace() }
        if (u.isEmpty() || pwd.isEmpty()) {
            isError = true
            statusText = "请输入账号和密码"
            return
        }
        isSubmitting = true
        onBusyChange(true)
        isError = false
        statusText = if (captcha == null) "正在登录…" else "验证通过，正在登录…"
        scope.launch {
            when (val outcome = actions.loginByPassword(u, pwd, captcha)) {
                is BiliPasswordLoginOutcome.Success -> {
                    statusText = "登录成功，正在验证并加密保存…"
                    val saved = actions.saveCredential(outcome.credential)
                    isSubmitting = false
                    onBusyChange(false)
                    saved.fold(
                        onSuccess = onLoginSuccess,
                        onFailure = { err ->
                            isError = true
                            statusText = err.message ?: "保存登录态失败，请重试"
                        },
                    )
                }
                is BiliPasswordLoginOutcome.NeedCaptcha -> {
                    isSubmitting = false
                    onBusyChange(false)
                    statusText = "请完成人机验证以继续登录"
                    pendingCaptcha = outcome.challenge
                }
                is BiliPasswordLoginOutcome.NeedRiskVerify -> {
                    isSubmitting = false
                    onBusyChange(false)
                    statusText = "本次登录环境存在风险，需要验证绑定手机号"
                    pendingRiskSession = outcome.session
                }
                is BiliPasswordLoginOutcome.Error -> {
                    isSubmitting = false
                    onBusyChange(false)
                    isError = true
                    statusText = outcome.message
                }
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(top = 12.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (statusText != null) {
            BiliStatusCard(text = statusText.orEmpty(), isError = isError)
        }

        OutlinedTextField(
            value = username,
            onValueChange = { value ->
                username = value.filterNot { it.isWhitespace() }
                if (isError) {
                    isError = false
                    statusText = null
                }
            },
            label = { Text("账号") },
            placeholder = { Text("手机号 / 邮箱") },
            leadingIcon = { Icon(Icons.Outlined.Person, contentDescription = null) },
            trailingIcon = if (username.isNotEmpty() && !isSubmitting) {
                {
                    IconButton(onClick = { username = "" }) {
                        Icon(Icons.Outlined.Clear, contentDescription = "清空")
                    }
                }
            } else {
                null
            },
            enabled = !isSubmitting,
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )

        OutlinedSecureTextField(
            state = passwordState,
            label = { Text("密码") },
            leadingIcon = { Icon(Icons.Outlined.Lock, contentDescription = null) },
            trailingIcon = {
                IconButton(onClick = { showPassword = !showPassword }) {
                    Icon(
                        imageVector = if (showPassword) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                        contentDescription = if (showPassword) "隐藏密码" else "显示密码",
                    )
                }
            },
            textObfuscationMode = if (showPassword) TextObfuscationMode.Visible else TextObfuscationMode.RevealLastTyped,
            enabled = !isSubmitting,
            modifier = Modifier.fillMaxWidth(),
        )

        Spacer(modifier = Modifier.height(2.dp))

        Button(
            onClick = { submitLogin(captcha = null) },
            enabled = !isSubmitting && username.isNotBlank() && passwordState.text.isNotBlank(),
            modifier = Modifier.fillMaxWidth(),
        ) {
            if (isSubmitting) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.onPrimary,
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text("登录中…")
            } else {
                Icon(Icons.AutoMirrored.Outlined.Login, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("登录")
            }
        }

        Text(
            text = "根据 B 站官方登录接口规范，密码将在本地加盐并以 RSA 加密后传输，不会保存明文密码；本地仅加密存储登录凭证。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 4.dp),
        )
    }

    pendingCaptcha?.let { challenge ->
        GeetestCaptchaDialog(
            challenge = challenge,
            onResult = { result ->
                pendingCaptcha = null
                submitLogin(captcha = result)
            },
            onError = { msg ->
                pendingCaptcha = null
                isError = true
                statusText = msg
            },
            onDismiss = {
                pendingCaptcha = null
                statusText = "已取消人机验证"
            },
        )
    }

    pendingRiskSession?.let { session ->
        BiliRiskVerifyDialog(
            session = session,
            actions = actions,
            onVerifiedSuccess = { nav ->
                pendingRiskSession = null
                onLoginSuccess(nav)
            },
            onDismiss = {
                pendingRiskSession = null
            },
        )
    }
}

@Composable
internal fun SmsLoginTab(
    actions: BiliLoginActions,
    onBusyChange: (Boolean) -> Unit,
    onLoginSuccess: (BiliNavInfo) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var dialCode by remember { mutableStateOf(BiliDialCodes.DEFAULT) }
    var showDialPicker by remember { mutableStateOf(false) }
    var phone by remember { mutableStateOf("") }
    var smsCode by remember { mutableStateOf("") }
    var captchaKey by remember { mutableStateOf("") }
    var smsSentAtMs by remember { mutableLongStateOf(0L) }
    var cooldownSeconds by remember { mutableIntStateOf(0) }
    var isSendingSms by remember { mutableStateOf(false) }
    var isLoggingIn by remember { mutableStateOf(false) }
    var statusText by remember { mutableStateOf<String?>(null) }
    var isError by remember { mutableStateOf(false) }
    var pendingCaptcha by remember { mutableStateOf<BiliGeetestChallenge?>(null) }

    LaunchedEffect(cooldownSeconds) {
        if (cooldownSeconds > 0) {
            delay(1000L)
            cooldownSeconds = (cooldownSeconds - 1).coerceAtLeast(0)
        }
    }

    fun requestSmsCode(captcha: BiliGeetestResult? = null) {
        if (isSendingSms || isLoggingIn) return
        val cleanedPhone = phone.trim()
        if (cleanedPhone.isEmpty()) {
            isError = true
            statusText = "请先输入手机号"
            return
        }
        isSendingSms = true
        isError = false
        statusText = if (captcha == null) "正在请求发送验证码…" else "人机验证通过，正在发送短信验证码…"
        scope.launch {
            when (val outcome = actions.sendSmsCode(dialCode.countryId, cleanedPhone, captcha)) {
                is BiliSendSmsOutcome.Sent -> {
                    isSendingSms = false
                    captchaKey = outcome.captchaKey
                    smsSentAtMs = System.currentTimeMillis()
                    cooldownSeconds = SMS_COOLDOWN_SECONDS
                    isError = false
                    statusText = "短信验证码已发送，请查收"
                }
                is BiliSendSmsOutcome.NeedCaptcha -> {
                    isSendingSms = false
                    statusText = "请完成人机验证以发送短信验证码"
                    pendingCaptcha = outcome.challenge
                }
                is BiliSendSmsOutcome.Error -> {
                    isSendingSms = false
                    isError = true
                    statusText = outcome.message
                }
            }
        }
    }

    fun submitSmsLogin() {
        if (isLoggingIn || isSendingSms) return
        val cleanedPhone = phone.trim()
        val cleanedCode = smsCode.trim()
        if (cleanedPhone.isEmpty()) {
            isError = true
            statusText = "手机号不能为空"
            return
        }
        if (captchaKey.isBlank()) {
            isError = true
            statusText = "请先点击「获取验证码」"
            return
        }
        if (cleanedCode.isEmpty()) {
            isError = true
            statusText = "请输入短信验证码"
            return
        }
        if (System.currentTimeMillis() - smsSentAtMs > SMS_CODE_VALID_MS) {
            isError = true
            statusText = "验证码已过期，请重新获取"
            return
        }
        isLoggingIn = true
        onBusyChange(true)
        isError = false
        statusText = "正在登录…"
        scope.launch {
            when (val outcome = actions.loginBySms(dialCode.countryId, cleanedPhone, cleanedCode, captchaKey)) {
                is BiliSmsLoginOutcome.Success -> {
                    statusText = "登录成功，正在验证并加密保存…"
                    val saved = actions.saveCredential(outcome.credential)
                    isLoggingIn = false
                    onBusyChange(false)
                    saved.fold(
                        onSuccess = onLoginSuccess,
                        onFailure = { err ->
                            isError = true
                            statusText = err.message ?: "保存登录态失败，请重试"
                        },
                    )
                }
                is BiliSmsLoginOutcome.Error -> {
                    isLoggingIn = false
                    onBusyChange(false)
                    isError = true
                    statusText = outcome.message
                }
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(top = 12.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (statusText != null) {
            BiliStatusCard(text = statusText.orEmpty(), isError = isError)
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedButton(
                onClick = { showDialPicker = true },
                enabled = !isLoggingIn && !isSendingSms,
                modifier = Modifier.height(56.dp),
            ) {
                Text("+${dialCode.countryId}")
                Icon(Icons.Outlined.KeyboardArrowDown, contentDescription = "选择区号", modifier = Modifier.size(18.dp))
            }
            OutlinedTextField(
                value = phone,
                onValueChange = { value ->
                    phone = value.filter { it.isDigit() }
                    if (isError) {
                        isError = false
                        statusText = null
                    }
                },
                label = { Text("手机号") },
                leadingIcon = { Icon(Icons.Outlined.Phone, contentDescription = null) },
                trailingIcon = if (phone.isNotEmpty() && !isLoggingIn) {
                    {
                        IconButton(onClick = { phone = "" }) {
                            Icon(Icons.Outlined.Clear, contentDescription = "清空")
                        }
                    }
                } else {
                    null
                },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                enabled = !isLoggingIn,
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedTextField(
                value = smsCode,
                onValueChange = { value ->
                    smsCode = value.filter { it.isDigit() }.take(8)
                    if (isError) {
                        isError = false
                        statusText = null
                    }
                },
                label = { Text("短信验证码") },
                leadingIcon = { Icon(Icons.Outlined.Sms, contentDescription = null) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                enabled = !isLoggingIn,
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
            OutlinedButton(
                onClick = { requestSmsCode(captcha = null) },
                enabled = !isLoggingIn && !isSendingSms && cooldownSeconds == 0 && phone.isNotBlank(),
                modifier = Modifier.height(56.dp),
            ) {
                if (isSendingSms) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                } else {
                    Text(if (cooldownSeconds > 0) "${cooldownSeconds}s" else "获取验证码")
                }
            }
        }

        Spacer(modifier = Modifier.height(2.dp))

        Button(
            onClick = ::submitSmsLogin,
            enabled = !isLoggingIn && !isSendingSms && phone.isNotBlank() && smsCode.isNotBlank(),
            modifier = Modifier.fillMaxWidth(),
        ) {
            if (isLoggingIn) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.onPrimary,
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text("登录中…")
            } else {
                Icon(Icons.AutoMirrored.Outlined.Login, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("登录")
            }
        }

        Text(
            text = "手机号仅用于 B 站官方发送验证码与登录接口，不予保存；本地仅加密存储登录凭证。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 4.dp),
        )
    }

    if (showDialPicker) {
        DialCodePickerDialog(
            selected = dialCode,
            onSelect = {
                dialCode = it
                showDialPicker = false
            },
            onDismiss = { showDialPicker = false },
        )
    }

    pendingCaptcha?.let { challenge ->
        GeetestCaptchaDialog(
            challenge = challenge,
            onResult = { result ->
                pendingCaptcha = null
                requestSmsCode(captcha = result)
            },
            onError = { msg ->
                pendingCaptcha = null
                isError = true
                statusText = msg
            },
            onDismiss = {
                pendingCaptcha = null
                statusText = "已取消人机验证"
            },
        )
    }
}

@Composable
private fun BiliRiskVerifyDialog(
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
private fun DialCodePickerDialog(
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

@Composable
internal fun BiliStatusCard(
    text: String,
    isError: Boolean,
) {
    Surface(
        color = if (isError) {
            MaterialTheme.colorScheme.errorContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainerLow
        },
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = if (isError) {
                MaterialTheme.colorScheme.onErrorContainer
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
        )
    }
}
