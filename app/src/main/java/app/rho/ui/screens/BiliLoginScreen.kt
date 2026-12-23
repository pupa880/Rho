package app.rho.ui.screens

import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.QrCode2
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.rho.core.protocol.BiliCredential
import app.rho.core.protocol.BiliNavInfo
import app.rho.core.protocol.BiliQrLoginSession
import app.rho.core.protocol.BiliQrPollResult
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

private const val QR_VALID_SECONDS = 180
private const val QR_POLL_INTERVAL_MS = 2000L

private enum class BiliLoginTab(val label: String) {
    QR_CODE("扫码登录"),
    COOKIE("Cookie 登录"),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BiliLoginScreen(
    onGenerateQr: suspend () -> Result<BiliQrLoginSession>,
    onPollQr: suspend (String) -> BiliQrPollResult,
    onSaveCredential: suspend (BiliCredential) -> Result<BiliNavInfo>,
    onSaveCookie: suspend (String, String?) -> Result<BiliNavInfo>,
    onLoginSuccess: (BiliNavInfo) -> Unit,
    onBack: () -> Unit,
) {
    var selectedTab by remember { mutableStateOf(BiliLoginTab.QR_CODE) }
    var isSaving by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("登录 B 站") },
                navigationIcon = {
                    IconButton(onClick = onBack, enabled = !isSaving) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "返回")
                    }
                },
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            SingleChoiceSegmentedButtonRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 8.dp),
            ) {
                BiliLoginTab.entries.forEachIndexed { index, tab ->
                    SegmentedButton(
                        selected = selectedTab == tab,
                        onClick = { if (!isSaving) selectedTab = tab },
                        shape = SegmentedButtonDefaults.itemShape(index, BiliLoginTab.entries.size),
                        icon = {
                            val icon = if (tab == BiliLoginTab.QR_CODE) Icons.Outlined.QrCode2 else Icons.Outlined.Key
                            Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp))
                        },
                        label = { Text(tab.label) },
                    )
                }
            }

            AnimatedContent(
                targetState = selectedTab,
                transitionSpec = { fadeIn(tween(180)) togetherWith fadeOut(tween(140)) },
                label = "bili_login_tab",
                modifier = Modifier.weight(1f).fillMaxWidth(),
            ) { tab ->
                when (tab) {
                    BiliLoginTab.QR_CODE -> QrLoginTab(
                        onGenerateQr = onGenerateQr,
                        onPollQr = onPollQr,
                        onSaveCredential = onSaveCredential,
                        onSavingChange = { isSaving = it },
                        onLoginSuccess = onLoginSuccess,
                    )
                    BiliLoginTab.COOKIE -> CookieLoginTab(
                        onSaveCookie = onSaveCookie,
                        onSavingChange = { isSaving = it },
                        onLoginSuccess = onLoginSuccess,
                    )
                }
            }
        }
    }
}

