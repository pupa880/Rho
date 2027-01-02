package app.rho.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.rho.core.protocol.connectors.bili.BiliDialCodes
import app.rho.core.protocol.connectors.bili.BiliGeetestChallenge
import app.rho.core.protocol.connectors.bili.BiliGeetestResult
import app.rho.core.protocol.connectors.bili.BiliNavInfo
import app.rho.core.protocol.connectors.bili.BiliPasswordLoginOutcome
import app.rho.core.protocol.connectors.bili.BiliRiskVerifySession
import app.rho.core.protocol.connectors.bili.BiliSendSmsOutcome
import app.rho.core.protocol.connectors.bili.BiliSmsLoginOutcome
import app.rho.ui.components.GeetestCaptchaDialog
import app.rho.ui.icons.RhoIcons
import app.rho.ui.theme.RhoIconSize
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal const val SMS_COOLDOWN_SECONDS = 60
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
            leadingIcon = { Icon(RhoIcons.User, contentDescription = null, modifier = Modifier.size(RhoIconSize.md)) },
            trailingIcon = if (username.isNotEmpty() && !isSubmitting) {
                {
                    IconButton(onClick = { username = "" }) {
                        Icon(RhoIcons.Close, contentDescription = "清空", modifier = Modifier.size(RhoIconSize.md))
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
            leadingIcon = { Icon(RhoIcons.Lock, contentDescription = null, modifier = Modifier.size(RhoIconSize.md)) },
            trailingIcon = {
                IconButton(onClick = { showPassword = !showPassword }) {
                    Icon(
                        imageVector = if (showPassword) RhoIcons.VisibilityOff else RhoIcons.Visibility,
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
                Icon(RhoIcons.Login, contentDescription = null, modifier = Modifier.size(RhoIconSize.md))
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
                Icon(RhoIcons.ChevronDown, contentDescription = "选择区号", modifier = Modifier.size(RhoIconSize.md))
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
                leadingIcon = { Icon(RhoIcons.Phone, contentDescription = null, modifier = Modifier.size(RhoIconSize.md)) },
                trailingIcon = if (phone.isNotEmpty() && !isLoggingIn) {
                    {
                        IconButton(onClick = { phone = "" }) {
                            Icon(RhoIcons.Close, contentDescription = "清空", modifier = Modifier.size(RhoIconSize.md))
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
                leadingIcon = { Icon(RhoIcons.Sms, contentDescription = null, modifier = Modifier.size(RhoIconSize.md)) },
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
                Icon(RhoIcons.Login, contentDescription = null, modifier = Modifier.size(RhoIconSize.md))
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
