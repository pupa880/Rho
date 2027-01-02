package app.rho

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.core.content.ContextCompat
import app.rho.platform.ReplyNotificationHelper
import app.rho.platform.RhoStreamService
import app.rho.ui.StartupState
import app.rho.ui.StartupViewModel
import app.rho.ui.audio.AudioPlaybackController
import app.rho.ui.audio.RhoAudioService
import app.rho.ui.navigation.RhoAppRoot
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

class MainActivity : ComponentActivity() {
    private val startup: StartupViewModel by viewModels()
    private val pendingLocateAudioTrigger = MutableStateFlow(0)
    private val pendingOpenConversationId = MutableStateFlow<String?>(null)
    private var notificationPermissionRequestedThisSession = false
    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { /* playback and streaming proceed regardless of user choice */ }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        consumeLocateAudioIntent(intent)
        consumeOpenConversationIntent(intent)
    }

    private fun consumeLocateAudioIntent(intent: Intent?) {
        if (intent?.action == RhoAudioService.ACTION_LOCATE_AUDIO) {
            intent.action = null
            pendingLocateAudioTrigger.update { it + 1 }
        }
    }

    private fun consumeOpenConversationIntent(intent: Intent?) {
        if (intent?.action == ReplyNotificationHelper.ACTION_OPEN_CONVERSATION) {
            val convId = intent.getStringExtra(ReplyNotificationHelper.EXTRA_CONVERSATION_ID)
            intent.action = null
            intent.removeExtra(ReplyNotificationHelper.EXTRA_CONVERSATION_ID)
            if (!convId.isNullOrBlank()) {
                pendingOpenConversationId.value = convId
            }
        }
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            !notificationPermissionRequestedThisSession &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermissionRequestedThisSession = true
            try {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            } catch (_: Throwable) {
            }
        }
    }

    override fun onStart() {
        super.onStart()
        ReplyNotificationHelper.setAppInForeground(true)
        RhoStreamService.onAppEnteredForeground(applicationContext)
    }

    override fun onPause() {
        if (!isChangingConfigurations) {
            RhoStreamService.onAppLeavingForeground(applicationContext)
        }
        super.onPause()
    }

    override fun onStop() {
        ReplyNotificationHelper.setAppInForeground(false)
        (startup.state.value as? StartupState.Ready)?.repository?.flushConversationsIfDirty()
        super.onStop()
    }

    override fun onDestroy() {
        AudioPlaybackController.onRequestNotificationPermission = null
        ReplyNotificationHelper.onRequestNotificationPermission = null
        super.onDestroy()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AudioPlaybackController.attach(applicationContext)
        consumeLocateAudioIntent(intent)
        consumeOpenConversationIntent(intent)
        AudioPlaybackController.onRequestNotificationPermission = ::requestNotificationPermissionIfNeeded
        ReplyNotificationHelper.onRequestNotificationPermission = ::requestNotificationPermissionIfNeeded
        val startupState = startup.state
        enableEdgeToEdge()
        // Removing a focused AndroidView makes Android synchronously refocus the window.
        // Let the stable content frame take that request before Compose can remeasure a
        // LazyColumn in the middle of applying its changes. Direct child requests still work.
        findViewById<View>(android.R.id.content).isFocusableInTouchMode = true
        setContent {
            RhoAppRoot(
                application = application,
                startupState = startupState,
                onRetryStartup = startup::retry,
                pendingLocateAudioTrigger = pendingLocateAudioTrigger,
                pendingOpenConversationId = pendingOpenConversationId,
            )
        }
    }
}