@Composable
private fun QrLoginTab(
    onGenerateQr: suspend () -> Result<BiliQrLoginSession>,
    onPollQr: suspend (String) -> BiliQrPollResult,
    onSaveCredential: suspend (BiliCredential) -> Result<BiliNavInfo>,
    onSavingChange: (Boolean) -> Unit,
    onLoginSuccess: (BiliNavInfo) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var refreshNonce by remember { mutableIntStateOf(0) }
    var session by remember { mutableStateOf<BiliQrLoginSession?>(null) }
    var isLoadingQr by remember { mutableStateOf(true) }
    var leftSeconds by remember { mutableIntStateOf(QR_VALID_SECONDS) }
    var statusText by remember { mutableStateOf("正在获取登录二维码…") }
    var isError by remember { mutableStateOf(false) }
    var isScanned by remember { mutableStateOf(false) }
    var isExpired by remember { mutableStateOf(false) }
    var isCompleted by remember { mutableStateOf(false) }

    val qrBitmap by produceState<ImageBitmap?>(initialValue = null, session?.url) {
        val url = session?.url
        value = if (url.isNullOrBlank()) null else generateQrBitmap(url, sizePx = 640)
    }

    LaunchedEffect(refreshNonce) {
        isLoadingQr = true
        isError = false
        isScanned = false
        isExpired = false
        isCompleted = false
        leftSeconds = QR_VALID_SECONDS
        statusText = "正在获取登录二维码…"
        session = null
        val res = onGenerateQr()
        isLoadingQr = false
        res.fold(
            onSuccess = { qr ->
                session = qr
                statusText = "请使用 B 站 App 扫码，或点击下方按钮直接打开确认"
            },
            onFailure = { err ->
                isError = true
                statusText = err.message ?: "获取二维码失败，请重试"
            },
        )
    }

    LaunchedEffect(session?.qrcodeKey) {
        val activeSession = session ?: return@LaunchedEffect
        val startMs = System.currentTimeMillis()
        var nextPollAtMs = startMs + QR_POLL_INTERVAL_MS
        while (!isCompleted && !isExpired) {
            val elapsedSec = ((System.currentTimeMillis() - startMs) / 1000L).toInt()
            val remaining = (QR_VALID_SECONDS - elapsedSec).coerceAtLeast(0)
            leftSeconds = remaining
            if (remaining <= 0) {
                isExpired = true
                isError = false
                statusText = "二维码已过期，请点击刷新"
                break
            }
            val now = System.currentTimeMillis()
            if (now >= nextPollAtMs) {
                nextPollAtMs = now + QR_POLL_INTERVAL_MS
                when (val poll = onPollQr(activeSession.qrcodeKey)) {
                    BiliQrPollResult.Waiting -> Unit
                    BiliQrPollResult.ScannedPendingConfirm -> {
                        isScanned = true
                        isError = false
                        statusText = "已扫码，请在 B 站 App 中确认登录"
                    }
                    BiliQrPollResult.Expired -> {
                        isExpired = true
                        isError = false
                        leftSeconds = 0
                        statusText = "二维码已过期，请点击刷新"
                    }
                    is BiliQrPollResult.Success -> {
                        isCompleted = true
                        isError = false
                        statusText = "登录成功，正在验证并加密保存…"
                        onSavingChange(true)
                        val saved = onSaveCredential(poll.credential)
                        onSavingChange(false)
                        saved.fold(
                            onSuccess = { nav -> onLoginSuccess(nav) },
                            onFailure = { err ->
                                isCompleted = false
                                isExpired = true
                                isError = true
                                statusText = err.message ?: "保存登录态失败，请刷新重试"
                            },
                        )
                        break
                    }
                    is BiliQrPollResult.Error -> {
                        isError = true
                        statusText = poll.message
                    }
                }
            }
            delay(500L)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(top = 12.dp, bottom = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text(
            text = "无需 WebView，登录自动下发刷新令牌，支持风控周期自动续期",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )

        Surface(
            color = androidx.compose.ui.graphics.Color.White,
            shape = RoundedCornerShape(20.dp),
            tonalElevation = 0.dp,
            shadowElevation = 2.dp,
            modifier = Modifier.size(224.dp),
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.fillMaxSize().padding(14.dp),
            ) {
                when {
                    isLoadingQr || (session != null && qrBitmap == null) -> {
                        CircularProgressIndicator(modifier = Modifier.size(32.dp), strokeWidth = 3.dp)
                    }
                    qrBitmap != null -> {
                        Image(
                            bitmap = qrBitmap!!,
                            contentDescription = "B 站登录二维码",
                            modifier = Modifier
                                .fillMaxSize()
                                .clip(RoundedCornerShape(8.dp)),
                        )
                        if (isExpired) {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(androidx.compose.ui.graphics.Color.White.copy(alpha = 0.9f)),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = "已过期",
                                    color = androidx.compose.ui.graphics.Color.Black,
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                        }
                    }
                    else -> {
                        Text(
                            text = "二维码加载失败",
                            color = androidx.compose.ui.graphics.Color.DarkGray,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
            }
        }

        if (session != null && !isExpired && !isCompleted) {
            Text(
                text = "剩余有效时间：$leftSeconds 秒",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
            )
        }

        Surface(
            color = when {
                isError -> MaterialTheme.colorScheme.errorContainer
                isScanned || isCompleted -> MaterialTheme.colorScheme.primaryContainer
                else -> MaterialTheme.colorScheme.surfaceContainerLow
            },
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (isScanned || isCompleted) {
                    Icon(
                        imageVector = Icons.Outlined.CheckCircle,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.size(18.dp),
                    )
                }
                Text(
                    text = statusText,
                    style = MaterialTheme.typography.bodySmall,
                    color = when {
                        isError -> MaterialTheme.colorScheme.onErrorContainer
                        isScanned || isCompleted -> MaterialTheme.colorScheme.onPrimaryContainer
                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
            }
        }

        Row(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val activeUrl = session?.url
            Button(
                onClick = {
                    if (activeUrl.isNullOrBlank()) return@Button
                    val encoded = URLEncoder.encode(activeUrl, StandardCharsets.UTF_8.name())
                    val intent = Intent(Intent.ACTION_VIEW, Uri.parse("bilibili://browser?url=$encoded"))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    try {
                        context.startActivity(intent)
                    } catch (_: ActivityNotFoundException) {
                        scope.launch {
                            isError = true
                            statusText = "未检测到 B 站 App，请使用其他设备扫码或切换到 Cookie 登录"
                        }
                    }
                },
                enabled = !activeUrl.isNullOrBlank() && !isExpired && !isCompleted,
            ) {
                Icon(Icons.AutoMirrored.Outlined.OpenInNew, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("在 B 站 App 打开")
            }

            OutlinedButton(
                onClick = { refreshNonce++ },
                enabled = !isLoadingQr && !isCompleted,
            ) {
                Icon(Icons.Outlined.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("刷新")
            }
        }
    }
}

@Composable
private fun CookieLoginTab(
    onSaveCookie: suspend (String, String?) -> Result<BiliNavInfo>,
    onSavingChange: (Boolean) -> Unit,
    onLoginSuccess: (BiliNavInfo) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var cookieInput by remember { mutableStateOf("") }
    var refreshTokenInput by remember { mutableStateOf("") }
    var isVerifying by remember { mutableStateOf(false) }
    var statusText by remember { mutableStateOf("从浏览器复制 B 站 Cookie（至少包含 SESSDATA 与 bili_jct）；若同时填写 refresh_token（ac_time_value）可支持自动续期。") }
    var isError by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(top = 12.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Surface(
            color = if (isError) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.surfaceContainerLow,
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                text = statusText,
                style = MaterialTheme.typography.bodySmall,
                color = if (isError) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            )
        }

        OutlinedTextField(
            value = cookieInput,
            onValueChange = { cookieInput = it },
            label = { Text("Cookie（必填）") },
            placeholder = { Text("SESSDATA=...; bili_jct=...; DedeUserID=...") },
            enabled = !isVerifying,
            minLines = 4,
            maxLines = 8,
            modifier = Modifier.fillMaxWidth(),
        )

        OutlinedTextField(
            value = refreshTokenInput,
            onValueChange = { refreshTokenInput = it },
            label = { Text("refresh_token / ac_time_value（可选）") },
            placeholder = { Text("用于触发风控时自动刷新 Cookie") },
            enabled = !isVerifying,
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )

        Spacer(modifier = Modifier.height(4.dp))

        Button(
            onClick = {
                if (isVerifying) return@Button
                val cleaned = cookieInput.trim()
                if (!cleaned.contains("SESSDATA=")) {
                    isError = true
                    statusText = "未检测到 SESSDATA，请确认粘贴了完整的 B 站 Cookie"
                    return@Button
                }
                isVerifying = true
                isError = false
                statusText = "正在验证并加密保存…"
                onSavingChange(true)
                scope.launch {
                    val res = onSaveCookie(cleaned, refreshTokenInput.trim().ifEmpty { null })
                    isVerifying = false
                    onSavingChange(false)
                    res.fold(
                        onSuccess = { nav -> onLoginSuccess(nav) },
                        onFailure = { err ->
                            isError = true
                            statusText = err.message ?: "Cookie 验证失败，请检查后重试"
                        },
                    )
                }
            },
            enabled = !isVerifying && cookieInput.isNotBlank(),
            modifier = Modifier.fillMaxWidth(),
        ) {
            if (isVerifying) {
                CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                Spacer(modifier = Modifier.width(8.dp))
                Text("验证中…")
            } else {
                Icon(Icons.Outlined.CheckCircle, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("验证并保存")
            }
        }
    }
}

private suspend fun generateQrBitmap(content: String, sizePx: Int): ImageBitmap? =
    withContext(Dispatchers.Default) {
        runCatching {
            val hints = mapOf(
                EncodeHintType.CHARACTER_SET to "UTF-8",
                EncodeHintType.MARGIN to 1,
            )
            val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, sizePx, sizePx, hints)
            val width = matrix.width
            val height = matrix.height
            val pixels = IntArray(width * height)
            for (y in 0 until height) {
                val offset = y * width
                for (x in 0 until width) {
                    pixels[offset + x] = if (matrix.get(x, y)) Color.BLACK else Color.WHITE
                }
            }
            Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply {
                setPixels(pixels, 0, width, 0, 0, width, height)
            }.asImageBitmap()
        }.getOrNull()
    }
